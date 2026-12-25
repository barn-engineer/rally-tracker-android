package uk.co.rallytracker.dash.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Draws the camera overlay: one band across the bottom (or top) of the picture, in the dashboard's colours. It is
 * drawn through Painter so the same layout runs on Android (Canvas) and on a desktop (for checking it), from the
 * overlay map CamEngine makes (texts already formatted).
 *
 * Left to right, for the items switched on: speed, rev bar (with the shift light, and the gear), stage name and
 * time, distance to the finish (or the intermediate), g-meter, then the car's label and the time of day.
 */
public final class OverlayArt {
    public interface Painter {
        void rect(float x, float y, float w, float h, int argb, float radius);
        void text(String s, float x, float baseline, float size, int argb, boolean bold, int align);   // align -1 left, 0 centre, 1 right
        float width(String s, float size, boolean bold);
        void circle(float cx, float cy, float r, int argb, boolean fill, float stroke);
        void line(float x1, float y1, float x2, float y2, int argb, float stroke);
    }

    public static final int BG = 0xD90D0904, AMBER = 0xFFFFB21A, MUTED = 0xFFB08A3E, DIM = 0xFF3A2909,
            RED = 0xFFFF3B30, REDZONE = 0xFF5A1712;

    private OverlayArt() {}

    /** The band's height for a picture this size: s, m or l. */
    public static int height(int videoW, int videoH, String size) {
        double f = "s".equals(size) ? 0.12 : "l".equals(size) ? 0.19 : 0.15;
        return Math.max(40, (int) Math.round(videoH * f));
    }

    private static final class Col {
        final String kind;
        final double weight;
        float x, w;
        Col(String kind, double weight) { this.kind = kind; this.weight = weight; }
    }

    @SuppressWarnings("unchecked")
    public static void draw(Painter p, Map<String, Object> o, int W, int H) {
        List<String> items = o.get("items") instanceof List ? (List<String>) o.get("items") : new ArrayList<>();
        boolean offline = Boolean.TRUE.equals(o.get("offline"));
        float pad = H * 0.10f;
        p.rect(0, 0, W, H, BG, 0);
        p.rect(0, 0, W, Math.max(1, H * 0.025f), AMBER, 0);          // the dash's amber rule along the edge

        List<Col> cols = new ArrayList<>();
        if (!offline) {
            if (items.contains("speed") && o.get("speed") != null) cols.add(new Col("speed", 1.0));
            if ((items.contains("rpm") && o.get("rpm") != null) || o.get("gear") != null) cols.add(new Col("rpm", 1.9));
            if (items.contains("stage") && o.get("stage_name") != null) cols.add(new Col("stage", 2.0));
            if (items.contains("togo") && o.get("togo") != null) cols.add(new Col("togo", 1.35));
            if (items.contains("g") && o.get("g_long") != null) cols.add(new Col("g", 0));
        } else {
            cols.add(new Col("offline", 3.0));
        }
        if (o.get("label") != null || o.get("clock") != null) cols.add(new Col("right", 1.35));
        if (cols.isEmpty()) return;

        float fixed = 0, weights = 0;
        for (Col c : cols) {
            if (c.weight == 0) fixed += H; else weights += c.weight;
        }
        float free = W - fixed - pad * 2;
        float x = pad;
        for (Col c : cols) {
            c.x = x;
            c.w = c.weight == 0 ? H : (float) (free * c.weight / weights);
            x += c.w;
        }
        float small = H * 0.20f, big = H * 0.52f;
        float top = H * 0.30f, base = H * 0.84f;
        for (int i = 0; i < cols.size(); i++) {
            Col c = cols.get(i);
            float cx = c.x + pad * 0.5f, cw = c.w - pad;
            if (i > 0) p.line(c.x, H * 0.18f, c.x, H * 0.86f, DIM, Math.max(1, H * 0.015f));
            switch (c.kind) {
                case "speed": {
                    String unit = String.valueOf(o.get("speed_unit")).toUpperCase();
                    p.text(unit, cx, top, small, MUTED, true, -1);
                    p.text(String.valueOf(o.get("speed")), cx + cw, base, fit(p, String.valueOf(o.get("speed")), big * 1.15f, cw, true), AMBER, true, 1);
                    break;
                }
                case "rpm": {
                    float gx = cx;
                    if (o.get("gear") != null) {
                        float gw = H * 0.80f;
                        p.text("GEAR", cx, top, small, MUTED, true, -1);
                        p.text(String.valueOf(o.get("gear")), cx + gw * 0.5f, base, big * 1.15f, AMBER, true, 0);
                        gx = cx + gw + pad * 0.5f;
                    }
                    if (o.get("rpm") != null) {
                        float bw = cx + cw - gx;
                        boolean shift = Boolean.TRUE.equals(o.get("shift"));
                        p.text(o.get("rpm") + " RPM", gx, top, small, shift ? RED : MUTED, true, -1);
                        float by = H * 0.46f, bh = H * 0.34f;
                        double frac = num(o.get("rpm_frac")), warn = num(o.get("rpm_warn"));
                        p.rect(gx, by, bw, bh, DIM, bh * 0.15f);
                        if (warn > 0 && warn < 1) p.rect(gx + (float) (bw * warn), by, (float) (bw * (1 - warn)), bh, REDZONE, bh * 0.15f);
                        if (frac > 0) p.rect(gx, by, (float) (bw * frac), bh, shift ? RED : AMBER, bh * 0.15f);
                        // tick marks every tenth
                        for (int t = 1; t < 10; t++) p.line(gx + bw * t / 10f, by, gx + bw * t / 10f, by + bh * 0.3f, BG, Math.max(1, H * 0.01f));
                    }
                    break;
                }
                case "stage": {
                    String name = String.valueOf(o.get("stage_name"));
                    String state = String.valueOf(o.get("stage_state"));
                    String tag = state.equals("stopped") ? "  ·  FINISHED" : state.startsWith("armed") ? "  ·  ARMED" : "";
                    p.text(clip(p, name.toUpperCase() + tag, small, cw), cx, top, small, MUTED, true, -1);
                    if (o.get("stage_time") != null) {
                        String t = String.valueOf(o.get("stage_time"));
                        p.text(t, cx, base, fit(p, t, big, cw, true), AMBER, true, -1);
                    }
                    break;
                }
                case "togo": {
                    p.text(String.valueOf(o.get("togo_label")), cx, top, small, MUTED, true, -1);
                    String t = String.valueOf(o.get("togo"));
                    p.text(t, cx, base, fit(p, t, big * 0.78f, cw, true), AMBER, true, -1);
                    break;
                }
                case "g": {
                    float r = H * 0.36f, gcx = c.x + c.w / 2, gcy = H * 0.54f;
                    p.circle(gcx, gcy, r, DIM, false, Math.max(1, H * 0.02f));
                    p.circle(gcx, gcy, r * 0.5f, DIM, false, Math.max(1, H * 0.012f));
                    p.line(gcx - r, gcy, gcx + r, gcy, DIM, Math.max(1, H * 0.012f));
                    p.line(gcx, gcy - r, gcx, gcy + r, DIM, Math.max(1, H * 0.012f));
                    // 1.5 g at the edge; braking (long_g negative) moves the dot up, as the car's nose dips
                    double lat = clamp(num(o.get("g_lat")) / 1.5), lon = clamp(num(o.get("g_long")) / 1.5);
                    double len = Math.hypot(lat, lon);
                    if (len > 1) { lat /= len; lon /= len; }
                    p.circle(gcx + (float) (lat * r), gcy + (float) (lon * r), r * 0.2f, AMBER, true, 0);
                    break;
                }
                case "offline":
                    p.text("NO DATA FROM THE CAR", cx, H * 0.62f, small * 1.3f, MUTED, true, -1);
                    break;
                case "right": {
                    float rx = c.x + c.w - pad * 0.5f;
                    if (o.get("label") != null) p.text(clip(p, String.valueOf(o.get("label")), small * 1.25f, cw), rx, H * 0.42f, small * 1.25f, AMBER, true, 1);
                    if (o.get("clock") != null) p.text(String.valueOf(o.get("clock")), rx, base, small * 1.25f, MUTED, true, 1);
                    break;
                }
                default: break;
            }
        }
    }

    private static double num(Object v) { return v instanceof Number ? ((Number) v).doubleValue() : 0; }

    private static double clamp(double v) { return Math.max(-1.2, Math.min(1.2, v)); }

    /** The biggest size up to max at which s fits in w. */
    static float fit(Painter p, String s, float max, float w, boolean bold) {
        float tw = p.width(s, max, bold);
        return tw <= w || tw <= 0 ? max : max * w / tw;
    }

    /** s cut with … to fit w. */
    static String clip(Painter p, String s, float size, float w) {
        if (p.width(s, size, true) <= w) return s;
        while (s.length() > 1 && p.width(s + "…", size, true) > w) s = s.substring(0, s.length() - 1);
        return s + "…";
    }
}
