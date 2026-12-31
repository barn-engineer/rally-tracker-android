package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/**
 * 2.26.1: a short history of the app's own troubles, kept on storage (the ordinary log is lost when the app closes): when
 * it started and closed, when the car's position stopped going to RallyDash and came back, the screen or the web server
 * started again, and anything stuck. In app-health.txt, next to the logs, and on the settings page.
 *
 * It has its own thread and asks the rest of the app from another one, so it still works when the rest is stuck.
 */
public final class Health extends Thread {
    /** The parts it looks at. */
    public interface Tracking { String state(); }

    static final int MOST = 64 * 1024;
    /** How often it looks; how long without a position being sent, and without an answer, is worth noting. */
    static volatile double EVERY_S = 5, GAP_S = 30, STUCK_S = 15;

    private final File file;
    private final Tracking tracking;
    private final Runnable probe;
    private volatile boolean stopping;

    private double notSentT = -1;
    private boolean gapNoted;
    private volatile double askedT = -1;          // when the question still waiting for its answer was asked
    private boolean stuckNoted;

    /** probe: asks for what the screens show; it only comes back if nothing is stuck. */
    public Health(File dir, Tracking tracking, Runnable probe) {
        super("health");
        setDaemon(true);
        this.file = new File(dir, "app-health.txt");
        this.tracking = tracking;
        this.probe = probe;
    }

    public synchronized void add(String what) {
        Log.i("health: " + what);
        String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date()) + "  " + what + "\n";
        try {
            File d = file.getParentFile();
            if (!d.isDirectory() && !d.mkdirs()) throw new IOException("cannot make the folder");
            if (file.length() > MOST) {
                String t = text();
                int half = t.indexOf('\n', t.length() / 2);
                Files.writeAtomic(file, t.substring(half + 1));
            }
            try (FileOutputStream o = new FileOutputStream(file, true)) { o.write(line.getBytes(StandardCharsets.UTF_8)); }
        } catch (IOException e) {
            Log.w("health: cannot write: " + e.getMessage());
        }
    }

    public synchronized String text() {
        try {
            return file.isFile() ? Files.read(file) : "";
        } catch (IOException e) {
            return "";
        }
    }

    public void shutdown() {
        stopping = true;
        interrupt();
    }

    @Override
    public void run() {
        while (!stopping) {
            try {
                Thread.sleep((long) (EVERY_S * 1000));
                double now = Mono.now();
                sending(now, tracking.state());
                stuck(now);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                Log.e("health", e);
            }
        }
    }

    static String ago(double s) {
        long n = Math.round(s);
        return n < 120 ? n + " seconds" : Math.round(n / 60.0) + " minutes";
    }

    /** state: as Tracker.positionStatus. Off, or not paid for, isn't trouble. */
    void sending(double now, String state) {
        if (state.equals("off") || state.equals("unpaid") || state.equals("disabled")) {
            notSentT = -1;
            gapNoted = false;
            return;
        }
        if (state.equals("sending")) {
            if (gapNoted) add("Position being sent again, after " + ago(now - notSentT));
            notSentT = -1;
            gapNoted = false;
            return;
        }
        if (notSentT < 0) notSentT = now;
        if (!gapNoted && now - notSentT >= GAP_S) {
            gapNoted = true;
            add("Position not being sent: " + (state.equals("offline") ? "not connected to RallyDash (it's kept, to send later)"
                    : state.equals("no_gps") ? "no GPS" : "RallyDash hasn't confirmed it"));
        }
    }

    private void stuck(double now) {
        double asked = askedT;
        if (asked < 0) {
            if (stuckNoted) add("No longer stuck");
            stuckNoted = false;
            askedT = now;
            Thread t = new Thread(() -> {
                try { probe.run(); } catch (RuntimeException e) { Log.e("health", e); } finally { askedT = -1; }
            }, "health-probe");
            t.setDaemon(true);
            t.start();
        } else if (!stuckNoted && now - asked >= STUCK_S) {
            stuckNoted = true;
            StringBuilder b = new StringBuilder("STUCK: part of the app hasn't answered for " + ago(now - asked));
            for (Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
                if (e.getKey().getState() != Thread.State.BLOCKED) continue;
                b.append("\n    ").append(e.getKey().getName()).append(" waits at");
                for (int i = 0; i < Math.min(6, e.getValue().length); i++) b.append(i == 0 ? " " : " < ").append(e.getValue()[i].getFileName()).append(':').append(e.getValue()[i].getLineNumber());
            }
            add(b.toString());
        }
    }
}
