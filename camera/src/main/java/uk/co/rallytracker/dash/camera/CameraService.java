package uk.co.rallytracker.dash.camera;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.util.Map;

import uk.co.rallytracker.dash.core.CamEngine;
import uk.co.rallytracker.dash.core.Log;
import uk.co.rallytracker.dash.net.ControllerFinder;
import uk.co.rallytracker.dash.net.NetInfo;

/**
 * The camera phone's work, kept going with the screen off: the camera engine (stream, recording, overlay, control
 * page on port 8100) and finding the controller on the car's Wi-Fi for the overlay's data. A notification shows
 * what it is doing and has a Stop button.
 */
public final class CameraService extends Service {
    static final String CHANNEL = "camera";
    static final String ACTION_STOP = "uk.co.rallytracker.dash.CAMERA_STOP";
    static final int NOTE = 2;
    /** 2.12.0: "a newer RallyDash Camera is on the controller": its own notification, which opens the installer. */
    static final String CHANNEL_UPDATES = "updates";
    static final int NOTE_UPDATE = 3;

    private static volatile CameraService running;
    private CamEngine engine;
    private AndroidCam cam;
    private ControllerFinder finder;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable noteUpdater;
    private String lastNote = "";

    static void start(Context c) {
        Intent i = new Intent(c, CameraService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    static boolean isRunning() {
        return running != null;
    }

    /** The running camera engine, or null. */
    static CamEngine engine() {
        CameraService s = running;
        return s == null ? null : s.engine;
    }

    /** A newer version on the controller (or none any more): a notification that installs it when tapped. */
    void showUpdate(java.util.Map<String, Object> u) {
        main.post(() -> {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (u == null) { nm.cancel(NOTE_UPDATE); return; }
            Intent i = new Intent(this, CameraActivity.class).setAction(CameraActivity.ACTION_INSTALL)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 3, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL_UPDATES) : new Notification.Builder(this);
            nm.notify(NOTE_UPDATE, b.setSmallIcon(R.drawable.ic_note)
                    .setContentTitle("RallyDash Camera " + u.get("version") + " is ready")
                    .setContentText("Tap to install it from the car's controller")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build());
        });
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Camera", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shown while RallyDash is streaming or recording the car's camera");
            nm.createNotificationChannel(ch);
            NotificationChannel up = new NotificationChannel(CHANNEL_UPDATES, "Updates", NotificationManager.IMPORTANCE_DEFAULT);
            up.setDescription("A newer RallyDash Camera is on the car's controller");
            nm.createNotificationChannel(up);
        }
        goForeground(note("Starting"));
        cam = new AndroidCam(this);
        engine = new CamEngine(cam);
        cam.attach(engine);
        try {
            engine.start();
        } catch (Exception e) {
            Log.e("camera: cannot start", e);
            stopSelf();
            return;
        }
        running = this;
        // the controller's address comes from its beacon; one typed on the control page is used by the engine itself
        finder = new ControllerFinder(this, null, new ControllerFinder.Listener() {
            @Override
            public void reachable(String host, int dashPort, int tripPort) {
                cam.setControllerBase("https://" + host + ":" + dashPort);
            }

            @Override
            public void unreachable(String message) {
                cam.setControllerBase(null);
            }
        });
        finder.start();

        PowerManager pm = getSystemService(PowerManager.class);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RallyDash:camera");
        wake.acquire();
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            @SuppressWarnings("deprecation")
            int mode = Build.VERSION.SDK_INT >= 29 ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifi = wm.createWifiLock(mode, "RallyDash:camera");
            wifi.acquire();
        }
        noteUpdater = new Runnable() {
            @Override
            public void run() {
                updateNote();
                main.postDelayed(this, 3000);
            }
        };
        main.postDelayed(noteUpdater, 2000);
    }

    /**
     * Connected device (the USB webcam), camera (the phone's own), and location (2.18.0: Android names the Wi-Fi, for
     * uploads, only to an app allowed it), so it all keeps working with the screen off. A service started at boot on newer
     * Androids is refused some of these: the most it will give is taken, and opening the app asks again.
     */
    @SuppressLint("InlinedApi")
    private void goForeground(Notification n) {
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(NOTE, n);
            return;
        }
        int device = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        int cam = Build.VERSION.SDK_INT >= 30 && allowed(Manifest.permission.CAMERA) ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA : 0;
        int loc = allowed(Manifest.permission.ACCESS_FINE_LOCATION) ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0;
        for (int type : new int[]{device | cam | loc, device | cam, device | loc}) {
            try {
                startForeground(NOTE, n, type);
                return;
            } catch (RuntimeException e) {
                Log.w("camera: foreground type " + type + " refused (" + e.getMessage() + ")");
            }
        }
        startForeground(NOTE, n, device);
    }

    private boolean allowed(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private Notification note(String text) {
        Intent open = new Intent(this, CameraActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, CameraService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_note)
                .setContentTitle("RallyDash camera")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(pi)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    private void updateNote() {
        if (engine == null) return;
        Map<String, Object> s = engine.status();
        String st = String.valueOf(s.get("state"));
        Object kbps = s.get("kbps");
        @SuppressWarnings("unchecked") Map<String, Object> rec = (Map<String, Object>) s.get("rec");
        String t = (st.equals("live") ? "Streaming" + (kbps == null ? "" : " " + kbps + " kbps") : String.valueOf(s.get("message")))
                + (rec != null && Boolean.TRUE.equals(rec.get("on")) ? " · recording" : "")
                + " · control page https://" + NetInfo.ip() + ":" + CamEngine.PORT;
        if (!t.equals(lastNote)) {
            lastNote = t;
            getSystemService(NotificationManager.class).notify(NOTE, note(t));
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        // opened again, or just allowed something: take up whatever Android now gives
        if (intent != null && running == this) goForeground(note(lastNote.isEmpty() ? "Starting" : lastNote));
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = null;
        main.removeCallbacksAndMessages(null);
        if (finder != null) finder.stop();
        if (engine != null) engine.stop();
        if (cam != null) cam.shutdown();
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
