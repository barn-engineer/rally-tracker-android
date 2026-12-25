package uk.co.rallytracker.dash.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The car's setup, kept in AWS so a replacement phone can take it over: the settings (dash, engine link and its
 * adapter, GPS, limits...), the layouts saved on the device and the trip meter's stage list, in backups/<thing>/ in the log bucket. Each car's
 * keys can only reach its own folder. Written a little after each change (latest.json, and one file a day), so
 * the last few days can be restored too.
 *
 * Left out: the AWS identity (it comes with the car's file), the admin PIN, and the motion calibration (it belongs
 * to how this phone sits in its holder).
 */
public final class Backup extends Thread {
    static final Set<String> NOT_KEPT = new HashSet<>(Arrays.asList("admin_pin", "admin_pin_set", "admin_recovery", "motion_cal",
            "aws_host", "thing_name", "client_id", "topic", "vehicle_name", "s3_bucket", "s3_region", "s3_endpoint",
            "cred_host", "role_alias", "setup_done"));
    static final Pattern FILE = Pattern.compile("(latest|\\d{8})\\.json");

    public interface Source {
        Config cfg();
        Layouts layouts();
        /** The trip meter's stage list. */
        default List<Map<String, Object>> stages() { return new ArrayList<>(); }
        /** The trip meter's remote buttons. */
        default List<Map<String, Object>> remote() { return new ArrayList<>(); }
    }

    private final Source src;
    private final Uploader up;
    private volatile boolean dirty = true, stopping;
    private volatile double changedT = -1e9;
    private volatile String state = "waiting", message = "";
    private volatile long lastMs;

    public Backup(Source src, Uploader up) {
        super("backup");
        setDaemon(true);
        this.src = src;
        this.up = up;
    }

    /** Something to keep changed: back up in a little while. */
    public void changed() {
        dirty = true;
        changedT = Mono.now();
    }

    public void shutdown() {
        stopping = true;
        interrupt();
    }

    static boolean usable(Config c) {
        return !c.s3Bucket.isEmpty() && !c.thingName.isEmpty() && !c.credHost.isEmpty();
    }

    static String folder(Config c) {
        return "backups/" + c.thingName + "/";
    }

    /** What is kept: {version, saved_ms, vehicle_name, app, settings, layouts}. */
    public static Map<String, Object> snapshot(Config c, Layouts l, String app) {
        return snapshot(c, l, app, null);
    }

    public static Map<String, Object> snapshot(Config c, Layouts l, String app, List<Map<String, Object>> stages) {
        Map<String, Object> s = new LinkedHashMap<>(c.toMap(false));
        for (String k : NOT_KEPT) s.remove(k);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("version", 1);
        b.put("saved_ms", System.currentTimeMillis());
        b.put("vehicle_name", c.vehicleName);
        b.put("app", app);
        b.put("settings", s);
        b.put("layouts", l.all());
        b.put("stages", stages == null ? new ArrayList<>() : stages);
        return b;
    }

    public static Map<String, Object> snapshot(Config c, Layouts l, String app, List<Map<String, Object>> stages, List<Map<String, Object>> remote) {
        Map<String, Object> b = snapshot(c, l, app, stages);
        b.put("remote", remote == null ? new ArrayList<>() : remote);
        return b;
    }

    @Override
    public void run() {
        while (!stopping) {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                if (stopping) return;
            }
            Config c = src.cfg();
            if (!dirty || Mono.now() - changedT < 20) continue;
            if (!c.setupDone) {
                // a phone not set up yet must never write its defaults over the car's backup
                state = "waiting";
                message = "Waits until this phone is set up (or restored from the backup)";
                continue;
            }
            if (!usable(c) || !Certs.present(up.certDir())) {
                state = "off";
                message = "Needs the car's RallyDash identity (register it first)";
                continue;
            }
            try {
                dirty = false;
                save(c);
            } catch (IOException | RuntimeException e) {
                dirty = true;
                state = "error";
                message = e.getMessage();
                try { Thread.sleep(60000); } catch (InterruptedException ignored) {}
            }
        }
    }

    /** Backs up now: latest.json and today's file. */
    public void save(Config c) throws IOException {
        if (!c.setupDone) throw new IOException("Not until this phone is set up: it would replace the car's backup with an empty setup");
        byte[] body = Json.write(snapshot(c, src.layouts(), Engine.VERSION, src.stages(), src.remote())).getBytes(StandardCharsets.UTF_8);
        SimpleDateFormat d = new SimpleDateFormat("yyyyMMdd", Locale.ROOT);
        d.setTimeZone(TimeZone.getTimeZone("UTC"));
        for (String name : new String[]{"latest.json", d.format(new Date()) + ".json"}) {
            Uploader.S3Reply r = up.s3("PUT", folder(c) + name, "", body, "application/json");
            if (r.code / 100 != 2) throw refused("Backing up", r);
        }
        lastMs = System.currentTimeMillis();
        state = "ok";
        message = "";
        Log.i("setup backed up to RallyDash");
    }

    static IOException refused(String what, Uploader.S3Reply r) {
        String why = r.code == 403 ? "refused (403): run aws\\setup-layout-library.ps1 once (it also allows backups)"
                : r.code == 404 ? "none found (404)" : "error " + r.code;
        return new IOException(what + " " + why + " " + Uploader.shorten(r.text()));
    }

    /** The backups of this car, newest first: [{name ("latest" or yyyymmdd), size, modified}]. */
    public List<Map<String, Object>> list(Config c) throws IOException {
        if (!usable(c)) throw new IOException("Needs the car's RallyDash identity (register it first)");
        Uploader.S3Reply r = up.s3("GET", "", "list-type=2&prefix=" + Layouts.encodeQuery(folder(c)), null, null);
        if (r.code != 200) throw refused("Looking for backups", r);
        List<Map<String, Object>> out = new ArrayList<>();
        Matcher m = Pattern.compile("<Contents>(.*?)</Contents>", Pattern.DOTALL).matcher(r.text());
        while (m.find()) {
            Matcher k = Pattern.compile("<Key>(.*?)</Key>").matcher(m.group(1));
            Matcher t = Pattern.compile("<LastModified>(.*?)</LastModified>").matcher(m.group(1));
            if (!k.find()) continue;
            String name = k.group(1).substring(k.group(1).lastIndexOf('/') + 1);
            if (!FILE.matcher(name).matches()) continue;
            out.add(Json.obj("name", name.substring(0, name.length() - 5), "modified", t.find() ? t.group(1) : null));
        }
        out.sort((a, b) -> {
            String x = (String) a.get("name"), y = (String) b.get("name");
            if (x.equals("latest")) return -1;
            if (y.equals("latest")) return 1;
            return y.compareTo(x);
        });
        return out;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> get(Config c, String name) throws IOException {
        if (!name.matches("latest|\\d{8}")) throw new IllegalArgumentException("no such backup");
        Uploader.S3Reply r = up.s3("GET", folder(c) + name + ".json", "", null, null);
        if (r.code != 200) throw refused("Fetching the backup", r);
        Object o = Json.parse(r.text());
        if (!(o instanceof Map) || !(((Map<String, Object>) o).get("settings") instanceof Map)) throw new IOException("not a RallyDash backup");
        return (Map<String, Object>) o;
    }

    /** The settings to apply from a backup (what is never kept is dropped, in case). */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> settingsOf(Map<String, Object> b) {
        Map<String, Object> s = new LinkedHashMap<>((Map<String, Object>) b.get("settings"));
        for (String k : NOT_KEPT) s.remove(k);
        return s;
    }

    public Map<String, Object> status() {
        return Json.obj("state", state, "message", message, "last_ms", lastMs == 0 ? null : lastMs, "pending", dirty);
    }
}
