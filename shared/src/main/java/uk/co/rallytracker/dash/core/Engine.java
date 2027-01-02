package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Everything the app does, apart from the Android parts: the engine link, logging, the tracker, the trip meter and
 * the two web servers (8080: the dashboard, the settings and status page, the logs; 8090: the trip meter).
 */
public final class Engine {
    public static final String VERSION = "2.29.0";
    /** Different at each start: the pages reload their settings when it changes (as pidash's run_id). */
    public final String runId = Long.toHexString(System.currentTimeMillis());

    private final Platform pf;
    private final File cfgFile;
    private volatile Config cfg;
    public final DashState st = new DashState();
    private final DataLogger logger;
    private final StageLog stageLog;
    private final Tracker tracker;
    /** Managing this controller from the account site, over the tracker's connection (2.8.0). */
    final Manage manage;
    private final Trip trip;
    /** Pacenotes from the recce (2.14.0, the Pacenotes service). */
    private final Recce recce;
    private final Motion motion;
    /** The gear, worked out from rpm and speed (2.26.0). */
    final Gears gears;
    private final Uploader uploader;
    private EngineLink link;
    private NmeaGps extGps;
    private SimDrive simDrive;
    private Beacon beacon;
    private Http dashHttp, tripHttp;
    private volatile Tls tls;

    /** This controller's key fingerprint (what the apps remember when they pair), or null without https. */
    public String tlsPin() { return tls == null ? null : tls.pin(); }
    private Thread ticker;
    private Health health;
    /** The history of the app's own troubles (2.26.1). */
    public Health health() { return health; }
    private volatile boolean stopping;
    private volatile Fix lastFix;
    private volatile String gpsState = "waiting", gpsMessage = "Waiting for GPS";
    private volatile Integer gpsSatsSeen;
    private final PinGuard pins = new PinGuard(), recoveries = new PinGuard(), setups = new PinGuard();

    /** While there is no admin PIN: a 6-digit code shown on the controller's screen, typed in on the laptop that sets it up. */
    private String setupCode;
    /**
     * 2.26.1: these have locks of their own, not the engine's, which a settings change holds while it changes everything else:
     * the screens and the tracking messages must never have to wait for that.
     */
    private final Object setupLock = new Object(), revLock = new Object(), batteryLock = new Object();

    /** The setup code, made the first time it's asked for; null once the admin PIN is set. */
    public String setupCode() {
        synchronized (setupLock) {
            if (!cfg.adminPin.isEmpty()) return setupCode = null;
            if (setupCode == null) setupCode = String.format(Locale.ROOT, "%06d", new java.security.SecureRandom().nextInt(1000000));
            return setupCode;
        }
    }
    final Layouts layouts;
    final Remote remote;
    final Pairing pairing;
    final Backup backup;
    final CarName carName;
    final AppStore apps;
    final Services services;

    public Engine(Platform pf) throws IOException {
        this.pf = pf;
        this.cfgFile = new File(pf.filesDir(), "settings.json");
        this.cfg = Config.load(cfgFile);
        st.theme = cfg.theme;
        this.logger = new DataLogger(cfg, pf.logDir());
        this.stageLog = new StageLog(pf.logDir());
        this.tracker = new Tracker(cfg, new File(pf.filesDir(), "queue"), new File(pf.filesDir(), "certs"), this::ecuHex);
        this.trip = new Trip(cfg, new File(pf.filesDir(), "trip.json"), null);
        this.recce = new Recce(new File(pf.filesDir(), "pacenotes.json"));
        this.motion = new Motion(cfg, pf.logDir(), logger::currentStamp, () -> {
            Fix f = lastFix;
            return f != null && Mono.now() - f.mono < 3 ? f.speedMs : null;
        }, cal -> {
            // not on the sensor thread: it holds the motion lock, and a settings change takes the engine's
            Thread t = new Thread(() -> {
                try {
                    changeSettings(Json.obj("motion_cal", cal));
                } catch (Exception e) {
                    Log.w("motion: cannot save the calibration: " + e.getMessage());
                }
            }, "motion-save");
            t.start();
        });
        this.gears = new Gears(cfg, () -> lastFix, change -> {
            // not on the engine link's thread: it holds the gears' lock, and a settings change takes the engine's
            Thread t = new Thread(() -> {
                try {
                    changeSettings(change);
                } catch (Exception e) {
                    Log.w("gears: cannot save the calibration: " + e.getMessage());
                }
            }, "gears-save");
            t.start();
        });
        st.gears = gears;
        tracker.setPeaks(motion::takePeaks);
        tracker.setEvents(() -> {
            // motion events and the trip meter's stage start and finish, in one evt list
            List<Map<String, String>> a = motion.events().take(), b = trip.takeEvents(), c = takeCrew();
            List<Map<String, String>> all = new ArrayList<>();
            for (List<Map<String, String>> x : Arrays.asList(a, b, c)) if (x != null) all.addAll(x);
            return all.isEmpty() ? null : all;
        });
        tracker.setDash(this::dashLayout);
        health = new Health(pf.logDir(), () -> String.valueOf(tracker.positionStatus(gpsFresh()).get("state")), this::dashSnapshot);
        motion.events().setEngine(this::engineState);
        logger.setOnEnd(why -> {
            // the run ended by itself once parked: say so, so the silence is known to be deliberate
            // On its own thread (2.26.1): the message needs the motion sensors' peaks, and the logger is held here. Each waited
            // for the other, and GPS, tracking and the screens stopped until the app was closed.
            if (why.startsWith("engine stopped and parked")) new Thread(() -> sessionEnd("parked"), "run-ended").start();
        });
        // an OBD-II or CAN car's readings go to AWS as readable fields (a Speeduino's go as the ecu bytes)
        tracker.setLive(() -> {
            // readable OBD-II fields, then the trip meter's stage (name, state, time so far, length, bogey)
            Map<String, String> m = null;
            if (!linkKind(cfg).equals("speeduino")) {
                synchronized (st) {
                    if (st.ecu != null && Mono.now() - st.ecuT < Math.max(2, cfg.staleS)) m = Obd.forAws(st.ecu);
                }
            }
            Map<String, String> sg = trip.forAws();
            if (sg != null) {
                if (m == null) m = new java.util.LinkedHashMap<>();
                m.putAll(sg);
            }
            Map<String, String> vd = videoForAws();
            if (vd != null) {
                if (m == null) m = new java.util.LinkedHashMap<>();
                m.putAll(vd);
            }
            return m;
        });
        this.recSwitch = new RecSwitch(new File(pf.filesDir(), "rec-on.json"));
        this.layouts = new Layouts(new File(pf.filesDir(), "layouts.json"));
        this.remote = new Remote(new File(pf.filesDir(), "remote.json"));
        this.pairing = new Pairing(new File(pf.filesDir(), "pairing.json"));
        this.uploader = new Uploader(cfg, pf.logDir(), new File(pf.filesDir(), "certs"), new File(pf.filesDir(), "upload.json"),
                logger::currentStamp);
        this.backup = new Backup(new Backup.Source() {
            public Config cfg() { return cfg; }
            public Layouts layouts() { return layouts; }
            public List<Map<String, Object>> stages() { return trip.stages(); }
            public List<Map<String, Object>> remote() { return remote.all(); }
        }, uploader);
        // the car's name follows the account site (My cars)
        // what the car has paid for: from the same file as its name
        this.services = new Services(new File(pf.filesDir(), "services.json"));
        this.carName = new CarName(cfg, uploader, this::nameFromAccount, services);
        // the car's apps, for its tablets and camera (and this phone's own updates); and where it is, for its owner
        this.apps = new AppStore(cfg, new File(pf.filesDir(), "apps"), uploader, services, this::about);
        carName.onDoc(doc -> { apps.carDoc(doc); carVideo(doc); });
        // the Tracking service lets anything go; the car's position every fix also needs "Send the car's location"
        // (off when installed, 2.8.1). Crew messages go without it (2.8.6: 2.8.1 stopped them too).
        tracker.setGate(() -> services.on("tracking"));
        tracker.setPositionGate(() -> cfg.sendLocation);
        manage = new Manage(new Manage.Pages() {
            // through the same door as the controller's own screen (a request from this phone itself)
            @Override public void dash(Http.Request q, Http.Response r) throws IOException { guard(q, r, Engine.this::dashPage, "dash"); }
            @Override public void trip(Http.Request q, Http.Response r) throws IOException { guard(q, r, Engine.this::tripPage, "trip"); }
        }, tracker::reply);
        tracker.onRequests(manage::request);
        uploader.setGate(() -> services.on("logging"));
    }

    /** What this controller tells its account about itself: where the dash and trip tablets find it. */
    Map<String, Object> about() {
        return Json.obj("ip", pf.localIp(), "dash_port", dashPort(), "trip_port", tripPort(),
                "key", tls == null ? null : Tls.shortPin(tls.pin()), "version", VERSION);
    }

    /** The Apps page's list: the car's apps, kept here, and whether this phone's own is newer than it runs. */
    /** One of the tablets' apps (or the camera's) has arrived on the controller: the Apps page has something to offer. */
    boolean hasTabletApp() {
        for (String a : new String[]{"dash", "trip", "camera"}) if (apps.file(a) != null) return true;
        return false;
    }

    Map<String, Object> appsInfo() {
        java.util.List<Map<String, Object>> l = apps.list();
        String mine = apps.version("controller");
        return Json.obj("apps", l, "running", VERSION, "status", apps.status(),
                "update", mine != null && AppStore.compare(mine, VERSION) > 0 ? mine : null);
    }

    private void nameFromAccount(String name) {
        try {
            changeSettings(Json.obj("vehicle_name", name));
            Log.i("car's name from the account site: " + name);
        } catch (IOException | RuntimeException e) {
            Log.w("car's name from the account site not saved: " + e.getMessage());
        }
    }

    public Config config() { return cfg; }
    public AppStore apps() { return apps; }
    public Trip trip() { return trip; }
    public Remote remote() { return remote; }
    public Tracker tracker() { return tracker; }
    public DataLogger logger() { return logger; }
    public Motion motion() { return motion; }
    public int dashPort() { return dashHttp == null ? cfg.dashPort : dashHttp.port(); }
    public int tripPort() { return tripHttp == null ? cfg.tripPort : tripHttp.port(); }

    // ------------------------------------------------------------------ starting and stopping
    public void start() {
        Log.i("RallyDash " + VERSION + " starting");
        link = makeLink(cfg);
        link.start();
        startExtGps(cfg);
        tracker.start();
        uploader.start();
        backup.start();
        carName.start();
        apps.start();
        dashHttp = new Http("dash", cfg.dashPort, (q, r) -> guard(q, r, this::dashPage, "dash"));
        tripHttp = new Http("trip", cfg.tripPort, (q, r) -> guard(q, r, this::tripPage, "trip"));
        try {
            // HTTPS for other devices, with this controller's own certificate (made the first time, renewed by itself)
            tls = Tls.load(new File(pf.filesDir(), "tls.p12"), cfg.vehicleName);
            dashHttp.tls(tls.context());
            tripHttp.tls(tls.context());
            Log.i("https: key " + Tls.shortPin(tls.pin()) + ", certificate until " + tls.certificate().getNotAfter());
        } catch (IOException e) {
            Log.e("https not available (" + e.getMessage() + "): pages are plain http");
        }
        for (Http h : new Http[]{dashHttp, tripHttp}) {
            h.onTrouble(health::add);
            try {
                h.bindAndStart();
            } catch (IOException e) {
                Log.e("cannot open the page's port (" + e.getMessage() + "): is another copy running?");
            }
        }
        beacon = new Beacon(this);
        beacon.start();
        ticker = new Thread(this::tick, "tick");
        ticker.setDaemon(true);
        ticker.start();
        health.add("RallyDash " + VERSION + " started");
        health.start();
    }

    /** Which kind of link the settings ask for: obd, can, or speeduino (which also does "off"). */
    public static String linkKind(Config c) {
        String s = c.source();
        return s.equals("none") ? "speeduino" : s;
    }

    /** A Speeduino link, an OBD-II one or a CAN bus one, by the settings. */
    private EngineLink makeLink(Config c) {
        EcuLink.Listener l = (e, raw, now) -> logger.add(e, raw, now, speedMph());
        Transport.Factory f = x -> x.link.equals("obd_sim") ? new SimObdTransport()
                : x.link.equals("can_sim") ? new SimCanTransport(x, false) : pf.transports().make(x);
        String k = linkKind(c);
        return k.equals("obd") ? new ObdLink(c, st, f, l) : k.equals("can") ? new CanLink(c, st, f, l) : new EcuLink(c, st, f, l);
    }

    /** "running", "stopped" or "unknown": from fresh engine data (Speeduino or OBD-II rpm). */
    String engineState() {
        Config c = cfg;
        if (c.link.equals("off")) return "unknown";
        synchronized (st) {
            if (st.ecu == null || st.ecuT < 0 || Mono.now() - st.ecuT > c.staleS) return "unknown";
            Object r = st.ecu.get("rpm");
            return r instanceof Number && ((Number) r).intValue() > 0 ? "running" : "stopped";
        }
    }

    /** A session_end event, sent now. */
    void sessionEnd(String reason) {
        motion.events().sessionEnd(reason, Mono.now(), System.currentTimeMillis());
        tracker.sendNow(lastFix);
    }

    /**
     * The design page's layout actions: apply (to this car), save / delete (on this device), upload / download /
     * unshare (the shared library in S3).
     */
    @SuppressWarnings("unchecked")
    void layoutCmd(Map<String, Object> body, Http.Response res) throws IOException {
        String a = Json.str(body, "action", "");
        String name = Json.str(body, "name", "");
        Object lo = body.get("layout");
        Map<String, Object> layout = lo instanceof Map ? (Map<String, Object>) lo : null;
        try {
            switch (a) {
                case "apply": {
                    if (layout == null) throw new IllegalArgumentException("no layout");
                    changeSettings(Layouts.toSettings(layout));
                    res.json(200, Json.obj("ok", true, "message", "On the car's screens now", "current", Layouts.fromConfig(cfg)));
                    return;
                }
                case "save": {
                    if (layout == null) throw new IllegalArgumentException("no layout");
                    layouts.save(Layouts.checkName(name), Layouts.clean(cfg, layout));
                    backup.changed();
                    res.json(200, Json.obj("ok", true, "message", "Saved as " + name, "local", layouts.list()));
                    return;
                }
                case "delete":
                    layouts.delete(name);
                    backup.changed();
                    res.json(200, Json.obj("ok", true, "message", "Deleted " + name, "local", layouts.list()));
                    return;
                case "upload": {
                    Map<String, Object> l = layout != null ? Layouts.clean(cfg, layout) : layouts.get(name);
                    if (l == null) throw new IllegalArgumentException("no layout called " + name);
                    Layouts.cloudPut(uploader, Layouts.checkName(name), l);
                    res.json(200, Json.obj("ok", true, "message", name + " is in the shared library"));
                    return;
                }
                case "download": {
                    String src = Json.str(body, "source", "any");
                    Map<String, Object> got = Layouts.cloudGet(uploader, name, src);
                    Map<String, Object> l = Layouts.clean(cfg, got);
                    l.put("source", got.get("source") instanceof String ? got.get("source") : src);
                    layouts.save(name, l);
                    backup.changed();
                    res.json(200, Json.obj("ok", true, "message", "Downloaded " + name, "layout", l, "local", layouts.list()));
                    return;
                }
                case "unshare":
                    Layouts.cloudDelete(uploader, name, Json.str(body, "source", "any"));
                    res.json(200, Json.obj("ok", true, "message", name + " is no longer in the shared library"));
                    return;
                default:
                    throw new IllegalArgumentException("unknown action " + a);
            }
        } catch (IllegalArgumentException e) {
            res.json(400, Json.obj("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            res.json(200, Json.obj("ok", false, "message", e.getMessage()));
        }
    }

    /** Takes over a car's setup from its backup in AWS: its settings (key by key, skipping any this phone refuses) and its layouts. */
    @SuppressWarnings("unchecked")
    String restore(String name) throws IOException {
        Map<String, Object> b = backup.get(cfg, name);
        Map<String, Object> s = Backup.settingsOf(b);
        s.put("setup_done", true);
        // a backup made while recording mustn't start this car recording (2.18.0)
        for (String k : new String[]{"camera_does", "camera_does_2"})
            if (s.get(k) != null) s.put(k, RecSwitch.without(String.valueOf(s.get(k))));
        List<String> skipped = new ArrayList<>();
        try {
            changeSettings(new java.util.LinkedHashMap<>(s));
        } catch (IllegalArgumentException e) {
            for (Map.Entry<String, Object> x : s.entrySet()) {
                try {
                    changeSettings(new java.util.LinkedHashMap<>(Collections.singletonMap(x.getKey(), x.getValue())));
                } catch (IllegalArgumentException e2) {
                    skipped.add(x.getKey());
                }
            }
        }
        int n = b.get("layouts") instanceof Map ? layouts.putAll((Map<String, Object>) b.get("layouts")) : 0;
        if (b.get("stages") instanceof List && !((List<?>) b.get("stages")).isEmpty()) {
            try {
                trip.command(Json.obj("cmd", "stages_set", "stages", b.get("stages")));
                trip.save();
            } catch (IllegalArgumentException e) {
                skipped.add("stages");
            }
        }
        if (b.get("remote") instanceof List && !((List<?>) b.get("remote")).isEmpty()) {
            try {
                remote.setAll(b.get("remote"));
            } catch (IllegalArgumentException e) {
                skipped.add("remote buttons");
            }
        }
        Object when = b.get("saved_ms");
        String from = when instanceof Number ? new java.text.SimpleDateFormat("d MMM yyyy HH:mm", Locale.UK).format(new java.util.Date(((Number) when).longValue())) : name;
        Log.i("setup restored from the backup of " + from + (skipped.isEmpty() ? "" : ", skipped " + skipped));
        return "Restored the setup from " + from + (n > 0 ? " with " + n + " saved layout" + (n == 1 ? "" : "s") : "")
                + (skipped.isEmpty() ? "" : ". Not taken: " + String.join(", ", skipped)) + ". Calibrate the motion sensors (they do it themselves).";
    }

    // ------------------------------------------------------------------ pairing
    /**
     * In front of both page servers: only this phone itself and paired devices get in. Others get the pairing page
     * (for a page) or 401 (for data), and the few open endpoints they need to pair.
     */
    void guard(Http.Request req, Http.Response res, Http.Handler h, String site) throws IOException {
        String p = req.path;
        if (p.equals("/pair") || p.equals("/pair.html")) { asset(res, "pair.html"); return; }
        if (p.startsWith("/fonts/") && p.indexOf("..") < 0 && req.method.equals("GET") && asset(res, p.substring(1))) return;
        if (p.startsWith("/api/pair/")) { pairOpen(req, res, site); return; }
        // 2.8.2: the Apps page is open to any phone or tablet on the car's network, with no pairing or PIN: it's how the
        // tablets and camera phone get their apps in the first place. Only the car's apps for them (not the controller's).
        if ("dash".equals(site) && req.method.equals("GET") && openApps(p)) { h.handle(req, res); return; }
        Pairing.Device d = who(req);
        if (d == null) {
            boolean page = req.method.equals("GET") && !p.startsWith("/api/") && (p.equals("/") || !p.contains(".") || p.endsWith(".html"));
            if (page) {
                String next = p + (req.query.isEmpty() ? "" : "?" + req.query);
                res.send(302, "text/plain; charset=utf-8", "Pair this device first".getBytes(StandardCharsets.UTF_8),
                        header("Location", "/pair?next=" + java.net.URLEncoder.encode(next, "UTF-8")));
            } else {
                res.json(401, Json.obj("ok", false, "error", "not_paired", "message", "This device isn't paired with the controller"));
            }
            return;
        }
        req.who = d.type;
        if (d != Pairing.LOCAL) {
            req.device = d;
            pairing.battery(d, req.headers.get(Pairing.BATTERY_HEADER));
        }
        if (d != Pairing.LOCAL && !d.type.equals("camera") && cfg.adminPin.isEmpty() && req.method.equals("GET")
                && !p.startsWith("/api/") && (p.equals("/") || !p.contains(".") || p.endsWith(".html"))) {
            // a new controller, paired with its setup code but no admin PIN yet: back to set it
            String next = p + (req.query.isEmpty() ? "" : "?" + req.query);
            res.send(302, "text/plain; charset=utf-8", "Set the admin PIN first".getBytes(StandardCharsets.UTF_8),
                    header("Location", "/pair?next=" + java.net.URLEncoder.encode(next, "UTF-8")));
            return;
        }
        if (p.startsWith("/api/pairing/")) { pairManage(req, res, d); return; }
        if (p.startsWith("/api/admin/")) { admin(req, res, d); return; }
        String need = serviceFor(d, site);
        if (need != null && !services.on(need)) { notSubscribed(req, res, need); return; }
        h.handle(req, res);
    }

    /** What the Apps page needs, open to the car's network (2.8.2): the page, its list, and the tablets' and camera's apps. */
    public static boolean openApps(String p) {
        return p.equals("/apps") || p.equals("/apps.html") || p.equals("/api/apps")
                || p.equals("/apps/dash.apk") || p.equals("/apps/trip.apk") || p.equals("/apps/camera.apk");
    }

    /** The service a paired app needs: the dash and trip tablets, and the camera. Laptops and this phone need none. */
    public static String serviceFor(Pairing.Device d, String site) {
        if (d == null || d == Pairing.LOCAL) return null;
        switch (d.type) {
            case "dash": return "dashboard";
            case "trip": return "trip";
            case "camera": return "camera";
            case "display": return "trip".equals(site) ? "trip" : "dashboard";
            default: return null;
        }
    }

    /** What a paired app gets instead, while its service is off: a page that checks again every minute, or 402. */
    private void notSubscribed(Http.Request req, Http.Response res, String need) throws IOException {
        String why = services.whyOff(need);
        if (req.path.startsWith("/api/")) {
            res.json(402, Json.obj("ok", false, "error", "not_subscribed", "service", need, "message", why));
            return;
        }
        String car = cfg.vehicleName.isEmpty() ? "this car" : cfg.vehicleName;
        String html = "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">"
                + "<meta http-equiv=refresh content=60><title>RallyDash</title></head>"
                + "<body style=\"margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0b0906;"
                + "color:#f1e6cf;font:18px/1.5 system-ui,sans-serif;text-align:center;padding:24px;box-sizing:border-box\">"
                + "<div style=\"max-width:520px\"><div style=\"font-size:30px;font-weight:700\">Rally<span style=\"color:#ffb21a\">Dash</span></div>"
                + "<h1 style=\"font-size:22px;margin:22px 0 8px\">" + esc(Services.name(need)) + " isn't on for " + esc(car) + "</h1>"
                + "<p style=\"color:#a8977a\">" + esc(why) + "</p><p style=\"color:#a8977a;font-size:14px\">Checking again every minute.</p></div></body></html>";
        res.text(402, "text/html; charset=utf-8", html);
    }

    static String esc(String t) {
        return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** Who is asking: this phone, a paired device, or null (not paired, or a browser while browser access is off). */
    Pairing.Device who(Http.Request req) {
        if (req.local()) return Pairing.LOCAL;
        Pairing.Device d = pairing.check(Pairing.token(req), req.remote == null ? null : req.remote.getHostAddress());
        if (d != null && d.type.equals("browser") && !cfg.webAccess) return null;
        return d;
    }

    /** What a device asking to pair is: the camera app and the display app say so; anything else is a browser. */
    public static String typeOf(Http.Request req, String page) {
        if ("camera".equals(req.headers.get(Pairing.APP_HEADER))) return "camera";
        String ua = req.headers.getOrDefault("user-agent", "");
        if (ua.contains("RallyDashDisplay")) return "trip".equals(page) ? "trip" : "dash".equals(page) ? "dash" : "display";
        return "browser";
    }

    private static final java.util.regex.Pattern DEVICE = java.util.regex.Pattern.compile("RallyDashDevice/([0-9a-f]{16})");

    /** 2.18.1: which tablet is asking (the Dash and Trip apps say), or null. */
    static String deviceOf(Http.Request req) {
        java.util.regex.Matcher m = DEVICE.matcher(req.headers.getOrDefault("user-agent", ""));
        return m.find() ? m.group(1) : null;
    }

    /** 2.16.0: how long the add-tablets window stays open (after the controller starts, or Add a tablet). */
    public static final long JOIN_MS = 15 * 60_000L;
    private volatile long joinUntil = System.currentTimeMillis() + JOIN_MS;

    /** Opens the add-tablets window for another 15 minutes (Add a tablet, on the controller's screen or in Settings). */
    public long openJoin() {
        joinUntil = System.currentTimeMillis() + JOIN_MS;
        Log.i("pairing: add-tablets window open for 15 minutes");
        return joinUntil;
    }

    /** Seconds the add-tablets window is still open for (0: closed, or auto-join switched off). */
    public long joinLeftS() {
        if (!cfg.autoJoin) return 0;
        return Math.max(0, (joinUntil - System.currentTimeMillis() + 999) / 1000);
    }

    public static boolean tabletApp(String type) {
        return type.equals("dash") || type.equals("trip") || type.equals("display");
    }

    /** The endpoints a device uses before it is paired. */
    void pairOpen(Http.Request req, Http.Response res, String site) throws IOException {
        String p = req.path;
        String ip = req.remote == null ? null : req.remote.getHostAddress();
        try {
            if (p.equals("/api/pair/hello")) {
                // also how a display checks the controller answers (before it is paired)
                Pairing.Device d = who(req);
                String t = typeOf(req, site);
                res.json(200, Json.obj("app", "RallyDash", "role", "controller", "version", VERSION, "vehicle", cfg.vehicleName,
                        "pin_set", !cfg.adminPin.isEmpty(), "recovery", !cfg.adminRecovery.isEmpty(), "setup_done", cfg.setupDone,
                        "paired", d != null, "as", d == null ? t : d.type, "name", d == null ? null : d.name,
                        "web_access", cfg.webAccess, "browser_refused", d == null && t.equals("browser") && !cfg.webAccess,
                        // 2.16.0: for the RallyDash tablet apps: whether they can join by themselves now, and become kiosks
                        "join_open", tabletApp(t) && joinLeftS() > 0, "kiosk", tabletApp(d == null ? t : d.type) && cfg.tabletKiosk,
                        "wifi_ssid", tabletApp(d == null ? t : d.type) ? cfg.wifiSsid : null));
                return;
            }
            if (p.equals("/api/pair/auto") && req.method.equals("POST")) {
                // 2.16.0: a RallyDash Dash or Trip app on the car's Wi-Fi joins without the admin PIN, while the window is open
                Map<String, Object> b = req.body.length == 0 ? new java.util.LinkedHashMap<>() : Json.parseObject(req.text());
                String t = typeOf(req, site);
                if (!tabletApp(t)) { res.json(403, Json.obj("ok", false, "message", "Only the RallyDash Dash and Trip apps join by themselves")); return; }
                if (joinLeftS() <= 0) {
                    res.json(403, Json.obj("ok", false, "message", "The controller isn't taking new tablets just now: press Add a tablet on its screen "
                            + "(or Settings › Pairing on a paired tablet), or pair with the admin PIN."));
                    return;
                }
                paired(res, pairing.addAuto(Json.str(b, "name", ""), t, ip, deviceOf(req)), Json.obj("ok", true, "message", "Joined", "kiosk", cfg.tabletKiosk));
                return;
            }
            if (p.equals("/api/pair/request") && req.method.equals("POST")) {
                Map<String, Object> b = req.body.length == 0 ? new java.util.LinkedHashMap<>() : Json.parseObject(req.text());
                String t = typeOf(req, site);
                if (t.equals("browser") && !cfg.webAccess) {
                    res.json(403, Json.obj("ok", false, "message", "Browser access is off on this controller. It can be switched on in RallyDash's "
                            + "settings (Pairing), on the controller or a paired dash or trip tablet."));
                    return;
                }
                res.json(200, Json.obj("ok", true, "request", pairing.request(Json.str(b, "name", ""), t, ip, deviceOf(req))));
                return;
            }
            if (p.equals("/api/pair/pin") && req.method.equals("POST")) {
                // pairing with the admin PIN: no need to reach the controller
                Map<String, Object> b = req.body.length == 0 ? new java.util.LinkedHashMap<>() : Json.parseObject(req.text());
                String t = typeOf(req, site);
                if (cfg.adminPin.isEmpty()) {
                    res.json(409, Json.obj("ok", false, "message", "This controller is new: enter the setup code shown on its screen."));
                    return;
                }
                if (t.equals("browser") && !cfg.webAccess) {
                    res.json(403, Json.obj("ok", false, "message", "Browser access is off on this controller."));
                    return;
                }
                String why = pins.check(cfg.adminPin, Json.str(b, "pin", ""));
                if (why != null) { res.json(403, Json.obj("ok", false, "message", why)); return; }
                paired(res, pairing.add(Json.str(b, "name", ""), t, ip, deviceOf(req)), Json.obj("ok", true, "message", "Paired"));
                return;
            }
            if (p.equals("/api/pair/setup") && req.method.equals("POST")) {
                // a new controller (no admin PIN): the setup code from its screen pairs this device, which then sets the PIN
                Map<String, Object> b = req.body.length == 0 ? new java.util.LinkedHashMap<>() : Json.parseObject(req.text());
                String t = typeOf(req, site);
                String code = setupCode();
                if (code == null) { res.json(409, Json.obj("ok", false, "message", "This controller already has an admin PIN: pair with that.")); return; }
                if (t.equals("camera")) { res.json(403, Json.obj("ok", false, "message", "The camera pairs with a code allowed on the controller")); return; }
                if (t.equals("browser") && !cfg.webAccess) { res.json(403, Json.obj("ok", false, "message", "Browser access is off on this controller.")); return; }
                String why = setups.check(code, Json.str(b, "code", "").replaceAll("\\D", ""));
                if (why != null) { res.json(403, Json.obj("ok", false, "message", why.replace("PIN", "setup code"))); return; }
                paired(res, pairing.add(Json.str(b, "name", ""), t, ip, deviceOf(req)), Json.obj("ok", true, "message", "Paired: now set the admin PIN"));
                return;
            }
            if (p.equals("/api/pair/recover") && req.method.equals("POST")) {
                // a forgotten PIN: the recovery code sets a new one (and pairs this device)
                Map<String, Object> b = req.body.length == 0 ? new java.util.LinkedHashMap<>() : Json.parseObject(req.text());
                String np = Json.str(b, "pin", "");
                if (!AdminPin.valid(np)) { res.json(400, Json.obj("ok", false, "message", "The new PIN must be 6 to 12 digits")); return; }
                if (cfg.adminRecovery.isEmpty()) { res.json(409, Json.obj("ok", false, "message", "This controller has no recovery code.")); return; }
                String why = recoveries.check(cfg.adminRecovery, AdminPin.normRecovery(Json.str(b, "code", "")));
                if (why != null) { res.json(403, Json.obj("ok", false, "message", why.replace("PIN", "recovery code"))); return; }
                String code = newPin(np, "recovered with the recovery code");
                paired(res, pairing.add(Json.str(b, "name", ""), typeOf(req, site), ip, deviceOf(req)),
                        Json.obj("ok", true, "message", "New PIN set", "recovery", code));
                return;
            }
            if (p.equals("/api/pair/status")) {
                Map<String, Object> st = pairing.status(req.param("id"));
                if ("approved".equals(st.get("state"))) {
                    res.send(200, "application/json; charset=utf-8", Json.write(st).getBytes(StandardCharsets.UTF_8),
                            header("Set-Cookie", Pairing.cookie(String.valueOf(st.get("token")))));
                } else {
                    res.json(200, st);
                }
                return;
            }
            res.json(404, Json.obj("ok", false, "message", "not found"));
        } catch (IllegalArgumentException e) {
            res.json(400, Json.obj("ok", false, "message", e.getMessage()));
        }
    }

    /** Paired devices (not the camera) manage pairing: the list, allow or refuse a request, remove, rename. */
    void pairManage(Http.Request req, Http.Response res, Pairing.Device by) throws IOException {
        if (by.type.equals("camera")) { res.json(403, Json.obj("ok", false, "message", "not for the camera")); return; }
        String p = req.path;
        try {
            if (p.equals("/api/pairing/list")) {
                res.json(200, Json.obj("ok", true, "devices", pairing.devices(), "pending", pairing.pending(), "web_access", cfg.webAccess,
                        "you", by.id, "counts", pairing.counts(), "auto_join", cfg.autoJoin, "join_left_s", joinLeftS()));
                return;
            }
            if (!req.method.equals("POST")) { res.json(405, Json.obj("ok", false)); return; }
            Map<String, Object> b = req.body.length == 0 ? new java.util.LinkedHashMap<>() : Json.parseObject(req.text());
            if (!allowed(req, b, res)) return;      // from another device: the admin PIN, as for settings
            String id = Json.str(b, "id", "");
            String msg;
            switch (p) {
                case "/api/pairing/approve": msg = pairing.approve(id); break;
                case "/api/pairing/deny": msg = pairing.deny(id); break;
                case "/api/pairing/remove": msg = pairing.remove(id) ? "Removed" : "Not found"; break;
                case "/api/pairing/remove_away": { int n = pairing.removeAway(); msg = n + " removed"; break; }
                case "/api/pairing/rename": msg = pairing.rename(id, Json.str(b, "name", "")) ? "Renamed" : "Not found"; break;
                case "/api/pairing/add_tablets":
                    // 2.16.0: RallyDash Dash and Trip apps on the car's Wi-Fi join by themselves for the next 15 minutes
                    if (!cfg.autoJoin) { res.json(409, Json.obj("ok", false, "message", "New tablets need the admin PIN on this controller (Settings › Pairing › Tablet options)")); return; }
                    openJoin();
                    msg = "Now open RallyDash Dash or Trip on the tablet";
                    break;
                default: res.json(404, Json.obj("ok", false)); return;
            }
            res.json(200, Json.obj("ok", true, "message", msg));
        } catch (IllegalArgumentException e) {
            res.json(400, Json.obj("ok", false, "message", e.getMessage()));
        }
    }

    /** Answers a successful PIN pairing: the key in the body (for the apps) and as the pages' cookie. */
    private static void paired(Http.Response res, String token, Map<String, Object> body) throws IOException {
        body.put("token", token);
        res.send(200, "application/json; charset=utf-8", Json.write(body).getBytes(StandardCharsets.UTF_8),
                header("Set-Cookie", Pairing.cookie(token)));
    }

    /** A new admin PIN and a new recovery code (returned, to be shown once); noted in the log and sent to AWS. */
    synchronized String newPin(String pin, String how) throws IOException {
        String code = AdminPin.newRecovery();
        Config c = cfg.copy();
        c.adminPin = AdminPin.hash(pin);
        c.adminRecovery = AdminPin.hash(AdminPin.normRecovery(code));
        c.save(cfgFile);
        cfg = c;
        Log.i("admin PIN " + how);
        Map<String, String> e = new java.util.LinkedHashMap<>();
        e.put("type", "admin_pin");
        e.put("ms", String.valueOf(System.currentTimeMillis()));
        e.put("how", how);
        synchronized (crewQueue) {
            if (crewQueue.size() < 50) crewQueue.add(e);
        }
        return code;
    }

    /** First boot, on the controller's own screen: the admin PIN (before anything can pair). Returns the recovery code. */
    public String firstPin(String pin, String how) throws IOException {
        if (!cfg.adminPin.isEmpty()) throw new IllegalArgumentException("The admin PIN is already set");
        if (!AdminPin.valid(pin)) throw new IllegalArgumentException("The admin PIN must be 6 to 12 digits");
        return newPin(pin, how);
    }

    /**
     * The admin PIN: set on the controller's own screen the first time; reset from the RallyDash app on a paired
     * dash or trip tablet (the controller is usually out of reach; the tablet lives in the car and was paired).
     */
    void admin(Http.Request req, Http.Response res, Pairing.Device by) throws IOException {
        if (!req.method.equals("POST")) { res.json(405, Json.obj("ok", false)); return; }
        Map<String, Object> b = req.body.length == 0 ? new java.util.LinkedHashMap<>() : Json.parseObject(req.text());
        try {
            switch (req.path) {
                case "/api/admin/first_pin":
                    // the controller itself, or (while there is no PIN) a device paired with the setup code
                    if (by.type.equals("camera")) { res.json(403, Json.obj("ok", false, "message", "Not from the camera")); return; }
                    res.json(200, Json.obj("ok", true, "recovery", firstPin(Json.str(b, "pin", ""),
                            by == Pairing.LOCAL ? "set on the controller" : "set from " + by.name + " (" + by.type + ")")));
                    return;
                case "/api/admin/reset_pin": {
                    boolean app = by.type.equals("dash") || by.type.equals("trip") || by.type.equals("display");
                    if (!app) { res.json(403, Json.obj("ok", false, "message", "Only from the RallyDash app on a paired dash or trip tablet")); return; }
                    if (by.auto) {
                        // anything on the car's Wi-Fi could have joined in the window: resetting the PIN needs more
                        res.json(403, Json.obj("ok", false, "message", "This tablet joined without the admin PIN, so it can't reset it. "
                                + "Use the recovery code (Forgot the PIN? on the pairing page), or a tablet paired with the PIN."));
                        return;
                    }
                    String np = Json.str(b, "pin", "");
                    if (!AdminPin.valid(np)) { res.json(400, Json.obj("ok", false, "message", "The new PIN must be 6 to 12 digits")); return; }
                    res.json(200, Json.obj("ok", true, "recovery", newPin(np, "reset from " + by.name + " (" + by.type + ")")));
                    return;
                }
                default: res.json(404, Json.obj("ok", false));
            }
        } catch (IllegalArgumentException e) {
            res.json(400, Json.obj("ok", false, "message", e.getMessage()));
        }
    }

    /** The controller's own screen: PIN set?, its web address, the lights, devices waiting to pair. */
    Map<String, Object> home(Http.Request req) {
        Config c = cfg;
        String ip = pf.localIp();
        Map<String, Object> snap = dashSnapshot();
        return Json.obj("version", VERSION, "vehicle", c.vehicleName, "registered", Certs.present(new File(pf.filesDir(), "certs")),
                "apps_ready", hasTabletApp(), "send_location", cfg.sendLocation, "tracking_paid", services.on("tracking"),
                "tracking", tracker.positionStatus(gpsFresh()), "source", c.source(),
                "remote", Json.obj("online", tracker.managed(), "last_ms", manage.lastMs()),
                "pin_set", !c.adminPin.isEmpty(), "setup_code", setupCode(), "setup_done", c.setupDone,
                "address", ip == null ? null : "https://" + ip + ":" + dashPort() + "/", "trip_address", ip == null ? null : "https://" + ip + ":" + tripPort() + "/",
                "key", tls == null ? null : Tls.shortPin(tls.pin()), "ind", snap.get("ind"), "alert", snap.get("alert"),
                "services", services.status(System.currentTimeMillis()),
                "update", appsInfo().get("update"),
                "pending", pairing.pending(), "paired", pairing.devices().size(), "paired_here", pairing.here(), "run", logger.status(), "web_access", c.webAccess,
                "auto_join", c.autoJoin, "join_left_s", joinLeftS(), "wifi_ssid", c.wifiSsid, "wifi_qr", wifiQr(c),
                "net", network(), "hotspot_needed", hotspotNeeded());
    }

    /** 2.17.0: how the phone is connected (pf.network), at most every 3 s. */
    private volatile Map<String, Object> netCache = new java.util.LinkedHashMap<>();
    private volatile long netAt;

    public Map<String, Object> network() {
        long now = System.currentTimeMillis();
        if (now - netAt > 3000) {
            netAt = now;
            netCache = pf.network();
        }
        return netCache;
    }

    /**
     * 2.17.0: the tablets can't reach this phone: it isn't on a Wi-Fi network and its hotspot is off. Only once it's
     * registered (before that it doesn't matter yet), and only where the phone can tell.
     */
    public boolean hotspotNeeded() {
        Map<String, Object> n = network();
        if (n.isEmpty() || !Certs.present(new File(pf.filesDir(), "certs"))) return false;
        return !Boolean.TRUE.equals(n.get("hotspot")) && !Boolean.TRUE.equals(n.get("wifi"));
    }

    /** The standard Wi-Fi QR text (Android's and iOS's cameras join from it), or null without the network's name. */
    public static String wifiQr(Config c) {
        if (c.wifiSsid.isEmpty()) return null;
        String q = c.wifiSsid.replaceAll("([\\\\;,:\"])", "\\\\$1");
        String pw = c.wifiPassword.replaceAll("([\\\\;,:\"])", "\\\\$1");
        return c.wifiPassword.isEmpty() ? "WIFI:T:nopass;S:" + q + ";;" : "WIFI:T:WPA;S:" + q + ";P:" + pw + ";;";
    }

    /** For the controller's notification: devices waiting to pair. */
    public List<Map<String, Object>> pairingRequests() { return pairing.pending(); }

    public String pairApprove(String id) { return pairing.approve(id); }

    public String pairDeny(String id) { return pairing.deny(id); }

    // ------------------------------------------------------------------ the camera phones (2.10.0: up to two)
    /** Camera 1 and Camera 2 (each camera phone says which it is): what each last said, when, and from where. */
    private final Map<String, Object>[] camStatus = newCamArray();
    private final double[] camT = {-1, -1};
    private final String[] camAddr = new String[2];
    private final RecSwitch recSwitch;
    /** A camera not heard from for this long is "lost". */
    static final double CAM_LOST_S = 10;

    @SuppressWarnings("unchecked")
    private static Map<String, Object>[] newCamArray() { return (Map<String, Object>[]) new Map[2]; }

    // ------------------------------------------------------------------ live video (2.9.0; 2.10.0: two cameras)
    /** RallyDash's addresses for this car's live video, from its car file (only with the Camera service). */
    private volatile String autoVideo = "", autoVideo2 = "";
    /** 2.18.0: {url, key}: where this car's cameras send their recordings, and the car's key for it; null: nowhere. */
    private volatile Map<String, Object> videoUpload;

    @SuppressWarnings("unchecked")
    public void carVideo(Map<String, Object> doc) {
        Object v = doc == null ? null : doc.get("video");
        String u = v instanceof Map ? Json.str((Map<String, Object>) v, "url", "") : "";
        String u2 = v instanceof Map ? Json.str((Map<String, Object>) v, "url2", "") : "";
        if (!u.equals(autoVideo)) Log.i(u.isEmpty() ? "live video: no address from RallyDash (no Camera service)" : "live video: this car's address from RallyDash");
        autoVideo = u;
        autoVideo2 = u2;
        Object up = v instanceof Map ? ((Map<String, Object>) v).get("upload") : null;
        videoUpload = up instanceof Map ? (Map<String, Object>) up : null;
    }

    /** Where camera 1 or 2 sends its live video: the address set here, or else RallyDash's for this car. */
    String videoUrl(int slot) {
        String set = slot == 2 ? cfg.videoUrl2 : cfg.videoUrl;
        return set.isEmpty() ? (slot == 2 ? autoVideo2 : autoVideo) : set;
    }
    String videoUrl() { return videoUrl(1); }

    String cameraDoes(int slot) { return slot == 2 ? cfg.cameraDoes2 : cfg.cameraDoes; }

    Map<String, Object> videoInfo(int slot) {
        String set = slot == 2 ? cfg.videoUrl2 : cfg.videoUrl, auto = slot == 2 ? autoVideo2 : autoVideo;
        return Json.obj("from", !set.isEmpty() ? "settings" : auto.isEmpty() ? "none" : "rallydash",
                "url", CamEngine.hidePassword(videoUrl(slot)), "auto", CamEngine.hidePassword(auto), "does", cameraDoes(slot));
    }

    /** Camera 1's, as before, with camera 2's alongside (cam2). */
    Map<String, Object> videoInfo() {
        Map<String, Object> m = videoInfo(1);
        m.put("cam2", videoInfo(2));
        return m;
    }

    /**
     * The Dash and Trip screens' camera buttons (2.11.0), only when the car has the Camera service (RallyDash gives it
     * a video address): live video on or off, recording on or off (both cameras together, as camera 1 is set), and
     * what the cameras are doing (live: one streaming; recording: one recording). Null: no buttons.
     */
    Map<String, Object> camControls() {
        if (autoVideo.isEmpty() && autoVideo2.isEmpty()) return null;
        String d = cfg.cameraDoes;
        boolean live = false, recording = false, seen = false;
        for (int slot = 1; slot <= 2; slot++) {
            Map<String, Object> b = cameraBrief(slot);
            if (b == null || "lost".equals(b.get("state"))) continue;
            seen = true;
            live |= "live".equals(b.get("state"));
            recording |= Boolean.TRUE.equals(b.get("rec"));
        }
        return Json.obj("stream", d.equals("stream") || d.equals("both"), "rec", d.equals("record") || d.equals("both"),
                "seen", seen, "live", live, "recording", recording);
    }

    /** A camera button pressed on the Dash or Trip screen: {stream: bool} or {rec: bool}; both cameras follow. */
    public Map<String, Object> camButton(Map<String, Object> body) throws IOException {
        Map<String, Object> cc = camControls();
        if (cc == null) return Json.obj("ok", false, "message", "This car hasn't got the Camera service");
        boolean stream = body.containsKey("stream") ? Boolean.TRUE.equals(body.get("stream")) : Boolean.TRUE.equals(cc.get("stream"));
        boolean rec = body.containsKey("rec") ? Boolean.TRUE.equals(body.get("rec")) : Boolean.TRUE.equals(cc.get("rec"));
        String d = stream && rec ? "both" : stream ? "stream" : rec ? "record" : "off";
        changeSettings(Json.obj("camera_does", d, "camera_does_2", d));
        Log.i("camera buttons: " + d);
        return Json.obj("ok", true, "camctl", camControls());
    }

    /**
     * 2.18.0: a camera is here. Recording that was switched on carries on after a short break; but if no camera has been
     * heard from for half an hour, it's another outing, and it stays off until someone presses REC.
     */
    private void recCheck() {
        Config c = cfg;
        if (!RecSwitch.records(c.cameraDoes) && !RecSwitch.records(c.cameraDoes2)) return;
        if (!recSwitch.stale()) { recSwitch.alive(); return; }
        try {
            changeSettings(Json.obj("camera_does", RecSwitch.without(c.cameraDoes), "camera_does_2", RecSwitch.without(c.cameraDoes2)));
            Log.i("camera: recording was left on: off until someone switches it on");
        } catch (IOException e) {
            Log.w("camera: recording not switched off: " + e.getMessage());
        }
    }

    static int camSlot(Map<String, Object> status) {
        return status != null && status.get("slot") instanceof Number && ((Number) status.get("slot")).intValue() == 2 ? 2 : 1;
    }

    /**
     * A camera phone's status (state: off, connecting, live, retrying, error; kbps; rec; port; slot), and back the data
     * its overlay draws: speed, rpm, g, the stage, the intermediate, and how many messages are waiting to go to AWS
     * (so it can turn its bitrate down and leave the mobile signal to them), and where its video goes.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> cameraFeed(Map<String, Object> status, String addr) {
        int slot = camSlot(status);
        if (status != null) {
            camStatus[slot - 1] = status;
            camT[slot - 1] = Mono.now();
            camAddr[slot - 1] = addr;
            recCheck();
        }
        Config c = cfg;
        Map<String, Object> ecu;
        synchronized (st) {
            ecu = st.ecu != null && Mono.now() - st.ecuT < c.staleS ? st.ecu : null;
        }
        Double mph = speedMph();
        boolean kmh = "kmh".equals(c.speedUnit) || "km/h".equals(c.speedUnit);
        Map<String, Object> tr = trip.snapshot();
        Map<String, Object> sg = (Map<String, Object>) tr.get("stage");
        Map<String, Object> stage = Json.obj("name", sg.get("name"), "state", sg.get("state"), "elapsed_s", sg.get("elapsed_s"),
                "togo_m", sg.get("togo_m"), "len_m", sg.get("len_m"), "to_go_s", sg.get("to_go_s"));
        Object inter = ((Map<?, ?>) tr.get("inter")).get("m");
        Map<String, Object> clk = (Map<String, Object>) tr.get("clock");
        return Json.obj("ok", true, "vehicle", c.vehicleName, "time", System.currentTimeMillis() / 1000.0,
                "local", clk == null ? null : clk.get("local"),
                "speed", mph == null ? null : (double) Math.round(kmh ? mph * 1.609344 : mph), "speed_unit", kmh ? "km/h" : "mph",
                "rpm", ecu == null ? null : ecu.get("rpm"), "gear", ecu == null || !c.showGear ? null : ecu.get("gear"),
                "shift_start", c.shiftStart, "shift_rpm", c.shiftRpm, "rev_scale", c.revScale,
                "g", motion.now(), "dist_unit", tr.get("units"), "inter_m", inter, "total_m", tr.get("total_m"),
                "stage", stage, "queue", c.tracker ? ((Number) tracker.status().get("queue")).intValue() : 0,
                "alert", alert() != null,
                // this camera's live video address (2.9.0): set on this controller, or RallyDash's for this car
                "video_url", videoUrl(slot),
                // and what it does with it (2.9.2): stream, record to the phone, or both
                "camera_does", cameraDoes(slot), "slot", slot,
                // 2.18.0: whose recordings they are, where they go, and the Wi-Fi they must not go on
                "car", c.thingName, "upload", videoUpload, "car_wifi", c.wifiSsid,
                "hotspot", Boolean.TRUE.equals(network().get("hotspot")));
    }

    /** The dashboard's camera light: null (no camera phone), true (all of them streaming), false (one not, or lost). */
    Boolean camOk() {
        Boolean ok = null;
        for (int i = 0; i < 2; i++) {
            if (camT[i] < 0) continue;
            Map<String, Object> s = camStatus[i];
            boolean live = Mono.now() - camT[i] < CAM_LOST_S && s != null && "live".equals(s.get("state"))
                    || s != null && "recording".equals(s.get("state")) && Mono.now() - camT[i] < CAM_LOST_S;
            ok = (ok == null || ok) && live;
        }
        return ok;
    }

    /** For the status page: what camera 1 or 2 is doing and where its control page is (null: never heard from). */
    Map<String, Object> cameraBrief(int slot) {
        int i = slot - 1;
        if (camT[i] < 0) return null;
        Map<String, Object> s = camStatus[i];
        boolean lost = Mono.now() - camT[i] >= CAM_LOST_S;
        Object port = s == null ? null : s.get("port");
        return Json.obj("slot", slot, "state", lost ? "lost" : s == null ? null : s.get("state"), "message", s == null || lost ? null : s.get("message"),
                "kbps", s == null || lost ? null : s.get("kbps"), "rec", s != null && !lost && Boolean.TRUE.equals(s.get("rec")),
                "url", camAddr[i] == null ? null : "https://" + camAddr[i] + ":" + (port == null ? 8100 : port) + "/",
                "seen_s", Math.round(Mono.now() - camT[i]));
    }
    Map<String, Object> cameraBrief() { return cameraBrief(1); }

    // ------------------------------------------------------------------ batteries (2.21.0)
    private Map<String, Object> ownBattery;
    private double ownBatteryT = -1;

    /**
     * The batteries of this phone and of the tablets and camera phones connected now, for the Dash and Trip screens:
     * [{name, pct, charging}]. A device that hasn't said (an older app) or has been gone for a minute isn't in it.
     */
    List<Map<String, Object>> batteries() {
        List<Map<String, Object>> found = new ArrayList<>();
        Map<String, Object> own;
        synchronized (batteryLock) {
            // the dashboard asks many times a second: no need to ask Android each time
            if (ownBatteryT < 0 || Mono.now() - ownBatteryT > 10) {
                ownBattery = pf.battery();
                ownBatteryT = Mono.now();
            }
            own = ownBattery;
        }
        if (own != null) found.add(Json.obj("name", "Phone", "pct", own.get("pct"), "charging", own.get("charging")));
        for (Map<String, Object> b : pairing.batteries()) {
            String type = String.valueOf(b.get("type"));
            found.add(Json.obj("name", type.equals("trip") ? "Trip" : type.equals("dash") ? "Dash" : "Tablet",
                    "pct", b.get("pct"), "charging", b.get("charging")));
        }
        for (int i = 0; i < 2; i++) {
            Map<String, Object> s = camStatus[i];
            if (camT[i] < 0 || s == null || Mono.now() - camT[i] > 60 || !(s.get("battery") instanceof Number)) continue;
            int pct = Math.max(0, Math.min(100, ((Number) s.get("battery")).intValue()));
            found.add(Json.obj("name", "Cam", "pct", pct, "charging", Boolean.TRUE.equals(s.get("charging"))));
        }
        // two of a kind (two cameras, say): numbered, so they can be told apart
        Map<String, Integer> of = new java.util.HashMap<>(), at = new java.util.HashMap<>();
        for (Map<String, Object> b : found) of.merge((String) b.get("name"), 1, Integer::sum);
        for (Map<String, Object> b : found) {
            String n = (String) b.get("name");
            if (of.get(n) > 1) b.put("name", n + " " + at.merge(n, 1, Integer::sum));
        }
        return found;
    }

    /** AWS fields video, video_kbps and video_rec (camera 1), and video2... (camera 2): for the web app's "Watch live". */
    Map<String, String> videoForAws() {
        Map<String, String> m = null;
        for (int slot = 1; slot <= 2; slot++) {
            Map<String, Object> b = cameraBrief(slot);
            if (b == null) continue;
            if (m == null) m = new java.util.LinkedHashMap<>();
            String k = slot == 1 ? "video" : "video2";
            m.put(k, String.valueOf(b.get("state")));
            if (b.get("kbps") instanceof Number) m.put(k + "_kbps", String.valueOf(((Number) b.get("kbps")).intValue()));
            m.put(k + "_rec", Boolean.TRUE.equals(b.get("rec")) ? "1" : "0");
        }
        return m;
    }

    // ------------------------------------------------------------------ remote buttons
    /** From the trip meter (learn, cancel, clear) or a device with a remote paired (key). */
    String remoteCmd(Map<String, Object> body) {
        String a = Json.str(body, "action", "");
        switch (a) {
            case "key": {
                Object c = body.get("code");
                if (!(c instanceof Number)) throw new IllegalArgumentException("'code'");
                String act = remote.key(((Number) c).intValue(), Json.str(body, "dev", ""), Json.str(body, "name", ""), Json.bool(body, "held", false));
                if (act == null) return "";
                if (act.isEmpty()) { backup.changed(); return "Learnt"; }
                return remoteDo(act);
            }
            case "learn": return remote.learn(Json.str(body, "for", ""), Json.str(body, "kind", "press"));
            case "cancel": remote.cancel(); return "";
            case "clear": { String m = remote.clear(Json.str(body, "for", "")); backup.changed(); return m; }
            default: throw new IllegalArgumentException("unknown action " + a);
        }
    }

    /** A remote button's action: as the trip meter's own buttons. */
    String remoteDo(String act) {
        Map<String, Object> snap = trip.snapshot();
        String st = String.valueOf(((Map<?, ?>) snap.get("stage")).get("state"));
        Map<String, Object> c;
        switch (act) {
            case "zero": c = Json.obj("cmd", "zero"); break;
            case "undo": c = Json.obj("cmd", "undo"); break;
            case "freeze": c = Json.obj("cmd", "freeze"); break;
            case "plus": case "minus": {
                double step = "miles".equals(snap.get("units")) ? 16.09344 : 10;
                c = Json.obj("cmd", "adjust", "m", act.equals("plus") ? step : -step);
                break;
            }
            case "arm": c = Json.obj("cmd", st.equals("armed_move") || st.equals("armed") ? "stage_reset" : "stage_arm"); break;
            case "start": c = Json.obj("cmd", "stage_start"); break;
            case "startstop": c = Json.obj("cmd", st.equals("running") ? "stage_stop" : "stage_start"); break;
            case "finish": c = Json.obj("cmd", "stage_stop"); break;
            case "sw": c = Json.obj("cmd", "sw"); break;
            case "cd": c = Json.obj("cmd", "cd"); break;
            case "reg": {
                Object rs = ((Map<?, ?>) ((Map<?, ?>) snap.get("tools")).get("reg")).get("state");
                c = Json.obj("cmd", "running".equals(rs) ? "reg_stop" : "reg_start");
                break;
            }
            case "cal": c = Json.obj("cmd", "cal_select", "n", Integer.valueOf(2).equals(snap.get("cal_n")) ? 1 : 2); break;
            case "theme": c = Json.obj("cmd", "theme", "theme", "night".equals(snap.get("theme")) ? "day" : "night"); break;
            case "ok": return crewOk() ? "We're OK sent" : "No possible off to answer";
            case "msg_at_start": return crewMessage("at_start", "");
            case "msg_clear": return crewMessage("clear", "");
            default: return "";
        }
        if (act.equals("start") && st.equals("running")) throw new IllegalArgumentException("the stage timer is running");
        String m = trip.command(c);
        trip.save();
        return m;
    }

    /** The crew ended the run (hold menu, or the Logging card). */
    public void endRun() {
        sessionEnd("crew");
        logger.endRunNow("ended by the crew", Mono.now());
    }

    // ------------------------------------------------------------------ messages from the crew to rally control
    /** code → what rally control sees. */
    static final Map<String, String> CREW_MSGS = new java.util.LinkedHashMap<>();
    static {
        CREW_MSGS.put("at_start", "At the stage start");
        CREW_MSGS.put("clear", "Stage clear: through the finish");
        CREW_MSGS.put("stopped_ok", "Stopped on the stage: OK, no help needed");
        CREW_MSGS.put("mechanical", "Stopped: mechanical problem, crew OK");
        CREW_MSGS.put("retired", "Retired: crew OK");
        CREW_MSGS.put("blocking", "Stopped and blocking the stage: warn following cars");
        CREW_MSGS.put("need_help", "Need help: not medical");
        CREW_MSGS.put("sos", "SOS: medical help needed");
        CREW_MSGS.put("text", "");
    }
    private final List<Map<String, String>> crewQueue = new ArrayList<>();
    private volatile Map<String, Object> lastCrew;

    private List<Map<String, String>> takeCrew() {
        synchronized (crewQueue) {
            if (crewQueue.isEmpty()) return null;
            List<Map<String, String>> r = new ArrayList<>(crewQueue);
            crewQueue.clear();
            return r;
        }
    }

    /**
     * A message from the crew to rally control: a crew_msg event, sent at once (or as soon as there is signal: it
     * waits in the queue like every message). "I'm OK" messages also answer a possible_off and hold off new ones
     * for 5 minutes; an SOS never does.
     */
    public String crewMessage(String code, String text) {
        Config c = cfg;
        if (!CREW_MSGS.containsKey(code)) throw new IllegalArgumentException("unknown message " + code);
        if (!c.tracker) throw new IllegalArgumentException("Online tracking is off: messages can't go to rally control (Settings → Online tracking)");
        String words = code.equals("text") ? (text == null ? "" : text.trim()) : CREW_MSGS.get(code);
        if (words.isEmpty()) throw new IllegalArgumentException("type a message first");
        if (words.length() > 100) words = words.substring(0, 100);
        long ms = System.currentTimeMillis();
        Map<String, String> e = new java.util.LinkedHashMap<>();
        e.put("type", "crew_msg");
        e.put("ms", String.valueOf(ms));
        e.put("code", code);
        e.put("text", words);
        Map<String, String> sg = trip.forAws();
        if (sg != null && sg.get("stage") != null) e.put("stage", sg.get("stage"));
        Fix f = lastFix;
        if (f != null) {
            // where the car last was, and how long ago (the message's own lat/long are only there with a current fix)
            e.put("lat", String.format(Locale.ROOT, "%.6f", f.lat));
            e.put("long", String.format(Locale.ROOT, "%.6f", f.lon));
            e.put("fix_age_s", String.valueOf(Math.max(0, Math.round(Mono.now() - f.mono))));
        }
        synchronized (crewQueue) {
            if (crewQueue.size() < 50) crewQueue.add(e);
        }
        if (code.equals("stopped_ok") || code.equals("mechanical") || code.equals("retired") || code.equals("clear")) {
            crewOk();
            motion.events().quiet(Mono.now(), 300);
        }
        lastCrew = Json.obj("code", code, "text", words, "ms", ms, "queue_at", null);
        Log.i("crew message: " + words);
        tracker.sendNow(f);
        return tracker.awsOk() ? "Sent to rally control" : "No signal: it will go as soon as there is";
    }

    /** The last crew message and whether it has gone ({text, at_ms, state: sent / waiting}). */
    Map<String, Object> crewStatus() {
        Map<String, Object> l = lastCrew;
        if (l == null) return null;
        boolean gone = tracker.awsOk() && ((Number) tracker.status().get("queue")).intValue() == 0;
        return Json.obj("text", l.get("text"), "code", l.get("code"), "at_ms", l.get("ms"), "state", gone ? "sent" : "waiting");
    }

    /** The crew's OK after a possible_off. */
    public boolean crewOk() {
        boolean ok = motion.events().crewOk(Mono.now(), System.currentTimeMillis());
        if (ok) tracker.sendNow(lastFix);
        return ok;
    }

    public Map<String, Object> alert() {
        return motion.events().alert(Mono.now());
    }

    public void stop() {
        if (!stopping) {
            sessionEnd("app_closed");
            tracker.waitSent(3000);
        }
        if (!stopping) health.add("RallyDash closed");
        stopping = true;
        health.shutdown();
        if (link != null) link.shutdown();
        if (extGps != null) extGps.shutdown();
        if (simDrive != null) simDrive.shutdown();
        if (beacon != null) beacon.shutdown();
        if (dashHttp != null) dashHttp.shutdown();
        if (tripHttp != null) tripHttp.shutdown();
        tracker.stop();
        uploader.shutdown();
        backup.shutdown();
        carName.shutdown();
        apps.shutdown();
        stageLog.tick(trip, logger.currentStamp());      // before the run ends: a finish just pressed
        logger.close();
        motion.close();
        trip.save();
        Log.i("stopped");
    }

    private void tick() {
        double lastSlow = 0, lastSvc = 0;
        while (!stopping) {
            try {
                trip.tick();
                stageLog.tick(trip, logger.currentStamp());
                double now = Mono.now();
                if (now - lastSvc >= 1) {
                    lastSvc = now;
                    Fix f = lastFix;
                    for (String id : services.tick(System.currentTimeMillis(), f != null && Mono.now() - f.mono < 5 ? f.speedMs : null))
                        Log.i(Services.name(id) + (services.on(id) ? ": on" : ": off (not subscribed for this car)"));
                }
                if (now - lastSlow >= 2) {
                    lastSlow = now;
                    logger.tick(now);
                    motion.tick(now);
                    if (trip.changedAndClear()) trip.save();
                }
                Thread.sleep(200);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                Log.e("tick", e);
            }
        }
    }

    // ------------------------------------------------------------------ GPS
    /** The external receiver runs only when gps_source is usb or bluetooth. */
    private synchronized void startExtGps(Config c) {
        boolean sim = c.gpsSource.equals("sim");
        if (sim && simDrive == null) {
            Fix f = lastFix;
            lastFix = null;
            simDrive = new SimDrive(f != null ? f.lat : 52.60, f != null ? f.lon : 1.30, c.gpsSimHz, new NmeaGps.Sink() {
                @Override public void fix(Fix x) { gotFix(x); }
                @Override public void state(String st, Integer sats, String m) { gotGps(st, sats, m); }
            });
            simDrive.start();
        } else if (!sim && simDrive != null) {
            simDrive.shutdown();
            simDrive = null;
            lastFix = null;
        } else if (simDrive != null) {
            simDrive.setHz(c.gpsSimHz);
        }
        boolean want = c.gpsSource.equals("usb") || c.gpsSource.equals("bluetooth");
        if (want && extGps == null) {
            lastFix = null;
            gpsState = "no_gps";
            gpsMessage = "Starting";
            extGps = new NmeaGps(c, pf.gpsTransports(), new NmeaGps.Sink() {
                @Override public void fix(Fix f) { gotFix(f); }
                @Override public void state(String s, Integer sats, String m) { gotGps(s, sats, m); }
            });
            extGps.start();
        } else if (!want && extGps != null) {
            extGps.shutdown();
            extGps = null;
            lastFix = null;
        } else if (extGps != null) {
            extGps.reconfigure(c);
        }
    }

    /** A fix from the tablet's own GPS: used when gps_source is tablet. */
    public void onFix(Fix f) {
        if (cfg.gpsSource.equals("tablet")) gotFix(f);
    }

    /** The tablet GPS's state without a fix: no_fix (searching), off (location switched off), no_permission. */
    public void onGps(String state, Integer satsSeen, String message) {
        if (cfg.gpsSource.equals("tablet")) gotGps(state, satsSeen, message);
    }

    private volatile Fix lastGood;
    private int rejected;

    /** A fix good enough to use: enough satellites, HDOP not too high, and no impossible jump from the last one. */
    boolean goodFix(Fix f) {
        return goodFix(cfg, lastGood, f);
    }

    public static boolean goodFix(Config c, Fix p, Fix f) {
        if (f.hdop != null && f.hdop > c.maxHdop) return false;
        if (f.sats != null && f.sats < c.minSats) return false;
        if (f.speedMs > c.tripMaxMs()) return false;
        if (p != null) {
            double dt = (f.utcMs - p.utcMs) / 1000.0;
            if (dt > 0 && dt < 30) {
                double la = Math.toRadians((f.lat + p.lat) / 2);
                double dy = (f.lat - p.lat) * 111195, dx = (f.lon - p.lon) * 111195 * Math.cos(la);
                if (Math.sqrt(dx * dx + dy * dy) / dt > c.tripMaxMs()) return false;
            }
        }
        return true;
    }

    private void gotFix(Fix f) {
        boolean used = goodFix(f);
        logger.gps(f, used, Mono.now());
        if (!used) {
            if (++rejected >= 5) lastGood = null;          // not a jump if it keeps happening: start again
            gpsState = "poor";
            gpsMessage = "Poor fix ignored" + (f.sats != null ? ": " + f.sats + " satellites" : "")
                    + (f.hdop != null ? String.format(Locale.ROOT, ", HDOP %.1f", f.hdop) : "");
            return;
        }
        rejected = 0;
        lastGood = f;
        lastFix = f;
        gpsState = "fix";
        gpsMessage = "";
        trip.feed(f);
        tracker.onFix(f);
        Double[] rc = motion.takeRecce();
        recce.sample(trip.total(), rc[0], f.speedMs, f.course, rc[1], f.lat, f.lon);
        motion.gpsFix(f);
    }

    private void gotGps(String state, Integer satsSeen, String message) {
        gpsState = state;
        gpsMessage = message == null ? "" : message;
        if (satsSeen != null) gpsSatsSeen = satsSeen;
        if (!"fix".equals(state)) trip.gps(state, satsSeen, message);
    }

    private boolean gpsFresh() {
        Fix f = lastFix;
        return f != null && Mono.now() - f.mono < 3;
    }

    private Double speedMph() {
        Config c = cfg;
        if (c.speedSource.equals("gps")) {
            Fix f = lastFix;
            return f != null && Mono.now() - f.mono < 3 ? f.speedMph() : null;
        }
        if (c.speedSource.equals("vss")) {
            synchronized (st) {
                if (st.ecu != null && Mono.now() - st.ecuT < c.staleS && st.ecu.get("vss") != null) {
                    return ((Number) st.ecu.get("vss")).doubleValue();
                }
            }
        }
        return null;
    }

    /** The newest ECU reply as the ESP32's comma-separated hex, or "" when it is older than stale_s. */
    String ecuHex(int maxBytes) {
        synchronized (st) {
            if (st.raw == null || Mono.now() - st.ecuT > Math.max(2, cfg.staleS)) return "";
            StringBuilder sb = new StringBuilder(st.raw.length * 3);
            for (int i = 0; i < Math.min(maxBytes, st.raw.length); i++) {
                if (i > 0) sb.append(',');
                sb.append(String.format("%02X", st.raw[i] & 0xFF));
            }
            return sb.toString();
        }
    }

    // ------------------------------------------------------------------ the dashboard's data (as pidash's snapshot)
    Map<String, Object> tripSnapshot() {
        Map<String, Object> m = new java.util.LinkedHashMap<>(trip.snapshot());
        m.put("version", VERSION);       // 2.24.0: shown in the trip meter's Settings; the page loads again when it changes
        m.put("alert", alert());
        m.put("crew", crewStatus());
        m.put("remote", remote.brief());
        m.put("camctl", camControls());
        m.put("batteries", batteries());
        m.put("pacenotes", services.on("pacenotes") ? recce.brief() : null);
        return m;
    }

    public Map<String, Object> dashSnapshot() {
        Config c = cfg;
        double now = Mono.now();
        Map<String, Object> ecu, link, counts;
        double ecuT, rate;
        synchronized (st) {
            ecu = st.ecu;
            ecuT = st.ecuT;
            link = st.link;
            counts = st.counts;
            rate = st.rateHz;
        }
        Double age = ecuT < 0 ? null : Math.round((now - ecuT) * 100) / 100.0;
        boolean fresh = age != null && age < c.staleS;
        Double spd = speedMph();
        Map<String, Object> ind = Json.obj("ecu", fresh, "wifi", pf.networkUp(),
                "gps", c.speedSource.equals("gps") || c.tracker ? gpsFresh() : null,
                "aws", c.tracker ? tracker.awsOk() : null, "cam", camOk(), "ip", pf.localIp());
        return Json.obj("link", link, "mode", c.mode, "rate_hz", fresh ? Math.round(rate * 10) / 10.0 : 0,
                "counts", counts, "age_s", age, "fresh", fresh, "ecu", fresh ? ecu : null,
                "alarms", fresh ? Speeduino.alarms(ecu, c) : Collections.emptyList(),
                "speed", spd == null ? null : (double) Math.round(spd), "cam", null, "log", logger.status(),
                "ind", ind, "camera", cameraBrief(), "theme", st.theme, "net", null, "time", System.currentTimeMillis() / 1000.0,
                "run_id", runId, "alert", alert(), "cfg_rev", dashRev(c), "camctl", camControls(), "batteries", batteries(), "mo", motion.now(), "gpsd", gpsDash());
    }

    private Config revOf;
    private String rev;

    /** Changes when a dashboard setting changes: the dashboards reload. */
    private String dashRev(Config c) {
        synchronized (revLock) {
            if (c != revOf) {
                Map<String, Object> m = new java.util.LinkedHashMap<>(c.dashPublic(""));
                m.remove("theme");
                m.put("afr", Arrays.asList(c.afrLean, c.afrLeanTps, c.afrLeanRpm, c.launchByte, c.squirts));
                rev = Integer.toHexString(Json.write(m).hashCode());
                revOf = c;
            }
            return rev;
        }
    }

    /** The dashboard's layout for AWS (field dash): what a web view needs to draw the same dash. */
    Map<String, Object> dashLayout() {
        Config c = cfg;
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("rev", dashRev(c));
        m.put("tiles", c.dashTiles.isEmpty() ? "stock" : c.dashTiles);
        m.put("lamps", c.dashLamps);
        m.put("source", c.source());
        m.put("show_gear", c.showGear);
        m.put("speed_source", c.speedSource);
        m.put("speed_unit", c.speedUnit);
        m.put("shift_start", c.shiftStart);
        m.put("shift_rpm", c.shiftRpm);
        m.put("rev_scale", c.revScale);
        m.put("alarms", Json.obj("coolant_warn", c.coolantWarn, "coolant_alarm", c.coolantAlarm, "iat_warn", c.iatWarn,
                "battery_low", c.batteryLow, "afr_lean", c.afrLean, "afr_lean_tps", c.afrLeanTps, "afr_lean_rpm", c.afrLeanRpm));
        m.put("launch_byte", c.launchByte);
        m.put("squirts", c.squirts);
        return m;
    }

    /** GPS values the dashboard's gauges can show. */
    private Map<String, Object> gpsDash() {
        Fix f = lastFix;
        if (f == null || !gpsFresh()) return null;
        return Json.obj("mph", Math.round(f.speedMph() * 10) / 10.0, "kmh", Math.round(f.speedMs * 36) / 10.0,
                "course", f.course, "alt", f.alt, "sats", f.sats);
    }

    private static String utc(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    /** Everything for the settings and status page. */
    public Map<String, Object> status() {
        Config c = cfg;
        Map<String, Object> d = dashSnapshot();
        Fix f = lastFix;
        NmeaGps eg = extGps;
        SimDrive sd = simDrive;
        Map<String, Object> g = Json.obj("source", c.gpsSource,
                "receiver", sd != null ? String.format(Locale.ROOT, "simulated drive (%.1f km laps)", sd.lapM() / 1000) : eg == null ? null : eg.name,
                "rate_hz", sd != null ? (Object) (Math.round(sd.rateHz() * 10) / 10.0) : eg == null ? null : Math.round(eg.rateHz() * 10) / 10.0,
                "state", gpsFresh() ? "fix" : gpsState, "message", gpsMessage,
                "sats", f != null && gpsFresh() ? f.sats : gpsSatsSeen, "hdop", f == null ? null : f.hdop,
                "lat", f == null ? null : f.lat, "lon", f == null ? null : f.lon,
                "speed_mph", f == null || !gpsFresh() ? null : Math.round(f.speedMph() * 10) / 10.0,
                "alt", f == null ? null : f.alt, "age_s", f == null ? null : Math.round((Mono.now() - f.mono) * 10) / 10.0,
                "time_utc", f == null ? null : utc(f.utcMs));
        Map<String, Object> tr = trip.snapshot();
        return Json.obj("version", VERSION, "run_id", runId, "link", d.get("link"), "fresh", d.get("fresh"),
                "rate_hz", d.get("rate_hz"), "counts", d.get("counts"), "age_s", d.get("age_s"), "ecu", d.get("ecu"),
                "alarms", d.get("alarms"), "obd", link instanceof ObdLink ? ((ObdLink) link).info() : null, "can", link instanceof CanLink ? ((CanLink) link).info() : null, "gps", g, "motion", motion.status(), "gears", gears.status(), "upload", uploader.status(), "aws", tracker.status(), "log", logger.status(),
                "log_dir", logger.dir().getAbsolutePath(), "trip", Json.obj("total_m", tr.get("total_m"),
                        "inter", tr.get("inter"), "stage", tr.get("stage"), "units", tr.get("units")),
                "network", Json.obj("up", pf.networkUp(), "ip", pf.localIp(), "dash_port", dashPort(), "trip_port", tripPort()),
                "settings", c.toMap(false), "backup", backup.status(), "car_name", carName.status(), "source", c.source(), "camera", cameraBrief(1), "camera2", cameraBrief(2),
                "video", videoInfo(),
                "services", services.status(System.currentTimeMillis()));
    }

    /** RallyDash's own server addresses and names, in the settings: no use to an owner (2.18.1). */
    private static final String[] SERVER_KEYS = {"aws_host", "client_id", "topic", "thing_name", "register_url",
            "s3_bucket", "s3_region", "s3_prefix", "cred_host", "role_alias"};

    /**
     * 2.18.1: the status for whoever is asking. RallyDash's admin (signed in on the account site, managing a car of their
     * own) gets the AWS and video server addresses, to look into a problem; anyone else's hasn't got them in it at all.
     * An address the owner typed in (their own video server) stays in the settings: it's theirs to change.
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> statusFor(Http.Request req) {
        Map<String, Object> m = new java.util.LinkedHashMap<>(status());
        m.put("setup_needed", !cfg.setupDone && "browser".equals(req.who));   // the setup is done from a laptop: the tablets show their page
        m.put("diagnostics", req.admin);
        m.put("storage_set", !cfg.s3Bucket.isEmpty() && !cfg.credHost.isEmpty());
        if (req.admin) return m;
        without(m, "aws", "host", "client_id", "topic", "last_message");
        without(m, "upload", "bucket");
        without(m, "settings", SERVER_KEYS);
        without(m, "video", "url", "auto");
        without((Map<String, Object>) m.get("video"), "cam2", "url", "auto");
        return m;
    }

    @SuppressWarnings("unchecked")
    private static void without(Map<String, Object> m, String part, String... keys) {
        if (!(m.get(part) instanceof Map)) return;
        Map<String, Object> c = new java.util.LinkedHashMap<>((Map<String, Object>) m.get(part));
        for (String k : keys) c.remove(k);
        m.put(part, c);
    }

    /** An answer whose messages may name a server ("cannot reach ..."): for anyone but RallyDash's admin, it says RallyDash. */
    private void answer(Http.Request req, Http.Response res, Object o) throws IOException {
        String j = Json.write(o);
        Config c = cfg;
        if (!req.admin)
            for (String host : new String[]{c.awsHost, c.credHost, c.s3Bucket}) if (host.length() > 5) j = j.replace(host, "RallyDash");
        res.send(200, "application/json; charset=utf-8", j.getBytes(StandardCharsets.UTF_8), null);
    }

    // ------------------------------------------------------------------ settings changes
    static final Set<String> LINK_KEYS = new HashSet<>(Arrays.asList("link", "bt_device", "usb_device", "obd_device", "can_device", "can_ecu", "can_kbit", "can_map", "baud", "mode", "poll_hz",
            "reply_timeout_ms", "expect_length", "stale_s", "request", "launch_byte", "squirts_per_cycle"));

    /** Applies a change from the settings page. Returns a message; IllegalArgumentException when refused. */
    public synchronized String changeSettings(Map<String, Object> m) throws IOException {
        Config old = cfg;
        Config c = old.copy();
        m.remove("pin");
        m.remove("admin_recovery");
        if (m.containsKey("admin_pin")) {
            String np = String.valueOf(m.get("admin_pin")).trim();
            if (np.isEmpty()) m.remove("admin_pin");                  // can't be removed, only changed
            else if (!AdminPin.valid(np)) throw new IllegalArgumentException("The admin PIN must be 6 to 12 digits");
        }
        c.apply(m, true);
        // before the setting itself, so a camera asking at this moment doesn't find it on but old
        if (RecSwitch.records(c.cameraDoes) && !RecSwitch.records(old.cameraDoes)
                || RecSwitch.records(c.cameraDoes2) && !RecSwitch.records(old.cameraDoes2)) recSwitch.pressed();
        c.save(cfgFile);
        cfg = c;
        if (backup != null) backup.changed();
        st.theme = c.theme;
        boolean linkChanged = false;
        for (String k : m.keySet()) if (LINK_KEYS.contains(k)) linkChanged = true;
        if (!linkKind(c).equals(linkKind(old))) {
            // a Speeduino, an OBD-II and a CAN link are different kinds: start the other kind afresh
            link.shutdown();
            synchronized (st) { st.ecu = null; st.raw = null; st.ecuT = -1; st.rateHz = 0; }
            link = makeLink(c);
            link.start();
        } else if (linkChanged) link.reconfigure(c);
        else link.reconfigureQuiet(c);
        if (!c.gpsSource.equals(old.gpsSource)) {
            lastFix = null;
            gpsState = "waiting";
            gpsMessage = "Switching to the " + c.gpsSource + " GPS";
        }
        startExtGps(c);
        logger.reconfigure(c);
        motion.reconfigure(c);
        gears.reconfigure(c);
        uploader.reconfigure(c);
        if (carName != null) carName.reconfigure(c);
        if (apps != null) apps.reconfigure(c);
        tracker.reconfigure(c);
        trip.reconfigure(c);
        pf.settingsChanged(c);
        boolean ports = c.dashPort != old.dashPort || c.tripPort != old.tripPort;
        Log.i("settings changed: " + String.join(", ", m.keySet()));
        return ports ? "Saved. The new port works after the app is restarted." : "Saved";
    }

    public synchronized void setTheme(String t) throws IOException {
        Map<String, Object> m = Json.obj("theme", t);
        changeSettings(m);
    }

    // ------------------------------------------------------------------ pages: the dashboard server (8080)
    private static final Map<String, String> TYPES = new java.util.HashMap<>();
    static {
        TYPES.put("html", "text/html; charset=utf-8");
        TYPES.put("woff2", "font/woff2");
        TYPES.put("css", "text/css");
        TYPES.put("js", "application/javascript");
        TYPES.put("png", "image/png");
        TYPES.put("svg", "image/svg+xml");
    }

    private static Map<String, String> header(String k, String v) {
        Map<String, String> m = new java.util.HashMap<>();
        m.put(k, v);
        return m;
    }

    private boolean asset(Http.Response res, String name) throws IOException {
        byte[] b;
        try {
            b = pf.asset(name);
        } catch (IOException e) {
            return false;
        }
        String ext = name.substring(name.lastIndexOf('.') + 1);
        String type = TYPES.containsKey(ext) ? TYPES.get(ext) : "application/octet-stream";
        res.send(200, type, b, name.startsWith("fonts/") ? header("Cache-Control", "max-age=86400") : null);
        return true;
    }

    private boolean allowed(Http.Request req, Map<String, Object> body, Http.Response res) throws IOException {
        if (req.local()) return true;
        Config c = cfg;
        if (c.adminPin.isEmpty()) {
            res.json(403, Json.obj("ok", false, "message",
                    "Settings can only be changed on the controller itself. To allow it from a paired tablet, set an admin PIN there first."));
            return false;
        }
        String why = pins.check(c.adminPin, Json.str(body, "pin", ""));
        if (why != null) {
            res.json(403, Json.obj("ok", false, "message", why));
            return false;
        }
        return true;
    }

    void dashPage(Http.Request req, Http.Response res) throws IOException {
        String p = req.path;
        if (pacenotesRoute(req, res)) return;
        if (req.method.equals("GET")) {
            switch (p) {
                case "/":
                    // a laptop or phone browser is for setting up: settings (or the setup, until it's done).
                    // The dash tablet (the RallyDash app) gets the dashboard.
                    if ("browser".equals(req.who)) {
                        res.send(302, "text/plain", new byte[0], header("Location", cfg.setupDone ? "/settings" : "/setup"));
                        return;
                    }
                    asset(res, "dashboard.html");
                    return;
                case "/dashboard": case "/dashboard.html": asset(res, "dashboard.html"); return;
                case "/home": case "/home.html": asset(res, "home.html"); return;
                case "/api/home": res.json(200, home(req)); return;
                case "/status": case "/settings": case "/settings.html": asset(res, "settings.html"); return;
                case "/design": case "/design.html": asset(res, "design.html"); return;
                case "/setup": case "/setup.html": asset(res, "setup.html"); return;
                case "/api/layouts": res.json(200, Json.obj("source", cfg.source(), "current", Layouts.fromConfig(cfg), "stock", Layouts.stock(cfg),
                        "local", layouts.list(), "library", !cfg.s3Bucket.isEmpty() && Certs.present(new File(pf.filesDir(), "certs")))); return;
                case "/api/layouts/get": {
                    Map<String, Object> l = layouts.get(req.param("name") == null ? "" : req.param("name"));
                    if (l == null) res.json(404, Json.obj("ok", false, "message", "no such layout"));
                    else res.json(200, Json.obj("ok", true, "layout", l));
                    return;
                }
                case "/api/backup":
                    try {
                        res.json(200, Json.obj("ok", true, "status", backup.status(), "items", backup.list(cfg)));
                    } catch (IOException | RuntimeException e) {
                        res.json(200, Json.obj("ok", false, "status", backup.status(), "message", e.getMessage()));
                    }
                    return;
                case "/api/layouts/library":
                    try {
                        res.json(200, Json.obj("ok", true, "items", Layouts.cloudList(uploader)));
                    } catch (IOException | RuntimeException e) {
                        res.json(200, Json.obj("ok", false, "message", e.getMessage()));
                    }
                    return;
                case "/api/config": {
                    // the controller's own screen goes to /setup until this phone is set up (displays never do)
                    Map<String, Object> m = new java.util.LinkedHashMap<>(cfg.dashPublic(runId));
                    m.put("version", VERSION);      // 2.24.0: the dashboard shows it for a few seconds
                    m.put("setup_needed", !cfg.setupDone && "browser".equals(req.who));   // the setup is done from a laptop: the tablets show their page
                    res.json(200, m);
                    return;
                }
                case "/api/state": res.json(200, dashSnapshot()); return;
                case "/api/stream": stream(req, res, 1.0 / cfg.uiHz, this::dashSnapshot); return;
                case "/api/status": answer(req, res, statusFor(req)); return;
                case "/api/raw": {
                    String hex = ecuHex(255);
                    synchronized (st) {
                        res.json(200, Json.obj("ecu", hex.isEmpty() ? null : hex,
                                "age_s", st.ecuT < 0 ? null : Math.round((Mono.now() - st.ecuT) * 1000) / 1000.0,
                                "length", st.raw == null ? null : st.raw.length));
                    }
                    return;
                }
                case "/api/log": {
                    long after = 0;
                    try { after = Long.parseLong(req.param("after") == null ? "0" : req.param("after")); } catch (NumberFormatException ignored) {}
                    answer(req, res, Log.since(after));
                    return;
                }
                case "/api/health": res.json(200, Json.obj("text", health.text())); return;
                case "/api/can": res.json(200, CanMap.describe()); return;
                case "/api/devices":
                    res.json(200, Json.obj("bluetooth", pf.btDevices(), "usb", pf.usbDevices(),
                            "ble", "1".equals(req.param("ble")) ? pf.bleScan(5000) : null));
                    return;
                case "/api/bluetooth":
                    res.json(200, pf.bluetooth() == null ? Json.obj("ok", false, "message", "No Bluetooth here") : pf.bluetooth().status());
                    return;
                case "/api/certs": {
                    List<Object> out = new ArrayList<>();
                    File dir = new File(pf.filesDir(), "certs");
                    if (Certs.present(dir)) for (String[] x : Certs.check(dir)) out.add(Json.obj("level", x[0], "text", x[1]));
                    res.json(200, Json.obj("present", Certs.present(dir), "checks", out));
                    return;
                }
                case "/logs": case "/logs/": asset(res, "runs.html"); return;
                case "/api/runs": res.json(200, runsInfo()); return;
                case "/logs/viewer":
                    // the same page, to keep on a computer: it opens downloaded runs without the car (2.27.0)
                    res.send(200, "text/html; charset=utf-8", pf.asset("runs.html"), header("Content-Disposition", "attachment; filename=\"rallydash-viewer.html\""));
                    return;
                case "/apps": case "/apps.html": asset(res, "apps.html"); return;
                case "/api/apps": res.json(200, appsInfo()); return;
                default:
                    if (p.startsWith("/apps/") && p.endsWith(".apk")) {
                        // one of the car's apps, for a tablet or the camera phone to install
                        String app = p.substring(6, p.length() - 4);
                        if (app.equals("controller") && !req.local()) {
                            res.text(404, "text/plain; charset=utf-8", "The controller app comes from the car's set-up link on your RallyDash account");
                            return;
                        }
                        File f = java.util.Arrays.asList(AppStore.APPS).contains(app) ? apps.file(app) : null;
                        if (f == null) { res.text(404, "text/plain; charset=utf-8", "Not here: this car doesn't have that app, or it hasn't arrived yet"); return; }
                        Log.i("apps: " + AppStore.name(app) + " to " + (req.remote == null ? "?" : req.remote.getHostAddress()));
                        res.file(f, "application/vnd.android.package-archive", apps.fileName(app));
                        return;
                    }
                    if (p.startsWith("/fonts/") && p.indexOf("..") < 0 && asset(res, p.substring(1))) return;
                    if (p.equals("/fields.js") && asset(res, "fields.js")) return;
                    if (p.equals("/batteries.js") && asset(res, "batteries.js")) return;
                    if (p.equals("/btpair.js") && asset(res, "btpair.js")) return;
                    if (p.equals("/qrcode.js") && asset(res, "qrcode.js")) return;
                    if (p.startsWith("/logs/")) {
                        String name = p.substring(6);
                        File f = new File(logger.dir(), name);
                        if (DataLogger.isLog(name) && f.isFile()) {
                            res.file(f, "text/csv; charset=utf-8", name);
                            return;
                        }
                        if (name.matches("\\d{8}-\\d{6}\\.zip")) {
                            // a whole run (2.27.0)
                            String run = name.substring(0, 15);
                            List<File> files = new ArrayList<>();
                            for (File x : DataLogger.allFiles(logger.dir())) if (DataLogger.stampOf(x.getName()).equals(run)) files.add(x);
                            if (!files.isEmpty()) {
                                Thread me = Thread.currentThread();
                                int usual = me.getPriority();
                                me.setPriority(Thread.MIN_PRIORITY);    // packing it can wait for tracking and the screens
                                try { res.zip(files, LOGS_README, "rallydash-" + name); } finally { me.setPriority(usual); }
                                return;
                            }
                        }
                    }
                    res.text(404, "text/plain", "not found");
                    return;
            }
        }
        if (!req.method.equals("POST")) {
            res.text(400, "text/plain", "bad request");
            return;
        }
        if (p.equals("/api/secrets")) {
            secrets(req, res);
            return;
        }
        if (p.equals("/api/apps/check")) {
            apps.now();
            res.json(200, Json.obj("ok", true, "message", "Checking for new versions"));
            return;
        }
        Map<String, Object> body;
        try {
            body = req.body.length == 0 ? Json.obj() : Json.parseObject(req.text());
        } catch (IllegalArgumentException e) {
            res.json(400, Json.obj("ok", false, "message", "bad request"));
            return;
        }
        if (p.equals("/api/register")) {
            if (!allowed(req, body, res)) return;
            register(body, res);
            return;
        }
        if (p.equals("/api/camctl")) {
            // the dashboard's camera buttons (2.11.0): as harmless as the theme, so no PIN
            res.json(200, camButton(body));
            return;
        }
        if (p.equals("/api/theme")) {
            // the screens' day/night: harmless, so no PIN (as pidash)
            String t = Json.str(body, "theme", "");
            if (t.equals("toggle")) t = cfg.theme.equals("night") ? "day" : "night";
            if (!t.equals("day") && !t.equals("night")) {
                res.json(400, Json.obj("ok", false, "message", "theme must be day, night or toggle"));
                return;
            }
            setTheme(t);
            res.json(200, Json.obj("ok", true, "theme", t));
            return;
        }
        if (p.equals("/api/upload")) {
            if (!allowed(req, body, res)) return;
            uploader.now();
            res.json(200, Json.obj("ok", true, "message", "Uploading now"));
            return;
        }
        if (p.equals("/api/motion")) {
            if (!allowed(req, body, res)) return;
            try {
                res.json(200, Json.obj("ok", true, "message", motion.command(Json.str(body, "cmd", ""))));
            } catch (IllegalArgumentException e) {
                res.json(400, Json.obj("ok", false, "message", e.getMessage()));
            }
            return;
        }
        if (p.equals("/api/gears")) {
            if (!allowed(req, body, res)) return;
            try {
                res.json(200, Json.obj("ok", true, "message", gears.command(body)));
            } catch (IllegalArgumentException e) {
                res.json(400, Json.obj("ok", false, "message", e.getMessage()));
            }
            return;
        }
        if (p.equals("/api/bluetooth")) {
            if (!allowed(req, body, res)) return;
            try {
                if (pf.bluetooth() == null) throw new IllegalArgumentException("No Bluetooth here");
                res.json(200, pf.bluetooth().command(body));
            } catch (IllegalArgumentException e) {
                res.json(400, Json.obj("ok", false, "message", e.getMessage()));
            }
            return;
        }
        if (p.equals("/api/backup")) {
            if (!allowed(req, body, res)) return;
            String a = Json.str(body, "action", "");
            try {
                if (a.equals("now")) {
                    backup.save(cfg);
                    res.json(200, Json.obj("ok", true, "message", "Backed up"));
                } else if (a.equals("restore")) {
                    res.json(200, Json.obj("ok", true, "message", restore(Json.str(body, "name", "latest"))));
                } else {
                    res.json(400, Json.obj("ok", false, "message", "unknown action " + a));
                }
            } catch (IOException e) {
                res.json(200, Json.obj("ok", false, "message", e.getMessage()));
            } catch (IllegalArgumentException e) {
                res.json(400, Json.obj("ok", false, "message", e.getMessage()));
            }
            return;
        }
        if (p.equals("/api/layouts")) {
            if (!allowed(req, body, res)) return;
            layoutCmd(body, res);
            return;
        }
        if (p.equals("/api/end_run")) {
            endRun();
            res.json(200, Json.obj("ok", true));
            return;
        }
        if (p.equals("/api/crew_ok")) {
            res.json(200, Json.obj("ok", crewOk()));
            return;
        }
        if (p.equals("/api/camera")) {
            // the camera phone: its status in, the overlay's data out (about 5 times a second)
            Map<String, Object> camBody = req.method.equals("POST") && req.body.length > 0 ? Json.parseObject(req.text()) : null;
            res.json(200, cameraFeed(camBody, req.remote == null ? null : req.remote.getHostAddress()));
            return;
        }
        if (p.equals("/api/settings")) {
            if (!allowed(req, body, res)) return;
            try {
                res.json(200, Json.obj("ok", true, "message", changeSettings(body)));
            } catch (IllegalArgumentException e) {
                res.json(400, Json.obj("ok", false, "message", e.getMessage()));
            }
            return;
        }
        res.json(404, Json.obj("ok", false, "message", "not found"));
    }

    /** POST /api/secrets: the text of the ESP32's Secrets.h (from the settings page's file picker). */
    private void secrets(Http.Request req, Http.Response res) throws IOException {
        Map<String, Object> pinBody = Json.obj("pin", req.headers.getOrDefault("x-pin", ""));
        if (!allowed(req, pinBody, res)) return;
        Map<String, String> s = Certs.parseSecrets(req.text());
        List<Object> found = new ArrayList<>();
        String[][] what = {{"ca", "Amazon root CA"}, {"cert", "device certificate"}, {"key", "private key"},
                {"host", "server address"}, {"thing", "thing name"}, {"topic", "topic"}, {"vehicle_name", "vehicle"}};
        for (String[] w : what) {
            String v = s.get(w[0]);
            if (v == null && (w[0].equals("topic") || w[0].equals("vehicle_name"))) continue;    // optional
            found.add(Json.obj("item", w[1], "found", v != null,
                    "value", v == null ? null : (w[0].equals("ca") || w[0].equals("cert") || w[0].equals("key") ? s.get(w[0] + "_name") : v)));
        }
        if (s.get("ca") == null || s.get("cert") == null || s.get("key") == null) {
            res.json(400, Json.obj("ok", false, "message", "Secrets.h is missing some pieces (below)", "found", found));
            return;
        }
        File dir = new File(pf.filesDir(), "certs");
        Certs.write(dir, s.get("ca"), s.get("cert"), s.get("key"));
        List<Object> checks = new ArrayList<>();
        boolean bad = false;
        for (String[] x : Certs.check(dir)) {
            checks.add(Json.obj("level", x[0], "text", x[1]));
            if (x[0].equals("fail")) bad = true;
        }
        Map<String, Object> change = Json.obj();
        if (s.get("host") != null) change.put("aws_host", s.get("host"));
        if (s.get("thing") != null) change.put("thing_name", s.get("thing"));
        // a car set up with aws/new-vehicle.ps1: its own client ID and topic, and its name
        if (s.get("client_id") != null) change.put("client_id", s.get("client_id"));
        if (s.get("topic") != null) change.put("topic", s.get("topic"));
        if (s.get("vehicle_name") != null) change.put("vehicle_name", s.get("vehicle_name"));
        // and, from a newer new-vehicle.ps1, the log bucket and credentials endpoint (log upload and backups)
        if (s.get("s3_bucket") != null) change.put("s3_bucket", s.get("s3_bucket"));
        if (s.get("cred_host") != null) change.put("cred_host", s.get("cred_host"));
        if (s.get("role_alias") != null) change.put("role_alias", s.get("role_alias"));
        if (s.get("region") != null) change.put("s3_region", s.get("region"));
        if (!change.isEmpty()) {
            try { changeSettings(change); } catch (IllegalArgumentException ignored) {}
        } else {
            tracker.reconfigure(cfg);
        }
        uploader.reconfigure(cfg);
        Log.i("certificates imported from Secrets.h" + (bad ? " (they do not load)" : ""));
        res.json(bad ? 400 : 200, Json.obj("ok", !bad, "message", bad ? "Imported, but they do not load (below)"
                : "Imported. Delete the copy of Secrets.h from this device.", "found", found, "checks", checks));
    }

    /**
     * POST /api/register {code, replace}: registers this controller as a car with a code from the Rally Tracker web
     * app. This phone makes its own key; the service sends back the certificate and the car's settings.
     */
    private void register(Map<String, Object> body, Http.Response res) throws IOException {
        String code = Json.str(body, "code", "");
        if (!Registration.plausible(code)) {
            res.json(400, Json.obj("ok", false, "message", "A registration code is 12 letters and digits, like ABCD-EFGH-JKMN"));
            return;
        }
        File dir = new File(pf.filesDir(), "certs");
        if (Certs.present(dir) && !Boolean.TRUE.equals(body.get("replace"))) {
            res.json(409, Json.obj("ok", false, "replace", true, "message", "This controller is already " +
                    (cfg.vehicleName.isEmpty() ? "a car" : cfg.vehicleName) + ". Registering makes it a different car: its tracking moves to the new one."));
            return;
        }
        String url = cfg.registerUrl.isEmpty() ? Registration.DEFAULT_URL : cfg.registerUrl;
        Map<String, Object> j;
        Registration.Request rq;
        try {
            rq = Registration.newRequest();
            j = Registration.send(url, code, rq, VERSION);
        } catch (java.security.GeneralSecurityException e) {
            res.json(500, Json.obj("ok", false, "message", "Couldn't make this phone's key: " + e.getMessage()));
            return;
        } catch (IOException e) {
            Log.w("registration: " + url + ": " + e);
            res.json(502, Json.obj("ok", false, "message", "Couldn't reach the registration service (" + e.getMessage()
                    + "). Check this controller has internet."));
            return;
        }
        if (!Boolean.TRUE.equals(j.get("ok")) || Json.str(j, "certificate_pem", null) == null) {
            res.json(400, Json.obj("ok", false, "message", Json.str(j, "message", "Not registered")));
            return;
        }
        String ca = Json.str(j, "ca_pem", null);
        if (ca == null && new File(dir, Certs.CA).isFile()) ca = Files.read(new File(dir, Certs.CA));
        if (ca == null) { res.json(502, Json.obj("ok", false, "message", "The registration service sent no root certificate")); return; }
        Certs.write(dir, ca, Json.str(j, "certificate_pem", ""), rq.keyPem);
        List<Object> checks = new ArrayList<>();
        boolean bad = false;
        for (String[] x : Certs.check(dir)) {
            checks.add(Json.obj("level", x[0], "text", x[1]));
            if (x[0].equals("fail")) bad = true;
        }
        Map<String, Object> change = Json.obj("tracker", true);
        String[][] keys = {{"aws_host", "aws_host"}, {"thing_name", "thing_name"}, {"client_id", "client_id"}, {"topic", "topic"},
                {"vehicle_name", "vehicle_name"}, {"s3_bucket", "s3_bucket"}, {"cred_host", "cred_host"}, {"role_alias", "role_alias"},
                {"region", "s3_region"}};
        for (String[] k : keys) {
            String v = Json.str(j, k[0], null);
            if (v != null && !v.isEmpty()) change.put(k[1], v);
        }
        try {
            changeSettings(change);
        } catch (IllegalArgumentException e) {
            Log.w("registration: settings not all taken: " + e.getMessage());
        }
        uploader.reconfigure(cfg);
        services.markManaged();                // its services come from the account from now on
        carName.reconfigure(cfg);
        carName.now();
        Log.i("registered as " + cfg.vehicleName + " (" + cfg.thingName + ")" + (bad ? ", but the certificate does not load" : ""));
        res.json(bad ? 500 : 200, Json.obj("ok", !bad, "message", bad ? "Registered, but the certificate doesn't load (below)"
                : "Registered as " + cfg.vehicleName, "vehicle_name", cfg.vehicleName, "thing_name", cfg.thingName, "checks", checks));
    }

    private interface Snap { Map<String, Object> get(); }

    private void stream(Http.Request req, Http.Response res, double period, Snap snap) {
        try {
            OutputStream o = res.stream();
            o.write("retry: 1000\n\n".getBytes(StandardCharsets.UTF_8));
            while (!stopping) {
                if (req.device != null) req.device.seen = System.currentTimeMillis();     // one long request: still here
                o.write(("data: " + Json.write(snap.get()) + "\n\n").getBytes(StandardCharsets.UTF_8));
                o.flush();
                Thread.sleep((long) (period * 1000));
            }
        } catch (IOException | InterruptedException ignored) {
            // the page was closed
        }
    }

    /** The runs, newest first, for the Runs page: each one's files, and roughly how long it lasted. */
    private Map<String, Object> runsInfo() {
        Object current = logger.status().get("run");
        Map<String, Map<String, Object>> runs = new java.util.TreeMap<>(java.util.Collections.reverseOrder());
        SimpleDateFormat stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT);
        for (File f : DataLogger.allFiles(logger.dir())) {
            String n = DataLogger.stampOf(f.getName()), kind = f.getName().substring(0, f.getName().indexOf('-'));
            Map<String, Object> r = runs.get(n);
            if (r == null) runs.put(n, r = Json.obj("run", n, "current", n.equals(current), "seconds", 0L, "files", Json.obj()));
            @SuppressWarnings("unchecked") Map<String, Object> files = (Map<String, Object>) r.get("files");
            files.put(kind.equals("pidash") ? "engine" : kind, Json.obj("name", f.getName(), "bytes", f.length()));
            try {
                // from its start to when a file was last written to
                long s = (f.lastModified() - stamp.parse(n).getTime()) / 1000;
                if (s > (Long) r.get("seconds")) r.put("seconds", s);
            } catch (java.text.ParseException ignored) { }
        }
        Config c = cfg;
        return Json.obj("runs", new ArrayList<Object>(runs.values()), "logging", !c.log.equals("off"), "theme", c.theme, "free_mb", (long) Files.freeMb(logger.dir()),
                "max_mb", (long) c.logMaxMb, "folder", logger.dir().getAbsolutePath());
    }

    /** Goes in each downloaded run: what its files and columns are, for a spreadsheet or another program. */
    private static final String LOGS_README = String.join("\r\n",
            "RallyDash run",
            "",
            "To see it on a map with graphs: open the Runs page on the controller (or the viewer saved from it) and choose",
            "\"Open downloaded files\", then this zip.",
            "",
            "Every row has t_ms: the time in UTC milliseconds on the controller's clock. Use it to line the files up.",
            "",
            "gps-...csv     every GPS fix. lat and long in degrees, speed_mph, course in degrees, alt in metres, sats is satellites,",
            "               hdop is the accuracy (lower is better), used is 0 for a fix that was too poor to use.",
            "motion-...csv  the motion sensors, about 100 rows a second.",
            "               long_g: + accelerating, - braking.   lat_g: + in a left-hand bend, - in a right-hand one.",
            "               vert_g: 1.0 on a smooth road.   yaw_dps: turning, degrees a second, + to the left.",
            "               ax to gz_dps are the phone's own readings.   mounted is 0 while the phone was out of place: leave those rows out.",
            "pidash-...csv  the engine. rpm, tps_pct is the throttle, map_kpa, afr, clt_c is the coolant, speed is in mph.",
            "stage-...csv   the stage timer: when each stage was armed, started and finished.",
            "");

    // ------------------------------------------------------------------ pages: the trip meter (8090, as pitrip)
    /**
     * The pacenotes page and its API, on both the controller's and the trip meter's port (so the trip tablet, the
     * controller's own screen and the account site's Manage controller all reach it). Only with the Pacenotes service.
     */
    boolean pacenotesRoute(Http.Request req, Http.Response res) throws IOException {
        String p = req.path;
        if (!p.equals("/pacenotes") && !p.equals("/pacenotes.html") && !p.equals("/api/pacenotes")) return false;
        if (!services.on("pacenotes")) {
            String why = "Pacenotes is a RallyDash service: add it for this car (it needs the Trip meter) on your account's Services page";
            if (p.startsWith("/api/")) res.json(402, Json.obj("ok", false, "error", "not_subscribed", "service", "pacenotes", "message", why));
            else res.send(402, "text/html; charset=utf-8", ("<!doctype html><meta name=viewport content='width=device-width'><body style='background:#000;color:#FFB31A;font:20px sans-serif;padding:24px'>"
                    + why + "</body>").getBytes(StandardCharsets.UTF_8), null);
            return true;
        }
        if (req.method.equals("GET")) {
            if (p.equals("/api/pacenotes")) {
                // with the trip meter's stage list, to choose from
                Map<String, Object> a = recce.all(), ts = trip.snapshot();
                List<Object> names = new ArrayList<>();
                if (ts.get("stages") instanceof List) for (Object o : (List<?>) ts.get("stages"))
                    if (o instanceof Map && ((Map<?, ?>) o).get("name") != null) names.add(String.valueOf(((Map<?, ?>) o).get("name")));
                a.put("trip_stages", names);
                a.put("stage_now", ((Map<?, ?>) ts.get("stage")).get("name"));
                res.json(200, a);
            }
            else asset(res, "pacenotes.html");
            return true;
        }
        if (req.method.equals("POST") && p.equals("/api/pacenotes")) {
            try {
                Map<String, Object> body = Json.parseObject(req.body.length == 0 ? "{}" : req.text());
                boolean running = "running".equals(((Map<?, ?>) trip.snapshot().get("stage")).get("state"));
                String m = recce.command(body, trip.total(), running);
                res.json(200, Json.obj("ok", true, "message", m, "run", recce.brief()));
            } catch (IllegalArgumentException e) {
                res.json(400, Json.obj("ok", false, "message", e.getMessage()));
            }
            return true;
        }
        return false;
    }

    void tripPage(Http.Request req, Http.Response res) throws IOException {
        String p = req.path;
        if (pacenotesRoute(req, res)) return;
        if (req.method.equals("GET")) {
            if (p.equals("/") || p.equals("/index.html") || p.equals("/trip")) { asset(res, "trip.html"); return; }
            if (p.startsWith("/fonts/") && p.indexOf("..") < 0 && asset(res, p.substring(1))) return;
            if (p.equals("/batteries.js") && asset(res, "batteries.js")) return;
            if (p.equals("/api/state")) { res.json(200, trip.snapshot()); return; }
            if (p.equals("/api/remote")) { res.json(200, remote.state()); return; }
            if (p.equals("/api/stream")) { stream(req, res, 0.2, this::tripSnapshot); return; }
            if (p.equals("/api/events")) {
                try {
                    if (!Backup.usable(cfg) || !Certs.present(new File(pf.filesDir(), "certs"))) throw new IOException("Needs the car's RallyDash identity (register it first)");
                    res.json(200, Json.obj("ok", true, "items", StageLists.list(uploader)));
                } catch (IOException | RuntimeException e) {
                    res.json(200, Json.obj("ok", false, "message", e.getMessage()));
                }
                return;
            }
            if (p.equals("/api/log.csv")) {
                res.send(200, "text/csv; charset=utf-8", trip.csv().getBytes(StandardCharsets.UTF_8),
                        header("Content-Disposition", "attachment; filename=\"pitrip-log.csv\""));
                return;
            }
            res.json(404, Json.obj("error", "not found"));
            return;
        }
        if (req.method.equals("POST") && p.equals("/api/crew_ok")) {
            res.json(200, Json.obj("ok", crewOk()));
            return;
        }
        if (req.method.equals("POST") && p.equals("/api/remote")) {
            try {
                Map<String, Object> body = Json.parseObject(req.body.length == 0 ? "{}" : req.text());
                res.json(200, Json.obj("ok", true, "message", remoteCmd(body)));
            } catch (IllegalArgumentException e) {
                res.json(400, Json.obj("ok", false, "message", e.getMessage()));
            }
            return;
        }
        if (req.method.equals("POST") && p.equals("/api/camctl")) {
            res.json(200, camButton(Json.parseObject(req.body.length == 0 ? "{}" : req.text())));
            return;
        }
        if (req.method.equals("POST") && p.equals("/api/crew_msg")) {
            try {
                Map<String, Object> body = Json.parseObject(req.body.length == 0 ? "{}" : req.text());
                res.json(200, Json.obj("ok", true, "message", crewMessage(Json.str(body, "code", ""), Json.str(body, "text", ""))));
            } catch (IllegalArgumentException e) {
                res.json(400, Json.obj("ok", false, "message", e.getMessage()));
            }
            return;
        }
        if (req.method.equals("POST") && p.equals("/api/events")) {
            try {
                Map<String, Object> body = Json.parseObject(req.body.length == 0 ? "{}" : req.text());
                String a = Json.str(body, "action", ""), name = Layouts.checkName(Json.str(body, "name", ""));
                String msg;
                if (a.equals("save")) {
                    List<Map<String, Object>> list = trip.stages();
                    if (list.isEmpty()) throw new IllegalArgumentException("the stage list is empty");
                    StageLists.put(uploader, name, list);
                    msg = name + " is in the event library";
                } else if (a.equals("load")) {
                    List<Map<String, Object>> list = StageLists.get(uploader, name);
                    msg = trip.command(Json.obj("cmd", "stages_set", "stages", list)) + " from " + name;
                    trip.save();
                    backup.changed();
                } else if (a.equals("delete")) {
                    StageLists.delete(uploader, name);
                    msg = name + " is no longer in the event library";
                } else {
                    throw new IllegalArgumentException("unknown action " + a);
                }
                res.json(200, Json.obj("ok", true, "message", msg));
            } catch (IllegalArgumentException e) {
                res.json(400, Json.obj("ok", false, "message", e.getMessage()));
            } catch (IOException e) {
                res.json(200, Json.obj("ok", false, "message", e.getMessage()));
            }
            return;
        }
        if (req.method.equals("POST") && p.equals("/api/cmd")) {
            try {
                Map<String, Object> body = Json.parseObject(req.body.length == 0 ? "{}" : req.text());
                String msg = trip.command(body);
                trip.save();
                if ("stages_set".equals(body.get("cmd")) || "auto_finish".equals(body.get("cmd"))) backup.changed();
                res.json(200, Json.obj("ok", true, "message", msg));
            } catch (IllegalArgumentException e) {
                res.json(400, Json.obj("ok", false, "message", e.getMessage()));
            }
            return;
        }
        res.json(404, Json.obj("error", "not found"));
    }

    /** Five wrong PINs, then a minute's wait (as pidash). */
    static final class PinGuard {
        private int wrong;
        private double lockedUntil;

        private double lockS = 60;

        /** null when right; otherwise why not. 5 wrong in a row locks it for a minute, then 2, 4... up to an hour. */
        synchronized String check(String stored, String given) {
            double now = Mono.now();
            if (now < lockedUntil) return String.format(Locale.ROOT, "Too many wrong tries: wait %d s", (int) (lockedUntil - now) + 1);
            if (AdminPin.verify(stored, given)) {
                wrong = 0;
                lockS = 60;
                return null;
            }
            wrong++;
            if (wrong >= 5) {
                wrong = 0;
                lockedUntil = now + lockS;
                String m = String.format(Locale.ROOT, "Wrong. Locked for %d minute%s.", (int) (lockS / 60), lockS >= 120 ? "s" : "");
                lockS = Math.min(3600, lockS * 2);
                return m;
            }
            return "Wrong PIN";
        }
    }
}
