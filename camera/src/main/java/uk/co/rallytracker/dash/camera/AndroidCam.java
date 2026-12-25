package uk.co.rallytracker.dash.camera;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

import com.pedro.common.ConnectChecker;
import com.pedro.common.StreamingStatsReport;
import com.pedro.encoder.input.gl.render.filters.object.ImageFilterRender;
import com.pedro.encoder.input.sources.audio.NoAudioSource;
import com.pedro.encoder.input.sources.video.Camera2Source;
import com.pedro.encoder.input.sources.video.VideoSource;
import com.pedro.library.base.recording.RecordController;
import com.pedro.library.generic.GenericStream;
import com.pedro.library.util.QueueAwareBitrateAdapter;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import uk.co.rallytracker.dash.core.CamEngine;
import uk.co.rallytracker.dash.core.Json;
import uk.co.rallytracker.dash.core.Log;
import uk.co.rallytracker.dash.core.OverlayArt;

/**
 * The camera engine's phone side, on RootEncoder: the USB webcam (or the phone's camera) through its GL pipeline,
 * with the overlay as an image filter, H.264 to the server (RTSP, SRT or RTMP, picked from the address), adaptive
 * bitrate, and MP4 recording. No sound.
 *
 * The library's calls run on the main thread; its callbacks are passed on to the engine on a thread of their own,
 * so the engine (which holds its lock while asking for things here) never waits on itself.
 */
final class AndroidCam implements CamEngine.Platform, ConnectChecker {
    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService cb = Executors.newSingleThreadExecutor();
    private CamEngine engine;
    private volatile String controllerBase;

    private GenericStream stream;
    private ImageFilterRender overlay;
    private CamEngine.Settings cur;
    private QueueAwareBitrateAdapter adapter;
    private volatile int fps;
    private volatile String lastError;
    private volatile boolean uvcOk;
    private volatile String uvcMsg = "Not started";
    private volatile byte[] jpeg;
    private volatile long jpegAt, photoAsked;
    private Bitmap blank;

    AndroidCam(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    void attach(CamEngine e) { engine = e; }

    void setControllerBase(String b) { controllerBase = b; }

    /** Runs on the main thread and waits for it (up to 10 s). */
    private <T> T onMain(Callable<T> c, T onFail) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try { return c.call(); } catch (Exception e) { lastError = e.getMessage(); Log.w("camera: " + e); return onFail; }
        }
        FutureTask<T> t = new FutureTask<>(c);
        main.post(t);
        try {
            return t.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            Throwable x = e.getCause() != null ? e.getCause() : e;
            lastError = x.getMessage() == null ? x.toString() : x.getMessage();
            Log.w("camera: " + x);
            return onFail;
        }
    }

    // ------------------------------------------------------------------ CamEngine.Platform
    @Override
    public boolean open(CamEngine.Settings s) {
        return onMain(() -> {
            releaseStream();
            VideoSource src;
            if ("usb".equals(s.source)) {
                src = new UvcSource((ok, m) -> { uvcOk = ok; uvcMsg = m; Log.i("camera: " + m); });
            } else {
                Camera2Source c2 = new Camera2Source(ctx);
                if ("front".equals(s.source)) c2.switchCamera();
                src = c2;
            }
            GenericStream g = new GenericStream(ctx, this, src, new NoAudioSource());
            boolean ok;
            try {
                ok = g.prepareVideo(s.width, s.height, s.kbps * 1000, s.fps, s.keyframeS, 0)
                        && g.prepareAudio(32000, false, 32000);
            } catch (IllegalArgumentException e) {
                ok = false;
            }
            if (!ok) {
                lastError = "this camera or phone can't do " + s.width + "x" + s.height + " at " + s.fps + " fps";
                g.release();
                return false;
            }
            g.getStreamClient().setOnlyVideo(true);
            g.getStreamClient().setReTries(0);          // the engine retries, with its own waits
            g.setFpsListener(f -> fps = f);
            overlay = new ImageFilterRender();
            g.getGlInterface().setFilter(overlay);
            overlay.setAlpha(0f);
            stream = g;
            cur = s.copy();
            adapter = null;
            return true;
        }, false);
    }

    private void releaseStream() {
        if (stream != null) {
            try { stream.release(); } catch (RuntimeException e) { Log.w("camera: release: " + e); }
        }
        stream = null;
        overlay = null;
    }

    @Override
    public void close() {
        onMain(() -> { releaseStream(); return true; }, false);
    }

    @Override
    public void startStream(String url) {
        onMain(() -> {
            if (stream != null && !stream.isStreaming()) stream.startStream(url);
            return true;
        }, false);
    }

    @Override
    public void stopStream() {
        onMain(() -> {
            if (stream != null && stream.isStreaming()) stream.stopStream();
            return true;
        }, false);
    }

    @Override
    public void startRecord(File file) {
        onMain(() -> {
            if (stream == null || stream.isRecording()) return false;
            stream.startRecord(file.getAbsolutePath(), null, new RecordController.Listener() {
                @Override
                public void onStatusChange(RecordController.Status status) {}

                @Override
                public void onError(Exception e) {
                    cb.execute(() -> engine.recordError(e == null ? "write error" : String.valueOf(e.getMessage())));
                }
            });
            return true;
        }, false);
    }

    @Override
    public void stopRecord() {
        onMain(() -> {
            if (stream != null && stream.isRecording()) stream.stopRecord();
            return true;
        }, false);
    }

    @Override
    public void setMaxBitrate(int bps) {
        onMain(() -> {
            if (stream == null || cur == null) return false;
            if (cur.adaptive) {
                adapter = new QueueAwareBitrateAdapter(bps, Math.min(bps, cur.minKbps * 1000), b -> {
                    GenericStream g = stream;
                    if (g != null) g.setVideoBitrateOnFly(b);
                });
            } else {
                adapter = null;
            }
            stream.setVideoBitrateOnFly(bps);
            return true;
        }, false);
    }

    @Override
    public void setOverlay(Map<String, Object> o) {
        ImageFilterRender f = overlay;
        CamEngine.Settings s = cur;
        if (f == null || s == null) return;
        if (o == null) {
            f.setAlpha(0f);
            return;
        }
        // the band at up to 1280 wide, scaled onto the picture by the filter (percent of the frame)
        int w = Math.min(1280, s.width);
        int videoH = Math.round((float) s.height * w / s.width);
        int h = OverlayArt.height(w, videoH, String.valueOf(o.get("size")));
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        OverlayArt.draw(new CanvasPainter(new Canvas(bmp)), o, w, h);
        float pct = 100f * h / videoH;
        f.setImage(bmp);
        f.setScale(100f, pct);
        f.setPosition(0f, "top".equals(o.get("pos")) ? 0f : 100f - pct);
        f.setAlpha(1f);
    }

    @Override
    public byte[] snapshot() {
        long now = System.currentTimeMillis();
        GenericStream g = stream;
        if (g != null && (g.isStreaming() || g.isRecording()) && now - photoAsked > 900) {
            photoAsked = now;
            try {
                g.getGlInterface().takePhoto(bitmap -> {
                    if (bitmap == null) return;
                    Bitmap small = Bitmap.createScaledBitmap(bitmap, 640, Math.max(1, 640 * bitmap.getHeight() / Math.max(1, bitmap.getWidth())), true);
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    small.compress(Bitmap.CompressFormat.JPEG, 70, out);
                    jpeg = out.toByteArray();
                    jpegAt = System.currentTimeMillis();
                });
            } catch (RuntimeException ignored) {
            }
        }
        return jpeg != null && now - jpegAt < 5000 ? jpeg : null;
    }

    @Override
    public List<Map<String, Object>> sources() {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(Json.obj("id", "usb", "label", "USB webcam", "ok", uvcOk, "message", uvcMsg));
        out.add(Json.obj("id", "back", "label", "This phone's back camera", "ok", true, "message", null));
        out.add(Json.obj("id", "front", "label", "This phone's front camera", "ok", true, "message", null));
        return out;
    }

    @Override
    public Map<String, Object> device() {
        Intent b = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        Integer pct = null, plugged = null;
        Double temp = null;
        if (b != null) {
            int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (level >= 0) pct = Math.round(100f * level / scale);
            plugged = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            int t = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            if (t != Integer.MIN_VALUE) temp = t / 10.0;
        }
        String thermal = null;
        if (Build.VERSION.SDK_INT >= 29) {
            PowerManager pm = ctx.getSystemService(PowerManager.class);
            if (pm != null) {
                String[] names = {"normal", "light", "moderate", "severe", "critical", "emergency", "shutdown"};
                int ts = pm.getCurrentThermalStatus();
                thermal = ts >= 0 && ts < names.length ? names[ts] : String.valueOf(ts);
            }
        }
        return Json.obj("battery", pct, "charging", plugged != null && plugged != 0, "battery_c", temp, "thermal", thermal,
                "model", Build.MANUFACTURER + " " + Build.MODEL, "camera", Json.obj("usb_ok", uvcOk, "usb", uvcMsg));
    }

    @Override
    public File filesDir() { return ctx.getFilesDir(); }

    @Override
    public File recordDir() {
        File base = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES);
        return base == null ? new File(ctx.getFilesDir(), "recordings") : base;
    }

    @Override
    public String controllerBase() { return controllerBase; }

    @Override
    public InputStream asset(String name) throws IOException {
        return ctx.getAssets().open("web/" + name);
    }

    @Override
    public String lastError() { return lastError; }

    @Override
    public void offerUpdate(Map<String, Object> update) {
        if (ctx instanceof CameraService) ((CameraService) ctx).showUpdate(update);
    }

    @Override
    public String installUpdate() {
        // Android opens its installer only from an app on the screen: this phone's RallyDash Camera, or its notification
        return CameraActivity.installNow() ? null
                : "Open RallyDash Camera on the camera phone (or tap its update notification) to install it: Android asks there";
    }

    // ------------------------------------------------------------------ the Wi-Fi, for uploads (2.18.0)
    /** The Wi-Fi network this phone is joined to, or null (its mobile data, or its own hotspot, isn't one). */
    private Network wifiNetwork(ConnectivityManager cm) {
        if (cm == null) return null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
        }
        return null;
    }

    @Override
    @SuppressWarnings("deprecation")
    public Map<String, Object> wifi() {
        try {
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            Network n = wifiNetwork(cm);
            if (n == null) return Json.obj("on", false);
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
            WifiInfo i = wm == null ? null : wm.getConnectionInfo();
            String s = i == null ? null : i.getSSID();
            // Android gives the name only with Location switched on and allowed
            String name = s == null || s.contains("<unknown ssid>") ? null : s.replaceAll("^\"|\"$", "");
            return Json.obj("on", true, "name", name,
                    "metered", nc == null || !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
        } catch (RuntimeException e) {
            return Json.obj("on", false);
        }
    }

    @Override
    public HttpURLConnection openOnWifi(URL url) throws IOException {
        Network n = wifiNetwork(ctx.getSystemService(ConnectivityManager.class));
        if (n == null) throw new IOException("the Wi-Fi has gone");
        return (HttpURLConnection) n.openConnection(url);
    }

    @Override
    public String askWifiName() {
        return CameraActivity.askLocation()
                ? "Allow Location on the camera phone (Android needs it to name the Wi-Fi), then press this again"
                : "Open RallyDash Camera on the camera phone and press this there: Android asks for Location, to name the Wi-Fi";
    }

    // ------------------------------------------------------------------ ConnectChecker (the library's threads)
    @Override
    public void onConnectionStarted(String url) {
        QueueAwareBitrateAdapter a = adapter;
        if (a != null) a.reset();
    }

    @Override
    public void onConnectionSuccess() {
        cb.execute(() -> engine.connected());
    }

    @Override
    public void onConnectionFailed(String reason) {
        cb.execute(() -> engine.failed(reason, false));
    }

    @Override
    public void onDisconnect() {
        // after our own stopStream too: the engine ignores it when it wasn't streaming
        cb.execute(() -> engine.failed("disconnected", false));
    }

    @Override
    public void onAuthError() {
        cb.execute(() -> engine.failed("refused", true));
    }

    @Override
    public void onAuthSuccess() {}

    @Override
    public void onNewBitrate(long bitrate) {}

    @Override
    public void onStreamingStats(StreamingStatsReport report) {
        QueueAwareBitrateAdapter a = adapter;
        if (a != null) a.onStreamingStats(report);
        long kbps = report.getSmoothedBitrate() / 1000;
        int f = fps;
        cb.execute(() -> engine.stats(kbps, f));
    }

    void shutdown() {
        cb.shutdownNow();
    }

    // ------------------------------------------------------------------ the overlay on Android's Canvas
    static final class CanvasPainter implements OverlayArt.Painter {
        private final Canvas c;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private static final Typeface BOLD = Typeface.create("sans-serif-condensed", Typeface.BOLD);
        private static final Typeface PLAIN = Typeface.create("sans-serif-condensed", Typeface.NORMAL);

        CanvasPainter(Canvas c) { this.c = c; }

        @Override
        public void rect(float x, float y, float w, float h, int argb, float radius) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(argb);
            if (radius > 0) c.drawRoundRect(new RectF(x, y, x + w, y + h), radius, radius, p);
            else c.drawRect(x, y, x + w, y + h, p);
        }

        @Override
        public void text(String s, float x, float baseline, float size, int argb, boolean bold, int align) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(argb);
            p.setTextSize(size);
            p.setTypeface(bold ? BOLD : PLAIN);
            p.setTextAlign(align < 0 ? Paint.Align.LEFT : align == 0 ? Paint.Align.CENTER : Paint.Align.RIGHT);
            c.drawText(s, x, baseline, p);
        }

        @Override
        public float width(String s, float size, boolean bold) {
            p.setTextSize(size);
            p.setTypeface(bold ? BOLD : PLAIN);
            return p.measureText(s);
        }

        @Override
        public void circle(float cx, float cy, float r, int argb, boolean fill, float stroke) {
            p.setColor(argb);
            p.setStyle(fill ? Paint.Style.FILL : Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            c.drawCircle(cx, cy, r, p);
        }

        @Override
        public void line(float x1, float y1, float x2, float y2, int argb, float stroke) {
            p.setColor(argb);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            c.drawLine(x1, y1, x2, y2, p);
        }
    }
}
