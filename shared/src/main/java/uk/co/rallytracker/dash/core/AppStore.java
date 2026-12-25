package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The car's apps, from RallyDash, for its other devices; and the controller's address, for its owner.
 *
 * <ul>
 * <li><b>Apps.</b> The account site's Admin page puts each app in the apps' bucket, with apks/index.json saying
 * which version is current. This fetches the apps this car has (the controller always; RallyDash Dash with the
 * Dashboard service, Trip with the Trip meter, Camera with the Camera) when a new version is listed, and keeps
 * them here. The controller then serves them to the car's tablets and camera phone on the car's Wi-Fi (its Apps
 * page), so they install and update from the controller, not the website. Its own update is installed from its
 * screen.</li>
 * <li><b>Its address.</b> cars/&lt;car&gt;/controller.json in the log bucket says where the dash and trip tablets find
 * the controller (its address on the car's Wi-Fi, its ports and its key), when that changes and every 15 minutes
 * while online. The account site shows it in My cars.</li>
 * </ul>
 * Both need the car's RallyDash identity (registered). Nothing is fetched or sent without it.
 */
public final class AppStore extends Thread {
    public static final String[] APPS = {"controller", "dash", "trip", "camera"};
    static final long TICK_MS = 60000, INDEX_EVERY_MS = 30 * 60000, REPORT_EVERY_MS = 15 * 60000, FIRST_MS = 30000;

    private final File dir;
    private final Uploader up;
    private final Services services;
    private final Supplier<Map<String, Object>> about;
    private volatile Config cfg;
    private volatile boolean stopping, forced;
    private volatile String apkBucket = "";
    private volatile Map<String, Object> index = null;
    private volatile String state = "waiting", message = "", busy = null;
    private volatile long indexMs, reportMs;
    private volatile String reported = "";

    /** about: what the controller says about itself ({ip, dash_port, trip_port, key, version}). */
    public AppStore(Config c, File dir, Uploader up, Services services, Supplier<Map<String, Object>> about) {
        super("apps");
        setDaemon(true);
        this.cfg = c;
        this.dir = dir;
        this.up = up;
        this.services = services;
        this.about = about;
        dir.mkdirs();
    }

    public void reconfigure(Config c) { cfg = c; }

    /** Looks again now (Check for updates, a new car file). */
    public void now() {
        forced = true;
        interrupt();
    }

    public void shutdown() {
        stopping = true;
        interrupt();
    }

    /** The car's file from the account (CarName passes it on): where its apps are. */
    public void carDoc(Map<String, Object> doc) {
        String b = doc == null ? "" : Json.str(doc, "apk_bucket", "");
        if (!b.equals(apkBucket)) {
            apkBucket = b;
            if (!b.isEmpty()) now();
        }
    }

    /** The apps' bucket: as the car's file says, or next to the log bucket (rallydash-logs-N → rallydash-apks-N). */
    public String bucket() {
        if (!apkBucket.isEmpty()) return apkBucket;
        String b = cfg.s3Bucket;
        return b.startsWith("rallydash-logs-") ? "rallydash-apks-" + b.substring("rallydash-logs-".length()) : "";
    }

    public static String name(String app) {
        switch (app) {
            case "controller": return "RallyDash Controller";
            case "dash": return "RallyDash Dash";
            case "trip": return "RallyDash Trip";
            case "camera": return "RallyDash Camera";
            default: return app;
        }
    }

    /** The service an app comes with (null: the controller, always). */
    public static String service(String app) {
        switch (app) {
            case "dash": return "dashboard";
            case "trip": return "trip";
            case "camera": return "camera";
            default: return null;
        }
    }

    public boolean entitled(String app) {
        String s = service(app);
        return s == null || services == null || services.on(s);
    }

    /** 2.10.0 > 2.9.3; a missing or odd number counts as 0. */
    public static int compare(String a, String b) {
        String[] x = String.valueOf(a).split("[.\\-]"), y = String.valueOf(b).split("[.\\-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return p < q ? -1 : 1;
        }
        return 0;
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.replaceAll("\\D.*$", "")); } catch (NumberFormatException e) { return 0; }
    }

    // ------------------------------------------------------------------ what's here
    private File apk(String app) { return new File(dir, app + ".apk"); }
    private File meta(String app) { return new File(dir, app + ".json"); }

    /** The version kept here, or null. */
    public String version(String app) {
        try {
            if (!apk(app).isFile()) return null;
            return Json.str(Json.parseObject(Files.read(meta(app))), "version", null);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The app's file to hand out: only one this car has, and only once it's all here. */
    public File file(String app) {
        if (!entitled(app) || version(app) == null) return null;
        return apk(app);
    }

    /** The file name a download gets: RallyDash-Dash-2.7.0.apk. */
    public String fileName(String app) {
        String v = version(app);
        return name(app).replace(" ", "-") + "-" + (v == null ? "" : v) + ".apk";
    }

    /** For the Apps page: each app this car has, its version here, and the newest listed. */
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Object> idx = index;
        for (String a : APPS) {
            if (!entitled(a)) continue;
            String v = version(a);
            Object listed = null;
            if (idx != null && idx.get("apps") instanceof Map && ((Map<?, ?>) idx.get("apps")).get(a) instanceof Map)
                listed = ((Map<?, ?>) ((Map<?, ?>) idx.get("apps")).get(a)).get("version");
            out.add(Json.obj("app", a, "name", name(a), "version", v, "size", v == null ? 0 : apk(a).length(),
                    "ready", v != null, "latest", listed, "fetching", a.equals(busy)));
        }
        return out;
    }

    public Map<String, Object> status() {
        return Json.obj("state", state, "message", message, "checked_ms", indexMs, "reported_ms", reportMs, "bucket", bucket());
    }

    // ------------------------------------------------------------------ the loop
    @Override
    public void run() {
        long wait = FIRST_MS;
        while (!stopping) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                if (stopping) return;
            }
            wait = TICK_MS;
            Config c = cfg;
            if (c.thingName.isEmpty() || !Backup.usable(c) || !Certs.present(up.certDir())) {
                state = "off";
                message = "Needs the car's RallyDash identity (register it first)";
                continue;
            }
            try {
                report(false);
            } catch (IOException | RuntimeException e) {
                // the address is told next time; the apps don't depend on it
            }
            long now = System.currentTimeMillis();
            if (forced || now - indexMs >= INDEX_EVERY_MS) {
                forced = false;
                try {
                    refresh();
                } catch (IOException | RuntimeException e) {
                    state = "error";
                    message = e.getMessage();
                    indexMs = now - INDEX_EVERY_MS + 5 * 60000;      // try again in 5 minutes
                }
            }
        }
    }

    /** Tells the account where this controller is, when that changed or every 15 minutes. */
    public void report(boolean always) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>(about.get());
        if (m.get("ip") == null) return;                         // not on a network: nothing to tell
        String same = Json.write(m);
        long now = System.currentTimeMillis();
        if (!always && same.equals(reported) && now - reportMs < REPORT_EVERY_MS) return;
        m.put("updated_ms", now);
        Uploader.S3Reply r = up.s3(null, "PUT", "cars/" + cfg.thingName + "/controller.json", "",
                Json.write(m).getBytes(java.nio.charset.StandardCharsets.UTF_8), "application/json", null);
        if (r.code / 100 != 2) throw new IOException("the controller's address: answered " + r.code);
        reported = same;
        reportMs = now;
    }

    /** Reads the list of apps, and fetches each this car has that is newer than the one here. */
    @SuppressWarnings("unchecked")
    public void refresh() throws IOException {
        String b = bucket();
        if (b.isEmpty()) throw new IOException("no apps' bucket known yet");
        state = "checking";
        Uploader.S3Reply r = up.s3(b, "GET", "apks/index.json", "", null, null, null);
        if (r.code == 403) throw new IOException("RallyDash refused the list of apps (403): this car's access needs updating (deploy.ps1 -Steps library)");
        if (r.code == 404) {
            index = Json.obj("apps", new LinkedHashMap<>());
            indexMs = System.currentTimeMillis();
            state = "ok";
            message = "No apps put up yet";
            return;
        }
        if (r.code != 200) throw new IOException("the list of apps: answered " + r.code);
        Map<String, Object> idx;
        try { idx = Json.parseObject(r.text()); } catch (RuntimeException e) { throw new IOException("the list of apps: not JSON"); }
        index = idx;
        indexMs = System.currentTimeMillis();
        Object apps = idx.get("apps");
        int got = 0;
        if (apps instanceof Map) {
            for (String a : APPS) {
                Object o = ((Map<String, Object>) apps).get(a);
                if (!(o instanceof Map) || !entitled(a)) continue;
                Map<String, Object> x = (Map<String, Object>) o;
                String v = Json.str(x, "version", ""), key = Json.str(x, "key", "");
                if (v.isEmpty() || key.isEmpty() || v.equals(version(a))) continue;
                fetch(b, a, x);
                got++;
            }
        }
        state = "ok";
        message = got == 0 ? "Up to date" : "Fetched " + got + " app" + (got == 1 ? "" : "s");
    }

    private void fetch(String bucket, String app, Map<String, Object> x) throws IOException {
        String v = Json.str(x, "version", "");
        long size = (long) Json.num(x, "size", 0);
        File part = new File(dir, app + ".apk.part");
        busy = app;
        try {
            Uploader.S3Reply r = up.s3(bucket, "GET", Json.str(x, "key", ""), "", null, null, part);
            if (r.code != 200) throw new IOException(name(app) + ": answered " + r.code);
            if (size > 0 && part.length() != size) throw new IOException(name(app) + ": arrived incomplete");
            if (!part.renameTo(apk(app))) {
                apk(app).delete();
                if (!part.renameTo(apk(app))) throw new IOException(name(app) + ": couldn't be kept");
            }
            Files.writeAtomic(meta(app), Json.write(Json.obj("version", v, "size", part.length() > 0 ? part.length() : apk(app).length(),
                    "etag", Json.str(x, "etag", ""), "fetched_ms", System.currentTimeMillis())));
            Log.i("apps: " + name(app) + " " + v + " fetched");
        } finally {
            part.delete();
            busy = null;
        }
    }
}
