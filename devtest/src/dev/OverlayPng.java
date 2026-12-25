package dev;

import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Map;

import javax.imageio.ImageIO;

import uk.co.rallytracker.dash.core.Json;
import uk.co.rallytracker.dash.core.OverlayArt;

/** Draws the camera overlay with Java2D over a made-up picture, to check how it looks: OverlayPng <out-dir>. */
public final class OverlayPng {
    static final class G2 implements OverlayArt.Painter {
        final Graphics2D g;
        G2(Graphics2D g) { this.g = g; }
        static Font font(float size, boolean bold) { return new Font("DejaVu Sans Condensed", bold ? Font.BOLD : Font.PLAIN, 1).deriveFont(size); }
        public void rect(float x, float y, float w, float h, int argb, float r) {
            g.setColor(new Color(argb, true));
            g.fill(r > 0 ? new RoundRectangle2D.Float(x, y, w, h, r * 2, r * 2) : new Rectangle2D.Float(x, y, w, h));
        }
        public void text(String s, float x, float base, float size, int argb, boolean bold, int align) {
            g.setFont(font(size, bold));
            g.setColor(new Color(argb, true));
            float w = width(s, size, bold);
            g.drawString(s, align < 0 ? x : align == 0 ? x - w / 2 : x - w, base);
        }
        public float width(String s, float size, boolean bold) { return g.getFontMetrics(font(size, bold)).stringWidth(s); }
        public void circle(float cx, float cy, float r, int argb, boolean fill, float stroke) {
            g.setColor(new Color(argb, true));
            Ellipse2D e = new Ellipse2D.Float(cx - r, cy - r, r * 2, r * 2);
            if (fill) g.fill(e); else { g.setStroke(new BasicStroke(stroke)); g.draw(e); }
        }
        public void line(float x1, float y1, float x2, float y2, int argb, float stroke) {
            g.setColor(new Color(argb, true));
            g.setStroke(new BasicStroke(stroke));
            g.draw(new Line2D.Float(x1, y1, x2, y2));
        }
    }

    public static BufferedImage frame(Map<String, Object> o, int W, int H) {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        // a made-up forest stage: sky, trees, a gravel road
        g.setPaint(new GradientPaint(0, 0, new Color(150, 180, 210), 0, H / 2f, new Color(210, 220, 225)));
        g.fillRect(0, 0, W, H);
        g.setColor(new Color(40, 70, 40));
        g.fillRect(0, (int) (H * 0.35), W, (int) (H * 0.65));
        g.setColor(new Color(150, 130, 100));
        g.fillPolygon(new int[]{(int) (W * 0.47), (int) (W * 0.53), W, 0}, new int[]{(int) (H * 0.36), (int) (H * 0.36), H, H}, 4);
        String pos = String.valueOf(o.get("pos"));
        int bh = OverlayArt.height(W, H, String.valueOf(o.get("size")));
        Graphics2D b = (Graphics2D) g.create(0, pos.equals("top") ? 0 : H - bh, W, bh);
        if (!pos.equals("top")) {
            OverlayArt.draw(new G2(b), o, W, bh);
        } else {
            b.translate(0, bh);
            b.scale(1, -1);       // keep the amber rule on the picture's side
            b.scale(1, -1);
            b.translate(0, -bh);
            OverlayArt.draw(new G2(b), o, W, bh);
        }
        return img;
    }

    public static void main(String[] a) throws Exception {
        File out = new File(a.length > 0 ? a[0] : ".");
        java.util.List<Object> all = java.util.Arrays.asList("speed", "rpm", "gear", "stage", "togo", "g", "label", "clock");
        Map<String, Object> o = Json.obj("pos", "bottom", "size", "m", "items", all, "offline", false,
                "speed", "63", "speed_unit", "mph", "rpm", 6450, "rpm_frac", 0.81, "rpm_warn", 0.69, "shift", true, "gear", "3",
                "stage_name", "SS3 Sweet Lamb", "stage_time", "3:04.6", "stage_state", "running",
                "togo", "2.50 mi", "togo_label", "TO FINISH", "g_long", -0.8, "g_lat", 0.45, "label", "Car 42", "clock", "14:02:11");
        ImageIO.write(frame(o, 1280, 720), "png", new File(out, "overlay-full.png"));
        Map<String, Object> o2 = Json.obj("pos", "bottom", "size", "s", "items", java.util.Arrays.asList("speed", "rpm", "stage", "togo", "g", "label", "clock"),
                "offline", false, "speed", "41", "speed_unit", "km/h", "rpm", 3900, "rpm_frac", 0.49, "rpm_warn", 0.69, "shift", false,
                "stage_name", "Stage 6.78 miles", "stage_time", "−0:12.0", "stage_state", "armed",
                "togo", "12.35 km", "togo_label", "INTER", "g_long", 0.1, "g_lat", -0.2, "label", "Micra", "clock", "14:06:40");
        ImageIO.write(frame(o2, 1280, 720), "png", new File(out, "overlay-small.png"));
        Map<String, Object> o3 = Json.obj("pos", "bottom", "size", "m", "items", all, "offline", true, "label", "Car 42", "clock", "14:09:03");
        ImageIO.write(frame(o3, 1280, 720), "png", new File(out, "overlay-offline.png"));
    }
}
