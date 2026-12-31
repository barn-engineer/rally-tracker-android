package uk.co.rallytracker.dash.core;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The run, and its engine and GPS logs. A run starts when the engine runs or the car moves (log = running), or with
 * any data (log = always), and ends when the engine has stopped and the car has been parked for log_park_s. Each
 * run's files share its date and time: pidash-<run>.csv (every ECU reply, pidash's columns), gps-<run>.csv (every
 * fix, and fixes rejected as poor), and motion-<run>.csv (written by Motion). Every row has t_ms, UTC milliseconds
 * on the phone's clock; the GPS log also has gps_ms, the fix's own time, so the two clocks can be matched.
 * Rows are written out every flush_s seconds, the oldest files are deleted to stay under max_mb, and logging pauses
 * when the storage is nearly full.
 */
public final class DataLogger {
    public static final Pattern NAME = Pattern.compile("^pidash-\\d{8}-\\d{6}\\.csv$");
    /** The motion sensors' log of the same run (MotionLog): motion-<the same date and time>.csv. */
    public static final Pattern MOTION = Pattern.compile("^motion-\\d{8}-\\d{6}\\.csv$");
    /** The GPS log of the same run: gps-<the same date and time>.csv. */
    public static final Pattern GPS = Pattern.compile("^gps-\\d{8}-\\d{6}\\.csv$");
    /** The stage timer's marks in the same run (StageLog): stage-<the same date and time>.csv. */
    public static final Pattern STAGE = Pattern.compile("^stage-\\d{8}-\\d{6}\\.csv$");
    public static final String GPS_HEAD = "time,t_ms,gps_ms,lat,long,speed_mph,course,alt,sats,hdop,used\n";
    static final String[] COLS = {"rpm", "map_kpa", "tps_pct", "afr", "afr_target", "ego_corr_pct", "ve_pct", "pw1_ms",
            "inj_duty_pct", "advance_deg", "dwell_ms", "clt_c", "iat_c", "battery_v", "baro_kpa", "boost_target_kpa",
            "boost_duty_pct", "gear", "vss", "oil_pressure", "fuel_pressure", "fuel_temp_c"};

    /** Added at the end of each row for an OBD-II or CAN car (values a Speeduino doesn't have). */
    static final String[] OBD_COLS = {"obd_kmh", "load_pct", "maf_gs", "stft_pct", "ltft_pct", "oil_c", "fuel_pct"};
    private boolean obdCols;
    private final File dir;
    private volatile Config cfg;
    private BufferedWriter f;
    private File path;
    private int rows;
    private double tOpen, tLastRow, tLastRun, tLastAdd, tFlush, retryT;
    // the run: its date and time, and when the engine last ran, the car last moved, and any data last came
    private volatile String run;
    private double tRunStart, tLastMove = -1e9, tLastData = -1e9;
    private BufferedWriter gf;
    private File gpath;
    private int grows;
    private String state, message = "";

    public DataLogger(Config cfg, File dir) {
        this.cfg = cfg;
        this.dir = dir;
        this.state = cfg.log.equals("off") ? "off" : "waiting";
    }

    public File dir() { return dir; }

    /**
     * The run's date and time ("20261214-230344"), or null when not logging. Never waits: the motion sensors ask 100 times a
     * second, holding what the end of a run may be waiting for (2.26.1).
     */
    public String currentStamp() {
        return run;
    }

    private static String stampNow() {
        return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
    }

    /** Starts a run if there isn't one (and there is room). */
    private boolean ensureRun(double now, Config c) {
        if (run != null) return true;
        if (now < retryT || now < holdUntil) return false;
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot make the folder");
            prune(c);
        } catch (IOException ex) {
            fail("cannot log to " + dir + ": " + ex.getMessage(), now);
            return false;
        }
        if (Files.freeMb(dir) < c.logMinFreeMb) {
            state = "full";
            message = String.format(Locale.ROOT, "Less than %d MB free: not logging", (long) c.logMinFreeMb);
            retryT = now + 60;
            return false;
        }
        String st = stampNow();
        if (new File(dir, "pidash-" + st + ".csv").exists() || new File(dir, "gps-" + st + ".csv").exists()) {
            try { Thread.sleep(1050); } catch (InterruptedException ignored) {}
            st = stampNow();
        }
        run = st;
        tRunStart = now;
        state = "logging";
        message = "";
        Log.i("run " + run + " started");
        return true;
    }

    /** Told when a run ends, with why. Called while the logger is busy: do any work on another thread (2.26.1). */
    public interface RunEnded { void ended(String why); }

    private volatile RunEnded onEnd;
    private double holdUntil = -1;

    public void setOnEnd(RunEnded r) { onEnd = r; }

    /** The crew ended the run: no new run for 60 s. */
    public synchronized void endRunNow(String why, double now) {
        endRun(why);
        holdUntil = now + 60;
    }

    private void endRun(String why) {
        boolean had = run != null;
        if (f != null) close(why);
        if (gf != null) {
            try { gf.close(); } catch (IOException ignored) {}
            Log.i("GPS log closed: " + gpath.getName() + ", " + grows + " fixes");
            gf = null;
        }
        if (run != null) Log.i("run " + run + " ended (" + why + ")");
        run = null;
        RunEnded r = onEnd;
        if (had && r != null) {
            try { r.ended(why); } catch (RuntimeException ex) { Log.w("run end: " + ex); }
        }
        if (!state.equals("full") && !state.equals("error")) state = cfg.log.equals("off") ? "off" : "waiting";
    }

    /** How long the GPS must say the car is moving before that starts a run. */
    static final double MOVE_HOLD_S = 10, QUICK_HOLD_S = 3;
    private double tQuick = -1, tLastFix = -1e9;            // at twice that speed since then; the last good fix
    private double tFast = -1;                              // going that fast since then; -1 if not
    private final List<String> early = new ArrayList<>();   // the fixes since then, for the run's file if it starts

    /**
     * Every GPS fix, and whether it was good enough to use. Starts a run when the car has been moving for 10 s, or for 3 s at
     * twice log_move_mph: a parked phone's GPS can jump past log_move_mph, and each jump used to make a 5-minute run of nothing
     * (2.27.2). A real one drifted at 5 to 10 mph for 8 s in a row (2.27.3).
     */
    public synchronized void gps(Fix x, boolean used, double now) {
        Config c = cfg;
        if (c.log.equals("off") || x == null) return;
        tLastData = now;
        // moving, once it's held: also what keeps a run going, or a parked phone's GPS would keep one going for hours (2.27.3)
        if (used) {
            if (x.speedMph() < c.logMoveMph || now - tLastFix > 5) notMoving();     // or no GPS for a while: count again
            if (x.speedMph() >= c.logMoveMph && tFast < 0) tFast = now;
            if (x.speedMph() < 2 * c.logMoveMph) tQuick = -1;
            else if (tQuick < 0) tQuick = now;
            tLastFix = now;
        }
        boolean moving = tFast >= 0 && now - tFast >= MOVE_HOLD_S || tQuick >= 0 && now - tQuick >= QUICK_HOLD_S;
        if (moving) tLastMove = now;
        long ms = System.currentTimeMillis();
        if (run == null) {
            if (!c.log.equals("always")) {
                if (!used || tFast < 0) return;             // a poor fix says nothing either way
                if (!moving) {
                    if (early.size() < 100) early.add(row(x, true, ms));
                    return;
                }
            }
            if (!ensureRun(now, c)) return;
        }
        try {
            if (gf == null) {
                File p = new File(dir, "gps-" + run + ".csv");
                boolean fresh = !p.exists() || p.length() == 0;
                gf = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(p, true), StandardCharsets.UTF_8), 64 * 1024);
                if (fresh) gf.write(GPS_HEAD);
                for (String r : early) gf.write(r);
                gpath = p;
                grows = early.size();
            }
            early.clear();                                  // in the file now
            gf.write(row(x, used, ms));
            grows++;
        } catch (IOException ex) {
            Log.w("GPS log: " + ex.getMessage());
            try { if (gf != null) gf.close(); } catch (IOException ignored) {}
            gf = null;
        }
    }

    private void notMoving() {
        tFast = tQuick = -1;
        early.clear();
    }

    private static String row(Fix x, boolean used, long ms) {
        return wall(ms) + ',' + ms + ',' + x.utcMs
                + String.format(Locale.ROOT, ",%.7f,%.7f,%.2f,", x.lat, x.lon, x.speedMph())
                + (x.course == null ? "" : String.format(Locale.ROOT, "%.1f", x.course)) + ','
                + (x.alt == null ? "" : String.format(Locale.ROOT, "%.1f", x.alt)) + ','
                + (x.sats == null ? "" : String.valueOf(x.sats)) + ','
                + (x.hdop == null ? "" : String.format(Locale.ROOT, "%.1f", x.hdop)) + ','
                + (used ? '1' : '0') + '\n';
    }

    static String wall(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(ms))
                + String.format(Locale.ROOT, ".%03d", ms % 1000);
    }

    public synchronized void reconfigure(Config c) {
        cfg = c;
        if (c.log.equals("off")) {
            endRun("logging switched off");
            state = "off";
        } else if (state.equals("off")) {
            state = "waiting";
        }
    }

    private static String b(Object x) {
        return x == null ? "" : (Boolean.TRUE.equals(x) ? "1" : "0");
    }

    private static String v(Map<String, Object> e, String k) {
        Object o = e.get(k);
        if (o == null) return "";
        if (o instanceof Double) {
            double d = (Double) o;
            if (d == Math.rint(d)) return String.valueOf((long) d) + ".0";
            return String.valueOf(Math.round(d * 1000) / 1000.0);
        }
        return o.toString();
    }

    public synchronized void add(Map<String, Object> e, byte[] raw, double now, Double speed) {
        Config c = cfg;
        if (c.log.equals("off") || e == null) return;
        tLastAdd = now;
        tLastData = now;
        boolean running = ((Number) e.get("rpm")).intValue() > 0;
        if (running) tLastRun = now;
        if (run == null) {
            if (!(c.log.equals("always") || running) || !ensureRun(now, c)) return;
        }
        if (f == null) {
            open(now, c);
            if (f == null) return;
        }
        if (rows > 0 && now - tLastRow < c.logEveryS) return;
        tLastRow = now;
        StringBuilder sb = new StringBuilder(256);
        long ms = System.currentTimeMillis();
        sb.append(wall(ms)).append(',').append(ms).append(',')
                .append(String.format(Locale.ROOT, "%.3f", now - tOpen));
        for (String k : COLS) sb.append(',').append(v(e, k));
        Map<?, ?> eng = (Map<?, ?>) e.get("engine");
        Map<?, ?> s2 = (Map<?, ?>) e.get("status2");
        Map<?, ?> l = (Map<?, ?>) e.get("launch");
        sb.append(',').append(b(eng.get("running"))).append(',').append(b(eng.get("cranking")))
                .append(',').append(b(eng.get("warmup"))).append(',').append(b(s2.get("sync")))
                .append(',').append(b(Boolean.TRUE.equals(s2.get("soft_limit")) || Boolean.TRUE.equals(s2.get("hard_limit"))))
                .append(',').append(b(Boolean.TRUE.equals(s2.get("launch_soft")) || Boolean.TRUE.equals(s2.get("launch_hard"))))
                .append(',').append(b(l == null ? null : l.get("clutch")))
                .append(',').append(b(l == null ? null : l.get("armed")))
                .append(',').append(b(l == null ? null : l.get("fault")))
                .append(',').append(v(e, "secl"))
                .append(',').append(speed == null ? "" : String.valueOf(Math.round(speed * 100) / 100.0));
        if (c.logRaw) {
            sb.append(',');
            if (raw != null) for (byte x : raw) sb.append(String.format("%02X", x & 0xFF));
        }
        if (obdCols) for (String k : OBD_COLS) sb.append(',').append(v(e, k));
        sb.append('\n');
        try {
            f.write(sb.toString());
            rows++;
            if (now - tFlush >= c.logFlushS) {
                f.flush();
                tFlush = now;
            }
        } catch (IOException ex) {
            fail("cannot write " + path.getName() + ": " + ex.getMessage(), now);
        }
    }

    /** Called every couple of seconds: writes out, ends the run, watches the free space. */
    public synchronized void tick(double now) {
        if (run == null) return;
        Config c = cfg;
        if (f != null && now - tLastAdd > c.logStopAfterS) close("no ECU data");
        boolean engineOff = now - tLastRun > c.logStopAfterS;
        boolean parked = now - tLastMove > c.logParkS;
        if (c.log.equals("always") ? now - tLastData > c.logStopAfterS : engineOff && parked && now - tRunStart > 5) {
            endRun(c.log.equals("always") ? "no data" : "engine stopped and parked");
            return;
        }
        try {
            if (f != null) f.flush();
            if (gf != null) gf.flush();
            tFlush = now;
        } catch (IOException ex) {
            fail("cannot write " + (path == null ? "the logs" : path.getName()) + ": " + ex.getMessage(), now);
            return;
        }
        if (Files.freeMb(dir) < c.logMinFreeMb / 2) {
            endRun("storage nearly full");
            state = "full";
            message = "Storage nearly full: logging stopped";
        }
    }

    public synchronized void close() {
        endRun("stopping");
    }

    public synchronized Map<String, Object> status() {
        return Json.obj("state", state, "run", run, "file", f != null && path != null ? path.getName() : null,
                "rows", f != null ? rows : 0, "gps_file", gf != null ? gpath.getName() : null, "gps_rows", gf != null ? grows : 0,
                "message", message);
    }

    private void open(double now, Config c) {
        try {
            File p = new File(dir, "pidash-" + run + ".csv");
            boolean fresh = !p.exists() || p.length() == 0;
            BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(p, true), StandardCharsets.UTF_8),
                    256 * 1024);
            List<String> head = new ArrayList<>(Arrays.asList("time", "t_ms", "elapsed_s"));
            head.addAll(Arrays.asList(COLS));
            head.addAll(Arrays.asList("running", "cranking", "warmup", "sync", "rev_limit", "launch", "clutch",
                    "launch_armed", "clutch_fault", "ecu_secl", "speed"));
            if (c.logRaw) head.add("raw_hex");
            obdCols = c.link.startsWith("obd") || c.link.startsWith("can");
            if (obdCols) head.addAll(Arrays.asList(OBD_COLS));
            if (fresh) w.write(String.join(",", head) + "\n");
            f = w;
            path = p;
            rows = 0;
            tOpen = tFlush = now;
            Log.i("engine log " + p.getName());
        } catch (IOException ex) {
            fail("cannot log to " + dir + ": " + ex.getMessage(), now);
        }
    }

    private void close(String why) {
        try { f.close(); } catch (IOException ignored) {}
        Log.i("engine log closed (" + why + "): " + path.getName() + ", " + rows + " rows");
        f = null;
    }

    private void fail(String msg, double now) {
        Log.w("logging: " + msg);
        if (f != null) {
            try { f.close(); } catch (IOException ignored) {}
        }
        if (gf != null) {
            try { gf.close(); } catch (IOException ignored) {}
        }
        f = null;
        gf = null;
        run = null;
        state = "error";
        message = msg;
        retryT = now + 60;
    }

    private void prune(Config c) {
        List<File> files = allFiles(dir);
        long total = 0;
        for (File x : files) total += x.length();
        long limit = (long) (c.logMaxMb * 1048576);
        for (File x : files) {
            if (total <= limit) break;
            long sz = x.length();
            if (x.delete()) {
                total -= sz;
                Log.i("deleted old log " + x.getName() + " to stay under " + (long) c.logMaxMb + " MB");
            }
        }
    }

    /** The engine, GPS, motion and stage logs in dir, oldest run first (a run's files together). */
    public static List<File> allFiles(File dir) {
        List<File> out = new ArrayList<>();
        File[] all = dir.listFiles();
        if (all == null) return out;
        for (File x : all) if (isLog(x.getName())) out.add(x);
        out.sort((a, b) -> {
            String sa = a.getName().substring(a.getName().indexOf('-') + 1), sb = b.getName().substring(b.getName().indexOf('-') + 1);
            int c = sa.compareTo(sb);
            return c != 0 ? c : a.getName().compareTo(b.getName());
        });
        return out;
    }

    public static boolean isLog(String n) {
        return NAME.matcher(n).matches() || MOTION.matcher(n).matches() || GPS.matcher(n).matches() || STAGE.matcher(n).matches();
    }

    /** A log file's run: its date and time. */
    public static String stampOf(String n) {
        int i = n.indexOf('-') + 1;
        return n.substring(i, i + 15);
    }

    /** The runs in dir, newest first. */
    public static List<String> runs(File dir) {
        java.util.TreeSet<String> s = new java.util.TreeSet<>(java.util.Collections.reverseOrder());
        for (File x : allFiles(dir)) s.add(stampOf(x.getName()));
        return new ArrayList<>(s);
    }

    /** The engine logs in dir, oldest first. */
    public static List<File> files(File dir) {
        List<File> out = new ArrayList<>();
        File[] all = dir.listFiles();
        if (all == null) return out;
        for (File x : all) if (NAME.matcher(x.getName()).matches()) out.add(x);
        out.sort((a, b) -> a.getName().compareTo(b.getName()));
        return out;
    }
}
