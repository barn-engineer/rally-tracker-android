package dev;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import uk.co.rallytracker.dash.core.CamEngine;
import uk.co.rallytracker.dash.core.Json;

/**
 * The camera phone on a desktop, for checking the control page and the link to the controller: CamRun <files-dir>
 * <web-dir> [controller https://host:port]. Streams nowhere: "connects" a second after starting, and its picture is a
 * made-up stage with the real overlay drawn on it.
 */
public final class CamRun {
    public static void main(String[] a) throws Exception {
        File files = new File(a[0]);
        File web = new File(a[1]);
        String ctl = a.length > 2 ? a[2] : "https://127.0.0.1:8080";
        files.mkdirs();
        final CamEngine[] ce = new CamEngine[1];
        final Map<String, Object>[] ov = new Map[1];
        CamEngine.Platform pf = new CamEngine.Platform() {
            public boolean open(CamEngine.Settings s) { return true; }
            public void close() {}
            public void startStream(String url) {
                new Thread(() -> {
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                    ce[0].connected();
                    ce[0].stats(1380, 30);
                }).start();
            }
            public void stopStream() {}
            public void startRecord(File f) { try { f.createNewFile(); } catch (IOException ignored) {} }
            public void stopRecord() {}
            public void setMaxBitrate(int bps) {}
            public void setOverlay(Map<String, Object> o) { ov[0] = o; }
            public byte[] snapshot() {
                Map<String, Object> o = ov[0];
                if (o == null) o = Json.obj("pos", "bottom", "size", "m", "items", new ArrayList<>(), "offline", true);
                try {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    ImageIO.write(OverlayPng.frame(o, 1280, 720), "jpg", out);
                    return out.toByteArray();
                } catch (IOException e) { return null; }
            }
            public List<Map<String, Object>> sources() {
                List<Map<String, Object>> l = new ArrayList<>();
                l.add(Json.obj("id", "usb", "label", "USB webcam", "ok", true, "message", "USB camera: HD Pro Webcam C920, 1280x720"));
                return l;
            }
            public Map<String, Object> device() { return Json.obj("battery", 87, "charging", true, "battery_c", 34.5, "thermal", "normal", "model", "Ulefone Armor X7 Pro"); }
            public File filesDir() { return files; }
            public File recordDir() { return new File(files, "rec"); }
            public String controllerBase() { return ctl; }
            public InputStream asset(String name) throws IOException { return new FileInputStream(new File(web, name)); }
            public String lastError() { return null; }
        };
        ce[0] = new CamEngine(pf);
        ce[0].start();
        System.out.println("camera on http://127.0.0.1:" + CamEngine.PORT + "/");
        Thread.sleep(Long.MAX_VALUE);
    }
}
