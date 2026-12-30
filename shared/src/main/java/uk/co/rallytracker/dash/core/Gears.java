package uk.co.rallytracker.dash.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 2.26.0: which gear the car is in, worked out from the engine's rpm and the car's speed, for a car whose ECU doesn't say.
 *
 * In any one gear, rpm divided by speed is always the same number, and each gear's is lower than the one before. The
 * calibration learns those numbers: from a standstill, the driver holds each gear steady in turn, 1st to top, and it goes
 * on to the next by itself. After that every engine reading gets the gear its own number is nearest to. Nothing near
 * (clutch down, neutral, wheels spinning, nearly stopped) gives no gear, never a guess: neutral can't be told from a
 * dipped clutch, so it isn't shown as N.
 *
 * The speed is the ECU's own when it has one (it comes from the gearbox, so wheelspin doesn't matter), or else the GPS's.
 * Which one was used is kept with the numbers, as the two never quite agree.
 */
public final class Gears {
    /** The speed's source: the newest GPS fix that can be used, or null. */
    public interface Gps { Fix get(); }
    /** Saves settings (not on the caller's thread: see Engine). */
    public interface Saver { void save(Map<String, Object> settings); }

    public static final int MOST = 8;
    /** Learning: how long a gear is held, how steady, and how much lower than the last gear the next must be. */
    static final double HOLD_S = 2.5, STEADY = 1.08, NEXT = 0.90;
    static final double CAL_MIN_KMH = 12, CAL_TIME_S = 900;
    /** Showing: below these the clutch is likely slipping, or the engine idling with the car rolling. */
    static final double MIN_RPM = 1200, MIN_KMH = 6;
    /** A new gear must be seen for this long; the last one stays for this long with nothing near (a gear change). */
    static final double SURE_S = 0.25, KEEP_S = 0.6;
    /** A GPS speed is of a moment ago, by about this much more than its age. */
    static final double GPS_LAG_S = 0.3;
    static final double LOW_RATIO = 10, HIGH_RATIO = 1000;       // rpm per km/h: far outside any car's gears

    private final Gps gps;
    private final Saver saver;
    private volatile Config cfg;

    // showing
    private Integer shown, maybe;
    private double maybeT, nearT = -1e9;
    private Fix fix0, fix1;                       // the last two fixes, for how the speed is changing

    // the newest reading, for the page
    private double lastT = -1e9;
    private Double lastRpm, lastKmh;
    /** The ECU's speed is a real one. A Speeduino without a speed sensor always says 0, which isn't the same as stopped. */
    private boolean ecuWorks;

    // learning
    private String step = "idle", message = "";   // idle, stop, learn, done, failed
    private String want = "auto", from;           // the speed asked for; and the one in use (gps or ecu), once known
    private int count;
    private double calT0, gpsOnlyT = -1;
    private final List<Double> got = new ArrayList<>();
    private final ArrayDeque<double[]> held = new ArrayDeque<>();      // time, rpm per km/h, km/h

    public Gears(Config cfg, Gps gps, Saver saver) {
        this.cfg = cfg;
        this.gps = gps;
        this.saver = saver;
    }

    public synchronized void reconfigure(Config c) {
        if (!c.gearRatios.equals(cfg.gearRatios) || !c.gearSpeed.equals(cfg.gearSpeed)) { shown = null; maybe = null; }
        cfg = c;
    }

    // ------------------------------------------------------------------ each engine reading
    /** Puts the worked-out gear in an engine reading, once calibrated; before that the ECU's own (if any) is left alone. */
    public synchronized void add(Map<String, Object> e, double now) {
        Double rpm = num(e.get("rpm")), ecu = ecuKmh(e), sat = gpsKmh(now);
        Config c = cfg;
        if (now - lastT > 2) { shown = null; maybe = null; held.clear(); ecuWorks = false; }
        if (num(e.get("obd_kmh")) != null || ecu != null && ecu > 3) ecuWorks = true;
        lastT = now;
        lastRpm = rpm;
        if (step.equals("stop") || step.equals("learn")) learn(now, rpm, ecu, sat);
        String src = running() ? from != null ? from : want.equals("auto") ? null : want : c.gearRatios.isEmpty() ? null : c.gearSpeed;
        lastKmh = "gps".equals(src) ? sat : "ecu".equals(src) ? ecu : ecu != null && ecu > 0 ? ecu : sat != null ? sat : ecu;
        if (c.gearRatios.isEmpty()) return;
        Integer g = follow(now, rpm, c.gearSpeed.equals("ecu") ? ecu : sat, c.gearRatios);
        if (g == null) e.remove("gear"); else e.put("gear", g);
    }

    private Integer follow(double now, Double rpm, Double kmh, List<Double> ratios) {
        Integer g = rpm == null || kmh == null || rpm < MIN_RPM || kmh < MIN_KMH ? null : match(ratios, rpm / kmh);
        if (g == null) maybe = null;
        else {
            if (g.equals(shown)) maybe = null;
            else if (!g.equals(maybe)) { maybe = g; maybeT = now; }
            else if (now - maybeT >= SURE_S) { shown = g; maybe = null; }
            if (g.equals(shown)) nearT = now;
        }
        if (shown != null && now - nearT > KEEP_S) shown = null;
        return shown;
    }

    /** The gear (1 up) whose number this is near enough to, or null. Near: 12%, or less where two gears are close together. */
    public static Integer match(List<Double> ratios, double r) {
        int best = -1;
        double off = 0;
        for (int i = 0; i < ratios.size(); i++) {
            double d = Math.log(r / ratios.get(i));
            if (best < 0 || Math.abs(d) < Math.abs(off)) { best = i; off = d; }
        }
        if (best < 0) return null;
        double room = Math.log(1.12);
        int next = off > 0 ? best - 1 : best + 1;             // the neighbour on the side it's off to
        if (next >= 0 && next < ratios.size()) room = Math.min(room, 0.45 * Math.abs(Math.log(ratios.get(next) / ratios.get(best))));
        return Math.abs(off) <= room ? best + 1 : null;
    }

    private static Double num(Object o) { return o instanceof Number ? ((Number) o).doubleValue() : null; }

    /** The ECU's own speed: an OBD-II or CAN car's in km/h, or a Speeduino's. */
    private static Double ecuKmh(Map<String, Object> e) {
        Double k = num(e.get("obd_kmh"));
        if (k != null) return k;
        Double v = num(e.get("vss"));
        return v == null ? null : v * 1.609344;
    }

    /**
     * The GPS speed now, in km/h. Fixes come as little as once a second and are a little old, which matters while the
     * car speeds up, so the change between the last two is carried on to now.
     */
    private Double gpsKmh(double now) {
        Fix f = gps.get();
        if (f == null) return null;
        if (f != fix1) { fix0 = fix1; fix1 = f; }
        double age = now - f.mono;
        if (age > 2) return null;
        double v = f.speedMs;
        if (fix0 != null) {
            double dt = f.mono - fix0.mono;
            if (dt >= 0.05 && dt <= 1.6) {
                double a = Math.max(-10, Math.min(6, (f.speedMs - fix0.speedMs) / dt));
                v += a * Math.min(1.3, Math.max(0, age) + GPS_LAG_S);
            }
        }
        return Math.max(0, v) * 3.6;
    }

    // ------------------------------------------------------------------ learning
    private boolean running() { return step.equals("stop") || step.equals("learn"); }

    static String nth(int n) { return n + (n == 1 ? "st" : n == 2 ? "nd" : n == 3 ? "rd" : "th"); }

    /** From the page: start {gears, speed}, undo, finish, cancel, clear. */
    public synchronized String command(Map<String, Object> b) {
        String cmd = Json.str(b, "cmd", "");
        switch (cmd) {
            case "start": {
                Object n = b.get("gears");
                int k = n instanceof Number ? ((Number) n).intValue() : 0;
                if (k < 2 || k > MOST) throw new IllegalArgumentException("How many forward gears: 2 to " + MOST);
                String s = Json.str(b, "speed", "auto");
                if (!Arrays.asList("auto", "gps", "ecu").contains(s)) throw new IllegalArgumentException("speed must be auto, gps or ecu");
                count = k;
                want = s;
                from = null;
                got.clear();
                held.clear();
                gpsOnlyT = -1;
                calT0 = Mono.now();
                step = "stop";
                message = "Stop the car to begin.";
                Log.i("gears: calibrating " + k + " gears, speed " + s);
                return message;
            }
            case "undo":
                if (!running() || got.isEmpty()) throw new IllegalArgumentException("Nothing to undo");
                got.remove(got.size() - 1);
                held.clear();
                message = ask();
                return message;
            case "finish":
                if (!running() || got.size() < 2) throw new IllegalArgumentException("Learn at least two gears first");
                done();
                return message;
            case "cancel":
                step = "idle";
                message = "";
                return "Calibration cancelled";
            case "clear":
                step = "idle";
                message = "";
                saver.save(Json.obj("gear_ratios", new ArrayList<Object>()));
                return "Gears forgotten";
            default:
                throw new IllegalArgumentException("unknown command " + cmd);
        }
    }

    private String ask() {
        int n = got.size() + 1;
        return n == 1 ? "Set off, and hold a steady speed in 1st gear, foot off the clutch."
                : nth(n - 1) + " learnt. Change up to " + nth(n) + " and hold a steady speed.";
    }

    private void learn(double now, Double rpm, Double ecu, Double sat) {
        if (now - calT0 > CAL_TIME_S) {
            step = "failed";
            message = "Stopped after 15 minutes without all the gears. Nothing was changed: start again when ready.";
            Log.i("gears: calibration timed out with " + got.size() + " of " + count);
            return;
        }
        if (step.equals("stop")) {
            // from a standstill, so the first gear learnt is 1st: a wrong start would number every gear wrongly
            Double a = want.equals("gps") || want.equals("auto") && !ecuWorks ? null : ecu, b = want.equals("ecu") ? null : sat;
            if (a == null && b == null) { message = noSpeed(); return; }
            message = "Stop the car to begin.";
            if ((a == null || a < 3) && (b == null || b < 3)) { step = "learn"; message = ask(); }
            return;
        }
        if (from == null) {
            if (!want.equals("auto")) from = want;
            else if (ecu != null && ecu > 8) from = "ecu";
            else if (sat != null && sat > 15 && (ecu == null || ecu < 2)) {
                // moving, and the ECU says it isn't: no speed sensor. A second's grace, as some answer slowly
                if (gpsOnlyT < 0) gpsOnlyT = now;
                else if (now - gpsOnlyT >= 1) from = "gps";
            } else gpsOnlyT = -1;
            if (from == null) {
                message = sat == null && (ecu == null || !ecuWorks) ? noSpeed() : ask();
                return;
            }
        }
        Double kmh = from.equals("ecu") ? ecu : sat;
        if (kmh == null) { held.clear(); message = noSpeed(); return; }
        message = ask();
        if (rpm == null || rpm < MIN_RPM || kmh < CAL_MIN_KMH) { held.clear(); return; }
        if (!held.isEmpty() && now - held.peekLast()[0] > 1) held.clear();
        held.addLast(new double[]{now, rpm / kmh, kmh});
        while (held.size() > 1 && !steady()) held.removeFirst();
        if (now - held.peekFirst()[0] < HOLD_S || held.size() < 6) return;
        double r = median();
        if (r < LOW_RATIO || r > HIGH_RATIO) return;
        if (!got.isEmpty() && r > got.get(got.size() - 1) * NEXT) { held.removeFirst(); return; }       // still the last gear (or a lower one)
        got.add(Math.round(r * 100) / 100.0);
        held.clear();
        Log.i(String.format(Locale.ROOT, "gears: %s learnt, %.1f rpm per km/h (%s speed)", nth(got.size()), r, from));
        if (got.size() >= count) done(); else message = ask();
    }

    private String noSpeed() {
        return want.equals("ecu") || "ecu".equals(from) ? "Waiting for a speed from the ECU." : "Waiting for a speed: the GPS has no fix yet.";
    }

    /** One gear, held: the number stays the same; with the GPS the speed must too, as its lag spoils it otherwise. */
    private boolean steady() {
        double lo = 1e9, hi = 0, slow = 1e9, fast = 0;
        for (double[] h : held) {
            lo = Math.min(lo, h[1]); hi = Math.max(hi, h[1]);
            slow = Math.min(slow, h[2]); fast = Math.max(fast, h[2]);
        }
        return hi <= lo * STEADY && ("ecu".equals(from) || fast <= slow * STEADY);
    }

    private double median() {
        double[] r = new double[held.size()];
        int i = 0;
        for (double[] h : held) r[i++] = h[1];
        Arrays.sort(r);
        return r[r.length / 2];
    }

    private void done() {
        step = "done";
        message = "All " + got.size() + " gears learnt. The dashboard shows the gear now.";
        held.clear();
        saver.save(Json.obj("gear_ratios", new ArrayList<Object>(got), "gear_speed", from, "show_gear", true));
    }

    // ------------------------------------------------------------------ for the page
    public synchronized Map<String, Object> status() {
        double now = Mono.now();
        boolean fresh = now - lastT < 2;
        if (running() && !fresh && now - calT0 > 2) message = "Waiting for engine data.";
        double part = !step.equals("learn") || held.isEmpty() || !fresh ? 0 : Math.min(1, (held.peekLast()[0] - held.peekFirst()[0]) / HOLD_S);
        // held in the gear just learnt isn't progress on the next one
        if (part > 0 && !got.isEmpty() && median() > got.get(got.size() - 1) * NEXT) part = 0;
        return Json.obj("step", step, "message", message, "running", running(), "count", count, "got", new ArrayList<Object>(got),
                "held", Math.round(part * 100) / 100.0, "from", running() ? from : cfg.gearRatios.isEmpty() ? null : cfg.gearSpeed,
                "ratios", new ArrayList<Object>(cfg.gearRatios), "gear", fresh ? shown : null,
                "rpm", fresh && lastRpm != null ? Math.round(lastRpm) : null, "kmh", fresh && lastKmh != null ? Math.round(lastKmh * 10) / 10.0 : null);
    }
}
