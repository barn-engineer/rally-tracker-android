package uk.co.rallytracker.dash;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import uk.co.rallytracker.dash.core.Config;
import uk.co.rallytracker.dash.core.Engine;
import uk.co.rallytracker.dash.core.Log;

/**
 * Keeps everything running while the screen is off or another app is in front: the engine link, logging, the
 * tracker, the trip meter and the pages. A notification shows it is running and has a Stop button.
 */
public final class RallyService extends Service {
    static final String CHANNEL = "running";
    static final String ACTION_STOP = "uk.co.rallytracker.dash.STOP";
    static final String ACTION_PAIR_ALLOW = "uk.co.rallytracker.dash.PAIR_ALLOW", ACTION_PAIR_REFUSE = "uk.co.rallytracker.dash.PAIR_REFUSE";
    static final int NOTE = 1;

    private static volatile RallyService running;
    private Engine engine;
    private GpsSource gps;
    private MotionSource motionSrc;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable noteUpdater;
    private String lastNote = "";

    static void start(Context c) {
        Intent i = new Intent(c, RallyService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    /** Ends everything (onDestroy): the run's logs are saved and RallyDash is told the app was closed. */
    static void stop(Context c) {
        c.stopService(new Intent(c, RallyService.class));
    }

    static Engine engine() {
        RallyService s = running;
        return s == null ? null : s.engine;
    }

    static void settingsChanged(Config c) {
        RallyService s = running;
        if (s != null) s.main.post(() -> {
            s.tabletGps(c);
            if (s.motionSrc != null) s.motionSrc.apply(c);
            s.updateNote();
        });
    }

    private final BroadcastReceiver usbAllowed = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            Log.i("USB adapter allowed: connecting");
            // the links retry on their own within a few seconds

        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Running", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shown while RallyDash is reading the engine and GPS");
            nm.createNotificationChannel(ch);
            NotificationChannel hs = new NotificationChannel(HOTSPOT_CHANNEL, "Hotspot off", NotificationManager.IMPORTANCE_HIGH);
            hs.setDescription("When the tablets can't reach this phone because its hotspot is off");
            nm.createNotificationChannel(hs);
        }
        goForeground(note("Starting"));
        try {
            engine = new Engine(new AndroidPlatform(this));
        } catch (Exception e) {
            Log.e("cannot start", e);
            stopSelf();
            return;
        }
        running = this;
        engine.start();
        tabletGps(engine.config());
        motionSrc = new MotionSource(this, engine.motion());
        motionSrc.apply(engine.config());

        PowerManager pm = getSystemService(PowerManager.class);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RallyDash:running");
        wake.acquire();
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            // keep the Wi-Fi awake so the navigator's phone still reaches the trip meter with the screen off
            @SuppressWarnings("deprecation")
            int mode = Build.VERSION.SDK_INT >= 29 ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifi = wm.createWifiLock(mode, "RallyDash:pages");
            wifi.acquire();
        }
        IntentFilter f = new IntentFilter(UsbTransport.ACTION_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbAllowed, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbAllowed, f);

        noteUpdater = new Runnable() {
            @Override
            public void run() {
                updateNote();
                main.postDelayed(this, 5000);
            }
        };
        main.postDelayed(noteUpdater, 2000);
    }

    /** The tablet's own GPS runs only when it is the one chosen (an external receiver saves its battery). */
    private void tabletGps(Config c) {
        boolean want = c.gpsSource.equals("tablet");
        if (want && gps == null) {
            gps = new GpsSource(this, engine);
            gps.start();
        } else if (!want && gps != null) {
            gps.stop();
            gps = null;
            Log.i("tablet GPS stopped: using the " + c.gpsSource + " receiver");
        }
    }

    /** Location as well as connected-device when location is allowed, so the GPS keeps going in the background. */
    @SuppressLint("InlinedApi")
    private void goForeground(Notification n) {
        if (Build.VERSION.SDK_INT >= 29) {
            int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
            }
            startForeground(NOTE, n, type);
        } else {
            startForeground(NOTE, n);
        }
    }

    private Notification note(String text) {
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, RallyService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_note)
                .setContentTitle("RallyDash running")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(pi)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    /**
     * A device asking to pair: shown in the notification with its code, and Allow / Refuse buttons, since the
     * controller is usually hidden away with its screen off (it can also be allowed on a paired tablet's settings page).
     */
    private Notification pairNote(java.util.Map<String, Object> r) {
        String id = String.valueOf(r.get("id"));
        PendingIntent allow = PendingIntent.getService(this, 2, new Intent(this, RallyService.class).setAction(ACTION_PAIR_ALLOW).putExtra("id", id),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent refuse = PendingIntent.getService(this, 3, new Intent(this, RallyService.class).setAction(ACTION_PAIR_REFUSE).putExtra("id", id),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_note)
                .setContentTitle("Pair " + r.get("name") + "? Code " + r.get("code"))
                .setContentText("Allow it only if the same code shows on the " + r.get("type") + " device")
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Allow", allow).build())
                .addAction(new Notification.Action.Builder(null, "Refuse", refuse).build())
                .build();
    }

    static final String HOTSPOT_CHANNEL = "hotspot";
    static final int NOTE_HOTSPOT = 4;
    private final long started = System.currentTimeMillis();
    private boolean hotspotShown;

    /**
     * 2.17.0: the hotspot is off (after a restart, usually) and the phone isn't on a Wi-Fi network either, so the
     * tablets can't reach it: a notification that opens Android's hotspot page. Not in the first minute (the phone
     * may still be joining a network), and gone again as soon as the hotspot or a network is there.
     */
    private void hotspotNote() {
        boolean want = engine.hotspotNeeded() && System.currentTimeMillis() - started > 60_000;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (want && !hotspotShown) {
            PendingIntent pi = PendingIntent.getActivity(this, 5, Hotspot.settings(this), PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, HOTSPOT_CHANNEL) : new Notification.Builder(this);
            nm.notify(NOTE_HOTSPOT, b.setSmallIcon(R.drawable.ic_note)
                    .setContentTitle("Hotspot off: tap to turn it on")
                    .setContentText("The tablets and camera can't reach the controller until it's on")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build());
            hotspotShown = true;
        } else if (!want && hotspotShown) {
            nm.cancel(NOTE_HOTSPOT);
            hotspotShown = false;
        }
    }

    private void updateNote() {
        if (engine == null) return;
        try {
            hotspotNote();
        } catch (RuntimeException e) {
            Log.w("hotspot note: " + e.getMessage());
        }
        java.util.List<java.util.Map<String, Object>> asks = engine.pairingRequests();
        if (!asks.isEmpty()) {
            String key = "pair " + asks.get(0).get("id");
            if (!key.equals(lastNote)) {
                lastNote = key;
                getSystemService(NotificationManager.class).notify(NOTE, pairNote(asks.get(0)));
            }
            return;
        }
        java.util.Map<String, Object> s = engine.dashSnapshot();
        @SuppressWarnings("unchecked") java.util.Map<String, Object> ind = (java.util.Map<String, Object>) s.get("ind");
        String ip = (String) ind.get("ip");
        String t = "ECU " + (Boolean.TRUE.equals(ind.get("ecu")) ? "ok" : "–")
                + " · GPS " + (Boolean.TRUE.equals(ind.get("gps")) ? "ok" : "–")
                + (ind.get("aws") == null ? "" : " · Online " + (Boolean.TRUE.equals(ind.get("aws")) ? "ok" : "–"))
                + (ip == null ? "" : " · https://" + ip + ":" + engine.dashPort() + "/");
        String sc = engine.setupCode();
        if (sc != null) t = "New controller: set it up from a laptop at " + (ip == null ? "its address" : "https://" + ip + ":" + engine.dashPort() + "/")
                + ", setup code " + sc.substring(0, 3) + " " + sc.substring(3);
        if (!t.equals(lastNote)) {
            lastNote = t;
            getSystemService(NotificationManager.class).notify(NOTE, note(t));
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && engine != null && (ACTION_PAIR_ALLOW.equals(intent.getAction()) || ACTION_PAIR_REFUSE.equals(intent.getAction()))) {
            String id = intent.getStringExtra("id");
            try {
                if (ACTION_PAIR_ALLOW.equals(intent.getAction())) engine.pairApprove(id);
                else engine.pairDeny(id);
            } catch (IllegalArgumentException e) {
                uk.co.rallytracker.dash.core.Log.w("pairing: " + e.getMessage());
            }
            lastNote = "";
            updateNote();
            return START_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            MainActivity.close();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = null;
        main.removeCallbacksAndMessages(null);
        getSystemService(NotificationManager.class).cancel(NOTE_HOTSPOT);      // nothing needs the hotspot now
        try { unregisterReceiver(usbAllowed); } catch (RuntimeException ignored) {}
        if (gps != null) gps.stop();
        if (motionSrc != null) motionSrc.stop();
        if (engine != null) engine.stop();
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
