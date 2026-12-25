package uk.co.rallytracker.dash.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The app's log: kept in memory (the last 500 lines, shown live on the settings page) and passed to the platform's
 * own log (Android's logcat, or the terminal in the tests).
 */
public final class Log {
    public interface Sink { void line(int level, String msg); }

    public static final int DEBUG = 0, INFO = 1, WARN = 2, ERROR = 3;
    private static final int KEEP = 500;
    private static final ArrayDeque<Map<String, Object>> ring = new ArrayDeque<>();
    private static long seq = 0;
    private static volatile Sink sink = (level, msg) -> System.err.println(new String[]{"D", "I", "W", "E"}[level] + " " + msg);

    private Log() {}

    public static void setSink(Sink s) { sink = s; }

    public static void d(String m) { add(DEBUG, m); }
    public static void i(String m) { add(INFO, m); }
    public static void w(String m) { add(WARN, m); }
    public static void e(String m) { add(ERROR, m); }

    public static void e(String m, Throwable t) {
        add(ERROR, m + ": " + t);
    }

    private static void add(int level, String msg) {
        Sink s = sink;
        if (s != null) {
            try { s.line(level, msg); } catch (RuntimeException ignored) {}
        }
        if (level == DEBUG) return;
        synchronized (ring) {
            ring.addLast(Json.obj("n", ++seq, "t", System.currentTimeMillis() / 1000.0, "level",
                    new String[]{"debug", "info", "warning", "error"}[level], "msg", msg));
            while (ring.size() > KEEP) ring.removeFirst();
        }
    }

    /** Lines after number `after` (0 = all kept). */
    public static List<Map<String, Object>> since(long after) {
        List<Map<String, Object>> out = new ArrayList<>();
        synchronized (ring) {
            for (Map<String, Object> m : ring) {
                if (((Number) m.get("n")).longValue() > after) out.add(m);
            }
        }
        return out;
    }
}
