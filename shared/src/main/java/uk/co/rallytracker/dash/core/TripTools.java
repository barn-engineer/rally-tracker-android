package uk.co.rallytracker.dash.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The trip meter's tools from a rally computer of the Terratrip 303 kind (2.13.0): maximum speed, a stopwatch whose
 * stop also freezes the time of day (to check an official's time), a countdown timer, regularity (a target average
 * speed, changed on the fly, with how many seconds early or late and a seven-light indicator), and performance timers
 * (0-60, 0-100 and 0-a speed of your own, braking back to a stop; the last eight runs kept). Owned by {@link Trip},
 * under its lock, and kept in trip.json under "tools".
 */
final class TripTools {
    /** Standing still below this (m/s); moving off above it. */
    static final double STILL_MS = 0.3;
    /** Regularity's lights: within ±steps[0] s green, then a yellow to steps[1], a second yellow to steps[2], then red. */
    double[] regSteps = {1, 3, 6};

    // --- maximum speed (since the intermediate's zero, as the 303's)
    double maxMs;

    // --- stopwatch: running from start (clock), with acc seconds from before; stoppedAt: the time of day it stopped
    String swState = "idle";
    double swStart, swAcc;
    Double swStoppedAt;

    // --- countdown timer: lenS set; running to end (clock), or paused with leftS
    String cdState = "idle";
    double cdLen = 0, cdEnd, cdLeft;
    boolean cdDone;

    // --- regularity: target km/h; from start (clock) and the total at the start; earlier speeds banked
    double regKmh = 0;
    String regState = "idle";
    double regStart, regD0, regBankS, regBankM;
    Double regStoppedErr;
    boolean regWithStage;

    // --- performance timers: targets in the units shown (60, 100, a speed of your own); runs kept
    boolean perfOn;
    double perfCustom = 30;
    String perfState = "wait_stop";
    double perfT0, perfTStill, perfDecel0, perfTop;
    double perfPrevT = -1, perfPrevV;
    Map<String, Object> perfRun;
    List<Map<String, Object>> perfRuns = new ArrayList<>();
    static final int PERF_KEEP = 8;
    static final double PERF_MAX_S = 120;

    // ------------------------------------------------------------------ the speed, at each fix (GPS time, m/s)
    void speed(double t, double v, String units) {
        if (v > maxMs) maxMs = v;
        if (perfOn) perf(t, v, units);
        perfPrevT = t;
        perfPrevV = v;
    }

    /** The moment the speed crossed `at` between the last fix and this one (straight line between them). */
    private double cross(double t, double v, double at) {
        if (perfPrevT < 0 || v == perfPrevV) return t;
        double f = (at - perfPrevV) / (v - perfPrevV);
        return perfPrevT + Math.max(0, Math.min(1, f)) * (t - perfPrevT);
    }

    double[] targetsMs(String units) {
        double k = "miles".equals(units) ? Trip.MILE / 3600 : 1 / 3.6;
        return new double[]{60 * k, 100 * k, perfCustom * k};
    }

    static String[] targetNames(double custom) {
        return new String[]{"60", "100", fmtNum(custom)};
    }

    private static String fmtNum(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.format(Locale.ROOT, "%.1f", d);
    }

    private void perf(double t, double v, String units) {
        double[] tg = targetsMs(units);
        switch (perfState) {
            case "wait_stop":
                if (v < STILL_MS) { perfState = "ready"; perfTStill = t; }
                return;
            case "ready":
                if (v < STILL_MS) { perfTStill = t; return; }
                perfState = "accel";
                perfT0 = perfPrevT >= 0 && perfPrevV < STILL_MS ? cross(t, v, STILL_MS) : perfTStill;
                perfTop = v;
                perfRun = null;
                break;
            default:
                break;
        }
        if (v > perfTop) perfTop = v;
        if ("accel".equals(perfState)) {
            if (v < STILL_MS) {                       // back to a stop before any target: nothing recorded
                perfState = "ready";
                perfTStill = t;
                if (perfRun != null) finishRun(t, v);
                return;
            }
            for (int i = 0; i < tg.length; i++) {
                if (tg[i] <= 0) continue;
                String key = "t" + i;
                if (v >= tg[i] && (perfRun == null || !perfRun.containsKey(key))) {
                    if (perfRun == null) newRun(units);
                    perfRun.put(key, Math.round((cross(t, v, tg[i]) - perfT0) * 100) / 100.0);
                }
            }
            if (perfRun != null) {
                perfRun.put("top_kmh", Math.round(perfTop * 36) / 10.0);
                // braking from the highest target reached: timed from dropping below it back to a stop
                double hi = highestReached(tg);
                if (hi > 0 && v < hi && perfPrevV >= hi) {
                    perfState = "decel";
                    perfDecel0 = cross(t, v, hi);
                    perfRun.put("decel_from", perfRun.get("hi_name"));
                }
            }
            if (t - perfT0 > PERF_MAX_S) perfState = perfRun != null ? "decel_wait" : "wait_stop";
        } else if ("decel".equals(perfState)) {
            double hi = highestReached(tg);
            if (v >= hi) {                            // speeding up again: not a braking run after all
                perfState = "accel";
                perfRun.remove("decel_from");
                return;
            }
            if (v < STILL_MS) {
                perfRun.put("decel", Math.round((cross(t, v, STILL_MS) - perfDecel0) * 100) / 100.0);
                finishRun(t, v);
            }
        } else if ("decel_wait".equals(perfState)) {
            if (v < STILL_MS) finishRun(t, v);
        }
    }

    private double highestReached(double[] tg) {
        double hi = 0;
        for (int i = 0; i < tg.length; i++) if (perfRun != null && perfRun.containsKey("t" + i) && tg[i] > hi) {
            hi = tg[i];
            perfRun.put("hi_name", targetNames(perfCustom)[i]);
        }
        return hi;
    }

    private void newRun(String units) {
        perfRun = new LinkedHashMap<>();
        perfRun.put("at", perfT0);
        perfRun.put("units", units);
        perfRun.put("names", java.util.Arrays.asList(targetNames(perfCustom)));
        perfRuns.add(perfRun);
        while (perfRuns.size() > PERF_KEEP) perfRuns.remove(0);
    }

    private void finishRun(double t, double v) {
        perfRun = null;
        perfState = "ready";
        perfTStill = t;
    }

    // ------------------------------------------------------------------ commands (null: not one of ours)
    String command(String cmd, Map<String, Object> c, double now, double total, boolean stageRunning, double stageStart, double stageTotal0) {
        switch (cmd) {
            case "max_reset": maxMs = 0; return "";
            // stopwatch
            case "sw": return command(swState.equals("running") ? "sw_stop" : "sw_start", c, now, total, stageRunning, stageStart, stageTotal0);
            case "sw_start":
                if (swState.equals("running")) return "";
                swStart = now;
                swState = "running";
                swStoppedAt = null;
                return "";
            case "sw_stop":
                if (!swState.equals("running")) return "";
                swAcc += now - swStart;
                swState = "stopped";
                swStoppedAt = now;
                return "";
            case "sw_reset":
                swState = "idle";
                swAcc = 0;
                swStoppedAt = null;
                return "";
            // countdown timer
            case "cd_set": {
                double s = Trip.numOf(c, "s");
                if (s <= 0 || s > 24 * 3600) throw new IllegalArgumentException("a countdown of up to 24 hours");
                cdLen = s;
                cdLeft = s;
                cdState = "idle";
                cdDone = false;
                return "";
            }
            case "cd": return command(cdState.equals("running") ? "cd_stop" : "cd_start", c, now, total, stageRunning, stageStart, stageTotal0);
            case "cd_start":
                if (cdLen <= 0) throw new IllegalArgumentException("set the countdown first");
                if (cdState.equals("running")) return "";
                if (cdState.equals("idle") || cdLeft <= 0) cdLeft = cdLen;
                cdEnd = now + cdLeft;
                cdState = "running";
                cdDone = false;
                return "";
            case "cd_stop":
                if (!cdState.equals("running")) return "";
                cdLeft = Math.max(0, cdEnd - now);
                cdState = "paused";
                return "";
            case "cd_reset":
                cdState = "idle";
                cdLeft = cdLen;
                cdDone = false;
                return "";
            // regularity
            case "reg_speed": {
                double k = Trip.numOf(c, "kmh");
                if (k <= 0 || k > 250) throw new IllegalArgumentException("a target average of up to 250 km/h");
                if (regState.equals("running")) {          // a change of speed on the way: what's done so far is banked
                    double d = total - regD0;
                    regBankS += (d - regBankM) / (regKmh / 3.6);
                    regBankM = d;
                }
                regKmh = k;
                return String.format(Locale.ROOT, "Target average %s km/h", fmtNum(Math.round(k * 10) / 10.0));
            }
            case "reg_start": {
                if (regKmh <= 0) throw new IllegalArgumentException("set the target average speed first");
                boolean atStage = Boolean.TRUE.equals(c.get("from_stage"));
                if (atStage && !stageRunning) throw new IllegalArgumentException("the stage timer isn't running");
                regStart = atStage ? stageStart : now;
                regD0 = atStage ? stageTotal0 : total;
                regBankS = regBankM = 0;
                regState = "running";
                regStoppedErr = null;
                return atStage ? "Regularity from the stage start" : "Regularity started";
            }
            case "reg_stop":
                if (!regState.equals("running")) return "";
                regStoppedErr = regErr(now, total);
                regState = "stopped";
                return "";
            case "reg_reset":
                regState = "idle";
                regStoppedErr = null;
                return "";
            case "reg_with_stage":
                regWithStage = Boolean.TRUE.equals(c.get("on"));
                return regWithStage ? "Regularity starts with the stage timer" : "";
            case "reg_steps": {
                double a = Trip.numOf(c, "a"), b = Trip.numOf(c, "b"), d = Trip.numOf(c, "c");
                if (!(a > 0 && b > a && d > b && d <= 60)) throw new IllegalArgumentException("three steps getting bigger, e.g. 1, 3, 6 seconds");
                regSteps = new double[]{a, b, d};
                return "";
            }
            // performance timers
            case "perf_on":
                perfOn = Boolean.TRUE.equals(c.get("on"));
                perfState = "wait_stop";
                perfRun = null;
                return perfOn ? "Performance timing on: stop, then go" : "Performance timing off";
            case "perf_custom": {
                double k = Trip.numOf(c, "speed");
                if (k < 5 || k > 300) throw new IllegalArgumentException("a speed of 5 to 300");
                perfCustom = k;
                return "";
            }
            case "perf_clear":
                perfRuns = new ArrayList<>();
                perfRun = null;
                return "Performance times cleared";
            default:
                return null;
        }
    }

    /** The stage timer has started: regularity too, if it's set to. */
    void stageStarted(double start, double total0) {
        if (regWithStage && regKmh > 0) {
            regStart = start;
            regD0 = total0;
            regBankS = regBankM = 0;
            regState = "running";
            regStoppedErr = null;
        }
    }

    /** Seconds late (+) or early (−) against the target average, so far. */
    double regErr(double now, double total) {
        double d = total - regD0;
        double ideal = regBankS + (d - regBankM) / (regKmh / 3.6);
        return (now - regStart) - ideal;
    }

    /** −3..+3: the light lit (0 green; negative: early, too fast; positive: late, too slow). */
    int regLight(double err) {
        double a = Math.abs(err);
        int n = a <= regSteps[0] ? 0 : a <= regSteps[1] ? 1 : a <= regSteps[2] ? 2 : 3;
        return err < 0 ? -n : n;
    }

    // ------------------------------------------------------------------ what the page shows
    Map<String, Object> snapshot(double now, double total, String units, Trip.Clock clock) {
        Map<String, Object> sw = Json.obj("state", swState, "s", swState.equals("running") ? swAcc + now - swStart : swAcc,
                "stopped_local", swStoppedAt == null ? null : clock.fmt(swStoppedAt, "HH:mm:ss") + String.format(Locale.ROOT, ".%d", (long) Math.floor(swStoppedAt * 10) % 10));
        double left = cdState.equals("running") ? Math.max(0, cdEnd - now) : cdState.equals("idle") ? cdLen : cdLeft;
        if (cdState.equals("running") && left <= 0 && !cdDone) cdDone = true;
        Map<String, Object> cd = Json.obj("state", cdState, "len_s", cdLen, "left_s", left, "done", cdDone);
        Map<String, Object> reg = Json.obj("state", regState, "kmh", regKmh > 0 ? regKmh : null, "with_stage", regWithStage,
                "steps", java.util.Arrays.asList(regSteps[0], regSteps[1], regSteps[2]));
        if (regState.equals("running")) {
            double err = regErr(now, total);
            reg.put("err_s", err);
            reg.put("light", regLight(err));
            reg.put("dist_m", total - regD0);
            reg.put("elapsed_s", now - regStart);
        } else if (regStoppedErr != null) {
            reg.put("err_s", regStoppedErr);
            reg.put("light", regLight(regStoppedErr));
        }
        Map<String, Object> perf = Json.obj("on", perfOn, "state", perfState, "custom", perfCustom,
                "names", java.util.Arrays.asList(targetNames(perfCustom)), "runs", new ArrayList<>(perfRuns));
        if (perfOn && "accel".equals(perfState) && perfPrevT >= 0) perf.put("live_s", perfPrevT - perfT0);
        return Json.obj("max_kmh", maxMs > 0 ? maxMs * 3.6 : null, "sw", sw, "cd", cd, "reg", reg, "perf", perf);
    }

    // ------------------------------------------------------------------ kept
    Map<String, Object> save() {
        return Json.obj("max", maxMs, "sw", Json.obj("state", swState, "start", swStart, "acc", swAcc, "stopped_at", swStoppedAt),
                "cd", Json.obj("state", cdState, "len", cdLen, "end", cdEnd, "left", cdLeft),
                "reg", Json.obj("kmh", regKmh, "state", regState, "start", regStart, "d0", regD0, "bank_s", regBankS, "bank_m", regBankM,
                        "stopped_err", regStoppedErr, "with_stage", regWithStage,
                        "steps", java.util.Arrays.asList(regSteps[0], regSteps[1], regSteps[2])),
                "perf", Json.obj("on", perfOn, "custom", perfCustom, "runs", new ArrayList<>(perfRuns)));
    }

    @SuppressWarnings("unchecked")
    void load(Object o) {
        if (!(o instanceof Map)) return;
        Map<String, Object> d = (Map<String, Object>) o;
        maxMs = n(d.get("max"), 0);
        if (d.get("sw") instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) d.get("sw");
            swState = Json.str(m, "state", "idle");
            swStart = n(m.get("start"), 0);
            swAcc = n(m.get("acc"), 0);
            swStoppedAt = m.get("stopped_at") instanceof Number ? ((Number) m.get("stopped_at")).doubleValue() : null;
        }
        if (d.get("cd") instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) d.get("cd");
            cdState = Json.str(m, "state", "idle");
            cdLen = n(m.get("len"), 0);
            cdEnd = n(m.get("end"), 0);
            cdLeft = n(m.get("left"), 0);
        }
        if (d.get("reg") instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) d.get("reg");
            regKmh = n(m.get("kmh"), 0);
            regState = Json.str(m, "state", "idle");
            regStart = n(m.get("start"), 0);
            regD0 = n(m.get("d0"), 0);
            regBankS = n(m.get("bank_s"), 0);
            regBankM = n(m.get("bank_m"), 0);
            regStoppedErr = m.get("stopped_err") instanceof Number ? ((Number) m.get("stopped_err")).doubleValue() : null;
            regWithStage = Boolean.TRUE.equals(m.get("with_stage"));
            if (m.get("steps") instanceof List && ((List<Object>) m.get("steps")).size() == 3) {
                List<Object> s = (List<Object>) m.get("steps");
                regSteps = new double[]{n(s.get(0), 1), n(s.get(1), 3), n(s.get(2), 6)};
            }
        }
        if (d.get("perf") instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) d.get("perf");
            perfOn = Boolean.TRUE.equals(m.get("on"));
            perfCustom = n(m.get("custom"), 30);
            if (m.get("runs") instanceof List)
                for (Object r : (List<Object>) m.get("runs")) if (r instanceof Map) perfRuns.add((Map<String, Object>) r);
        }
    }

    private static double n(Object o, double dflt) { return o instanceof Number ? ((Number) o).doubleValue() : dflt; }
}
