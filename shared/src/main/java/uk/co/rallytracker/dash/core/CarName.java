package uk.co.rallytracker.dash.core;

import java.io.IOException;
import java.util.Map;

/**
 * Keeps the car's name the same as on the RallyDash account site. When the owner names or renames the car in My cars,
 * the site writes cars/<thing>/car.json ({"name": ..., "updated_ms": ...}) in the log bucket; each car may read only
 * its own (AWS fills the thing name in from the car's certificate). This looks a little after start and then every
 * few minutes, and passes a changed name on. No file (a car never named there, or set up from a Secrets.h file) keeps
 * the name the car already has, and it can still be typed in Settings.
 */
public final class CarName extends Thread {
    public interface Changed { void name(String name); }

    static final long FIRST_MS = 20000, EVERY_MS = 5 * 60000, AFTER_ERROR_MS = 60000;

    private final Uploader up;
    private final Changed out;
    private volatile Config cfg;
    private volatile boolean stopping;
    private volatile String state = "waiting", message = "", fromAccount = "";
    private volatile long checkedMs;

    private final Services services;
    private volatile java.util.function.Consumer<Map<String, Object>> onDoc;

    /** Also given the car's whole file each time it's read (the apps want to know where theirs are). */
    public void onDoc(java.util.function.Consumer<Map<String, Object>> f) { onDoc = f; }

    public CarName(Config c, Uploader up, Changed out) { this(c, up, out, null); }

    /** With services: the same file also says what the car has paid for. */
    public CarName(Config c, Uploader up, Changed out, Services services) {
        super("car-name");
        setDaemon(true);
        this.cfg = c;
        this.up = up;
        this.out = out;
        this.services = services;
    }

    public void reconfigure(Config c) { cfg = c; }

    /** Looks again now (after registering, say). */
    public void now() { interrupt(); }

    public void shutdown() {
        stopping = true;
        interrupt();
    }

    public static String key(Config c) { return "cars/" + c.thingName + "/car.json"; }

    /** The car's file from the account, or null when there is none for this car. Throws when it can't be read. */
    public static Map<String, Object> fetchDoc(Uploader up, Config c) throws IOException {
        Uploader.S3Reply r = up.s3("GET", key(c), "", null, null);
        if (r.code == 404 || r.code == 403) return null;      // 403: AWS answers so for a missing file the car may not list
        if (r.code != 200) throw new IOException("the car's file: answered " + r.code);
        try { return Json.parseObject(r.text()); } catch (RuntimeException e) { throw new IOException("the car's file: not JSON"); }
    }

    static String nameIn(Map<String, Object> m) {
        if (m == null) return null;
        String n = Json.str(m, "name", "").trim();
        if (n.length() > 64) n = n.substring(0, 64);
        return n.isEmpty() ? null : n;
    }

    /** The name in the account, or null when the account has none for this car. Throws when it can't be read. */
    public static String fetch(Uploader up, Config c) throws IOException { return nameIn(fetchDoc(up, c)); }

    /** True when the name comes from the account (so Settings shows it rather than letting it be typed). */
    public boolean fromAccount() { return !fromAccount.isEmpty(); }

    public Map<String, Object> status() {
        return Json.obj("state", state, "message", message, "from_account", fromAccount(), "checked_ms", checkedMs);
    }

    /** One look: passes the name on if it differs. Returns the account's name, or null. */
    public String check() throws IOException {
        Config c = cfg;
        Map<String, Object> doc = fetchDoc(up, c);
        String n = nameIn(doc);
        checkedMs = System.currentTimeMillis();
        if (services != null) services.update(doc, checkedMs);
        java.util.function.Consumer<Map<String, Object>> f = onDoc;
        if (f != null && doc != null) f.accept(doc);
        fromAccount = n == null ? "" : n;
        state = "ok";
        message = n == null ? "Not named on the account site" : "As named on the account site";
        if (n != null && !n.equals(c.vehicleName)) out.name(n);
        return n;
    }

    @Override
    public void run() {
        long wait = FIRST_MS;
        while (!stopping) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                if (stopping) return;
            }
            Config c = cfg;
            if (c.thingName.isEmpty() || !Backup.usable(c) || !Certs.present(up.certDir())) {
                state = "off";
                message = "Needs the car's RallyDash identity (register it first)";
                wait = EVERY_MS;
                continue;
            }
            try {
                check();
                wait = EVERY_MS;
            } catch (IOException | RuntimeException e) {
                state = "error";
                message = e.getMessage();
                wait = AFTER_ERROR_MS;
            }
        }
    }
}
