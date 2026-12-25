package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;

/**
 * 2.18.0: recording starts only when someone switches it on. The switch is kept as a setting, so without this a car
 * left on REC would record again at its next outing. It carries on after a short break (the power cut for a moment, a
 * phone restarting), but after LONGEST_MS away it's off until someone switches it on again.
 */
final class RecSwitch {
    static final long LONGEST_MS = 30 * 60000;
    private final File file;
    private long written;
    private volatile boolean fresh;

    RecSwitch(File file) { this.file = file; }

    static boolean records(String does) { return "record".equals(does) || "both".equals(does); }

    /** The same setting without the recording. */
    static String without(String does) { return "both".equals(does) ? "stream" : "record".equals(does) ? "off" : does; }

    /** Someone has just switched it on: it waits, however long, for the camera to be there. */
    void pressed() {
        fresh = true;
        write(System.currentTimeMillis());
    }

    /** Still switched on, and the camera is there: noted once a minute. */
    void alive() {
        fresh = false;
        long now = System.currentTimeMillis();
        if (Math.abs(now - written) > 60000) write(now);
    }

    /** Switched on, but too long ago to carry on by itself. */
    boolean stale() {
        if (fresh) return false;
        long at = written;
        if (at == 0) {
            try {
                at = ((Number) Json.parseObject(Files.read(file)).get("ms")).longValue();
            } catch (IOException | RuntimeException e) {
                return true;                      // never noted: switched on before 2.18.0
            }
        }
        return Math.abs(System.currentTimeMillis() - at) > LONGEST_MS;
    }

    private synchronized void write(long now) {
        written = now;
        try {
            Files.writeAtomic(file, Json.write(Json.obj("ms", now)));
        } catch (IOException e) {
            Log.w("recording switch: not noted: " + e.getMessage());
        }
    }
}
