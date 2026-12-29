package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The camera phone (RallyDash's "camera" role): streams a USB webcam (or the phone's own camera) to the Rally
 * Tracker's MediaMTX server, records to the phone, draws an overlay of the car's data, and serves its control page
 * on the car's Wi-Fi (port 8100).
 *
 * This class decides what should happen; the Platform (Android, or a fake in the tests) does it. It runs tick()
 * twice a second: on or off (always, with the stage, or by hand), reconnecting with a growing wait after the
 * signal drops, a new recording file every few minutes, room kept free on the phone, and the bitrate held down
 * while the controller has messages waiting for the mobile signal.
 *
 * The overlay's data comes from the controller (found on the car's Wi-Fi like the displays find it), five times a
 * second, in the same request that tells the controller how the camera is doing (for the dash's CAM light).
 */
public final class CamEngine {
    /** The controller says this car has no camera subscription: no recording until it says otherwise. */
    private volatile boolean notSubscribed;

    public static final int PORT = 8100;
    public static final String VERSION = Engine.VERSION;

    /** What the phone does for the camera engine. */
    public interface Platform {
        /** Open the camera and get the encoder ready; false (with lastError) when it can't. */
        boolean open(Settings s);
        void close();
        void startStream(String url);
        void stopStream();
        void startRecord(File file);
        void stopRecord();
        /** The most the stream may use; the stream adapts below it to the signal. */
        void setMaxBitrate(int bps);
        /** The overlay to draw (null: none). Called only when it changes. */
        void setOverlay(Map<String, Object> overlay);
        /** A JPEG of what is being sent, overlay included, or null. */
        byte[] snapshot();
        /** The cameras there are: [{id, label, ok}]. */
        List<Map<String, Object>> sources();
        /** Battery %, charging, temperature, free space. */
        Map<String, Object> device();
        File filesDir();
        File recordDir();
        /** The controller's dashboard address, http://host:port, as found on the car's Wi-Fi; null if not found. */
        String controllerBase();
        InputStream asset(String name) throws IOException;
        String lastError();
        /** 2.12.0: a newer RallyDash Camera is on the controller ({version}), or none any more (null): say so on the phone. */
        default void offerUpdate(Map<String, Object> update) {}
        /** 2.12.0: the control page's Install: fetch it and open Android's installer on the phone; null, or why not. */
        default String installUpdate() { return "Install it on the camera phone itself"; }
        /** 2.18.0: the Wi-Fi this phone is on: {on, name (absent when Android won't say), metered}. */
        default Map<String, Object> wifi() { return new LinkedHashMap<>(); }
        /** 2.18.0: a connection made on the Wi-Fi itself, never on mobile data. */
        default HttpURLConnection openOnWifi(URL url) throws IOException { return (HttpURLConnection) url.openConnection(); }
        /** 2.18.0: ask Android for what it wants before it names the Wi-Fi (Location); what to tell the user. */
        default String askWifiName() { return "Do this on the camera phone itself"; }
    }

    /** The camera's settings, kept in camera.json. */
    public static final class Settings {
        public String url = "";
        public String source = "usb";             // usb, back, front
        public int width = 1280, height = 720, fps = 30;
        public int kbps = 1500, minKbps = 300;
        public boolean adaptive = true;
        public int keyframeS = 1;
        public String mode = "always";            // always, stage, manual
        public int stageTailS = 30;
        public boolean backoff = true;
        public boolean record = false;            // before 2.9.2; read once into does
        /** 2.9.2: as the controller says (its Settings › Live video), or stream, record (to this phone) or both. */
        public String does = "controller";
        /** 2.10.0: which of the car's two cameras this is (each has its own stream). */
        public int slot = 1;
        public int segmentMin = 5;
        public int keepFreeMb = 2000;
        public boolean overlay = true;
        public List<String> items = new ArrayList<>(DEFAULT_ITEMS);
        public String pos = "bottom";             // bottom, top
        public String size = "m";                 // s, m, l
        public String label = "";
        public String controller = "";            // address typed in; empty = found on the Wi-Fi
        /** 2.18.0: the Wi-Fi network recordings are uploaded on, by name; empty: they aren't. */
        public String uploadWifi = "";
        public boolean webAccess = false;         // browsers on the Wi-Fi may pair with this page (they still need allowing here)

        public Map<String, Object> toMap(boolean forPage) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("url", forPage ? hidePassword(url) : url);
            m.put("source", source); m.put("res", width + "x" + height); m.put("fps", fps);
            m.put("kbps", kbps); m.put("min_kbps", minKbps); m.put("adaptive", adaptive); m.put("keyframe_s", keyframeS);
            m.put("mode", mode); m.put("stage_tail_s", stageTailS); m.put("backoff", backoff);
            m.put("does", does); m.put("slot", slot); m.put("segment_min", segmentMin); m.put("keep_free_mb", keepFreeMb);
            m.put("overlay", overlay); m.put("items", new ArrayList<>(items)); m.put("pos", pos); m.put("size", size);
            m.put("label", label); m.put("controller", controller); m.put("web_access", webAccess);
            m.put("upload_wifi", uploadWifi);
            return m;
        }

        public Settings copy() {
            Settings s = new Settings();
            s.apply(toMap(false));
            return s;
        }

        /** Takes the keys given (as the page sends them); throws with a message for the page on a bad value. */
        @SuppressWarnings("unchecked")
        public void apply(Map<String, Object> m) {
            for (Map.Entry<String, Object> e : m.entrySet()) {
                Object v = e.getValue();
                switch (e.getKey()) {
                    case "url": {
                        String u = String.valueOf(v).trim();
                        if (u.contains(HIDDEN)) break;             // the page showed it hidden and it wasn't changed
                        if (!u.isEmpty() && !u.matches("(?i)(rtsp|rtsps|srt|rtmp|rtmps)://.+"))
                            throw new IllegalArgumentException("The server address must start rtsp://, srt:// or rtmp://");
                        url = u;
                        break;
                    }
                    case "source": source = oneOf(v, "source", "usb", "back", "front"); break;
                    case "res": {
                        String r = oneOf(v, "resolution", "640x360", "854x480", "1280x720", "1920x1080");
                        width = Integer.parseInt(r.substring(0, r.indexOf('x')));
                        height = Integer.parseInt(r.substring(r.indexOf('x') + 1));
                        break;
                    }
                    case "fps": fps = num(v, "fps", 10, 60); break;
                    case "kbps": kbps = num(v, "bitrate", 200, 8000); break;
                    case "min_kbps": minKbps = num(v, "lowest bitrate", 100, 4000); break;
                    case "adaptive": adaptive = bool(v); break;
                    case "keyframe_s": keyframeS = num(v, "keyframe interval", 1, 10); break;
                    case "mode": mode = oneOf(v, "mode", "always", "stage", "manual"); break;
                    case "stage_tail_s": stageTailS = num(v, "time after the finish", 0, 600); break;
                    case "backoff": backoff = bool(v); break;
                    case "record": record = bool(v); break;
                    case "slot": slot = num(v, "camera", 1, 2); break;
                    case "does": does = oneOf(v, "what it does", "controller", "stream", "record", "both", "off"); break;
                    case "segment_min": segmentMin = num(v, "file length", 1, 60); break;
                    case "keep_free_mb": keepFreeMb = num(v, "space to keep free", 200, 100000); break;
                    case "overlay": overlay = bool(v); break;
                    case "items": {
                        if (!(v instanceof List)) throw new IllegalArgumentException("items: not a list");
                        List<String> n = new ArrayList<>();
                        for (Object o : (List<Object>) v) {
                            if (!ITEMS.containsKey(String.valueOf(o))) throw new IllegalArgumentException("unknown overlay item " + o);
                            if (!n.contains(String.valueOf(o))) n.add(String.valueOf(o));
                        }
                        items = n;
                        break;
                    }
                    case "pos": pos = oneOf(v, "position", "bottom", "top"); break;
                    case "size": size = oneOf(v, "size", "s", "m", "l"); break;
                    case "label": label = text(v, 40); break;
                    case "controller": controller = String.valueOf(v).trim().replaceFirst("^https?://", "").replaceFirst("/.*$", ""); break;
                    case "web_access": webAccess = bool(v); break;
                    case "upload_wifi": uploadWifi = text(v, 64); break;
                    default: break;
                }
            }
            if (minKbps > kbps) minKbps = kbps;
        }
    }

    /** The overlay's items, in the order the control page lists them. */
    public static final Map<String, String> ITEMS = new LinkedHashMap<>();
    static {
        ITEMS.put("speed", "Speed");
        ITEMS.put("rpm", "Rev bar and shift light");
        ITEMS.put("gear", "Gear");
        ITEMS.put("stage", "Stage name and stage time");
        ITEMS.put("togo", "Distance to the finish (or the intermediate)");
        ITEMS.put("g", "g-meter (braking and cornering)");
        ITEMS.put("label", "Car number or crew names");
        ITEMS.put("clock", "Time of day");
    }
    static final List<String> DEFAULT_ITEMS = Arrays.asList("speed", "rpm", "stage", "togo", "g", "label", "clock");
    static final String HIDDEN = "••••";

    /** rtsp://user:secret@host/... → rtsp://user:••••@host/... (the page never gets the password back). */
    public static String hidePassword(String u) {
        return u == null ? "" : u.replaceFirst("^([a-zA-Z]+://[^:/@]+):[^@/]+@", "$1:" + HIDDEN + "@")
                .replaceFirst("(streamid=publish:[^:&]+:[^:&]+:)[^&]+", "$1" + HIDDEN);
    }

    // ------------------------------------------------------------------ state
    private final Platform pf;
    private final File settingsFile;
    private volatile Settings s;
    private Settings opened;                       // the settings the camera was opened with
    private boolean isOpen, streaming, recording, paused;
    private String state = "off", message = "";
    private double retryAt = 0, retryWait = 0, openRetryAt = 0;
    private int failures;
    private long kbpsNow;
    private double fpsNow;
    private volatile File recFile;
    private final CamUploader uploader;
    private final RecSwitch recSwitch;             // for this phone's own choice (does); the controller has its own
    private double recStart;
    private int capBps = -1;
    private volatile Map<String, Object> feed;
    private double feedT = -1;
    private String feedFrom;
    private String lastStageState;
    private double stageEndT = -1;
    private Map<String, Object> overlaySent;
    private String controllerMsg = "Looking for the controller";
    private final List<String> events = new ArrayList<>();

    private Http http;
    private Thread ticker, linker;
    private volatile boolean running;

    public CamEngine(Platform pf) {
        this.pf = pf;
        this.settingsFile = new File(pf.filesDir(), "camera.json");
        this.s = load();
        this.recSwitch = new RecSwitch(new File(pf.filesDir(), "rec-on.json"));
        if (RecSwitch.records(s.does) && recSwitch.stale()) {
            change(Json.obj("does", RecSwitch.without(s.does)));
            event("recording is off: switch it on when you want it");
        }
        this.uploader = new CamUploader(pf, () -> s, () -> recFile, this::event);
        this.keyFile = new File(pf.filesDir(), "controller-key.json");
        this.browsers = new Pairing(new File(pf.filesDir(), "pairing.json"));
        try {
            if (keyFile.isFile()) {
                Map<String, Object> k = Json.parseObject(Files.read(keyFile));
                ctlKey = Json.str(k, "key", null);
                ctlKeyFor = Json.str(k, "controller", null);
                ctlPin = Json.str(k, "pin", null);
            }
        } catch (IOException | RuntimeException e) {
            Log.w("camera: controller key not read: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ pairing
    /* With the controller: this camera asks to pair (showing a code on its page), someone allows it on the
       controller (its notification, or a paired tablet's settings), and the key is kept in controller-key.json.
       Browsers with this camera's own page: only when browser access is on, allowed on the camera's own screen. */
    private final File keyFile;
    private final Pairing browsers;
    private volatile String ctlKey, ctlKeyFor, ctlPin;
    private final Tls.Seen seenPin = new Tls.Seen();
    private volatile Map<String, Object> pairAsk;       // {id, code} while waiting for the controller to allow it
    private volatile String pairAskAt;

    private void saveKey(String key, String controller, String pin) {
        ctlKey = key;
        ctlKeyFor = controller;
        ctlPin = pin;
        if (key == null) uploader.unpaired();
        try {
            if (key == null) keyFile.delete();
            else Files.writeAtomic(keyFile, Json.write(Json.obj("key", key, "controller", controller, "pin", pin)));
        } catch (IOException e) {
            Log.w("camera: cannot save the controller key: " + e.getMessage());
        }
    }

    /** Forget the controller's key and ask to pair again (from the control page). */
    public synchronized String repair() {
        saveKey(null, null, null);
        pairAsk = null;
        return "Asking the controller to pair again";
    }

    /** Not paired (or the controller forgot us): ask, and keep checking until it is allowed or refused. */
    @SuppressWarnings("unchecked")
    private void pairWithController(String base) throws IOException {
        String host = base.replaceFirst("^https?://", "");
        if (pairAsk == null || !base.equals(pairAskAt)) {
            // the first contact: any key is accepted and noted (it is remembered once the controller allows us)
            Map<String, Object> r = postJson(base + "/api/pair/request", Json.obj("name", s.label.isEmpty() ? "Camera phone" : s.label + " camera"), 3000, null, null, seenPin);
            if (!Boolean.TRUE.equals(r.get("ok"))) throw new IOException(Json.str(r, "message", "refused"));
            pairAsk = (Map<String, Object>) r.get("request");
            pairAskAt = base;
        }
        Map<String, Object> st = getJson(base + "/api/pair/status?id=" + pairAsk.get("id"), 3000, seenPin.pin);
        String state = Json.str(st, "state", "");
        if (state.equals("approved")) {
            saveKey(Json.str(st, "token", null), host, seenPin.pin);
            pairAsk = null;
            controllerMsg = "Paired with the controller at " + host;
            Log.i("camera: paired with the controller at " + host);
        } else if (state.equals("waiting")) {
            controllerMsg = "Waiting to be allowed on the controller: code " + pairAsk.get("code");
        } else {
            controllerMsg = state.equals("denied") ? "The controller refused to pair: asking again" : "The pairing request ran out of time: asking again";
            pairAsk = null;
        }
    }

    private Settings load() {
        Settings x = new Settings();
        try {
            if (settingsFile.isFile()) {
                Map<String, Object> m = Json.parseObject(Files.read(settingsFile));
                x.apply(m);
                // before 2.9.2 it recorded from the start: now it does what the controller says (streams, by default)
                if (!m.containsKey("does")) x.does = "controller";
            }
        } catch (IOException | RuntimeException e) {
            Log.w("camera: settings not read: " + e.getMessage());
        }
        return x;
    }

    public Settings settings() { return s; }

    public CamUploader uploads() { return uploader; }

    // ------------------------------------------------------------------ running
    public void start() throws IOException {
        running = true;
        http = new Http("camera-http", PORT, this::handle);
        try {
            http.tls(Tls.load(new File(pf.filesDir(), "tls.p12"), "Camera").context());
        } catch (IOException e) {
            Log.e("camera: https not available (" + e.getMessage() + ")");
        }
        http.bindAndStart();
        ticker = new Thread(() -> {
            while (running) {
                try {
                    tick(Mono.now());
                } catch (RuntimeException e) {
                    Log.w("camera: " + e);
                }
                sleep(500);
            }
        }, "camera-tick");
        ticker.setDaemon(true);
        ticker.start();
        linker = new Thread(this::linkLoop, "camera-link");
        linker.setDaemon(true);
        linker.start();
        uploader.start();
    }

    public void stop() {
        running = false;
        uploader.stop();
        if (http != null) http.shutdown();
        synchronized (this) {
            if (streaming) pf.stopStream();
            if (recording) pf.stopRecord();
            if (isOpen) pf.close();
            streaming = recording = isOpen = false;
            state = "off";
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Should the camera be on now? */
    synchronized boolean wanted(double now) {
        if (paused) return false;
        switch (s.mode) {
            case "manual": return manualOn;
            case "stage": return stageWanted(now);
            default: return true;
        }
    }

    private boolean manualOn;
    private double lastNow;

    @SuppressWarnings("unchecked")
    private boolean stageWanted(double now) {
        Map<String, Object> f = feed;
        if (f == null || now - feedT > 10) return streaming || recording;      // no news: carry on as we were
        Object st = f.get("stage") instanceof Map ? ((Map<String, Object>) f.get("stage")).get("state") : null;
        String ss = st == null ? "idle" : String.valueOf(st);
        boolean on = ss.equals("armed") || ss.equals("armed_move") || ss.equals("running");
        if (!on && lastStageState != null && (lastStageState.equals("running") || lastStageState.equals("armed_move")
                || lastStageState.equals("armed"))) stageEndT = now;
        lastStageState = ss;
        return on || (stageEndT >= 0 && now - stageEndT < s.stageTailS);
    }

    /** Twice a second: camera on or off, stream (re)connecting, recording files, bitrate, overlay. */
    public synchronized void tick(double now) {
        lastNow = now;
        boolean want = wanted(now);
        if (!want) {
            if (streaming) { pf.stopStream(); streaming = false; }
            if (recording) { pf.stopRecord(); recording = false; recFile = null; }
            if (isOpen) { pf.close(); isOpen = false; }
            state = "off";
            message = paused || (s.mode.equals("manual") && !manualOn) ? "Stopped"
                    : s.mode.equals("stage") ? "Waiting for the stage" : "Off";
            failures = 0;
            retryWait = 0;
            return;
        }
        // reopen when a setting the camera or encoder was set up with has changed
        if (isOpen && opened != null && needsReopen(opened, s)) {
            if (streaming) { pf.stopStream(); streaming = false; }
            if (recording) { pf.stopRecord(); recording = false; recFile = null; }
            pf.close();
            isOpen = false;
        }
        if (!isOpen) {
            if (now < openRetryAt) return;
            if (pf.open(s)) {
                isOpen = true;
                opened = s.copy();
                capBps = -1;
                overlaySent = null;
                event("camera opened (" + s.source + ", " + s.width + "x" + s.height + ")");
            } else {
                state = "error";
                message = "Camera: " + (pf.lastError() == null ? "can't open it" : pf.lastError());
                openRetryAt = now + 5;
                return;
            }
        }
        if (RecSwitch.records(s.does)) recSwitch.alive();
        // stream: to the address set on this phone, or else the one the controller gives (2.9.0: RallyDash's address for
        // this car, or one set on the controller)
        String does = doing();
        boolean wantStream = does.equals("stream") || does.equals("both"), wantRec = does.equals("record") || does.equals("both");
        String target = wantStream ? streamTarget(s) : "";
        if (streaming && !target.equals(streamingTo)) { pf.stopStream(); streaming = false; retryAt = now; }   // the address changed
        if (!wantStream) {
            if (streaming) { pf.stopStream(); streaming = false; }
            state = wantRec ? "recording" : "off";
            message = notSubscribed ? controllerMsg : wantRec ? "Recording to this phone (set to record, not stream)"
                    : "Switched off from the car (neither streaming nor recording)";
        } else if (target.isEmpty()) {
            if (streaming) { pf.stopStream(); streaming = false; }
            state = wantRec && !notSubscribed ? "recording" : "ready";
            message = "No live video address (the car hasn't got the Camera service, or set one on the controller)"
                    + (wantRec ? ": recording only" : ": not streaming");
        } else if (!streaming && now >= retryAt) {
            pf.startStream(target);
            streaming = true;
            streamingTo = target;
            state = "connecting";
            message = "Connecting to the video server";
        }
        // record, a new file every segment_min minutes, oldest files deleted to keep space free
        boolean rec = wantRec && !notSubscribed;           // not without the car's camera subscription
        if (rec && !recording) startRecordFile(now);
        else if (!rec && recording) { pf.stopRecord(); recording = false; recFile = null; }
        else if (recording && now - recStart >= s.segmentMin * 60.0) {
            pf.stopRecord();
            recording = false;
            startRecordFile(now);
        }
        // bitrate: the most allowed, held at the lowest while the controller has messages waiting for the signal
        int want_bps = (backingOff(now) ? s.minKbps : s.kbps) * 1000;
        if (want_bps != capBps) {
            pf.setMaxBitrate(want_bps);
            if (capBps > 0 && want_bps < capBps) event("bitrate held at " + s.minKbps + " kbps: messages waiting to send");
            capBps = want_bps;
        }
        updateOverlay(now);
    }

    static boolean needsReopen(Settings a, Settings b) {
        return !a.source.equals(b.source) || a.width != b.width || a.height != b.height || a.fps != b.fps
                || a.keyframeS != b.keyframeS || !a.url.equals(b.url);
    }

    boolean backingOff(double now) {
        Map<String, Object> f = feed;
        return s.backoff && f != null && now - feedT < 5 && f.get("queue") instanceof Number && ((Number) f.get("queue")).intValue() > 0;
    }

    private void startRecordFile(double now) {
        File dir = pf.recordDir();
        if (dir == null) return;
        dir.mkdirs();
        keepFree(dir);
        String name = "cam-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".mp4";
        File f = new File(dir, name);
        for (int i = 2; f.exists(); i++) f = new File(dir, name.replace(".mp4", "-" + i + ".mp4"));
        pf.startRecord(f);
        recFile = f;
        recording = true;
        recStart = now;
        uploader.started(f, s.slot);
    }

    /**
     * Deletes recordings until keep_free_mb is free, keeping the newest two whatever: first those already uploaded
     * (2.18.0), the oldest first, and only then the oldest of the rest.
     */
    public void keepFree(File dir) {
        File[] fs = dir.listFiles((d, n) -> n.endsWith(".mp4"));
        if (fs == null) return;
        Arrays.sort(fs, (a, b) -> a.getName().compareTo(b.getName()));
        long need = s.keepFreeMb * 1024L * 1024L;
        for (boolean sent : new boolean[]{true, false}) {
            for (int i = 0; i < fs.length - 2 && dir.getUsableSpace() < need; i++) {
                if (uploader.sent(fs[i].getName()) == sent && fs[i].delete())
                    event("deleted " + fs[i].getName() + " to keep space free" + (sent ? " (it's uploaded)" : ", not uploaded"));
            }
        }
    }

    private static String host(String url) {
        String h = url.replaceFirst("^[a-zA-Z]+://", "").replaceFirst("^[^@/]*@", "");
        int i = h.indexOf('/');
        h = i < 0 ? h : h.substring(0, i);
        i = h.indexOf('?');
        return i < 0 ? h : h.substring(0, i);
    }

    // ------------------------------------------------------------------ from the platform
    /** The stream connected. */
    public synchronized void connected() {
        if (!streaming) return;
        state = "live";
        message = "Streaming to " + host(streamingTo);
        failures = 0;
        retryWait = 0;
        event("streaming");
    }

    /** The stream failed or dropped: try again after 2, 4, 8, 16, then every 30 s. */
    public synchronized void failed(String reason, boolean auth) {
        if (!streaming) return;
        pf.stopStream();
        streaming = false;
        failures++;
        retryWait = auth ? 30 : Math.min(30, retryWait == 0 ? 2 : retryWait * 2);
        retryAt = lastNow + retryWait;
        state = "retrying";
        message = (auth ? "The server refused the user name or password" : "Lost the connection: " + reason)
                + ". Trying again in " + Math.round(retryWait) + " s";
        event(message);
    }

    /** For the tests: when the next try is due. */
    public synchronized double retryAt() { return retryAt; }

    public synchronized void stats(long kbps, double fps) {
        kbpsNow = kbps;
        fpsNow = fps;
    }

    public synchronized void recordError(String why) {
        recording = false;
        recFile = null;
        event("recording stopped: " + why);
    }

    private synchronized void event(String m) {
        Log.i("camera: " + m);
        String t = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date());
        events.add(t + "  " + m);
        while (events.size() > 30) events.remove(0);
    }

    // ------------------------------------------------------------------ the controller
    // ------------------------------------------------------------------ updates (2.12.0): from the controller, as Dash and Trip
    /** A newer RallyDash Camera on the controller: {version, name}, or null. */
    private volatile Map<String, Object> update;
    /** When next to ask the controller: soon after it's found, then every 15 minutes (a minute after a failure). */
    private double nextUpdateCheck = Mono.now() + 20;
    static final double UPDATE_EVERY_S = 15 * 60;

    /** Asks the controller's Apps page whether it has a newer RallyDash Camera than this one. */
    @SuppressWarnings("unchecked")
    public void checkUpdate(String base) {
        Map<String, Object> mine = null;
        try {
            Map<String, Object> m = getJson(base + "/api/apps", 3000, ctlPin);
            if (m.get("apps") instanceof List)
                for (Object o : (List<Object>) m.get("apps"))
                    if (o instanceof Map && "camera".equals(((Map<String, Object>) o).get("app"))) mine = (Map<String, Object>) o;
        } catch (IOException | RuntimeException e) {
            nextUpdateCheck = Mono.now() + 60;
            return;
        }
        nextUpdateCheck = Mono.now() + UPDATE_EVERY_S;
        Map<String, Object> u = null;
        if (mine != null && Boolean.TRUE.equals(mine.get("ready")) && AppStore.compare(Json.str(mine, "version", ""), VERSION) > 0)
            u = Json.obj("version", Json.str(mine, "version", ""), "name", Json.str(mine, "name", "RallyDash Camera"));
        Object was = update == null ? null : update.get("version");
        update = u;
        if (!java.util.Objects.equals(was, u == null ? null : u.get("version"))) {
            if (u != null) event("update " + u.get("version") + " is on the controller");
            pf.offerUpdate(u);
        }
    }

    /** The update this camera could install, or null. */
    public Map<String, Object> update() { return update; }

    /** Fetches the newer RallyDash Camera from the controller into dir; returns the file (for Android's installer). */
    public File downloadUpdate(File dir) throws IOException {
        String base = controllerBase();
        if (base == null) throw new IOException("The controller isn't found on the car's Wi-Fi");
        HttpURLConnection c = open(base + "/apps/camera.apk", ctlPin, null);
        c.setConnectTimeout(3000);
        c.setReadTimeout(20000);
        c.setRequestProperty("X-RallyDash-App", "camera");
        if (ctlKey != null) c.setRequestProperty("X-RallyDash-Pair", ctlKey);
        int rc = c.getResponseCode();
        if (rc != 200) throw new IOException(rc == 404 ? "The update isn't on the controller (yet)" : "The controller answered " + rc);
        dir.mkdirs();
        File f = new File(dir, "rallydash-camera.apk");
        try (InputStream in = c.getInputStream(); OutputStream o = new java.io.FileOutputStream(f)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
        }
        long want = c.getContentLengthLong();
        if (want > 0 && f.length() != want) throw new IOException("The update arrived incomplete: try again");
        return f;
    }

    /** Five times a second: tell the controller how we are, get the overlay's data back. */
    private void linkLoop() {
        while (running) {
            String base = controllerBase();
            if (base == null) {
                controllerMsg = "Looking for the controller on the car's Wi-Fi";
                sleep(1000);
                continue;
            }
            try {
                if (ctlKey == null) {
                    pairWithController(base);
                    sleep(1000);
                    continue;
                }
                Map<String, Object> f;
                try {
                    f = postJson(base + "/api/camera", brief(), 1500, ctlKey, ctlPin, null);
                } catch (NotPaired np) {
                    // the controller removed this camera (or is a different one): ask again
                    Log.w("camera: the controller at " + base + " doesn't know this camera: pairing again");
                    saveKey(null, null, null);
                    continue;
                }
                if (Boolean.FALSE.equals(f.get("ok")) && "not_subscribed".equals(f.get("error"))) {
                    // the car has no camera subscription: say so, and don't record until it has
                    if (!notSubscribed) Log.w("camera: " + Json.str(f, "message", "not subscribed"));
                    notSubscribed = true;
                    controllerMsg = Json.str(f, "message", "The camera isn't subscribed for this car");
                    sleep(30000);
                    continue;
                }
                if (notSubscribed) Log.i("camera: subscribed again");
                notSubscribed = false;
                setFeed(f, Mono.now(), base);
                controllerMsg = "Connected to the controller at " + base.replaceFirst("^https?://", "");
                if (Mono.now() >= nextUpdateCheck) checkUpdate(base);
                synchronized (this) {
                    if (isOpen) updateOverlay(Mono.now());          // five times a second, not just at the tick
                }
            } catch (javax.net.ssl.SSLException e) {
                // its key isn't the one we paired with: a different (or reset) controller, or someone in between
                String m = "The controller at " + base.replaceFirst("^https?://", "") + " has a different key from the one this camera paired with."
                        + " If the controller was reset or replaced, press Pair again";
                if (!m.equals(controllerMsg)) Log.w("camera: " + m);
                controllerMsg = m;
                sleep(2000);
            } catch (IOException | RuntimeException e) {
                controllerMsg = "Can't reach the controller at " + base.replaceFirst("^https?://", "") + ": " + e.getMessage();
                sleep(800);
            }
            sleep(200);
        }
    }

    private String controllerBase() {
        String c = s.controller;
        if (c != null && !c.isEmpty()) return "https://" + (c.contains(":") ? c : c + ":8080");
        return pf.controllerBase();
    }

    /** The controller answered 401: it doesn't know this camera's key. */
    static final class NotPaired extends IOException {
        NotPaired() { super("not paired"); }
    }

    /** POST as the camera app (with its key, once paired). Errors with a JSON body (a refusal) are returned, not thrown. */
    static Map<String, Object> postJson(String url, Map<String, Object> body, int timeoutMs, String key, String pin, Tls.Seen seen) throws IOException {
        HttpURLConnection c = open(url, pin, seen);
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("X-RallyDash-App", "camera");
        if (key != null) c.setRequestProperty("X-RallyDash-Pair", key);
        try (OutputStream out = c.getOutputStream()) {
            out.write(Json.write(body).getBytes(StandardCharsets.UTF_8));
        }
        return answer(c);
    }

    static Map<String, Object> getJson(String url, int timeoutMs, String pin) throws IOException {
        HttpURLConnection c = open(url, pin, null);
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestProperty("X-RallyDash-App", "camera");
        return answer(c);
    }

    /** https to the controller: only its key once paired (pin), any key before (noted in seen). */
    static HttpURLConnection open(String url, String pin, Tls.Seen seen) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        if (c instanceof javax.net.ssl.HttpsURLConnection) {
            javax.net.ssl.HttpsURLConnection h = (javax.net.ssl.HttpsURLConnection) c;
            h.setSSLSocketFactory(Tls.pinned(pin, seen));
            h.setHostnameVerifier(Tls.ANY_HOST);
        }
        return c;
    }

    private static Map<String, Object> answer(HttpURLConnection c) throws IOException {
        int code = c.getResponseCode();
        if (code == 401) throw new NotPaired();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        if (in == null) throw new IOException("HTTP " + code);
        try (InputStream x = in) {
            Map<String, Object> m = Json.parseObject(new String(Files.readAll(x), StandardCharsets.UTF_8));
            if (code != 200 && !m.containsKey("ok")) throw new IOException("HTTP " + code);
            return m;
        }
    }

    /** What it does now: its own setting, or else the controller's (stream when there's no word from it). */
    String doing() {
        if (!s.does.equals("controller")) return s.does;
        Map<String, Object> f = feed;
        String d = f == null ? "" : Json.str(f, "camera_does", "");
        return d.equals("record") || d.equals("both") || d.equals("off") ? d : "stream";
    }

    /** The address the stream goes to: this phone's own setting, or else the controller's (empty: none). */
    String streamTarget(Settings s) {
        if (!s.url.isEmpty()) return s.url;
        Map<String, Object> f = feed;
        String u = f == null ? "" : Json.str(f, "video_url", "");
        return u.matches("(?i)(rtsp|rtsps|srt|rtmp|rtmps)://.+") ? u : "";
    }
    private String streamingTo = "";

    public synchronized void setFeed(Map<String, Object> f, double now, String from) {
        feed = f;
        feedT = now;
        feedFrom = from;
        uploader.heard(f);
    }

    /** What the controller is told (and shows on its status page, and sends to AWS). */
    public synchronized Map<String, Object> brief() {
        // 2.21.0: this phone's battery, for the Dash and Trip screens. This goes five times a second: read it now and then
        if (deviceT < 0 || Mono.now() - deviceT > 10) {
            device = pf.device();
            deviceT = Mono.now();
        }
        return Json.obj("state", state, "message", message, "kbps", state.equals("live") ? kbpsNow : null,
                "rec", recording, "port", PORT, "version", VERSION, "slot", s.slot,
                "battery", device == null ? null : device.get("battery"), "charging", device == null ? null : device.get("charging"));
    }
    private Map<String, Object> device;
    private double deviceT = -1;

    // ------------------------------------------------------------------ the overlay
    private void updateOverlay(double now) {
        Map<String, Object> o = s.overlay ? overlay(now) : null;
        Map<String, Object> cmp = o == null ? null : new LinkedHashMap<>(o);
        if (cmp != null) cmp.remove("ms");
        if (cmp == null ? overlaySent != null : !cmp.equals(overlaySent)) {
            pf.setOverlay(o);
            overlaySent = cmp;
        }
    }

    /** What the overlay shows now, ready to draw (texts already formatted). */
    @SuppressWarnings("unchecked")
    synchronized Map<String, Object> overlay(double now) {
        Map<String, Object> f = feed != null && now - feedT < 3 ? feed : null;
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("pos", s.pos);
        o.put("size", s.size);
        o.put("items", new ArrayList<>(s.items));
        o.put("offline", f == null);
        String label = !s.label.isEmpty() ? s.label : f != null && f.get("vehicle") != null ? String.valueOf(f.get("vehicle")) : "";
        if (s.items.contains("label") && !label.isEmpty()) o.put("label", label);
        if (s.items.contains("clock")) {
            o.put("clock", f != null && f.get("local") != null ? String.valueOf(f.get("local"))
                    : new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date()));
        }
        if (f == null) return o;
        if (s.items.contains("speed") && f.get("speed") instanceof Number) {
            o.put("speed", String.valueOf(((Number) f.get("speed")).intValue()));
            o.put("speed_unit", String.valueOf(f.get("speed_unit")));
        }
        if (s.items.contains("rpm") && f.get("rpm") instanceof Number) {
            double rpm = ((Number) f.get("rpm")).doubleValue();
            double scale = num(f.get("rev_scale"), 8000), shift = num(f.get("shift_rpm"), 7000), start = num(f.get("shift_start"), 5500);
            o.put("rpm", (int) Math.round(rpm));
            o.put("rpm_frac", Math.max(0, Math.min(1, Math.round(rpm / scale * 100) / 100.0)));
            o.put("rpm_warn", Math.max(0, Math.min(1, Math.round(start / scale * 100) / 100.0)));
            o.put("shift", rpm >= shift);
        }
        if (s.items.contains("gear") && f.get("gear") instanceof Number && ((Number) f.get("gear")).intValue() > 0) {
            o.put("gear", String.valueOf(((Number) f.get("gear")).intValue()));
        }
        Map<String, Object> st = f.get("stage") instanceof Map ? (Map<String, Object>) f.get("stage") : null;
        String ss = st == null ? "idle" : String.valueOf(st.get("state"));
        boolean miles = "miles".equals(f.get("dist_unit")) || "mi".equals(f.get("dist_unit"));
        if (s.items.contains("stage") && st != null && !ss.equals("idle")) {
            Object name = st.get("name");
            o.put("stage_name", name == null ? (st.get("len_m") instanceof Number ? "Stage " + dist(((Number) st.get("len_m")).doubleValue(), miles) : "Stage") : String.valueOf(name));
            if (st.get("elapsed_s") instanceof Number) o.put("stage_time", clockTime(((Number) st.get("elapsed_s")).doubleValue()));
            else if (st.get("to_go_s") instanceof Number) o.put("stage_time", "−" + clockTime(Math.max(0, ((Number) st.get("to_go_s")).doubleValue())));
            o.put("stage_state", ss);
        }
        if (s.items.contains("togo")) {
            if (ss.equals("running") && st.get("togo_m") instanceof Number) {
                o.put("togo", dist(Math.max(0, ((Number) st.get("togo_m")).doubleValue()), miles));
                o.put("togo_label", "TO FINISH");
            } else if (f.get("inter_m") instanceof Number) {
                o.put("togo", dist(((Number) f.get("inter_m")).doubleValue(), miles));
                o.put("togo_label", "INTER");
            }
        }
        if (s.items.contains("g") && f.get("g") instanceof Map) {
            Map<String, Object> g = (Map<String, Object>) f.get("g");
            o.put("g_long", num(g.get("long_g"), 0));
            o.put("g_lat", num(g.get("lat_g"), 0));
        }
        return o;
    }

    static double num(Object v, double dflt) {
        return v instanceof Number ? ((Number) v).doubleValue() : dflt;
    }

    /** 12.345 (km or miles, three decimals under 100, as the trip meter shows them). */
    public static String dist(double m, boolean miles) {
        double d = miles ? m / 1609.344 : m / 1000;
        return String.format(Locale.ROOT, d < 100 ? "%.2f" : "%.1f", d) + (miles ? " mi" : " km");
    }

    /** 3:04.5, or 1:03:04 over an hour. */
    public static String clockTime(double sec) {
        long t = Math.round(sec * 10);
        long h = t / 36000, m = (t / 600) % 60, ss = (t / 10) % 60, d = t % 10;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, ss) : String.format(Locale.ROOT, "%d:%02d.%d", m, ss, d);
    }

    // ------------------------------------------------------------------ the control page
    public synchronized Map<String, Object> status() {
        double now = Mono.now();
        File dir = pf.recordDir();
        File[] fs = dir == null ? null : dir.listFiles((d, n) -> n.endsWith(".mp4"));
        long bytes = 0;
        if (fs != null) for (File f : fs) bytes += f.length();
        Map<String, Object> ctl = Json.obj("ok", feed != null && now - feedT < 3, "message", controllerMsg,
                "paired", ctlKey != null, "paired_with", ctlKeyFor, "pair_code", pairAsk == null ? null : pairAsk.get("code"),
                "address", feedFrom == null ? null : feedFrom.replaceFirst("^https?://", ""),
                "queue", feed == null ? null : feed.get("queue"), "backing_off", backingOff(now));
        return Json.obj("version", VERSION, "update", update, "state", state, "message", message, "streaming", streaming,
                "kbps", state.equals("live") ? kbpsNow : null, "fps", state.equals("live") || recording ? Math.round(fpsNow) : null,
                "cap_kbps", capBps > 0 ? capBps / 1000 : null, "paused", paused, "manual_on", manualOn,
                "rec", Json.obj("on", recording, "file", recFile == null ? null : recFile.getName(),
                        "files", fs == null ? 0 : fs.length, "mb", bytes / (1024 * 1024),
                        "free_mb", dir == null ? null : dir.getUsableSpace() / (1024 * 1024)),
                "doing", doing(), "controller", ctl, "device", pf.device(), "settings", s.toMap(true), "sources", pf.sources(),
                "items", ITEMS, "overlay", s.overlay ? overlay(now) : null, "events", new ArrayList<>(events), "upload", uploader.status());
    }

    /** start, stop (whatever the mode: stays stopped until start), record_on, record_off. */
    public synchronized String command(String cmd) {
        switch (cmd) {
            case "start":
                paused = false;
                manualOn = true;
                retryAt = 0;
                openRetryAt = 0;
                return s.mode.equals("stage") ? "On: it streams while a stage is armed or running" : "Starting";
            case "stop":
                paused = true;
                manualOn = false;
                return "Stopped: press Start to go again";
            case "repair": return repair();
            case "record_on": return change(Json.obj("does", doing().equals("record") ? "record" : "both"));
            case "record_off": return change(Json.obj("does", "stream"));
            case "upload_now": return uploader.now();
            case "upload_here": {
                String w = Json.str(pf.wifi(), "name", "");
                if (w.isEmpty()) return pf.askWifiName();
                change(Json.obj("upload_wifi", w));
                return "Recordings are uploaded on " + w;
            }
            case "upload_off": change(Json.obj("upload_wifi", "")); return "Recordings stay on this phone";
            default: throw new IllegalArgumentException("unknown command " + cmd);
        }
    }

    public synchronized String change(Map<String, Object> m) {
        Settings n = s.copy();
        n.apply(m);
        if (RecSwitch.records(n.does) && !RecSwitch.records(s.does)) recSwitch.pressed();
        try {
            Files.writeAtomic(settingsFile, Json.write(n.toMap(false)));
        } catch (IOException e) {
            throw new IllegalArgumentException("Couldn't save the settings: " + e.getMessage());
        }
        boolean reopen = needsReopen(s, n);
        s = n;
        if (reopen) { retryAt = 0; openRetryAt = 0; }
        return reopen && isOpen ? "Saved: the camera restarts with the new settings" : "Saved";
    }

    void handle(Http.Request req, Http.Response res) throws IOException {
        String p = req.path;
        // this phone's own screen always; other devices only with browser access on, and once paired
        if (p.equals("/pair") || p.equals("/pair.html")) { asset(res, "pair.html", "text/html; charset=utf-8"); return; }
        if (p.startsWith("/fonts/") && !p.contains("..")) { asset(res, p.substring(1), "font/woff2"); return; }
        if (p.startsWith("/api/pair/")) { pairOpen(req, res); return; }
        Pairing.Device who = whoIs(req);
        if (who == null) {
            if (req.method.equals("GET") && !p.startsWith("/api/") && !p.startsWith("/rec/")) {
                res.send(302, "text/plain; charset=utf-8", "Pair first".getBytes(StandardCharsets.UTF_8),
                        java.util.Collections.singletonMap("Location", "/pair?next=" + java.net.URLEncoder.encode(p, "UTF-8")));
            } else {
                res.json(401, Json.obj("ok", false, "error", "not_paired", "message", "This device isn't paired with the camera"));
            }
            return;
        }
        if (p.startsWith("/api/pairing/")) { pairManage(req, res, who); return; }
        try {
            if (req.method.equals("GET")) {
                switch (p) {
                    case "/": case "/index.html": asset(res, "camera.html", "text/html; charset=utf-8"); return;
                    case "/api/state": res.json(200, status()); return;
                    case "/api/snapshot.jpg": {
                        byte[] j = pf.snapshot();
                        if (j == null) res.text(404, "text/plain", "no picture yet");
                        else res.send(200, "image/jpeg", j, java.util.Collections.singletonMap("Cache-Control", "no-store"));
                        return;
                    }
                    case "/api/recordings": res.json(200, recordings()); return;
                    default:
                        if (p.startsWith("/fonts/") && !p.contains("..")) { asset(res, p.substring(1), "font/woff2"); return; }
                        if (p.startsWith("/rec/") && !p.contains("..") && !p.substring(5).contains("/")) {
                            File f = new File(pf.recordDir(), p.substring(5));
                            if (f.isFile() && f.getName().endsWith(".mp4")) { res.file(f, "video/mp4", f.getName()); return; }
                        }
                        res.text(404, "text/plain", "not found");
                        return;
                }
            }
            Map<String, Object> body = req.body.length == 0 ? new LinkedHashMap<>() : Json.parseObject(req.text());
            switch (p) {
                case "/api/settings": res.json(200, Json.obj("ok", true, "message", change(body))); return;
                case "/api/cmd": res.json(200, Json.obj("ok", true, "message", command(Json.str(body, "cmd", "")))); return;
                case "/api/update": {
                    // 2.12.0: the Install button: fetched from the controller, then Android's installer on the phone
                    if (update == null) { res.json(200, Json.obj("ok", false, "message", "No update on the controller")); return; }
                    String why = pf.installUpdate();
                    res.json(200, Json.obj("ok", why == null, "message", why == null ? "Fetching it: Android asks on the phone to install it" : why));
                    return;
                }
                default: res.text(404, "text/plain", "not found");
            }
        } catch (IllegalArgumentException e) {
            res.json(400, Json.obj("ok", false, "message", e.getMessage()));
        }
    }

    Pairing.Device whoIs(Http.Request req) {
        if (req.local()) return Pairing.LOCAL;
        if (!s.webAccess) return null;
        return browsers.check(Pairing.token(req), req.remote == null ? null : req.remote.getHostAddress());
    }

    private void pairOpen(Http.Request req, Http.Response res) throws IOException {
        String p = req.path;
        String ip = req.remote == null ? null : req.remote.getHostAddress();
        try {
            if (p.equals("/api/pair/hello")) {
                Pairing.Device d = whoIs(req);
                res.json(200, Json.obj("app", "RallyDash Camera", "role", "camera", "version", VERSION, "paired", d != null, "as", "browser",
                        "web_access", s.webAccess, "browser_refused", d == null && !s.webAccess));
                return;
            }
            if (p.equals("/api/pair/request") && req.method.equals("POST")) {
                if (!s.webAccess) {
                    res.json(403, Json.obj("ok", false, "message", "Browser access is off on this camera"));
                    return;
                }
                Map<String, Object> b = req.body.length == 0 ? new LinkedHashMap<>() : Json.parseObject(req.text());
                res.json(200, Json.obj("ok", true, "request", browsers.request(Json.str(b, "name", ""), "browser", ip)));
                return;
            }
            if (p.equals("/api/pair/status")) {
                Map<String, Object> st = browsers.status(req.param("id"));
                if ("approved".equals(st.get("state"))) {
                    res.send(200, "application/json; charset=utf-8", Json.write(st).getBytes(StandardCharsets.UTF_8),
                            java.util.Collections.singletonMap("Set-Cookie", Pairing.cookie(String.valueOf(st.get("token")))));
                } else {
                    res.json(200, st);
                }
                return;
            }
            res.json(404, Json.obj("ok", false));
        } catch (IllegalArgumentException e) {
            res.json(400, Json.obj("ok", false, "message", e.getMessage()));
        }
    }

    /** Browsers paired with this page: listed for anyone allowed in, changed only on the camera phone itself. */
    private void pairManage(Http.Request req, Http.Response res, Pairing.Device who) throws IOException {
        String p = req.path;
        if (p.equals("/api/pairing/list")) {
            res.json(200, Json.obj("ok", true, "devices", browsers.devices(), "pending", browsers.pending(), "web_access", s.webAccess,
                    "local", who == Pairing.LOCAL));
            return;
        }
        if (who != Pairing.LOCAL) {
            res.json(403, Json.obj("ok", false, "message", "Pairing is changed on the camera phone itself"));
            return;
        }
        try {
            Map<String, Object> b = req.body.length == 0 ? new LinkedHashMap<>() : Json.parseObject(req.text());
            String id = Json.str(b, "id", ""), msg;
            switch (p) {
                case "/api/pairing/approve": msg = browsers.approve(id); break;
                case "/api/pairing/deny": msg = browsers.deny(id); break;
                case "/api/pairing/remove": msg = browsers.remove(id) ? "Removed" : "Not found"; break;
                default: res.json(404, Json.obj("ok", false)); return;
            }
            res.json(200, Json.obj("ok", true, "message", msg));
        } catch (IllegalArgumentException e) {
            res.json(400, Json.obj("ok", false, "message", e.getMessage()));
        }
    }

    private List<Map<String, Object>> recordings() {
        File dir = pf.recordDir();
        File[] fs = dir == null ? null : dir.listFiles((d, n) -> n.endsWith(".mp4"));
        List<Map<String, Object>> out = new ArrayList<>();
        if (fs == null) return out;
        Arrays.sort(fs, (a, b) -> b.getName().compareTo(a.getName()));
        for (File f : fs) out.add(Json.obj("name", f.getName(), "mb", Math.round(f.length() / 104857.6) / 10.0,
                "recording", f.equals(recFile), "upload", uploader.about(f.getName())));
        return out;
    }

    private void asset(Http.Response res, String name, String ctype) throws IOException {
        try (InputStream in = pf.asset(name)) {
            res.send(200, ctype, Files.readAll(in), null);
        } catch (IOException e) {
            res.text(404, "text/plain", "not found");
        }
    }

    // ------------------------------------------------------------------ small helpers
    static String oneOf(Object v, String what, String... ok) {
        String x = String.valueOf(v);
        for (String o : ok) if (o.equals(x)) return x;
        throw new IllegalArgumentException("Unknown " + what + ": " + x);
    }

    static int num(Object v, String what, int lo, int hi) {
        double d;
        try {
            d = v instanceof Number ? ((Number) v).doubleValue() : Double.parseDouble(String.valueOf(v));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("The " + what + " must be a number");
        }
        if (d < lo || d > hi) throw new IllegalArgumentException("The " + what + " must be from " + lo + " to " + hi);
        return (int) Math.round(d);
    }

    static boolean bool(Object v) {
        return v instanceof Boolean ? (Boolean) v : "true".equals(String.valueOf(v)) || "1".equals(String.valueOf(v));
    }

    static String text(Object v, int max) {
        String t = String.valueOf(v).replaceAll("[\\r\\n\\t]", " ").trim();
        return t.length() > max ? t.substring(0, max) : t;
    }
}
