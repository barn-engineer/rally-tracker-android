package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pacenotes (2.14.0, the Pacenotes service): drafted on the recce from the car's own movement, for the crew to check
 * and correct. Recce only: it can't record with the stage timer running.
 *
 * A recce run of a stage records, at each GPS fix, the distance from the start (the trip meter's calibrated total),
 * the yaw rate (the motion sensors, between fixes) or else the change of GPS course, the speed, and the lowest
 * vertical g (for crests and jumps). At the end, the curvature along the road (yaw rate ÷ speed: 1 / radius) is
 * smoothed, and each stretch tighter than a gentle bend is a corner: its direction, its tightest radius graded 1
 * (slowest) to 6 by a radius scale that can be changed, hairpins and squares, long, tightens, opens. Where the car
 * went light: crest, or jump. Distances between calls come from where each ends and the next begins.
 *
 * What was measured (radius, angle, length) is kept with each note, so the notes could be graded again on another
 * scale. Edited notes are marked; the next recce run of the stage drafts afresh (replacing them, once confirmed).
 * Kept in pacenotes.json: the radius scale and each stage's notes.
 */
public final class Recce {
    /** The tightest radius (m) for each grade, 1..6: tighter than [0] is a 1; wider than [5] (but still a bend) is flat. */
    double[] radii = {15, 30, 50, 80, 120, 200};
    /** A corner starts tighter than this radius (m), and carries on while tighter than OFF_R. */
    static final double ON_R = 250, OFF_R = 350;
    static final double STEP_M = 2, SMOOTH_M = 8, MERGE_M = 12, MIN_ANGLE = 15;
    static final double CREST_G = 0.55, JUMP_G = 0.25;
    static final int MAX_SAMPLES = 60000;

    public static final List<String> GRADES = Arrays.asList("1", "2", "3", "4", "5", "6", "flat", "hairpin", "square");
    public static final List<String> MODS = Arrays.asList("long", "very long", "tightens", "opens", "tightens late", "don't cut",
            "cut", "narrows", "bumps", "slippy", "care", "caution", "double caution");
    public static final List<String> TYPES = Arrays.asList("corner", "crest", "jump", "note");

    private final File file;
    private final Map<String, Map<String, Object>> stages = new LinkedHashMap<>();
    private int nextId = 1;

    // the run in hand: recording (recce) or check (reading the notes along a second pass)
    private String state = "idle", stage;
    private double d0;
    private final List<double[]> samples = new ArrayList<>();   // d, yaw (NaN), speed, course (NaN), vmin (NaN), lat, lon
    private double lastD = -1;

    public Recce(File file) {
        this.file = file;
        load();
    }

    // ------------------------------------------------------------------ recording
    /** Each good GPS fix: the trip meter's total (m), the mean yaw rate since the last fix (°/s, + left) and the lowest vertical g. */
    public synchronized void sample(double totalM, Double yawDps, double speedMs, Double course, Double vMinG, double lat, double lon) {
        if (!state.equals("recording") && !state.equals("check")) return;
        double d = totalM - d0;
        lastD = d;
        if (!state.equals("recording") || samples.size() >= MAX_SAMPLES) return;
        samples.add(new double[]{d, yawDps == null ? Double.NaN : yawDps, speedMs, course == null ? Double.NaN : course,
                vMinG == null ? Double.NaN : vMinG, lat, lon});
    }

    public synchronized String command(Map<String, Object> c, double totalM, boolean stageRunning) throws IOException {
        String cmd = Json.str(c, "cmd", "");
        switch (cmd) {
            case "record": {
                if (stageRunning) throw new IllegalArgumentException("Pacenotes record on the recce only: not with the stage timer running");
                String st = stageName(c);
                if (stages.containsKey(st) && !Boolean.TRUE.equals(c.get("replace")) && edited(st))
                    throw new IllegalArgumentException("“" + st + "” has edited notes: record again to replace them?");
                state = "recording";
                stage = st;
                d0 = totalM;
                lastD = 0;
                samples.clear();
                Log.i("pacenotes: recording the recce of " + st);
                return "Recording " + st + " from here: drive the stage, then Stop at the finish";
            }
            case "stop": {
                if (!state.equals("recording")) { state = "idle"; return ""; }
                List<Map<String, Object>> notes = detect(samples);
                Map<String, Object> s = Json.obj("notes", notes, "made_at", System.currentTimeMillis() / 1000, "len_m", Math.round(lastD),
                        "edited", false, "samples", samples.size());
                stages.put(stage, s);
                String st = stage;
                state = "idle";
                samples.clear();
                save();
                Log.i("pacenotes: " + st + ": " + notes.size() + " notes drafted over " + Math.round(lastD) + " m");
                return notes.size() + " notes drafted for " + st + ": check them on the next pass";
            }
            case "cancel":
                state = "idle";
                samples.clear();
                return "";
            case "check": {
                if (stageRunning) throw new IllegalArgumentException("Recce only: not with the stage timer running");
                String st = stageName(c);
                if (!stages.containsKey(st)) throw new IllegalArgumentException("No notes for " + st + " yet");
                state = "check";
                stage = st;
                d0 = totalM;
                lastD = 0;
                return "Checking " + st + " from here: the notes follow the distance";
            }
            case "check_stop": state = "idle"; return "";
            case "nudge": {                       // check pass: the distance from the start doesn't match the notes: move it
                if (!state.equals("check")) return "";
                d0 -= Trip.numOf(c, "m");
                return "";
            }
            case "save": {
                String st = stageName(c);
                stages.put(st, Json.obj("notes", clean(c.get("notes")), "made_at", stages.containsKey(st) ? stages.get(st).get("made_at") : null,
                        "len_m", stages.containsKey(st) ? stages.get(st).get("len_m") : null, "edited", true));
                save();
                return "Saved";
            }
            case "rename": {
                String st = stageName(c), to = Json.str(c, "to", "").trim();
                if (to.isEmpty() || to.length() > 60) throw new IllegalArgumentException("a name of up to 60 characters");
                if (!stages.containsKey(st)) throw new IllegalArgumentException("No notes for " + st);
                if (stages.containsKey(to)) throw new IllegalArgumentException("There are notes for " + to + " already");
                Map<String, Map<String, Object>> keep = new LinkedHashMap<>(stages);
                stages.clear();
                for (Map.Entry<String, Map<String, Object>> e : keep.entrySet()) stages.put(e.getKey().equals(st) ? to : e.getKey(), e.getValue());
                save();
                return "";
            }
            case "delete":
                stages.remove(stageName(c));
                save();
                return "";
            case "radii": {
                Object o = c.get("radii");
                if (!(o instanceof List) || ((List<?>) o).size() != 6) throw new IllegalArgumentException("six radii, 1 to 6");
                double[] r = new double[6];
                for (int i = 0; i < 6; i++) {
                    Object x = ((List<?>) o).get(i);
                    r[i] = x instanceof Number ? ((Number) x).doubleValue() : Double.parseDouble(String.valueOf(x));
                    if (!(r[i] > 0 && r[i] < 1000) || (i > 0 && r[i] <= r[i - 1])) throw new IllegalArgumentException("radii getting bigger from 1 to 6, in metres");
                }
                radii = r;
                save();
                return "Corner scale saved: it grades the next recce runs (and Re-grade)";
            }
            case "regrade": {                      // again from what was measured, on the scale as it is now
                String st = stageName(c);
                Map<String, Object> s = stages.get(st);
                if (s == null) throw new IllegalArgumentException("No notes for " + st);
                for (Object o : (List<?>) s.get("notes")) {
                    @SuppressWarnings("unchecked") Map<String, Object> n = (Map<String, Object>) o;
                    if (!"corner".equals(n.get("type")) || !(n.get("raw") instanceof Map)) continue;
                    Map<?, ?> raw = (Map<?, ?>) n.get("raw");
                    n.put("grade", grade(num(raw.get("min_r")), num(raw.get("angle")), num(raw.get("len"))));
                }
                save();
                return "Re-graded on the current scale";
            }
            default:
                throw new IllegalArgumentException("unknown " + cmd);
        }
    }

    private boolean edited(String st) { return Boolean.TRUE.equals(stages.get(st).get("edited")); }

    private static String stageName(Map<String, Object> c) {
        String s = Json.str(c, "stage", "").trim();
        if (s.isEmpty()) throw new IllegalArgumentException("which stage?");
        if (s.length() > 60) throw new IllegalArgumentException("a stage name of up to 60 characters");
        return s;
    }

    private static double num(Object o) { return o instanceof Number ? ((Number) o).doubleValue() : 0; }

    /** The notes as the page sent them, checked: only the known kinds, sizes and words. */
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> clean(Object o) {
        if (!(o instanceof List)) throw new IllegalArgumentException("the notes, as a list");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object x : (List<Object>) o) {
            if (!(x instanceof Map)) continue;
            Map<String, Object> n = (Map<String, Object>) x;
            String type = Json.str(n, "type", "corner");
            if (!TYPES.contains(type)) throw new IllegalArgumentException("a note is a corner, crest, jump or note");
            double at = num(n.get("at_m")), end = Math.max(at, num(n.get("end_m")));
            if (at < 0 || end > 200000) throw new IllegalArgumentException("distances from 0 to 200 km");
            Map<String, Object> m = Json.obj("id", n.get("id") instanceof Number ? ((Number) n.get("id")).intValue() : nextId++, "type", type,
                    "at_m", Math.round(at * 10) / 10.0, "end_m", Math.round(end * 10) / 10.0);
            if (type.equals("corner")) {
                String dir = Json.str(n, "dir", "L");
                if (!dir.equals("L") && !dir.equals("R")) throw new IllegalArgumentException("left or right");
                String g = Json.str(n, "grade", "4");
                if (!GRADES.contains(g)) throw new IllegalArgumentException("a grade of 1 to 6, flat, hairpin or square");
                m.put("dir", dir);
                m.put("grade", g);
            }
            List<String> mods = new ArrayList<>();
            if (n.get("mods") instanceof List) for (Object md : (List<Object>) n.get("mods")) if (MODS.contains(String.valueOf(md))) mods.add(String.valueOf(md));
            m.put("mods", mods);
            String text = Json.str(n, "text", "").trim();
            if (text.length() > 80) text = text.substring(0, 80);
            if (!text.isEmpty()) m.put("text", text);
            String link = Json.str(n, "link", "");
            if (link.equals("into") || link.equals("and") || link.equals("dist")) m.put("link", link);
            if (n.get("raw") instanceof Map) m.put("raw", n.get("raw"));
            if (Boolean.TRUE.equals(n.get("edited"))) m.put("edited", true);
            out.add(m);
        }
        out.sort((a, b) -> Double.compare(num(a.get("at_m")), num(b.get("at_m"))));
        for (Map<String, Object> m : out) nextId = Math.max(nextId, ((Number) m.get("id")).intValue() + 1);
        return out;
    }

    // ------------------------------------------------------------------ finding the corners
    /** Grade from the tightest radius (m), the angle turned (°) and the length (m). */
    String grade(double minR, double angle, double len) {
        if (angle >= 135 && minR < radii[1]) return "hairpin";
        if (angle >= 70 && angle <= 110 && minR < radii[0] * 1.5 && len < 35) return "square";
        for (int i = 0; i < 6; i++) if (minR < radii[i]) return String.valueOf(i + 1);
        return "flat";
    }

    /** The notes from a recce run's samples (in distance order). */
    public List<Map<String, Object>> detect(List<double[]> sm) {
        List<Map<String, Object>> notes = new ArrayList<>();
        if (sm.size() < 3) return notes;
        // curvature (1/m, + left) at each sample: the yaw rate over the speed, or else the change of course over the distance
        int n = sm.size();
        double[] d = new double[n], k = new double[n];
        for (int i = 0; i < n; i++) {
            double[] s = sm.get(i);
            d[i] = s[0];
            double v = s[2];
            if (!Double.isNaN(s[1]) && v > 2.5) k[i] = Math.toRadians(s[1]) / v;
            else if (i > 0 && !Double.isNaN(s[3]) && !Double.isNaN(sm.get(i - 1)[3]) && v > 2.5 && d[i] - d[i - 1] > 0.5) {
                double dc = s[3] - sm.get(i - 1)[3];
                while (dc > 180) dc -= 360;
                while (dc < -180) dc += 360;
                k[i] = -Math.toRadians(dc) / (d[i] - d[i - 1]);      // course grows turning right
            }
        }
        // every STEP_M along the road, then smoothed
        double len = d[n - 1];
        int m = (int) Math.floor(len / STEP_M) + 1;
        if (m < 3) return notes;
        double[] kk = new double[m];
        int j = 0;
        for (int i = 0; i < m; i++) {
            double x = i * STEP_M;
            while (j < n - 2 && d[j + 1] < x) j++;
            double span = d[j + 1] - d[j];
            double f = span <= 0 ? 0 : Math.max(0, Math.min(1, (x - d[j]) / span));
            kk[i] = k[j] + f * (k[j + 1] - k[j]);
        }
        int w = (int) Math.round(SMOOTH_M / STEP_M);
        double[] ks = new double[m];
        for (int i = 0; i < m; i++) {
            double sum = 0;
            int c = 0;
            for (int q = Math.max(0, i - w); q <= Math.min(m - 1, i + w); q++) { sum += kk[q]; c++; }
            ks[i] = sum / c;
        }
        // the corners: stretches tighter than ON_R (carrying on to OFF_R), the same way; close ones the same way joined
        List<int[]> segs = new ArrayList<>();
        int i = 0;
        while (i < m) {
            if (Math.abs(ks[i]) < 1 / ON_R) { i++; continue; }
            int sign = ks[i] > 0 ? 1 : -1, a = i;
            while (a > 0 && ks[a - 1] * sign > 1 / OFF_R) a--;
            int b = i;
            while (b < m - 1 && ks[b + 1] * sign > 1 / OFF_R) b++;
            if (!segs.isEmpty()) {
                int[] last = segs.get(segs.size() - 1);
                if (last[2] == sign && (a - last[1]) * STEP_M <= MERGE_M) { last[1] = b; i = b + 1; continue; }
            }
            segs.add(new int[]{a, b, sign});
            i = b + 1;
        }
        // one bend straight into another the same way (a hairpin into a 4): split where it eases right off, then bends again
        List<int[]> split = new ArrayList<>();
        for (int[] s : segs) splitAt(ks, s, split);
        segs = split;
        for (int[] s : segs) {
            double angle = 0, maxK = 0;
            for (int q = s[0]; q <= s[1]; q++) { angle += ks[q] * STEP_M; maxK = Math.max(maxK, Math.abs(ks[q])); }
            angle = Math.abs(Math.toDegrees(angle));
            if (angle < MIN_ANGLE) continue;
            double at = s[0] * STEP_M, end = s[1] * STEP_M, clen = end - at, minR = 1 / maxK;
            Map<String, Object> note = Json.obj("id", nextId++, "type", "corner", "at_m", at, "end_m", end, "dir", s[2] > 0 ? "L" : "R",
                    "grade", grade(minR, angle, clen));
            List<String> mods = new ArrayList<>();
            String g = (String) note.get("grade");
            if (!g.equals("hairpin") && !g.equals("square")) {
                if (clen > 200 || angle > 200) mods.add("very long");
                else if (clen > 80 || angle > 120) mods.add("long");
                // tightens / opens: the tightest radius in the last third against the first third
                int third = Math.max(1, (s[1] - s[0] + 1) / 3);
                double k1 = 0, k3 = 0;
                for (int q = s[0]; q < s[0] + third; q++) k1 = Math.max(k1, Math.abs(ks[q]));
                for (int q = s[1] - third + 1; q <= s[1]; q++) k3 = Math.max(k3, Math.abs(ks[q]));
                if (clen >= 25 && k3 > k1 * 1.5) mods.add("tightens");
                else if (clen >= 25 && k1 > k3 * 1.5) mods.add("opens");
            }
            note.put("mods", mods);
            note.put("raw", Json.obj("min_r", Math.round(minR * 10) / 10.0, "angle", Math.round(angle), "len", Math.round(clen)));
            notes.add(note);
        }
        // crests and jumps: where the car went light
        double lastAt = -1e9;
        for (double[] s : sm) {
            if (Double.isNaN(s[4]) || s[4] >= CREST_G) continue;
            boolean jump = s[4] < JUMP_G;
            if (s[0] - lastAt < 25) {
                Map<String, Object> prev = notes.get(notes.size() - 1);
                if (jump && "crest".equals(prev.get("type"))) prev.put("type", "jump");
                continue;
            }
            lastAt = s[0];
            notes.add(Json.obj("id", nextId++, "type", jump ? "jump" : "crest", "at_m", Math.round(s[0]), "end_m", Math.round(s[0]),
                    "mods", new ArrayList<>(), "raw", Json.obj("min_g", Math.round(s[4] * 100) / 100.0)));
        }
        notes.sort((a, b) -> Double.compare(num(a.get("at_m")), num(b.get("at_m"))));
        return notes;
    }

    /** Splits [a, b] where the bend eases to under 40 % of its tightest before (or after) and then tightens again. */
    private static void splitAt(double[] ks, int[] s, List<int[]> out) {
        int a = s[0], b = s[1], best = -1, minPts = (int) Math.ceil(6 / STEP_M);
        double bestK = Double.MAX_VALUE;
        for (int q = a + minPts; q <= b - minPts; q++) {
            double kq = Math.abs(ks[q]);
            if (kq > Math.abs(ks[q - 1]) || kq > Math.abs(ks[q + 1])) continue;        // a local least
            double left = 0, right = 0;
            for (int x = a; x <= q; x++) left = Math.max(left, Math.abs(ks[x]));
            for (int x = q; x <= b; x++) right = Math.max(right, Math.abs(ks[x]));
            boolean eases = (kq < 0.4 * left && right > 1.3 * kq && right > 1 / ON_R) || (kq < 0.4 * right && left > 1.3 * kq && left > 1 / ON_R);
            if (eases && kq < bestK) { bestK = kq; best = q; }
        }
        if (best < 0) { out.add(s); return; }
        splitAt(ks, new int[]{a, best, s[2]}, out);
        splitAt(ks, new int[]{best, b, s[2]}, out);
    }

    // ------------------------------------------------------------------ the calls (1 to 6, 1 slowest)
    /** One note's call: "L4 long", "R hairpin", "crest". */
    public static String call(Map<String, Object> n) {
        String type = String.valueOf(n.get("type"));
        StringBuilder b = new StringBuilder();
        if (type.equals("corner")) {
            String g = String.valueOf(n.get("grade"));
            b.append(n.get("dir"));
            b.append(g.equals("hairpin") ? " hairpin" : g.equals("square") ? " sq" : g.equals("flat") ? " flat" : g);
        } else if (!type.equals("note")) b.append(type);
        if (n.get("mods") instanceof List) for (Object md : (List<?>) n.get("mods")) b.append(b.length() > 0 ? " " : "").append(md);
        Object t = n.get("text");
        if (t != null && !String.valueOf(t).isEmpty()) b.append(b.length() > 0 ? " " : "").append(t);
        return b.toString();
    }

    /** From one note to the next: "into", "and", or the distance rounded as called (30, 50, 150, 200…). */
    public static String link(Map<String, Object> n, Map<String, Object> next) {
        if (next == null) return "";
        Object l = n.get("link");
        double gap = num(next.get("at_m")) - num(n.get("end_m"));
        if ("into".equals(l) || (l == null && gap < 10)) return "into";
        if ("and".equals(l) || (l == null && gap < 25)) return "and";
        return String.valueOf(roundCall(gap));
    }

    static long roundCall(double m) {
        if (m < 100) return Math.max(10, Math.round(m / 10) * 10);
        if (m < 300) return Math.round(m / 50) * 50;
        return Math.round(m / 100) * 100;
    }

    /** The notes as a line of calls: "L4 long into R2 tightens 50 crest 100 …". */
    public static String book(List<Map<String, Object>> notes) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < notes.size(); i++) {
            if (b.length() > 0) b.append(' ');
            b.append(call(notes.get(i)));
            String l = link(notes.get(i), i + 1 < notes.size() ? notes.get(i + 1) : null);
            if (!l.isEmpty()) b.append(' ').append(l);
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ what the pages see
    /** For the trip meter: whether a run is in hand, and where along it. */
    public synchronized Map<String, Object> brief() {
        return Json.obj("state", state, "stage", state.equals("idle") ? null : stage, "d_m", state.equals("idle") ? null : Math.round(lastD * 10) / 10.0,
                "samples", state.equals("recording") ? samples.size() : null);
    }

    public synchronized Map<String, Object> all() {
        List<Object> list = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> e : stages.entrySet()) {
            Map<String, Object> s = new LinkedHashMap<>(e.getValue());
            s.put("name", e.getKey());
            list.add(s);
        }
        return Json.obj("ok", true, "run", brief(), "radii", Arrays.asList(radii[0], radii[1], radii[2], radii[3], radii[4], radii[5]),
                "stages", list, "grades", GRADES, "mods", MODS);
    }

    // ------------------------------------------------------------------ kept
    private synchronized void save() throws IOException {
        if (file == null) return;
        Map<String, Object> d = Json.obj("radii", Arrays.asList(radii[0], radii[1], radii[2], radii[3], radii[4], radii[5]), "stages", stages, "next_id", nextId);
        Files.writeAtomic(file, Json.write(d).getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private void load() {
        if (file == null || !file.isFile()) return;
        try {
            Map<String, Object> d = Json.parseObject(Files.read(file));
            if (d.get("radii") instanceof List && ((List<Object>) d.get("radii")).size() == 6) {
                List<Object> r = (List<Object>) d.get("radii");
                for (int i = 0; i < 6; i++) radii[i] = num(r.get(i));
            }
            if (d.get("stages") instanceof Map)
                for (Map.Entry<String, Object> e : ((Map<String, Object>) d.get("stages")).entrySet())
                    if (e.getValue() instanceof Map) stages.put(e.getKey(), (Map<String, Object>) e.getValue());
            nextId = (int) Math.max(1, num(d.get("next_id")));
        } catch (IOException | RuntimeException e) {
            Log.w("pacenotes: couldn't read " + file.getName() + ": " + e.getMessage());
        }
    }
}
