package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * The stage marks of a run: stage-<run>.csv, next to its engine, GPS and motion logs (2.20.0). One row each time the
 * stage timer is armed, started, finished or cleared, or the stage's name or length is changed while it's in use, so
 * that looking at the logs afterwards can tell where each stage was.
 *
 * Its t_ms is on the phone's clock, as in the other logs, and not the trip meter's (which follows the GPS): otherwise
 * the marks wouldn't line up with them. It's when the thing happened: a start on the minute has that minute.
 *
 * A run often starts after the stage was armed (the car is standing at the line), and can end and start again during
 * a stage. So a new run's file begins with what the timer was doing already, with the time it happened.
 */
public final class StageLog {
    public static final String HEAD = "time,t_ms,event,stage_name,len_m,elapsed_s,dist_m\n";

    /** One change of the stage timer. */
    public static final class Mark {
        final String event, name;
        final long ms;
        final Double lenM;
        final double elapsedS, distM;

        Mark(String event, double at, String name, Double lenM, double elapsedS, double distM) {
            this.event = event;
            this.ms = Math.round(at * 1000);
            this.name = name;
            this.lenM = lenM;
            this.elapsedS = elapsedS;
            this.distM = distM;
        }

        String row() {
            return DataLogger.wall(ms) + "," + ms + "," + event + "," + quoted(name) + ","
                    + (lenM == null ? "" : String.format(Locale.ROOT, "%.0f", lenM))
                    + String.format(Locale.ROOT, ",%.1f,%.0f\n", Math.max(0, elapsedS), Math.max(0, distM));
        }
    }

    private final File dir;
    private String stamp;       // the run being written
    private Mark armed;         // armed while there was no run: for the next run's file

    public StageLog(File dir) { this.dir = dir; }

    /** A name is what someone typed: kept to one line, and quoted if it would break the columns. */
    static String quoted(String s) {
        if (s == null) return "";
        s = s.replaceAll("[\\r\\n]+", " ");
        return s.contains(",") || s.contains("\"") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }

    /** Writes the changes since the last call into the run's file. run: its date and time, or null when not logging. */
    public synchronized void tick(Trip trip, String run) {
        List<Mark> marks = trip.takeMarks();
        if (run != null && run.equals(stamp)) {
            StringBuilder sb = new StringBuilder();
            for (Mark m : marks) sb.append(m.row());
            write(sb.toString());
            return;
        }
        stamp = run;
        for (Mark m : marks) armed = m.event.equals("armed") ? m : m.event.equals("finish") || m.event.equals("cleared") ? null : armed;
        if (run == null) return;
        Mark now = trip.openMark();
        if (now != null) write((armed != null ? armed.row() : "") + (armed != null && now.event.equals("armed") ? "" : now.row()));
        armed = null;
    }

    private void write(String rows) {
        if (rows.isEmpty()) return;
        File f = new File(dir, "stage-" + stamp + ".csv");
        // opened for each write: there are only a few in a stage, and a power cut then loses none of them
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8)) {
            if (f.length() == 0) w.write(HEAD);
            w.write(rows);
        } catch (IOException e) {
            Log.w("stage log: " + e.getMessage());
        }
    }
}
