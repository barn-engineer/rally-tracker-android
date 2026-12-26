package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * pitrip's trip meter: GPS distance (total and intermediate: zero, undo, freeze, corrections, set, count down,
 * calibration), GPS rally time, the stage timer with its length counted down to the finish, the next time control,
 * and the log. The same commands and the same JSON as pitrip, so its page works unchanged. Kept in trip.json.
 */
public final class Trip {
    public static final double MILE = 1609.344;
    private static final double EARTH_R = 6371008.8;

    /** Rally time from GPS: the tablet's clock can be wrong; every fix corrects it. Times shown are local. */
    public static final class Clock {
        public interface Wall { double now(); }
        private final Wall wall;
        double offset;
        Double lastFix;
        final TimeZone tz;

        public Clock(String tz, Wall wall) {
            this.wall = wall;
            this.tz = TimeZone.getTimeZone(tz);
        }

        public void correct(double gpsEpoch) {
            double n = gpsEpoch - wall.now();
            if (lastFix == null || Math.abs(n - offset) > 2) offset = n;
            else offset += (n - offset) * 0.1;
            lastFix = wall.now();
        }

        public double now() { return wall.now() + offset; }

        public String source() { return lastFix != null && wall.now() - lastFix < 30 ? "gps" : "pi"; }

        public String fmt(double epoch, String pattern) {
            SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.ROOT);
            f.setTimeZone(tz);
            return f.format(new Date((long) Math.floor(epoch * 1000)));
        }

        /** '14:32' or '14:32:30' as the next such moment (today, or tomorrow if that passed more than 12 h ago). */
        public double atToday(String hhmm) {
            String[] p = hhmm.trim().replace('.', ':').split(":");
            if (p.length < 2 || p.length > 3) throw new IllegalArgumentException("time must be HH:MM or HH:MM:SS");
            int h, m, s;
            try {
                h = Integer.parseInt(p[0]);
                m = Integer.parseInt(p[1]);
                s = p.length == 3 ? Integer.parseInt(p[2]) : 0;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("time must be HH:MM or HH:MM:SS");
            }
            if (h < 0 || h > 23 || m < 0 || m > 59 || s < 0 || s > 59) throw new IllegalArgumentException("time must be HH:MM or HH:MM:SS");
            double now = now();
            Calendar c = Calendar.getInstance(tz, Locale.ROOT);
            c.setTimeInMillis((long) (now * 1000));
            c.set(Calendar.HOUR_OF_DAY, h);
            c.set(Calendar.MINUTE, m);
            c.set(Calendar.SECOND, s);
            c.set(Calendar.MILLISECOND, 0);
            double e = c.getTimeInMillis() / 1000.0;
            if (e < now - 12 * 3600) {
                c.add(Calendar.DAY_OF_MONTH, 1);
                e = c.getTimeInMillis() / 1000.0;
            }
            return e;
        }
    }

    private Config cfg;
    public final Clock clock;
    private final File file;
    private volatile boolean changed;
    // kept
    String units;
    double cal;
    /** Two calibrations, as the 303 (say gravel and tarmac, or two cars' wheels): the one in use is cal. */
    double[] cals;
    int calN;
    /** 2.13.0: maximum speed, stopwatch, countdown, regularity and performance timers. */
    final TripTools tools = new TripTools();
    String theme;
    double totalRaw, totalAdj, interRaw, interAdj;
    Double interZeroT, frozen, target, stageLen;
    Map<String, Object> undo;
    Map<String, Object> stage = Json.obj("state", "idle");
    double stageTotal0;
    Map<String, Object> tc;
    List<Map<String, Object>> entries = new ArrayList<>();
    /** The event's stages, filled in before: [{name, len_m, bogey_s}]; the one chosen, with its name and bogey. */
    List<Map<String, Object>> stages = new ArrayList<>();
    Integer stageIdx;
    String stageName;
    Double bogeyS;
    /**
     * The timer never stops by itself: the stage ends where the navigator presses Finish, at the flying finish board.
     * (Distances measured here never quite match the organisers', so stopping at the stage length could give a wrong
     * time.) Near the end the page prompts the navigator instead: within NEAR_M (or 2% of the stage) "finish ahead",
     * and from the stage length on "stage length reached: press Finish at the board".
     */
    static final double NEAR_M = 300;
    /** The last stage finished, for the panel: {name, time_s, bogey_s, dist_m, auto}. */
    Map<String, Object> lastResult;
    /** stage_start and stage_finish events for the tracker (not kept). */
    private final List<Map<String, String>> events = new ArrayList<>();
    /** Changes of the stage timer for the run's stage log (not kept). */
    private final List<StageLog.Mark> marks = new ArrayList<>();
    // not kept
    private double[] last;              // mono, ms, lat, lon, speed
    private double stillAt = -1;        // clock time of the last fix at a standstill (for start on move)
    private double prevStageDist = -1, prevStageT = -1;
    private Double speed;
    private String gpsState = "waiting", gpsMessage = "no GPS yet";
    private Integer gpsSats;
    private Double gpsHdop, gpsAt;
    int gaps;
    double gapS;
    public int fixes;

    public Trip(Config cfg, File file, Clock clock) {
        this.cfg = cfg;
        this.file = file;
        this.clock = clock != null ? clock : new Clock(cfg.timezone, () -> System.currentTimeMillis() / 1000.0);
        units = cfg.units;
        cal = cfg.calibration;
        cals = new double[]{cal, cal};
        theme = cfg.theme;
        if (file != null) load();
    }

    public synchronized void reconfigure(Config c) { cfg = c; }

    static double haversine(double la1, double lo1, double la2, double lo2) {
        double a1 = Math.toRadians(la1), a2 = Math.toRadians(la2);
        double h = Math.pow(Math.sin((a2 - a1) / 2), 2)
                + Math.cos(a1) * Math.cos(a2) * Math.pow(Math.sin(Math.toRadians(lo2 - lo1) / 2), 2);
        return 2 * EARTH_R * Math.asin(Math.min(1.0, Math.sqrt(h)));
    }

    // ------------------------------------------------------------------ distance
    public synchronized void gps(String state, Integer sats, String message) {
        gpsState = state;
        gpsSats = sats;
        gpsMessage = message == null ? "" : message;
        if (!"fix".equals(state)) speed = null;
    }

    public synchronized void feed(Fix f) {
        double now = f.mono;
        fixes++;
        clock.correct(f.utcMs / 1000.0);
        gpsState = "fix";
        gpsSats = f.sats;
        gpsHdop = f.hdop;
        gpsAt = now;
        gpsMessage = "";
        double spd = f.speedMs;
        speed = spd;
        tools.speed(f.utcMs / 1000.0, spd, units);
        moveStart(spd, clock.now());          // armed to start on moving off
        if ((f.hdop != null && f.hdop > cfg.maxHdop) || (f.sats != null && f.sats < cfg.minSats)) return;
        double[] prev = last;
        last = new double[]{now, f.utcMs, f.lat, f.lon, spd};
        if (prev == null) return;
        double dt = (f.utcMs - prev[1]) / 1000.0;
        if (dt <= 0) {
            last = prev;
            return;
        }
        if (dt <= 3.0) {
            // the receiver's speed (Doppler: steady, and the true length of the road) times the time
            double v = (prev[4] + spd) / 2;
            if (Math.min(prev[4], spd) < cfg.tripStillMs()) return;
            if (v > cfg.tripMaxMs()) return;
            add(v * dt);
            return;
        }
        // the fix was lost for a while: the straight line between the two positions
        gaps++;
        gapS += dt;
        double chord = haversine(prev[2], prev[3], f.lat, f.lon);
        if (dt > cfg.maxGapS || chord / dt > cfg.tripMaxMs()) return;
        add(chord);
    }

    private void add(double m) {
        totalRaw += m;
        interRaw += m;
        changed = true;
    }

    /**
     * Armed to start on moving off: the timer starts when the car first goes faster than 7 km/h, from the last
     * moment it stood still. A rally start is on the minute, so a move-off up to 2 s before or 10 s after a whole
     * minute (GPS time) counts from that minute.
     */
    private void moveStart(double spd, double t) {
        if (spd < 0.5) stillAt = t;
        if (!"armed_move".equals(stage.get("state")) || spd < 2.0) return;
        double from = stillAt > 0 && t - stillAt < 10 ? stillAt : t;
        double minute = Math.round(from / 60) * 60.0;
        boolean snapped = from >= minute - 2 && from <= minute + 10;
        double start = snapped ? minute : from;
        stage = Json.obj("state", "running", "start", start, "how", snapped ? "on the minute" : "on moving off");
        stageTotal0 = total();
        event("stage_start", start, "how", snapped ? "minute" : "move");
        tools.stageStarted(start, stageTotal0);
        prevStageDist = 0;
        prevStageT = start;
        changed = true;
    }

    private void finish(double at, double dist, boolean auto) {
        double start = ((Number) stage.get("start")).doubleValue();
        mark("finish", at, stageName, stageLen, at - start, dist);
        stage = Json.obj("state", "stopped", "start", start, "finish", at, "dist_m", dist, "auto", auto);
        double time = Math.round((at - start) * 10) / 10.0;
        log("stage", Json.obj("start", start, "finish", at, "time_s", time, "dist_m", (double) Math.round(dist), "len_m", stageLen,
                "name", stageName, "bogey_s", bogeyS));
        lastResult = Json.obj("name", stageName, "time_s", time, "bogey_s", bogeyS, "dist_m", dist, "auto", auto,
                "finish_local", clock.fmt(at, "HH:mm:ss") + "." + ((long) Math.floor(at * 10) % 10));
        event("stage_finish", at, "time_s", String.format(Locale.ROOT, "%.1f", time),
                "bogey_s", bogeyS == null ? null : String.format(Locale.ROOT, "%.0f", bogeyS), "auto", auto ? "1" : "0",
                "dist_m", String.format(Locale.ROOT, "%.0f", dist));
        // on to the next stage in the list, ready to arm
        if (stageIdx != null && stageIdx + 1 < stages.size()) select(stageIdx + 1);
        changed = true;
    }

    /** For the stage log. at is the trip meter's time; the log uses the phone's own clock, as the other logs do. */
    private void mark(String event, double at, String name, Double len, double elapsed, double dist) {
        if (marks.size() < 200) marks.add(new StageLog.Mark(event, at - clock.offset, name, len, elapsed, dist));
    }

    /** The changes of the stage timer since the last call. */
    synchronized List<StageLog.Mark> takeMarks() {
        List<StageLog.Mark> r = new ArrayList<>(marks);
        marks.clear();
        return r;
    }

    /** What the stage timer is doing now, for the start of a new run's stage log, or null when it isn't in use. */
    synchronized StageLog.Mark openMark() {
        String s = String.valueOf(stage.get("state"));
        if (s.equals("running")) {
            return new StageLog.Mark("start", ((Number) stage.get("start")).doubleValue() - clock.offset, stageName, stageLen, 0, 0);
        }
        return s.startsWith("armed") ? new StageLog.Mark("armed", clock.now() - clock.offset, stageName, stageLen, 0, 0) : null;
    }

    private void event(String type, double at, String... kv) {
        if (type.equals("stage_start")) mark("start", at, stageName, stageLen, 0, 0);
        Map<String, String> e = new LinkedHashMap<>();
        e.put("type", type);
        e.put("ms", String.valueOf(Math.round(at * 1000)));
        if (stageName != null) e.put("stage", stageName);
        for (int i = 0; i + 1 < kv.length; i += 2) if (kv[i + 1] != null) e.put(kv[i], kv[i + 1]);
        if (events.size() < 50) events.add(e);
    }

    /** The stage events since the last call (for the AWS message's evt), or null. */
    public synchronized List<Map<String, String>> takeEvents() {
        if (events.isEmpty()) return null;
        List<Map<String, String>> r = new ArrayList<>(events);
        events.clear();
        return r;
    }

    /** For the AWS message: the stage chosen, its state, its time so far, its length and bogey (strings), or null. */
    public synchronized Map<String, String> forAws() {
        String s = (String) stage.get("state");
        if (stageName == null && "idle".equals(s)) return null;
        Map<String, String> m = new LinkedHashMap<>();
        if (stageName != null) m.put("stage", stageName);
        m.put("stage_state", s);
        if ("running".equals(s)) m.put("stage_s", String.format(Locale.ROOT, "%.1f", clock.now() - ((Number) stage.get("start")).doubleValue()));
        if (stageLen != null) m.put("stage_len_m", String.format(Locale.ROOT, "%.0f", stageLen));
        if (bogeyS != null) m.put("stage_bogey_s", String.format(Locale.ROOT, "%.0f", bogeyS));
        return m;
    }

    /** The stage list as kept (for the backup and the event library). */
    public synchronized List<Map<String, Object>> stages() { return new ArrayList<>(stages); }

    private void select(Integer i) {
        if (i == null || i < 0 || i >= stages.size()) {
            stageIdx = null;
            stageName = null;
            stageLen = null;
            bogeyS = null;
            return;
        }
        Map<String, Object> st = stages.get(i);
        stageIdx = i;
        stageName = (String) st.get("name");
        stageLen = dbl(st.get("len_m"));
        bogeyS = dbl(st.get("bogey_s"));
    }

    /** A stage list from the page: names, lengths (m) and bogey times (s), checked. */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> cleanStages(Object v) {
        if (!(v instanceof List)) throw new IllegalArgumentException("stages must be a list");
        List<Object> in = (List<Object>) v;
        if (in.size() > 60) throw new IllegalArgumentException("at most 60 stages");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : in) {
            if (!(o instanceof Map)) throw new IllegalArgumentException("each stage must be an object");
            Map<String, Object> m = (Map<String, Object>) o;
            String name = String.valueOf(m.get("name") == null ? "" : m.get("name")).trim();
            if (name.isEmpty()) name = "SS" + (out.size() + 1);
            if (name.length() > 32) throw new IllegalArgumentException("a stage name of up to 32 characters");
            Double len = dbl(m.get("len_m")), bog = dbl(m.get("bogey_s"));
            if (len != null && (len <= 0 || len >= 200000)) throw new IllegalArgumentException(name + ": length out of range");
            if (bog != null && (bog <= 0 || bog >= 3 * 3600)) throw new IllegalArgumentException(name + ": bogey time out of range");
            out.add(Json.obj("name", name, "len_m", len, "bogey_s", bog));
        }
        return out;
    }

    public synchronized double inter() { return interRaw * cal + interAdj; }
    public synchronized double total() { return totalRaw * cal + totalAdj; }

    // ------------------------------------------------------------------ the navigator's buttons
    /** Returns a short message for the page (empty when nothing needs saying). IllegalArgumentException = refused. */
    public synchronized String command(Map<String, Object> c) {
        Map<String, Object> was = stage;
        String wasState = String.valueOf(was.get("state")), name = stageName;
        Double len = stageLen;
        boolean ran = wasState.equals("running"), inUse = ran || wasState.startsWith("armed");
        double at = clock.now(), elapsed = ran ? at - ((Number) was.get("start")).doubleValue() : 0, dist = ran ? total() - stageTotal0 : 0;
        String msg = cmd(Json.str(c, "cmd", ""), c);
        changed = true;
        // for the stage log: starts and finishes are marked where they happen; the rest shows in what the command changed
        String state = String.valueOf(stage.get("state"));
        boolean arms = stage != was && state.startsWith("armed");
        if (inUse && (state.equals("idle") || ran && arms)) mark("cleared", at, name, len, elapsed, dist);
        if (arms) mark("armed", at, stageName, stageLen, 0, 0);
        else if (inUse && stage == was && !(java.util.Objects.equals(name, stageName) && java.util.Objects.equals(len, stageLen))) {
            mark("edited", at, stageName, stageLen, elapsed, dist);
        }
        return msg;
    }

    private static double num(Map<String, Object> c, String k) {
        Object v = c.get(k);
        if (v == null) throw new IllegalArgumentException("'" + k + "'");
        if (v instanceof Number) return ((Number) v).doubleValue();
        try { return Double.parseDouble(v.toString()); } catch (NumberFormatException e) { throw new IllegalArgumentException(k + " must be a number"); }
    }

    static double numOf(Map<String, Object> c, String k) { return num(c, k); }

    private String cmd(String cmd, Map<String, Object> c) {
        double now = clock.now();
        boolean running = "running".equals(stage.get("state"));
        String toolMsg = tools.command(cmd, c, now, total(), running, running ? ((Number) stage.get("start")).doubleValue() : 0, stageTotal0);
        if (toolMsg != null) return toolMsg;
        switch (cmd) {
            case "zero":
                undo = Json.obj("raw", interRaw, "adj", interAdj, "zero_t", interZeroT, "target", target, "at", now);
                interRaw = interAdj = 0;
                interZeroT = now;
                frozen = null;
                target = null;
                tools.maxMs = 0;
                return "";
            case "undo": {
                if (undo == null) throw new IllegalArgumentException("nothing to undo");
                Map<String, Object> u = undo;
                undo = null;
                interRaw += ((Number) u.get("raw")).doubleValue();
                interAdj += ((Number) u.get("adj")).doubleValue();
                interZeroT = u.get("zero_t") == null ? null : ((Number) u.get("zero_t")).doubleValue();
                target = u.get("target") == null ? null : ((Number) u.get("target")).doubleValue();
                return "Zero undone";
            }
            case "freeze":
                frozen = frozen != null ? null : inter();
                return "";
            case "adjust": {
                double m = c.containsKey("m") ? num(c, "m") : 0;
                if (Math.abs(m) > 100000) throw new IllegalArgumentException("adjustment too large");
                interAdj += m;
                totalAdj += m;
                return "";
            }
            case "set_inter": {
                double m = num(c, "m");
                if (m < 0 || m >= 1e7) throw new IllegalArgumentException("distance out of range");
                interAdj += m - inter();
                return "";
            }
            case "countdown": {
                Object v = c.get("m");
                if (v == null || "".equals(v)) { target = null; return ""; }
                double m = num(c, "m");
                if (m <= 0 || m >= 1e7) throw new IllegalArgumentException("distance out of range");
                target = m;
                return "";
            }
            case "set_total": {
                double m = num(c, "m");
                if (m < 0 || m >= 1e8) throw new IllegalArgumentException("distance out of range");
                totalAdj += m - total();
                return "";
            }
            case "reset_total":
                totalRaw = totalAdj = 0;
                return "Total reset";
            case "calibrate": {
                double official = num(c, "m");
                if (interRaw < 500) throw new IllegalArgumentException("drive at least 0.5 km from a zero before calibrating (3 km or more is better)");
                double factor = (official - interAdj) / interRaw;
                if (factor < 0.8 || factor > 1.2) {
                    throw new IllegalArgumentException(String.format(Locale.ROOT, "that would be a %.1f%% correction: check the distance", (factor - 1) * 100));
                }
                cal = factor;
                cals[calN] = factor;
                return String.format(Locale.ROOT, "Calibration %d: %.4f", calN + 1, factor);
            }
            case "set_cal": {
                double f = num(c, "factor");
                if (f < 0.8 || f > 1.2) throw new IllegalArgumentException("calibration must be between 0.8 and 1.2");
                cal = f;
                cals[calN] = f;
                return "";
            }
            case "cal_select": {
                int n = (int) num(c, "n");
                if (n != 1 && n != 2) throw new IllegalArgumentException("calibration 1 or 2");
                if (n - 1 == calN) return "";
                // from here on: what's done so far stays as it was measured
                totalAdj = total();
                totalRaw = 0;
                interAdj = inter();
                interRaw = 0;
                calN = n - 1;
                cal = cals[calN];
                return String.format(Locale.ROOT, "Calibration %d (%.4f) from here", n, cal);
            }
            case "units": {
                String u = Json.str(c, "units", "");
                if (!u.equals("km") && !u.equals("miles")) throw new IllegalArgumentException("units must be km or miles");
                units = u;
                return "";
            }
            case "theme": {
                String t = Json.str(c, "theme", "");
                if (!t.equals("day") && !t.equals("night")) throw new IllegalArgumentException("theme must be day or night");
                theme = t;
                return "";
            }
            case "stage_start":
                stage = Json.obj("state", "running", "start", now, "how", "by hand");
                stageTotal0 = total();
                event("stage_start", now, "how", "button");
                tools.stageStarted(now, stageTotal0);
                prevStageDist = 0;
                prevStageT = now;
                return "";
            case "stage_arm":
                if ("running".equals(stage.get("state"))) throw new IllegalArgumentException("the stage timer is running");
                stage = Json.obj("state", "armed_move");
                return "Armed: the timer starts when the car moves off";
            case "stages_set":
                stages = cleanStages(c.get("stages"));
                if (stageIdx != null && stageIdx >= stages.size()) stageIdx = null;
                if (stageIdx == null && !stages.isEmpty() && !"running".equals(stage.get("state"))) select(0);
                else if (stageIdx != null) select(stageIdx);
                return stages.size() + " stage" + (stages.size() == 1 ? "" : "s") + " saved";
            case "stage_select": {
                if ("running".equals(stage.get("state"))) throw new IllegalArgumentException("not while the stage timer is running");
                int i = (int) num(c, "index");
                select(i);
                if ("armed_move".equals(stage.get("state")) || "armed".equals(stage.get("state"))) stage = Json.obj("state", "idle");
                return stageName == null ? "No stage chosen" : stageName;
            }
            case "auto_finish":
                // older pages: the timer no longer stops by itself (the navigator presses Finish at the board)
                return "The timer stops only with Finish: it prompts the navigator near the stage length";
            case "stage_start_at": {
                double at = clock.atToday(Json.str(c, "time", ""));
                if (at <= now) {
                    stage = Json.obj("state", "running", "start", at, "how", "at its time");
                    stageTotal0 = total();
                    prevStageDist = 0;
                    prevStageT = now;
                    event("stage_start", at, "how", "time");
                    return "That time has passed: timing from it";
                }
                stage = Json.obj("state", "armed", "start_at", at);
                return "";
            }
            case "stage_length": {
                Object v = c.get("m");
                if (v == null || "".equals(v) || num(c, "m") == 0) {
                    stageLen = null;
                    return "Stage length cleared";
                }
                double m = num(c, "m");
                if (m <= 0 || m >= 1e6) throw new IllegalArgumentException("stage length out of range");
                stageLen = m;
                return "";
            }
            case "stage_stop": {
                if (!"running".equals(stage.get("state"))) throw new IllegalArgumentException("the stage timer is not running");
                finish(now, total() - stageTotal0, false);
                return "";
            }
            case "stage_clear":
                // back to nothing: timer at zero, no stage chosen (the list itself is kept)
                stage = Json.obj("state", "idle");
                lastResult = null;
                select(null);
                return "Cleared: no stage chosen";
            case "stage_reset":
                stage = Json.obj("state", "idle");
                lastResult = null;
                return "";
            case "tc_due":
                tc = Json.obj("due", clock.atToday(Json.str(c, "time", "")));
                return "";
            case "tc_arrive": {
                if (tc == null) throw new IllegalArgumentException("no time control due");
                double due = ((Number) tc.get("due")).doubleValue();
                long arrMin = (long) Math.floor(now / 60), dueMin = (long) Math.floor(due / 60);
                long early = Math.max(0, dueMin - arrMin), late = Math.max(0, arrMin - dueMin);
                log("tc", Json.obj("due", due, "arrived", now, "early_min", early, "late_min", late));
                tc = null;
                return early > 0 ? early + " min early" : late > 0 ? late + " min late" : "On time";
            }
            case "tc_clear":
                tc = null;
                return "";
            case "log_clear":
                entries = new ArrayList<>();
                return "Log cleared";
            default:
                throw new IllegalArgumentException("unknown command '" + cmd + "'");
        }
    }

    private void log(String kind, Map<String, Object> kw) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("kind", kind);
        e.put("n", entries.isEmpty() ? 1 : ((Number) entries.get(entries.size() - 1).get("n")).longValue() + 1);
        e.putAll(kw);
        entries.add(e);
        while (entries.size() > 200) entries.remove(0);
    }

    /** Starts an armed stage timer at its minute; notices a GPS that has gone quiet. Called a few times a second. */
    public synchronized void tick() {
        if ("armed".equals(stage.get("state")) && clock.now() >= ((Number) stage.get("start_at")).doubleValue()) {
            stage = Json.obj("state", "running", "start", stage.get("start_at"), "how", "at its time");
            stageTotal0 = total();
            prevStageDist = 0;
            prevStageT = ((Number) stage.get("start")).doubleValue();
            event("stage_start", prevStageT, "how", "time");
            tools.stageStarted(prevStageT, stageTotal0);
            changed = true;
        }
        if ("fix".equals(gpsState) && gpsAt != null && Mono.now() - gpsAt > 3) {
            gpsState = "no_fix";
            gpsMessage = String.format(Locale.ROOT, "no fix for %.0f s", Mono.now() - gpsAt);
            speed = null;
        }
    }

    // ------------------------------------------------------------------ what the page shows (as pitrip)
    public synchronized Map<String, Object> snapshot() {
        double now = clock.now();
        double inter = inter();
        Double elapsed = interZeroT == null ? null : Math.max(0.0, now - interZeroT);
        Map<String, Object> st = new LinkedHashMap<>(stage);
        st.put("len_m", stageLen);
        st.put("name", stageName);
        st.put("bogey_s", bogeyS);
        st.put("idx", stageIdx);
        st.put("count", stages.size());
        st.put("last", lastResult);
        String s = (String) stage.get("state");
        if (s.equals("running")) {
            double start = ((Number) stage.get("start")).doubleValue();
            st.put("elapsed_s", now - start);
            double dist = total() - stageTotal0;
            st.put("dist_m", dist);
            if (stageLen != null) {
                double togo = stageLen - dist;
                st.put("togo_m", togo);
                // the prompt for the navigator: the finish is near, or the stage length has been reached
                st.put("prompt", togo <= 0 ? "at_length" : togo <= Math.max(NEAR_M, stageLen * 0.02) ? "near" : null);
            }
            // against the bogey: the bogey time pro rata to the distance done (negative = quicker than bogey pace)
            if (stageLen != null && bogeyS != null && dist > 50) st.put("vs_bogey_s", (now - start) - bogeyS * Math.min(1, dist / stageLen));
        } else if (s.equals("stopped")) {
            st.put("elapsed_s", ((Number) stage.get("finish")).doubleValue() - ((Number) stage.get("start")).doubleValue());
        } else if (s.equals("armed")) {
            double at = ((Number) stage.get("start_at")).doubleValue();
            st.put("to_go_s", at - now);
            st.put("start_local", clock.fmt(at, "HH:mm:ss"));
        }
        Map<String, Object> tcOut = null;
        if (tc != null) {
            double due = ((Number) tc.get("due")).doubleValue();
            double left = due - now;
            long nm = (long) Math.floor(now / 60), dm = (long) Math.floor(due / 60);
            tcOut = Json.obj("due", due, "due_local", clock.fmt(due, "HH:mm"), "left_s", left,
                    "status", nm < dm ? "early" : nm == dm ? "on_time" : "late");
            if (target != null && left > 0) {
                double togo = target - inter;
                if (togo > 0) tcOut.put("need_kmh", togo / left * 3.6);
            }
        }
        Map<String, Object> g = Json.obj("state", gpsState, "sats", gpsSats, "hdop", gpsHdop, "message", gpsMessage,
                "age_s", gpsAt == null ? null : Math.round((Mono.now() - gpsAt) * 10) / 10.0);
        boolean undoOk = undo != null && now - ((Number) undo.get("at")).doubleValue() < 60;
        Map<String, Object> in = Json.obj("m", inter, "frozen_m", frozen, "target_m", target,
                "togo_m", target == null ? null : target - inter,
                "avg_kmh", elapsed != null && elapsed > 5 ? inter / elapsed * 3.6 : null,
                "since_s", elapsed, "undo", undoOk);
        List<Map<String, Object>> tail = entries.subList(Math.max(0, entries.size() - 30), entries.size());
        return Json.obj("v", "android", "units", units, "cal", cal, "cal_n", calN + 1, "cals", java.util.Arrays.asList(cals[0], cals[1]),
                "tools", tools.snapshot(now, total(), units, clock), "theme", theme, "stages", stages, "auto_finish", false,
                "clock", Json.obj("epoch", now, "local", clock.fmt(now, "HH:mm:ss"), "source", clock.source()),
                "gps", g, "speed_kmh", speed == null ? null : speed * 3.6, "inter", in, "total_m", total(),
                "stage", st, "tc", tcOut, "gaps", Json.obj("count", gaps, "seconds", Math.round(gapS)),
                "log", new ArrayList<>(tail));
    }

    public synchronized String csv() {
        StringBuilder sb = new StringBuilder("n,kind,start or due,finish or arrived,time,distance km,early min,late min,stage,bogey\n");
        for (Map<String, Object> e : entries) {
            if ("stage".equals(e.get("kind"))) {
                double t = ((Number) e.get("time_s")).doubleValue();
                Double bg = dbl(e.get("bogey_s"));
                Object nm = e.get("name");
                sb.append(String.format(Locale.ROOT, "%d,stage,%s,%s,%d:%04.1f,%.2f,,,%s,%s\n", ((Number) e.get("n")).longValue(),
                        clock.fmt(((Number) e.get("start")).doubleValue(), "yyyy-MM-dd HH:mm:ss"),
                        clock.fmt(((Number) e.get("finish")).doubleValue(), "yyyy-MM-dd HH:mm:ss"),
                        (long) (t / 60), t % 60, ((Number) e.get("dist_m")).doubleValue() / 1000,
                        nm == null ? "" : String.valueOf(nm).replace(",", " "),
                        bg == null ? "" : String.format(Locale.ROOT, "%d:%02d", (long) (bg / 60), (long) (bg % 60))));
            } else {
                sb.append(String.format(Locale.ROOT, "%d,tc,%s,%s,,,%d,%d\n", ((Number) e.get("n")).longValue(),
                        clock.fmt(((Number) e.get("due")).doubleValue(), "yyyy-MM-dd HH:mm:ss"),
                        clock.fmt(((Number) e.get("arrived")).doubleValue(), "yyyy-MM-dd HH:mm:ss"),
                        ((Number) e.get("early_min")).longValue(), ((Number) e.get("late_min")).longValue()));
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ kept between runs
    public synchronized boolean changedAndClear() {
        boolean c = changed;
        changed = false;
        return c;
    }

    public void save() {
        Map<String, Object> d;
        synchronized (this) {
            d = Json.obj("units", units, "cal", cal, "cals", java.util.Arrays.asList(cals[0], cals[1]), "cal_n", calN,
                    "tools", tools.save(), "theme", theme, "total_raw", totalRaw, "total_adj", totalAdj,
                    "inter_raw", interRaw, "inter_adj", interAdj, "inter_zero_t", interZeroT, "frozen", frozen,
                    "target", target, "undo", undo, "stage", stage, "stage_total0", stageTotal0, "stage_len", stageLen,
                    "tc", tc, "entries", new ArrayList<>(entries), "stages", new ArrayList<>(stages), "stage_idx", stageIdx,
                    "stage_name", stageName, "bogey_s", bogeyS, "last_result", lastResult,
                    "saved", System.currentTimeMillis() / 1000.0);
        }
        if (file == null) return;
        try {
            Files.writeAtomic(file, Json.write(d));
        } catch (IOException e) {
            Log.w("trip: cannot save: " + e.getMessage());
        }
    }

    private static Double dbl(Object o) { return o instanceof Number ? ((Number) o).doubleValue() : null; }

    @SuppressWarnings("unchecked")
    private void load() {
        if (!file.isFile()) return;
        try {
            Map<String, Object> d = Json.parseObject(Files.read(file));
            if (d.get("units") instanceof String) units = (String) d.get("units");
            if (dbl(d.get("cal")) != null) cal = dbl(d.get("cal"));
            cals = new double[]{cal, cal};
            if (d.get("cals") instanceof List && ((List<Object>) d.get("cals")).size() == 2) {
                List<Object> cl = (List<Object>) d.get("cals");
                if (dbl(cl.get(0)) != null) cals[0] = dbl(cl.get(0));
                if (dbl(cl.get(1)) != null) cals[1] = dbl(cl.get(1));
            }
            calN = d.get("cal_n") instanceof Number && ((Number) d.get("cal_n")).intValue() == 1 ? 1 : 0;
            cals[calN] = cal;
            tools.load(d.get("tools"));
            if (d.get("theme") instanceof String) theme = (String) d.get("theme");
            totalRaw = orZero(d.get("total_raw"));
            totalAdj = orZero(d.get("total_adj"));
            interRaw = orZero(d.get("inter_raw"));
            interAdj = orZero(d.get("inter_adj"));
            interZeroT = dbl(d.get("inter_zero_t"));
            frozen = dbl(d.get("frozen"));
            target = dbl(d.get("target"));
            stageLen = dbl(d.get("stage_len"));
            if (d.get("undo") instanceof Map) undo = (Map<String, Object>) d.get("undo");
            if (d.get("stage") instanceof Map) stage = (Map<String, Object>) d.get("stage");
            stageTotal0 = orZero(d.get("stage_total0"));
            if (d.get("tc") instanceof Map) tc = (Map<String, Object>) d.get("tc");
            if (d.get("stages") instanceof List) {
                try { stages = cleanStages(d.get("stages")); } catch (IllegalArgumentException e) { stages = new ArrayList<>(); }
            }
            stageIdx = d.get("stage_idx") instanceof Number && ((Number) d.get("stage_idx")).intValue() < stages.size()
                    ? ((Number) d.get("stage_idx")).intValue() : null;
            if (d.get("stage_name") instanceof String) stageName = (String) d.get("stage_name");
            bogeyS = dbl(d.get("bogey_s"));
            if (d.get("last_result") instanceof Map) lastResult = (Map<String, Object>) d.get("last_result");
            if (d.get("entries") instanceof List) {
                entries = new ArrayList<>();
                for (Object o : (List<Object>) d.get("entries")) if (o instanceof Map) entries.add((Map<String, Object>) o);
            }
            Log.i(String.format(Locale.ROOT, "trip: carried on: total %.2f km, intermediate %.2f km", total() / 1000, inter() / 1000));
        } catch (IOException | RuntimeException e) {
            Log.w("trip: could not read " + file.getName() + " (" + e.getMessage() + "): starting from zero");
        }
    }

    private static double orZero(Object o) { return o instanceof Number ? ((Number) o).doubleValue() : 0.0; }
}
