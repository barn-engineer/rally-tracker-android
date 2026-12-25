package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 2.18.0: sends the camera phone's finished recordings to S3, on the one Wi-Fi network its owner chose for it.
 *
 * Android can't be relied on to know a mobile router from home broadband, and the car's Wi-Fi is always one or the
 * phone's own hotspot, so nothing is sent until a network is chosen, by name; and each connection is made on the
 * Wi-Fi itself, because Android quietly uses mobile data when a Wi-Fi network has no internet.
 *
 * This phone has no AWS keys. The controller passes on the car's upload key; with it the account service gives a link
 * that takes one file, of exactly the size and MD5 asked for (rallydash-cloud's accounts/recordings.py).
 *
 * Each file belongs to the car it was filmed in, whichever car the phone is in when it's sent. What's known of each
 * file, and what has gone, is in cam-upload.json. Recordings that aren't in it (from before 2.18.0) stay on the phone.
 */
public final class CamUploader {
    static final long HEARD_MS = 10000, SETTLE_MS = 5000, REFUSED_WAIT_MS = 24 * 3600 * 1000L, MOST_WAIT_MS = 30 * 60000;
    /** On battery, only above this: a parked car may not be charging the phone. */
    static final int LEAST_BATTERY = 50;

    private final CamEngine.Platform pf;
    private final Supplier<CamEngine.Settings> settings;
    private final Supplier<File> recording;
    private final Consumer<String> say;
    private final File stateFile;
    public LongSupplier clock = System::currentTimeMillis;          // the tests move it

    /** name: {car, slot, start_ms, state: wait, sent or damaged, md5, size, note, skip_ms}; car is absent until known. */
    private final Map<String, Map<String, Object>> files = new LinkedHashMap<>();
    /** car: {url, key}, as its controller last gave them. */
    private final Map<String, Map<String, Object>> cars = new LinkedHashMap<>();
    private String lastCar;                                   // the car last heard from; null after pairing afresh
    private long heardMs = Long.MIN_VALUE / 2;
    private String carWifi = "";
    private boolean onHotspot;

    private volatile boolean stopping, force;
    private volatile String state = "off", message = "", sending;
    private volatile int percent;
    private long retryAt, wait;
    private Thread thread;

    public CamUploader(CamEngine.Platform pf, Supplier<CamEngine.Settings> settings, Supplier<File> recording, Consumer<String> say) {
        this.pf = pf;
        this.settings = settings;
        this.recording = recording;
        this.say = say;
        this.stateFile = new File(pf.filesDir(), "cam-upload.json");
        load();
    }

    @SuppressWarnings("unchecked")
    private void load() {
        try {
            if (!stateFile.isFile()) return;
            Map<String, Object> m = Json.parseObject(Files.read(stateFile));
            lastCar = Json.str(m, "last_car", null);
            copy((Map<String, Object>) m.get("files"), files);
            copy((Map<String, Object>) m.get("cars"), cars);
        } catch (IOException | RuntimeException e) {
            Log.w("camera upload: cam-upload.json not read (" + e.getMessage() + "): the recordings here stay on the phone");
        }
    }

    @SuppressWarnings("unchecked")
    private static void copy(Map<String, Object> from, Map<String, Map<String, Object>> to) {
        if (from == null) return;
        for (Map.Entry<String, Object> e : from.entrySet()) {
            if (e.getValue() instanceof Map) to.put(e.getKey(), (Map<String, Object>) e.getValue());
        }
    }

    private void save() {
        try {
            Files.writeAtomic(stateFile, Json.write(Json.obj("last_car", lastCar, "cars", cars, "files", files)));
        } catch (IOException e) {
            Log.w("camera upload: cannot save cam-upload.json: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ which car
    /** A recording has started. */
    public synchronized void started(File f, int slot) {
        long now = clock.getAsLong();
        Map<String, Object> m = Json.obj("slot", slot, "start_ms", now, "state", "wait");
        if (lastCar != null && now - heardMs < HEARD_MS) m.put("car", lastCar);
        files.put(f.getName(), m);
        save();
    }

    /**
     * The controller answered: which car this is, and where its recordings go. A file from while the controller was
     * out of reach is this car's if this car was also the last one heard from before it. If not, the phone was moved
     * from one car to another around then and there's no telling whose it is, so it's never sent.
     */
    @SuppressWarnings("unchecked")
    public synchronized void heard(Map<String, Object> feed) {
        carWifi = Json.str(feed, "car_wifi", "");
        onHotspot = Boolean.TRUE.equals(feed.get("hotspot"));
        String car = Json.str(feed, "car", "");
        if (car.isEmpty()) return;                            // a controller from before 2.18.0
        heardMs = clock.getAsLong();
        boolean changed = false;
        for (Map.Entry<String, Map<String, Object>> e : files.entrySet()) {
            Map<String, Object> m = e.getValue();
            if (m.get("car") != null || Boolean.TRUE.equals(m.get("unsure"))) continue;
            if (car.equals(lastCar)) m.put("car", car);
            else m.put("unsure", true);
            changed = true;
        }
        if (!car.equals(lastCar)) {
            lastCar = car;
            changed = true;
        }
        Object u = feed.get("upload");
        if (u instanceof Map) {
            Map<String, Object> to = Json.obj("url", Json.str((Map<String, Object>) u, "url", ""), "key", Json.str((Map<String, Object>) u, "key", ""));
            if (!to.equals(cars.get(car))) {
                cars.put(car, to);
                changed = true;
            }
        }
        if (changed) save();
    }

    /** No longer paired with that controller: the next one may be another car's. */
    public synchronized void unpaired() {
        lastCar = null;
        heardMs = Long.MIN_VALUE / 2;
        save();
    }

    // ------------------------------------------------------------------ for the engine and its page
    /** Safely in S3: the first to be deleted when space is short. */
    public synchronized boolean sent(String name) {
        Map<String, Object> m = files.get(name);
        return m != null && "sent".equals(m.get("state"));
    }

    /** What the page says about a file. */
    public synchronized String about(String name) {
        Map<String, Object> m = files.get(name);
        if (m == null) return "stays on this phone (from before uploads)";
        if ("sent".equals(m.get("state"))) return "uploaded";
        if ("damaged".equals(m.get("state"))) return "damaged (cut off): not uploaded";
        if (name.equals(sending)) return "uploading " + percent + "%";
        if (Boolean.TRUE.equals(m.get("unsure"))) return "stays on this phone (which car isn't known)";
        if (m.get("note") != null) return "not uploaded: " + m.get("note");
        return "waiting to upload";
    }

    public synchronized Map<String, Object> status() {
        int waiting = 0, sent = 0;
        for (Map<String, Object> m : files.values()) {
            if ("sent".equals(m.get("state"))) sent++;
            else if ("wait".equals(m.get("state")) && !Boolean.TRUE.equals(m.get("unsure"))) waiting++;
        }
        Map<String, Object> w = pf.wifi();
        return Json.obj("state", state, "message", message, "waiting", waiting, "sent", sent, "wifi", settings.get().uploadWifi,
                "wifi_now", Boolean.TRUE.equals(w.get("on")) ? w.get("name") : null, "on_wifi", Boolean.TRUE.equals(w.get("on")));
    }

    /** Upload now: straight away, and whatever the battery. Still only on the chosen Wi-Fi. */
    public String now() {
        String why = blocked(true);
        if (why != null) return why;
        synchronized (this) {
            force = true;
            retryAt = 0;
            wait = 0;
            for (Map<String, Object> m : files.values()) m.remove("skip_ms");
        }
        Thread t = thread;
        if (t != null && sending == null) t.interrupt();      // out of its wait; not out of an upload
        return "Uploading";
    }

    // ------------------------------------------------------------------ running
    void start() {
        thread = new Thread(() -> {
            while (!stopping) {
                boolean more = false;
                try {
                    more = round();
                } catch (RuntimeException e) {
                    Log.e("camera upload", e);
                    set("error", e.toString());
                }
                if (more) continue;
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException e) {
                    // Upload now, or stopping
                }
            }
        }, "camera-upload");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        stopping = true;
        Thread t = thread;
        if (t != null) t.interrupt();
    }

    private void set(String s, String m) {
        if (!s.equals(state)) Log.i("camera upload: " + s + (m.isEmpty() ? "" : ": " + m));
        state = s;
        message = m;
    }

    /** Why nothing may be sent just now, or null. */
    private String blocked(boolean anyBattery) {
        String want = settings.get().uploadWifi;
        if (want.isEmpty()) return "Choose the Wi-Fi to upload on";
        Map<String, Object> w = pf.wifi();
        if (!Boolean.TRUE.equals(w.get("on"))) return "Waiting for the Wi-Fi " + want;
        String on = Json.str(w, "name", "");
        if (on.isEmpty()) return "Android isn't saying which Wi-Fi this is. Open RallyDash Camera on this phone, with Location switched on and allowed";
        if (!on.equals(want)) return "Waiting for the Wi-Fi " + want + " (this is " + on + ")";
        synchronized (this) {
            if (on.equals(carWifi) || onHotspot && clock.getAsLong() - heardMs < HEARD_MS)
                return on + " is the car's Wi-Fi, which is mobile data: choose another";
        }
        if (Boolean.TRUE.equals(w.get("metered"))) return "This phone has " + on + " marked as metered";
        if (anyBattery) return null;
        Map<String, Object> d = pf.device();
        Object b = d.get("battery");
        if (!Boolean.TRUE.equals(d.get("charging")) && !(b instanceof Number && ((Number) b).intValue() > LEAST_BATTERY))
            return "Waiting to be charged (or over " + LEAST_BATTERY + "%)";
        return null;
    }

    /** Sends the next recording if it may; true when it did, so there may be another. */
    public boolean round() {
        tidy();
        String why = blocked(force);
        if (why != null) {
            force = false;
            set(settings.get().uploadWifi.isEmpty() ? "off" : "waiting", why);
            return false;
        }
        String name;
        synchronized (this) {
            if (clock.getAsLong() < retryAt) return false;
            name = next();
        }
        if (name == null) {
            force = false;
            set("ok", "Nothing to upload");
            return false;
        }
        try {
            send(name);
            synchronized (this) { wait = 0; }
            return true;
        } catch (Refused e) {
            // this one was refused: leave it for a day, and carry on with the others
            synchronized (this) {
                Map<String, Object> m = files.get(name);
                if (m != null) {
                    m.put("note", e.getMessage());
                    m.put("skip_ms", clock.getAsLong() + REFUSED_WAIT_MS);
                    save();
                }
            }
            say.accept("upload of " + name + " refused: " + e.getMessage());
            return true;
        } catch (IOException e) {
            synchronized (this) {
                wait = wait == 0 ? 30000 : Math.min(MOST_WAIT_MS, wait * 2);
                retryAt = clock.getAsLong() + wait;
            }
            set("retrying", e.getMessage() + ". Trying again in " + (wait < 60000 ? wait / 1000 + " s" : wait / 60000 + " min"));
            return false;
        } finally {
            sending = null;
        }
    }

    private File file(String name) { return new File(pf.recordDir(), name); }

    /** Forgets files that have been deleted. One just started may not be on the disk yet. */
    private synchronized void tidy() {
        long now = clock.getAsLong();
        File cur = recording.get();
        if (files.entrySet().removeIf(e -> !file(e.getKey()).isFile() && (cur == null || !cur.getName().equals(e.getKey()))
                && Math.abs(now - num(e.getValue(), "start_ms")) > 60000)) save();
    }

    private static long num(Map<String, Object> m, String k) {
        return m.get(k) instanceof Number ? ((Number) m.get(k)).longValue() : 0;
    }

    /** The oldest finished recording that can go. */
    private String next() {
        long now = clock.getAsLong(), best = Long.MAX_VALUE;
        File cur = recording.get();
        String name = null;
        for (Map.Entry<String, Map<String, Object>> e : files.entrySet()) {
            Map<String, Object> m = e.getValue();
            File f = file(e.getKey());
            if (!"wait".equals(m.get("state")) || m.get("car") == null || !cars.containsKey(String.valueOf(m.get("car")))
                    || num(m, "skip_ms") > now || cur != null && cur.getName().equals(e.getKey())
                    || !f.isFile() || Math.abs(now - f.lastModified()) < SETTLE_MS || num(m, "start_ms") >= best) continue;
            best = num(m, "start_ms");
            name = e.getKey();
        }
        return name;
    }

    /** The account service or S3 won't have this file (the others may be fine). */
    static final class Refused extends IOException {
        Refused(String m) { super(m); }
    }

    private void mark(String name, Object... kv) {
        synchronized (this) {
            Map<String, Object> m = files.get(name);
            if (m == null) return;
            m.putAll(Json.obj(kv));
            if (!"wait".equals(m.get("state"))) { m.remove("note"); m.remove("skip_ms"); }
            save();
        }
    }

    private void send(String name) throws IOException {
        File f = file(name);
        if (!complete(f)) {
            mark(name, "state", "damaged");
            say.accept(name + " was cut off (the power went?): it stays on this phone");
            return;
        }
        Map<String, Object> m, to;
        synchronized (this) {
            m = new LinkedHashMap<>(files.get(name));
            to = cars.get(String.valueOf(m.get("car")));
        }
        percent = 0;
        sending = name;
        set("uploading", name);
        long size = f.length();
        String md5 = Json.str(m, "md5", null);
        if (md5 == null || num(m, "size") != size) {
            md5 = md5(f);
            mark(name, "md5", md5, "size", size);
        }
        Map<String, Object> r = ask(Json.str(to, "url", ""), Json.obj("car", m.get("car"), "key", to.get("key"), "camera", num(m, "slot"),
                "start_ms", num(m, "start_ms"), "size", size, "md5", md5));
        if (!Boolean.TRUE.equals(r.get("have"))) put(f, name, size, r);
        mark(name, "state", "sent");
        say.accept(name + " uploaded");
    }

    private HttpURLConnection open(String url) throws IOException {
        // never in the clear (the tests' servers are on this computer)
        if (!url.startsWith("https://") && !url.startsWith("http://127.0.0.1:")) throw new IOException("The upload address isn't https");
        HttpURLConnection h = pf.openOnWifi(new URL(url));
        h.setInstanceFollowRedirects(false);
        h.setConnectTimeout(15000);
        h.setReadTimeout(60000);
        h.setDoOutput(true);
        return h;
    }

    private Map<String, Object> ask(String url, Map<String, Object> body) throws IOException {
        HttpURLConnection h = open(url);
        int code;
        String text;
        try {
            h.setRequestMethod("POST");
            h.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = h.getOutputStream()) {
                o.write(Json.write(body).getBytes(StandardCharsets.UTF_8));
            }
            code = h.getResponseCode();
            text = Uploader.readAll(code >= 400 ? h.getErrorStream() : h.getInputStream());
        } catch (IOException e) {
            throw new IOException("Can't reach RallyDash: " + e.getMessage());
        } finally {
            h.disconnect();
        }
        Map<String, Object> r;
        try {
            r = Json.parseObject(text);
        } catch (RuntimeException e) {
            r = new LinkedHashMap<>();
        }
        if (code == 200) return r;
        String why = Json.str(r, "message", "RallyDash answered " + code);
        // 400, 409, 413: about this file. The rest (the key, the service, the server) would be the same for any.
        if (code == 400 || code == 409 || code == 413) throw new Refused(why);
        throw new IOException(why);
    }

    @SuppressWarnings("unchecked")
    private void put(File f, String name, long size, Map<String, Object> link) throws IOException {
        HttpURLConnection h = open(Json.str(link, "url", ""));
        int code;
        String text;
        try {
            h.setRequestMethod("PUT");
            if (link.get("headers") instanceof Map) {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) link.get("headers")).entrySet())
                    h.setRequestProperty(e.getKey(), String.valueOf(e.getValue()));
            }
            h.setFixedLengthStreamingMode(size);
            try (InputStream in = new FileInputStream(f); OutputStream o = h.getOutputStream()) {
                byte[] b = new byte[65536];
                long done = 0, look = System.nanoTime();
                int n;
                while (done < size && (n = in.read(b, 0, (int) Math.min(b.length, size - done))) > 0) {
                    o.write(b, 0, n);
                    done += n;
                    percent = (int) (done * 100 / size);
                    if (System.nanoTime() - look > 2_000_000_000L) {
                        look = System.nanoTime();
                        String why = stopping ? "Stopping" : blocked(force);
                        if (why != null) throw new Paused(why);
                    }
                }
            }
            code = h.getResponseCode();
            text = Uploader.readAll(code >= 400 ? h.getErrorStream() : h.getInputStream());
        } catch (Paused e) {
            throw e;
        } catch (IOException e) {
            throw new IOException("The upload of " + name + " was cut off: " + e.getMessage());
        } finally {
            h.disconnect();
        }
        if (code / 100 == 2) return;
        // the file isn't what its MD5 said: work it out afresh next time
        if (code == 400) mark(name, "size", 0);
        throw new IOException("S3 answered " + code + " " + Uploader.shorten(text));
    }

    /** Stopped part way because it's no longer allowed (another Wi-Fi, a low battery). */
    static final class Paused extends IOException {
        Paused(String m) { super(m); }
    }

    // ------------------------------------------------------------------ the files
    static String md5(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest d = MessageDigest.getInstance("MD5");
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) d.update(b, 0, n);
            return Base64.getEncoder().encodeToString(d.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /**
     * Whether an MP4 was finished: its index (the "moov" box) is written last, so one cut off by the power has none and
     * can't be played. Reads only each box's size and name.
     */
    static boolean complete(File f) throws IOException {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long at = 0, len = r.length();
            List<String> seen = new ArrayList<>();
            while (at + 8 <= len) {
                r.seek(at);
                long size = r.readInt() & 0xFFFFFFFFL;
                byte[] t = new byte[4];
                r.readFully(t);
                int head = 8;
                if (size == 1) {
                    if (at + 16 > len) return false;
                    size = r.readLong();
                    head = 16;
                } else if (size == 0) {
                    size = len - at;                          // to the end of the file
                }
                if (size < head || size > len - at) return false;
                seen.add(new String(t, StandardCharsets.ISO_8859_1));
                at += size;
            }
            return seen.contains("moov") && seen.contains("mdat");
        }
    }
}
