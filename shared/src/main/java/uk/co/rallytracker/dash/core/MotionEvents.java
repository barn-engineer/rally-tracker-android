package uk.co.rallytracker.dash.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Picks out what a viewer of the tracker wants to see from the motion sensors and the GPS, as small events that go
 * in the next message to AWS (the evt list):
 *
 * brake       long_g below -evt_brake_g for 0.3 s or more: peak g, how long, speed in and out
 * corner      |lat_g| above evt_corner_g for 0.5 s or more: peak g, left or right
 * jump        vertical g near zero for 0.12 s or more (airborne), then the landing: time in the air, landing g
 * impact      a jolt over evt_impact_g (horizontal, or vertical above 1 + evt_impact_g)
 * spin        yaw above evt_spin_dps for 0.3 s or more
 * stop        from evt_stop_mph (50) or more to a standstill within evt_stop_s (3 s): beyond normal braking (GPS)
 * possible_off   an impact, spin or stop, then no movement for evt_off_s (60 s): someone should check on the crew.
 *             With engine (running / stopped / unknown) and peak_g (the largest g in the 5 s before the trigger).
 *             Not raised for 60 s after the crew ends a run (session_end).
 * resumed     after a possible_off, the car moved more than 50 m or above 10 mph: ref_ms = the possible_off's ms
 * crew_ok     after a possible_off, the crew pressed OK (shown for 60 s): ref_ms
 * session_end the crew ended the run or closed the app, or the run ended once parked (reason: crew, app_closed,
 *             parked): a silence after it is deliberate
 *
 * Every value is a string, like the rest of the message. g events need the motion sensors calibrated; stop and
 * possible_off need only the GPS.
 *
 * Not at walking pace, and not with the phone loose: brake, corner and spin need a GPS speed of 10 mph or more
 * when they start, a jump 15 mph, an impact 10 mph within the 5 s before it; with no recent GPS fix there are no
 * g events at all. Motion stops calling sample() while the phone is being handled or has moved in its holder,
 * and reset() drops anything half-seen. A jump is free fall of the whole phone (all three axes near zero, so it
 * doesn't depend on how the phone sits) for 0.12 to 2 s.
 */
public final class MotionEvents {
    private volatile Config cfg;
    private final List<Map<String, String>> out = new ArrayList<>();
    private Fix fix;                       // the latest good fix

    // brake / corner / spin in progress
    private double bT0 = -1, bPeak, cT0 = -1, cPeak, sT0 = -1, sPeak;
    private long bMs, cMs, sMs;
    private Double bV;
    private Fix bFix, cFix, sFix;
    // jump: airborne since aT0; landing watched until lEnd
    private double aT0 = -1, airS, lEnd = -1, lPeak;
    private long aMs;
    private Fix aFix;
    private double impactUntil = -1;
    // GPS: recent speeds for stop; possible_off armed after an event
    private final double[] vt = new double[64], vv = new double[64];
    private int vn;
    private double stopUntil = -1;
    private double armT = -1, stillT0 = -1;
    private String armBy;
    private long armMs;
    private double armPeak = -1;
    // the largest g in each 0.1 s, for the 5 s before a trigger
    private final double[] gSlotT = new double[60], gSlotV = new double[60];
    // after a possible_off: watching for movement (resumed), and the crew's OK button
    private Fix offFix;
    private long offMs;
    private boolean watchResume;
    private double alertUntil = -1, quietUntil = -1;
    private java.util.function.Supplier<String> engine = () -> "unknown";
    private double nowT;                    // the time of the sample or fix being looked at
    private double lastSampleT = -1;
    private boolean airVoid;
    static final double MIN_MPH = 10, JUMP_MPH = 15, MAX_AIR_S = 2.0;

    public MotionEvents(Config c) { cfg = c; }

    public synchronized void reconfigure(Config c) { cfg = c; }

    /** Forgets any brake, corner, spin or jump half-seen (the phone was picked up, or samples stopped). */
    public synchronized void reset() {
        bT0 = cT0 = sT0 = aT0 = lEnd = -1;
    }

    /** GPS speed now in mph, or null if there's no fix in the last 3 s. */
    private Double mphAt(double t) {
        return fix == null || t - fix.mono > 3 ? null : fix.speedMph();
    }

    /** The highest GPS speed (mph) in the 5 s up to t, or -1. */
    private double maxMphBefore(double t) {
        double m = -1;
        for (int i = 0; i < Math.min(vn, vt.length); i++) if (t - vt[i] <= 5 && vt[i] <= t + 0.5) m = Math.max(m, vv[i] * 2.236936);
        return m;
    }

    /** "running", "stopped" or "unknown", from the engine data, for possible_off. */
    public synchronized void setEngine(java.util.function.Supplier<String> e) { engine = e; }

    /** The largest g (any direction, gravity taken off) in the 5 s up to t, or -1 if none. */
    private double peakBefore(double t) {
        double m = -1;
        for (int i = 0; i < gSlotT.length; i++) if (gSlotT[i] > 0 && t - gSlotT[i] <= 5.05 && gSlotT[i] <= t + 0.05) m = Math.max(m, gSlotV[i]);
        return m;
    }

    /** The crew has said they're stopped and OK: no possible_off for a while. */
    public synchronized void quiet(double t, double seconds) {
        armT = -1;
        alertUntil = -1;
        quietUntil = Math.max(quietUntil, t + seconds);
    }

    /** The OK button: {ref_ms, left_s} while a possible_off is less than 60 s old and not answered, else null. */
    public synchronized Map<String, Object> alert(double t) {
        if (alertUntil < 0 || t > alertUntil) return null;
        return Json.obj("ref_ms", String.valueOf(offMs), "left_s", Math.round(alertUntil - t));
    }

    /** The crew pressed OK. */
    public synchronized boolean crewOk(double t, long ms) {
        if (offMs == 0) return false;
        nowT = t;
        emit("crew_ok", ms, null, "ref_ms", String.valueOf(offMs));
        alertUntil = -1;
        return true;
    }

    /** The run ended (crew, app_closed, parked): a session_end event, and no possible_off for 60 s. */
    public synchronized void sessionEnd(String reason, double t, long ms) {
        nowT = t;
        armT = -1;
        quietUntil = t + 60;
        emit("session_end", ms, fix, "reason", reason);
    }

    /** The events since the last call, oldest first, or null if none. */
    public synchronized List<Map<String, String>> take() {
        if (out.isEmpty()) return null;
        List<Map<String, String>> r = new ArrayList<>(out);
        out.clear();
        return r;
    }

    private static String f(String fmt, double v) { return String.format(Locale.ROOT, fmt, v); }

    private Double mph() {
        return fix == null ? null : fix.speedMph();
    }

    private void emit(String type, long ms, Fix where, Object... kv) {
        Map<String, String> e = new LinkedHashMap<>();
        e.put("type", type);
        e.put("ms", String.valueOf(ms));
        for (int i = 0; i + 1 < kv.length; i += 2) if (kv[i + 1] != null) e.put((String) kv[i], String.valueOf(kv[i + 1]));
        if (where != null) {
            e.put("lat", f("%.6f", where.lat));
            e.put("long", f("%.6f", where.lon));
        }
        if (out.size() < 200) out.add(e);
        Log.i("event: " + Json.write(e));
        if (type.equals("impact") || type.equals("spin") || type.equals("stop")) {
            if (nowT < quietUntil) return;
            armPeak = peakBefore(nowT);
            armT = nowT;
            armBy = type;
            armMs = ms;
            stillT0 = -1;
        }
    }

    /**
     * One motion sample: sm = long_g, lat_g, vert_g, roll, pitch, yaw smoothed (about 0.1 s); fast = the same
     * lightly smoothed (about 0.03 s), for jumps and impacts. t = Mono seconds, ms = UTC milliseconds.
     */
    public synchronized void sample(double t, long ms, double[] sm, double[] fast) {
        Config c = cfg;
        if (!c.events) return;
        if (lastSampleT >= 0 && t - lastSampleT > 0.2) reset();      // a gap in the samples: start again
        lastSampleT = t;
        nowT = t;
        Double v0 = mphAt(t);
        boolean moving = v0 != null && v0 >= MIN_MPH;
        int slot = (int) Math.floor(t * 10) % gSlotT.length;
        double gAll = Math.sqrt(fast[0] * fast[0] + fast[1] * fast[1] + (fast[2] - 1) * (fast[2] - 1));
        if (Math.abs(gSlotT[slot] - Math.floor(t * 10) / 10) > 0.01) {
            gSlotT[slot] = Math.floor(t * 10) / 10;
            gSlotV[slot] = gAll;
        } else {
            gSlotV[slot] = Math.max(gSlotV[slot], gAll);
        }
        // brake
        if (sm[0] < -c.evtBrakeG && (bT0 >= 0 || moving)) {
            if (bT0 < 0) { bT0 = t; bMs = ms; bPeak = sm[0]; bV = mph(); bFix = fix; }
            bPeak = Math.min(bPeak, sm[0]);
        } else if (bT0 >= 0 && sm[0] > -0.6 * c.evtBrakeG) {
            if (t - bT0 >= 0.3) {
                Double v = mph();
                emit("brake", bMs, bFix, "g", f("%.2f", bPeak), "dur", f("%.1f", t - bT0),
                        "v_in", bV == null ? null : f("%.0f", bV), "v_out", v == null ? null : f("%.0f", v));
            }
            bT0 = -1;
        }
        // corner
        if (Math.abs(sm[1]) > c.evtCornerG && (cT0 >= 0 || moving)) {
            if (cT0 < 0) { cT0 = t; cMs = ms; cPeak = sm[1]; cFix = fix; }
            if (Math.abs(sm[1]) > Math.abs(cPeak)) cPeak = sm[1];
        } else if (cT0 >= 0 && Math.abs(sm[1]) < 0.6 * c.evtCornerG) {
            if (t - cT0 >= 0.5) {
                Double v = mph();
                emit("corner", cMs, cFix, "g", f("%.2f", Math.abs(cPeak)), "dir", cPeak > 0 ? "left" : "right",
                        "dur", f("%.1f", t - cT0), "v", v == null ? null : f("%.0f", v));
            }
            cT0 = -1;
        }
        // spin
        if (Math.abs(sm[5]) > c.evtSpinDps && (sT0 >= 0 || moving)) {
            if (sT0 < 0) { sT0 = t; sMs = ms; sPeak = sm[5]; sFix = fix; }
            if (Math.abs(sm[5]) > Math.abs(sPeak)) sPeak = sm[5];
        } else if (sT0 >= 0 && Math.abs(sm[5]) < 0.5 * c.evtSpinDps) {
            if (t - sT0 >= 0.3) {
                emit("spin", sMs, sFix, "dps", f("%.0f", Math.abs(sPeak)), "dir", sPeak > 0 ? "left" : "right",
                        "dur", f("%.1f", t - sT0));
            }
            sT0 = -1;
        }
        // jump: the whole phone in free fall (all axes near zero), then the landing
        double total = Math.sqrt(fast[0] * fast[0] + fast[1] * fast[1] + fast[2] * fast[2]);
        if (total >= 0.3) airVoid = false;
        if (total < 0.3 && !airVoid && (aT0 >= 0 || (v0 != null && v0 >= JUMP_MPH))) {
            if (aT0 < 0) { aT0 = t; aMs = ms; aFix = fix; }
            if (t - aT0 > MAX_AIR_S) { aT0 = -1; airVoid = true; }     // too long for a jump: ignore until it ends
        } else if (aT0 >= 0) {
            airS = t - aT0;
            aT0 = -1;
            if (airS >= 0.12 && airS <= MAX_AIR_S) {
                lEnd = t + 0.4;
                lPeak = fast[2];
            }
        }
        if (lEnd >= 0) {
            lPeak = Math.max(lPeak, fast[2]);
            if (t >= lEnd) {
                emit("jump", aMs, aFix, "air_s", f("%.2f", airS), "g", f("%.1f", lPeak));
                lEnd = -1;
                impactUntil = t + 0.5;          // the landing is not an impact
            }
        }
        // impact
        double h = Math.sqrt(fast[0] * fast[0] + fast[1] * fast[1]);
        if (t > impactUntil && lEnd < 0 && aT0 < 0 && (h > c.evtImpactG || fast[2] > 1 + c.evtImpactG) && maxMphBefore(t) >= MIN_MPH) {
            emit("impact", ms, fix, "g", f("%.1f", Math.max(h, fast[2] - 1)), "v", mph() == null ? null : f("%.0f", mph()));
            impactUntil = t + 2;
        }
    }

    /** Every good GPS fix: for stop and possible_off, and the position of each event. */
    public synchronized void fix(Fix x) {
        fix = x;
        Config c = cfg;
        if (!c.events) return;
        double t = x.mono;
        nowT = t;
        vt[vn % vt.length] = t;
        vv[vn % vv.length] = x.speedMs;
        vn++;
        if (x.speedMs < 1.5 && t > stopUntil) {
            double vmax = 0;
            for (int i = 0; i < Math.min(vn, vt.length); i++) if (t - vt[i] <= c.evtStopS + 0.05) vmax = Math.max(vmax, vv[i]);
            if (vmax >= c.evtStopMph / 2.236936) {
                emit("stop", x.utcMs, x, "v_in", f("%.0f", vmax * 2.236936));
                stopUntil = t + 10;
            }
        }
        if (armT >= 0) {
            if (x.speedMs > 2) {
                if (t - armT > 5) armT = -1;          // it drove on
                stillT0 = -1;
            } else {
                if (stillT0 < 0) stillT0 = t;
                if (t - stillT0 >= c.evtOffS) {
                    armT = -1;
                    if (t >= quietUntil) {
                        String eng;
                        try { eng = engine.get(); } catch (RuntimeException ex) { eng = "unknown"; }
                        emit("possible_off", x.utcMs, x, "after", armBy, "after_ms", String.valueOf(armMs),
                                "still_s", f("%.0f", t - stillT0), "engine", eng, "peak_g", armPeak < 0 ? null : f("%.1f", armPeak));
                        offFix = x;
                        offMs = x.utcMs;
                        watchResume = true;
                        alertUntil = t + 60;
                    }
                }
            }
            if (armT >= 0 && t - armT > 60 + c.evtOffS) armT = -1;
        }
        if (watchResume && offFix != null) {
            double la = Math.toRadians((x.lat + offFix.lat) / 2);
            double dy = (x.lat - offFix.lat) * 111195, dx = (x.lon - offFix.lon) * 111195 * Math.cos(la);
            if (Math.sqrt(dx * dx + dy * dy) > 50 || x.speedMs > 4.47) {
                watchResume = false;
                alertUntil = -1;
                emit("resumed", x.utcMs, x, "ref_ms", String.valueOf(offMs));
            }
        }
    }
}
