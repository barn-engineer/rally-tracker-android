package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Which devices may use this controller's (or camera's) pages: like pairing Bluetooth. A device asks to pair and
 * shows a 6-digit code; someone who can already use the controller (its own screen, or a paired display's settings
 * page) sees the same code and allows it. The device then gets a key that it sends with everything (a cookie for
 * pages, a header for the apps), and is listed by name and type so it can be removed later.
 *
 * Types are what each device is: dash, trip (the RallyDash app as a display, showing that page), camera
 * (RallyDash Camera), browser (any web browser, only when browser access is switched on). Kept so each part can be
 * licensed separately one day. Keys are kept only as SHA-256 hashes, in pairing.json.
 */
public final class Pairing {
    public static final String COOKIE = "rd_pair", HEADER = "x-rallydash-pair", APP_HEADER = "x-rallydash-app";
    /** 2.21.0: a tablet's battery, sent with the app's own requests: "83", or "83+" while charging. */
    public static final String BATTERY_HEADER = "x-rallydash-battery";
    public static final List<String> TYPES = Arrays.asList("dash", "trip", "display", "camera", "browser");
    static final double REQUEST_S = 300;
    static final int MAX_PENDING = 8;

    /** A device allowed in. */
    public static final class Device {
        public String id, name, type, hash, ip;
        /** 2.18.1: which tablet it is (deviceTag), so pairing it again replaces its old entry; null when not known. */
        public String device;
        public long created;
        public volatile long seen;
        /** Joined by itself, without the admin PIN (2.16.0): it can't reset the PIN. */
        public boolean auto;
        /** 2.21.0: its battery, as it last said, and when (Mono); not kept in the file. */
        private int batteryPct;
        private boolean charging;
        private double batteryT = -1;

        Map<String, Object> toMap(boolean withHash) {
            Map<String, Object> m = Json.obj("id", id, "name", name, "type", type, "created", created, "seen", seen, "ip", ip);
            if (auto) m.put("auto", true);
            if (withHash) {
                m.put("hash", hash);
                if (device != null) m.put("device", device);
            } else m.put("here", here());
            return m;
        }

        /** Using the controller now: every page and app asks it something, or is sent something, more often than this. */
        boolean here() { return Math.abs(System.currentTimeMillis() - seen) < HERE_MS; }
    }

    static final long HERE_MS = 60_000;

    /** This device itself (its own screens, on 127.0.0.1): always allowed. */
    public static final Device LOCAL = new Device();
    static {
        LOCAL.id = "local";
        LOCAL.name = "This phone";
        LOCAL.type = "local";
    }

    private static final class Request {
        String id, code, name, type, ip, device, token, state = "waiting";
        double t;
    }

    private final File file;
    private final List<Device> devices = new ArrayList<>();
    private final Map<String, Request> pending = new LinkedHashMap<>();
    private final SecureRandom rnd = new SecureRandom();
    private long lastSave;

    public Pairing(File file) {
        this.file = file;
        load();
    }

    // ------------------------------------------------------------------ asking
    /** A device asks to pair: returns {id, code}. The same device (address and type) asking again replaces its earlier request. */
    public synchronized Map<String, Object> request(String name, String type, String ip) {
        return request(name, type, ip, null);
    }

    public synchronized Map<String, Object> request(String name, String type, String ip, String device) {
        if (!TYPES.contains(type)) throw new IllegalArgumentException("unknown device type " + type);
        expire();
        for (Iterator<Request> it = pending.values().iterator(); it.hasNext(); ) {
            Request r = it.next();
            if (r.state.equals("waiting") && ip != null && ip.equals(r.ip) && type.equals(r.type)) it.remove();
        }
        if (pending.size() >= MAX_PENDING) throw new IllegalArgumentException("Too many devices are asking to pair: try again in a few minutes");
        Request r = new Request();
        r.id = random(12);
        r.code = String.format(Locale.ROOT, "%06d", rnd.nextInt(1000000));
        r.name = clean(name, defaultName(type));
        r.type = type;
        r.ip = ip;
        r.device = device;
        r.t = Mono.now();
        pending.put(r.id, r);
        Log.i("pairing: " + r.name + " (" + type + ", " + ip + ") asks to pair, code " + r.code);
        return Json.obj("id", r.id, "code", r.code, "name", r.name, "type", r.type);
    }

    /** The asking device checks: waiting, denied, expired, or approved (with its key, given once). */
    public synchronized Map<String, Object> status(String id) {
        expire();
        Request r = id == null ? null : pending.get(id);
        if (r == null) return Json.obj("state", "expired");
        if (r.state.equals("approved")) {
            pending.remove(id);
            return Json.obj("state", "approved", "token", r.token, "name", r.name, "type", r.type);
        }
        if (r.state.equals("denied")) {
            pending.remove(id);
            return Json.obj("state", "denied");
        }
        return Json.obj("state", "waiting", "code", r.code);
    }

    /** Someone allowed in says yes. */
    public synchronized String approve(String id) {
        expire();
        Request r = pending.get(id);
        if (r == null || !r.state.equals("waiting")) throw new IllegalArgumentException("That request has gone: ask again on the device");
        Device d = new Device();
        d.id = random(8);
        d.name = r.name;
        d.type = r.type;
        d.ip = r.ip;
        d.device = r.device;
        d.created = System.currentTimeMillis();
        d.seen = d.created;
        r.token = random(32);
        d.hash = hash(r.token);
        replaceOld(d);
        devices.add(d);
        r.state = "approved";
        r.t = Mono.now();
        save();
        Log.i("pairing: " + d.name + " (" + d.type + ") paired");
        return d.name + " paired";
    }

    /** Paired straight away (the admin PIN was given): returns the device's key. */
    public synchronized String add(String name, String type, String ip) {
        return add(name, type, ip, false, null);
    }

    public synchronized String add(String name, String type, String ip, String device) {
        return add(name, type, ip, false, device);
    }

    /** Joined by itself (a RallyDash tablet app while the controller's add-tablets window is open): its key. */
    public synchronized String addAuto(String name, String type, String ip) {
        return add(name, type, ip, true, null);
    }

    public synchronized String addAuto(String name, String type, String ip, String device) {
        return add(name, type, ip, true, device);
    }

    /** The same app on the same tablet, paired again (reinstalled, say): its old key is no use to anyone, so it goes. */
    private void replaceOld(Device d) {
        if (d.device != null) devices.removeIf(x -> d.device.equals(x.device) && d.type.equals(x.type));
    }

    /** 2.18.1: a tablet's own number, as the apps send it: made from Android's, which stays out of it. */
    public static String deviceTag(String androidId) {
        return androidId == null || androidId.isEmpty() ? null : hash("rallydash " + androidId).substring(0, 16);
    }

    private String add(String name, String type, String ip, boolean auto, String device) {
        if (!TYPES.contains(type)) throw new IllegalArgumentException("unknown device type " + type);
        Device d = new Device();
        d.auto = auto;
        d.id = random(8);
        d.name = clean(name, defaultName(type));
        d.type = type;
        d.ip = ip;
        d.device = device;
        d.created = System.currentTimeMillis();
        d.seen = d.created;
        String token = random(32);
        d.hash = hash(token);
        replaceOld(d);
        devices.add(d);
        save();
        Log.i("pairing: " + d.name + " (" + type + ") " + (auto ? "joined by itself" : "paired"));
        return token;
    }

    public synchronized String deny(String id) {
        Request r = pending.get(id);
        if (r != null) r.state = "denied";
        return "Refused";
    }

    // ------------------------------------------------------------------ checking
    /** The device a key belongs to, or null. */
    public synchronized Device check(String token, String ip) {
        if (token == null || token.length() < 16) return null;
        String h = hash(token);
        for (Device d : devices) {
            if (MessageDigest.isEqual(h.getBytes(StandardCharsets.US_ASCII), d.hash.getBytes(StandardCharsets.US_ASCII))) {
                long now = System.currentTimeMillis();
                d.seen = now;
                if (ip != null) d.ip = ip;
                if (now - lastSave > 600_000) save();        // last seen kept every 10 minutes, not on every request
                return d;
            }
        }
        return null;
    }

    /** The key a request carries: the app header, else the pages' cookie, else ?pair= (for the odd client without either). */
    public static String token(Http.Request req) {
        String t = req.headers.get(HEADER);
        if (t != null && !t.isEmpty()) return t.trim();
        String c = req.headers.get("cookie");
        if (c != null) {
            for (String part : c.split(";")) {
                String kv = part.trim();
                if (kv.startsWith(COOKIE + "=")) return kv.substring(COOKIE.length() + 1);
            }
        }
        return req.param("pair");
    }

    /** The cookie that remembers the key in a browser or display (ten years; pages on both ports share it). */
    public static String cookie(String token) {
        return COOKIE + "=" + token + "; Path=/; Max-Age=315360000; HttpOnly; SameSite=Lax";
    }

    // ------------------------------------------------------------------ managing
    public synchronized boolean remove(String id) {
        boolean r = devices.removeIf(d -> d.id.equals(id));
        if (r) save();
        return r;
    }

    /** 2.18.1: removes every device that isn't connected now; how many went. */
    public synchronized int removeAway() {
        int n = devices.size();
        devices.removeIf(d -> !d.here());
        if (devices.size() != n) save();
        return n - devices.size();
    }

    /** How many paired devices are using the controller now. */
    public synchronized int here() {
        int n = 0;
        for (Device d : devices) if (d.here()) n++;
        return n;
    }

    // ------------------------------------------------------------------ batteries (2.21.0)
    /** A tablet's battery, from its request's header. Anything that isn't a percentage is ignored. */
    public synchronized void battery(Device d, String header) {
        if (header == null || !header.trim().matches("\\d{1,3}\\+?")) return;
        String h = header.trim();
        boolean plus = h.endsWith("+");
        int pct = Integer.parseInt(plus ? h.substring(0, h.length() - 1) : h);
        if (pct > 100) return;
        d.batteryPct = pct;
        d.charging = plus;
        d.batteryT = Mono.now();
    }

    /**
     * The batteries of the tablets connected now: [{type, pct, charging}], the driver's first. A tablet with both
     * apps on it is paired twice but has one battery: only the app that spoke last counts.
     */
    public synchronized List<Map<String, Object>> batteries() {
        double now = Mono.now();
        List<Device> on = new ArrayList<>();
        for (Device d : devices) {
            if (d.batteryT < 0 || now - d.batteryT > HERE_MS / 1000.0) continue;
            Device same = null;
            for (Device x : on) if (d.device != null && d.device.equals(x.device)) same = x;
            if (same != null && same.batteryT >= d.batteryT) continue;
            on.remove(same);
            on.add(d);
        }
        on.sort((a, b) -> TYPES.indexOf(a.type) - TYPES.indexOf(b.type));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Device d : on) out.add(Json.obj("type", d.type, "pct", d.batteryPct, "charging", d.charging));
        return out;
    }

    public synchronized boolean rename(String id, String name) {
        for (Device d : devices) {
            if (d.id.equals(id)) {
                d.name = clean(name, d.name);
                save();
                return true;
            }
        }
        return false;
    }

    public synchronized List<Map<String, Object>> devices() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Device d : devices) out.add(d.toMap(false));
        return out;
    }

    public synchronized List<Map<String, Object>> pending() {
        expire();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Request r : pending.values()) {
            if (r.state.equals("waiting")) out.add(Json.obj("id", r.id, "code", r.code, "name", r.name, "type", r.type, "ip", r.ip,
                    "age_s", Math.round(Mono.now() - r.t)));
        }
        return out;
    }

    /** How many paired devices of each type (for a licence check one day, and the status page). */
    public synchronized Map<String, Object> counts() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Device d : devices) m.put(d.type, ((Number) m.getOrDefault(d.type, 0)).intValue() + 1);
        return m;
    }

    private void expire() {
        double now = Mono.now();
        pending.values().removeIf(r -> now - r.t > REQUEST_S);
    }

    // ------------------------------------------------------------------ keeping it
    private void save() {
        lastSave = System.currentTimeMillis();
        if (file == null) return;
        List<Map<String, Object>> l = new ArrayList<>();
        for (Device d : devices) l.add(d.toMap(true));
        try {
            Files.writeAtomic(file, Json.write(Json.obj("devices", l)));
        } catch (IOException e) {
            Log.w("pairing: cannot save: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private void load() {
        if (file == null || !file.isFile()) return;
        try {
            Map<String, Object> m = Json.parseObject(Files.read(file));
            for (Object o : (List<Object>) m.getOrDefault("devices", new ArrayList<>())) {
                Map<String, Object> x = (Map<String, Object>) o;
                Device d = new Device();
                d.id = Json.str(x, "id", random(8));
                d.name = Json.str(x, "name", "Device");
                d.type = Json.str(x, "type", "browser");
                d.hash = Json.str(x, "hash", "");
                d.ip = Json.str(x, "ip", null);
                d.device = Json.str(x, "device", null);
                d.created = x.get("created") instanceof Number ? ((Number) x.get("created")).longValue() : 0;
                d.seen = x.get("seen") instanceof Number ? ((Number) x.get("seen")).longValue() : 0;
                d.auto = Boolean.TRUE.equals(x.get("auto"));
                if (d.hash.length() == 64) devices.add(d);
            }
        } catch (IOException | RuntimeException e) {
            Log.w("pairing: could not read " + file.getName() + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ helpers
    private String random(int bytes) {
        byte[] b = new byte[bytes];
        rnd.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static String hash(String token) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte x : h) sb.append(String.format(Locale.ROOT, "%02x", x));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String clean(String name, String dflt) {
        String n = name == null ? "" : name.replaceAll("[\\p{Cntrl}<>]", " ").trim();
        if (n.length() > 40) n = n.substring(0, 40);
        return n.isEmpty() ? dflt : n;
    }

    static String defaultName(String type) {
        switch (type) {
            case "dash": return "Dash tablet";
            case "trip": return "Trip tablet";
            case "camera": return "Camera phone";
            case "browser": return "Browser";
            default: return "Display";
        }
    }
}
