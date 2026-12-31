package uk.co.rallytracker.dash.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Managing the controller from the RallyDash account site (2.8.0), from anywhere, within seconds.
 *
 * The account site sends a request (the owner signed in; the account checks the car is theirs) to AWS IoT on
 * RALLY/CMD/<thing>, which only this car may listen to. It is one of the controller's own web requests:
 * {"id", "ts", "port": "dash"|"trip", "method", "path", "query", "body"}. It runs here exactly as if it came from the
 * controller's own screen (no admin PIN: the account owner is the car's owner), and the answer goes back on
 * RALLY/REPLY/<thing> in parts of at most PART characters: {"id", "part", "parts", "status", "ctype", "b64", "data"}.
 * So the website shows the controller's own settings, setup, apps and trip meter pages, always the ones this version
 * has, and changes take effect straight away.
 *
 * Not relayed: the live streams (/api/stream: the site polls /api/state instead), anything older than MAX_AGE_S (a
 * request that waited somewhere), and answers over MAX_BYTES (a long log: those are on the controller itself).
 */
public final class Manage {
    public interface Pages {
        void dash(Http.Request req, Http.Response res) throws IOException;
        void trip(Http.Request req, Http.Response res) throws IOException;
    }
    public interface Replies { boolean send(byte[] payload); }

    public static final int PART = 90000;
    static final int MAX_BYTES = 1500000;
    static final double MAX_AGE_S = 120;

    private final Pages pages;
    private final Replies replies;
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "manage");
        t.setDaemon(true);
        return t;
    });
    private volatile long lastMs;
    private volatile int count;

    public Manage(Pages pages, Replies replies) {
        this.pages = pages;
        this.replies = replies;
    }

    /** When the account site last asked something (ms), and how many requests since starting. */
    public long lastMs() { return lastMs; }
    public int count() { return count; }

    /** A request from the account site (on the MQTT reader thread: handed to the pool straight away). */
    public void request(byte[] payload) {
        Map<String, Object> m;
        try {
            Object o = Json.parse(new String(payload, StandardCharsets.UTF_8));
            if (!(o instanceof Map)) return;
            @SuppressWarnings("unchecked") Map<String, Object> mm = (Map<String, Object>) o;
            m = mm;
        } catch (RuntimeException e) {
            Log.w("account site: a request that isn't JSON");
            return;
        }
        pool.execute(() -> {
            try {
                for (byte[] r : run(m, System.currentTimeMillis())) replies.send(r);
            } catch (RuntimeException e) {
                Log.w("account site: " + e);
            }
        });
    }

    /** Runs one request; the replies to send, in order (none if it has no id). */
    public List<byte[]> run(Map<String, Object> m, long nowMs) {
        String id = Json.str(m, "id", "");
        if (id.isEmpty() || id.length() > 64) return new ArrayList<>();
        double ts = m.get("ts") instanceof Number ? ((Number) m.get("ts")).doubleValue() : 0;
        if (ts > 0 && Math.abs(nowMs / 1000.0 - ts) > MAX_AGE_S) return reply(id, 408, "text/plain", "Too old: send it again".getBytes(StandardCharsets.UTF_8));
        String method = Json.str(m, "method", "GET").toUpperCase(Locale.ROOT);
        String path = Json.str(m, "path", "/");
        if (!method.equals("GET") && !method.equals("POST")) return reply(id, 405, "text/plain", "GET or POST".getBytes(StandardCharsets.UTF_8));
        if (!path.startsWith("/") || path.contains("..") || path.length() > 300) return reply(id, 400, "text/plain", "Bad path".getBytes(StandardCharsets.UTF_8));
        if (path.equals("/api/stream")) return reply(id, 501, "text/plain", "Live streams aren't relayed: use /api/state".getBytes(StandardCharsets.UTF_8));
        boolean trip = "trip".equals(Json.str(m, "port", "dash"));
        Http.Request q = new Http.Request();
        q.method = method;
        q.path = path;
        q.query = Json.str(m, "query", "");
        Object body = m.get("body");
        q.body = body == null ? new byte[0] : (body instanceof String ? (String) body : Json.write(body)).getBytes(StandardCharsets.UTF_8);
        q.headers.put("content-type", "application/json");
        q.remote = InetAddress.getLoopbackAddress();       // as the controller's own screen
        q.secure = true;
        q.who = "local";
        q.admin = Boolean.TRUE.equals(m.get("admin"));      // said by the account service, never by the page
        Capped out = new Capped();
        Http.Response r = new Http.Response(out);
        lastMs = nowMs;
        count++;
        if (method.equals("POST")) Log.i("account site: " + (trip ? "trip " : "") + path);
        try {
            if (trip) pages.trip(q, r); else pages.dash(q, r);
        } catch (IOException | RuntimeException e) {
            if (out.full) return tooBig(id);
            return reply(id, 500, "text/plain", ("The controller couldn't do that: " + e.getMessage()).getBytes(StandardCharsets.UTF_8));
        }
        if (out.full) return tooBig(id);
        if (!r.sent) return reply(id, 404, "text/plain", "Not found".getBytes(StandardCharsets.UTF_8));
        return parse(id, out.kept.toByteArray());
    }

    private static List<byte[]> tooBig(String id) {
        return reply(id, 413, "text/plain", "Too big to send to the website: open it on the controller".getBytes(StandardCharsets.UTF_8));
    }

    /** Stops an answer as soon as it's too big (2.27.0): a long log used to be read into the phone's memory first. */
    private static final class Capped extends java.io.OutputStream {
        final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        boolean full;

        @Override public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }

        @Override public void write(byte[] b, int off, int n) throws IOException {
            if (full || kept.size() + n > MAX_BYTES) {
                full = true;
                throw new IOException("too big");
            }
            kept.write(b, off, n);
        }
    }

    /** The raw HTTP answer (status line, headers, body), as the account site wants it. */
    List<byte[]> parse(String id, byte[] raw) {
        int split = -1;
        for (int i = 0; i + 3 < raw.length; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r' && raw[i + 3] == '\n') { split = i; break; }
        }
        if (split < 0) return reply(id, 502, "text/plain", "No answer".getBytes(StandardCharsets.UTF_8));
        String head = new String(raw, 0, split, StandardCharsets.ISO_8859_1);
        String[] lines = head.split("\r\n");
        int status = 200;
        try { status = Integer.parseInt(lines[0].split(" ")[1]); } catch (RuntimeException ignored) { }
        String ctype = "application/octet-stream";
        for (String l : lines) {
            int c = l.indexOf(':');
            if (c > 0 && l.substring(0, c).trim().equalsIgnoreCase("Content-Type")) ctype = l.substring(c + 1).trim();
        }
        byte[] body = java.util.Arrays.copyOfRange(raw, split + 4, raw.length);
        return reply(id, status, ctype, body);
    }

    static boolean textual(String ctype) {
        String c = ctype.toLowerCase(Locale.ROOT);
        return c.startsWith("text/") || c.contains("json") || c.contains("javascript") || c.contains("xml") || c.contains("svg");
    }

    /** The answer in parts small enough for one IoT message each. */
    static List<byte[]> reply(String id, int status, String ctype, byte[] body) {
        boolean b64 = !textual(ctype);
        String data = b64 ? Base64.getEncoder().encodeToString(body) : new String(body, StandardCharsets.UTF_8);
        int parts = Math.max(1, (data.length() + PART - 1) / PART);
        List<byte[]> out = new ArrayList<>();
        for (int i = 0; i < parts; i++) {
            String piece = data.substring(i * PART, Math.min(data.length(), (i + 1) * PART));
            out.add(Json.write(Json.obj("id", id, "part", i, "parts", parts, "status", status, "ctype", ctype, "b64", b64,
                    "data", piece)).getBytes(StandardCharsets.UTF_8));
        }
        return out;
    }
}
