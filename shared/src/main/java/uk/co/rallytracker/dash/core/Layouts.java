package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dashboard layouts: the gauges and the top row's settings, saved under a name on this device (layouts.json), and
 * a shared library in S3 (layouts/<name>.json in the log bucket) that every car and the web app can use.
 *
 * A layout: {"tiles": "stock" or [{f, warn, alarm}, ...], "lamps": [{f, label}, ...], "show_gear", "speed_source", "speed_unit",
 * "shift_start", "shift_rpm", "rev_scale"}.
 */
public final class Layouts {
    public static final List<String> KEYS = Arrays.asList("show_gear", "speed_source", "speed_unit", "shift_start", "shift_rpm", "rev_scale");
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9 _.()-]{0,39}");
    public static final String PREFIX = "layouts/";

    private final File file;

    public Layouts(File file) { this.file = file; }

    // ---------------------------------------------------------------- the two stock dashboards (built in, read only)
    public static final String STOCK_SPEEDUINO = "Stock Speeduino", STOCK_OBD2 = "Stock OBD2";
    static Map<String, Object> tile(String f, Double warn, Double alarm) { return Json.obj("f", f, "warn", warn, "alarm", alarm); }
    static Map<String, Object> lamp(String f) { return Json.obj("f", f); }
    static final Map<String, Map<String, Object>> STOCK_LAYOUTS = new LinkedHashMap<>();
    static {
        // Speeduino: temperatures, mixture, battery, load and timing, with the ECU's status lights
        STOCK_LAYOUTS.put(STOCK_SPEEDUINO, Json.obj(
                "tiles", Arrays.asList(tile("clt", 100.0, 108.0), tile("iat", 50.0, 60.0), tile("afr", null, null), tile("bat", 12.2, 11.8),
                        tile("map", null, null), tile("tps", null, null), tile("adv", null, null), tile("duty", 85.0, 95.0)),
                "lamps", Arrays.asList(lamp("sync"), lamp("running"), lamp("wue"), lamp("ase"), lamp("accel"), lamp("dfco"),
                        lamp("rev_limit"), lamp("launch"), lamp("protect"), lamp("fan"), lamp("idle"), lamp("error")),
                "show_gear", true, "speed_source", "gps", "about", "For a Speeduino ECU: coolant, inlet air, air-fuel, battery, "
                        + "manifold pressure, throttle, ignition advance and injector duty, with the ECU's status lights."));
        // OBD-II: what most cars' diagnostic port gives, no status lights (OBD-II has none of these)
        STOCK_LAYOUTS.put(STOCK_OBD2, Json.obj(
                "tiles", Arrays.asList(tile("clt", 100.0, 108.0), tile("iat", 50.0, 60.0), tile("bat", 12.2, 11.8), tile("load", null, null),
                        tile("tps", null, null), tile("maf", null, null), tile("stft", 15.0, 25.0), tile("fuel_lvl", 15.0, 8.0)),
                "lamps", new ArrayList<Object>(),
                "show_gear", true, "speed_source", "gps", "about", "For a car on its OBD-II port: coolant, inlet air, battery, "
                        + "engine load, throttle, air flow, short-term fuel trim and fuel level."));
    }
    public static boolean stockName(String n) { return n != null && STOCK_LAYOUTS.containsKey(n.trim()); }

    public static String checkName(String n) {
        n = n == null ? "" : n.trim();
        if (!NAME.matcher(n).matches()) throw new IllegalArgumentException("A name of 1 to 40 letters, digits, spaces and _ . ( ) -");
        return n;
    }

    /** The car's layout now. */
    public static Map<String, Object> fromConfig(Config c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tiles", c.dashTiles.isEmpty() ? "stock" : new ArrayList<Object>(c.dashTiles));
        m.put("lamps", new ArrayList<Object>(c.dashLamps));
        m.put("source", c.source());
        Map<String, Object> all = c.toMap(false);
        for (String k : KEYS) m.put(k, all.get(k));
        return m;
    }

    /** The stock layout: the shipped gauges with this car's top row as it is. */
    public static Map<String, Object> stock(Config c) {
        Map<String, Object> m = fromConfig(c);
        m.put("tiles", "stock");
        return m;
    }

    /** The settings that apply a layout (checked by Config when applied). Unknown keys are ignored. */
    public static Map<String, Object> toSettings(Map<String, Object> layout) {
        Map<String, Object> s = new LinkedHashMap<>();
        Object t = layout.get("tiles");
        s.put("dash_tiles", t == null || "stock".equals(t) ? new ArrayList<Object>() : t);
        s.put("dash_lamps", layout.get("lamps") instanceof List ? layout.get("lamps") : new ArrayList<Object>());
        for (String k : KEYS) if (layout.containsKey(k) && layout.get(k) != null) s.put(k, layout.get(k));
        return s;
    }

    /** Checks a layout by applying it to a copy of the settings: throws IllegalArgumentException if it's wrong. */
    public static Map<String, Object> clean(Config c, Map<String, Object> layout) {
        Config x = c.copy();
        x.apply(toSettings(layout), true);
        return fromConfig(x);
    }

    @SuppressWarnings("unchecked")
    private synchronized Map<String, Object> load() {
        try {
            if (!file.isFile()) return new TreeMap<>();
            Object o = Json.parse(new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            return o instanceof Map ? new TreeMap<>((Map<String, Object>) o) : new TreeMap<>();
        } catch (IOException | RuntimeException e) {
            Log.w("layouts: " + e.getMessage());
            return new TreeMap<>();
        }
    }

    private synchronized void store(Map<String, Object> all) throws IOException {
        Files.writeAtomic(file, Json.write(all).getBytes(StandardCharsets.UTF_8));
    }

    /** The saved layouts: [{name, gauges ("stock" or a count), saved_ms}], by name. */
    @SuppressWarnings("unchecked")
    public synchronized List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> e : STOCK_LAYOUTS.entrySet())
            out.add(Json.obj("name", e.getKey(), "gauges", ((List<?>) e.getValue().get("tiles")).size(), "saved_ms", null,
                    "builtin", true, "about", e.getValue().get("about")));
        for (Map.Entry<String, Object> e : load().entrySet()) {
            Map<String, Object> l = (Map<String, Object>) e.getValue();
            Object t = l.get("tiles");
            out.add(Json.obj("name", e.getKey(), "gauges", t instanceof List ? ((List<?>) t).size() : "stock", "saved_ms", l.get("saved_ms")));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public synchronized Map<String, Object> get(String name) {
        if (stockName(name)) {
            Map<String, Object> m = new LinkedHashMap<>(STOCK_LAYOUTS.get(name.trim()));
            m.remove("about");
            return m;
        }
        Object o = load().get(name);
        if (o == null) return null;
        Map<String, Object> m = new LinkedHashMap<>((Map<String, Object>) o);
        m.remove("saved_ms");
        return m;
    }

    /** Every saved layout, for the backup. */
    public synchronized Map<String, Object> all() { return load(); }

    /** Layouts from a backup: added, replacing any of the same name. */
    @SuppressWarnings("unchecked")
    public synchronized int putAll(Map<String, Object> more) throws IOException {
        Map<String, Object> all = load();
        int n = 0;
        for (Map.Entry<String, Object> e : more.entrySet()) {
            if (!(e.getValue() instanceof Map) || !NAME.matcher(e.getKey()).matches() || stockName(e.getKey())) continue;
            all.put(e.getKey(), e.getValue());
            n++;
        }
        store(all);
        return n;
    }

    public synchronized void save(String name, Map<String, Object> layout) throws IOException {
        if (stockName(name)) throw new IllegalArgumentException(name.trim() + " is a stock layout: save yours under another name");
        Map<String, Object> all = load();
        Map<String, Object> l = new LinkedHashMap<>(layout);
        l.put("saved_ms", System.currentTimeMillis());
        all.put(checkName(name), l);
        store(all);
    }

    public synchronized boolean delete(String name) throws IOException {
        if (stockName(name)) throw new IllegalArgumentException(name.trim() + " is a stock layout: it can't be deleted");
        Map<String, Object> all = load();
        boolean had = all.remove(name) != null;
        if (had) store(all);
        return had;
    }

    // ------------------------------------------------------------------ the shared library in S3
    static final List<String> SOURCES = Arrays.asList("speeduino", "obd", "can", "none", "any");

    static String checkSource(String s) {
        if (!SOURCES.contains(s)) throw new IllegalArgumentException("source must be speeduino, obd, can, none or any");
        return s;
    }

    /** layouts/<source>/<name>.json: the kind of car a layout was made for (speeduino, obd, can, none) is in its path. */
    static String key(String name, String source) {
        return PREFIX + checkSource(source) + "/" + checkName(name) + ".json";
    }

    static String encodeQuery(String v) {
        StringBuilder sb = new StringBuilder();
        for (byte b : v.getBytes(StandardCharsets.UTF_8)) {
            int ch = b & 0xFF;
            if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
                sb.append((char) ch);
            } else {
                sb.append('%').append(String.format("%02X", ch));
            }
        }
        return sb.toString();
    }

    static IOException refused(String what, Uploader.S3Reply r) {
        String why = r.code == 403 ? "refused (403): run aws\\setup-layout-library.ps1 once so cars may use the library"
                : r.code == 404 ? "not found (404)" : "error " + r.code;
        return new IOException(what + " " + why + " " + Uploader.shorten(r.text()));
    }

    /** The library: [{name, size, modified}]. */
    public static List<Map<String, Object>> cloudList(Uploader up) throws IOException {
        Uploader.S3Reply r = up.s3("GET", "", "list-type=2&prefix=" + encodeQuery(PREFIX), null, null);
        if (r.code != 200) throw refused("Listing the library", r);
        List<Map<String, Object>> out = new ArrayList<>();
        Matcher m = Pattern.compile("<Contents>(.*?)</Contents>", Pattern.DOTALL).matcher(r.text());
        while (m.find()) {
            String k = tag(m.group(1), "Key");
            if (k == null || !k.startsWith(PREFIX) || !k.endsWith(".json")) continue;
            String rest = xml(k.substring(PREFIX.length(), k.length() - 5));
            int slash = rest.indexOf('/');
            String source = slash < 0 ? "any" : rest.substring(0, slash), name = rest.substring(slash + 1);
            if (!SOURCES.contains(source) || name.contains("/")) continue;
            String size = tag(m.group(1), "Size");
            out.add(Json.obj("name", name, "source", source, "size", size == null ? null : Long.valueOf(size), "modified", tag(m.group(1), "LastModified")));
        }
        out.sort((x, y) -> String.valueOf(x.get("name")).compareToIgnoreCase(String.valueOf(y.get("name"))));
        return out;
    }

    private static String tag(String s, String t) {
        Matcher m = Pattern.compile("<" + t + ">(.*?)</" + t + ">", Pattern.DOTALL).matcher(s);
        return m.find() ? m.group(1) : null;
    }

    private static String xml(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
    }

    public static void cloudPut(Uploader up, String name, Map<String, Object> layout) throws IOException {
        Map<String, Object> l = new LinkedHashMap<>(layout);
        l.remove("saved_ms");
        String src = l.get("source") instanceof String && SOURCES.contains(l.get("source")) ? (String) l.get("source") : "any";
        Uploader.S3Reply r = up.s3("PUT", key(name, src), "", Json.write(l).getBytes(StandardCharsets.UTF_8), "application/json");
        if (r.code / 100 != 2) throw refused("Uploading " + name, r);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> cloudGet(Uploader up, String name, String source) throws IOException {
        Uploader.S3Reply r = up.s3("GET", key(name, source), "", null, null);
        if (r.code != 200) throw refused("Downloading " + name, r);
        Object o = Json.parse(r.text());
        if (!(o instanceof Map)) throw new IOException(name + " is not a layout");
        return (Map<String, Object>) o;
    }

    public static void cloudDelete(Uploader up, String name, String source) throws IOException {
        Uploader.S3Reply r = up.s3("DELETE", key(name, source), "", null, null);
        if (r.code / 100 != 2) throw refused("Deleting " + name, r);
    }
}
