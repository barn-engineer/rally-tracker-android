package uk.co.rallytracker.dash.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.HttpsURLConnection;

/**
 * Copies the logs to S3 while they are written: every upload_every_s the new whole lines of each log go up as one
 * gzip part, so a stage's data reaches S3 within a minute or two of a connection, and nothing is lost when there
 * isn't one (the log stays on the device; where each file got to is kept in upload.json).
 *
 * S3 keys: <prefix>/<thing>/<run>/engine-0001.csv.gz, gps-0001.csv.gz, motion-0001.csv.gz,
 * stage-0001.csv.gz (from 2.20.0), ... (run = 20261214-230344). Joined in
 * order, a file's parts make the whole CSV (gzip parts may simply be concatenated).
 *
 * Signing in: the AWS IoT credentials provider swaps the device certificate (the MQTT one) for short-lived keys
 * of an IAM role (through its role alias) that may only write to the bucket.
 */
public final class Uploader extends Thread {
    private final File dir, certDir, stateFile;
    private final Motion.Run current;
    private volatile Config cfg;
    private volatile boolean stopping, kick;
    private final Map<String, Map<String, Object>> files = new LinkedHashMap<>();

    private String akid, secret, token;
    private long expiresMs;

    private volatile String state = "off", message = "";
    private volatile long sentBytes, sentParts, lastOkMs;
    private volatile long waitingBytes;

    public Uploader(Config cfg, File logDir, File certDir, File stateFile, Motion.Run current) {
        super("upload");
        setDaemon(true);
        this.cfg = cfg;
        this.dir = logDir;
        this.certDir = certDir;
        this.stateFile = stateFile;
        this.current = current;
        load();
    }

    @SuppressWarnings("unchecked")
    private void load() {
        try {
            if (stateFile.exists()) {
                Map<String, Object> m = Json.parseObject(Files.read(stateFile));
                for (Map.Entry<String, Object> e : m.entrySet()) {
                    if (e.getValue() instanceof Map) files.put(e.getKey(), (Map<String, Object>) e.getValue());
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.w("upload: cannot read " + stateFile.getName() + ": starting again");
        }
    }

    private void save() {
        try {
            Files.writeAtomic(stateFile, Json.write(files));
        } catch (IOException e) {
            Log.w("upload: cannot save " + stateFile.getName() + ": " + e.getMessage());
        }
    }

    /** Whether data logging is on for this car (its subscription): off, the logs stay on the phone. */
    private volatile java.util.function.BooleanSupplier gate = () -> true;
    public void setGate(java.util.function.BooleanSupplier g) { gate = g; }

    public void reconfigure(Config c) {
        Config old = cfg;
        cfg = c;
        if (!old.credHost.equals(c.credHost) || !old.roleAlias.equals(c.roleAlias) || !old.thingName.equals(c.thingName)) {
            synchronized (this) {
                expiresMs = 0;
            }
        }
        now();
    }

    /** Upload straight away (settings changed, or the Upload now button). */
    public void now() {
        kick = true;
        interrupt();
    }

    public void shutdown() {
        stopping = true;
        interrupt();
    }

    public Map<String, Object> status() {
        Config c = cfg;
        return Json.obj("enabled", c.upload, "state", c.upload ? state : "off", "message", c.upload ? message : "",
                "bucket", c.s3Bucket, "sent_mb", Math.round(sentBytes / 1048576.0 * 100) / 100.0, "parts", sentParts,
                "waiting_mb", Math.round(waitingBytes / 1048576.0 * 100) / 100.0,
                "last_ok", lastOkMs == 0 ? null : lastOkMs / 1000.0);
    }

    private void set(String s, String m) {
        if (!s.equals(state) || !m.equals(message)) {
            if (!s.equals(state)) Log.i("upload: " + s + (m.isEmpty() ? "" : ": " + m));
            state = s;
            message = m;
        }
    }

    @Override
    public void run() {
        while (!stopping) {
            Config c = cfg;
            kick = false;
            if (!c.upload) {
                set("off", "");
            } else if (!gate.getAsBoolean()) {
                set("not_subscribed", "Data logging isn't subscribed for this car: the logs stay on this phone (RallyDash account › Services)");
            } else if (c.s3Bucket.isEmpty() || c.credHost.isEmpty() || c.roleAlias.isEmpty() || c.thingName.isEmpty()) {
                set("no_settings", "Set the bucket, the credentials endpoint, the role alias and the thing name (Settings)");
            } else if (!Certs.present(certDir)) {
                set("no_certs", "No certificates: import Secrets.h (Settings)");
            } else {
                try {
                    round(c);
                } catch (IOException e) {
                    set("offline", e.getMessage() + " (trying again shortly)");
                } catch (RuntimeException e) {
                    Log.e("upload", e);
                    set("error", e.toString());
                }
            }
            try {
                long wait = (long) (c.uploadEveryS * 1000);
                if (!state.equals("ok") && !state.equals("off") && c.upload) wait = Math.min(wait, 30000);
                if (!kick) Thread.sleep(wait);
            } catch (InterruptedException e) {
                if (stopping) return;
            }
        }
    }

    /** One pass now, on the caller's thread (the tests). */
    public void uploadOnce() throws IOException {
        round(cfg);
    }

    /** One pass over the logs: each file's new whole lines go up as one part. */
    private void round(Config c) throws IOException {
        String run = current.stamp();
        List<File> logs = DataLogger.allFiles(dir);
        // forget files that were deleted (the oldest go when the logs reach log_max_mb)
        java.util.Set<String> names = new java.util.HashSet<>();
        for (File f : logs) names.add(f.getName());
        if (files.keySet().retainAll(names)) save();
        long waiting = 0;
        for (File f : logs) {
            Map<String, Object> st = files.get(f.getName());
            long off = st == null ? 0 : ((Number) st.get("offset")).longValue();
            waiting += Math.max(0, f.length() - off);
        }
        waitingBytes = waiting;
        int sent = 0;
        for (File f : logs) {
            if (stopping || !cfg.upload) return;
            String name = f.getName();
            Map<String, Object> st = files.get(name);
            if (st == null) {
                st = Json.obj("offset", 0, "parts", 0);
                files.put(name, st);
            }
            long off = ((Number) st.get("offset")).longValue();
            int parts = ((Number) st.get("parts")).intValue();
            long len = f.length();
            if (len <= off) continue;
            boolean open = run != null && name.substring(name.indexOf('-') + 1, name.indexOf('-') + 16).equals(run);
            byte[] chunk = read(f, off, Math.min(len - off, 16L * 1024 * 1024));
            int end = chunk.length;
            if (open || len - off > chunk.length) {
                // only whole lines: the rest comes next time
                while (end > 0 && chunk[end - 1] != '\n') end--;
                if (end == 0) continue;
            }
            byte[] gz = gzip(chunk, end);
            String kind = name.startsWith("motion-") ? "motion" : name.startsWith("gps-") ? "gps"
                    : name.startsWith("stage-") ? "stage" : "engine";
            String stamp = name.substring(name.indexOf('-') + 1, name.indexOf('-') + 16);
            String key = (c.s3Prefix.isEmpty() ? "" : c.s3Prefix + "/") + c.thingName + "/" + stamp + "/"
                    + String.format(Locale.ROOT, "%s-%04d.csv.gz", kind, parts + 1);
            put(c, key, gz);
            st.put("offset", off + end);
            st.put("parts", parts + 1);
            save();
            sentBytes += end;
            sentParts++;
            waitingBytes = Math.max(0, waitingBytes - end);
            lastOkMs = System.currentTimeMillis();
            sent++;
        }
        set("ok", sent == 0 ? "Up to date" : "Sent " + sent + " part" + (sent == 1 ? "" : "s"));
    }

    static byte[] read(File f, long off, long n) throws IOException {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            r.seek(off);
            byte[] b = new byte[(int) n];
            r.readFully(b);
            return b;
        }
    }

    static byte[] gzip(byte[] b, int len) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(len / 4 + 64);
        try (GZIPOutputStream g = new GZIPOutputStream(bo)) {
            g.write(b, 0, len);
        }
        return bo.toByteArray();
    }

    // ------------------------------------------------------------------ AWS
    /** Short-lived keys from the AWS IoT credentials provider, for the device certificate. */
    private synchronized void credentials(Config c) throws IOException {
        if (akid != null && System.currentTimeMillis() < expiresMs - 5 * 60000) return;
        HttpsURLConnection h;
        try {
            h = (HttpsURLConnection) new URL("https://" + c.credHost + "/role-aliases/" + SigV4.encodePath(c.roleAlias)
                    + "/credentials").openConnection();
            h.setSSLSocketFactory(Certs.clientFactory(certDir));
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException("the certificates do not load: " + e.getMessage());
        }
        h.setConnectTimeout(10000);
        h.setReadTimeout(15000);
        h.setRequestProperty("x-amzn-iot-thingname", c.thingName);
        int code;
        String body;
        try {
            code = h.getResponseCode();
            body = readAll(code >= 400 ? h.getErrorStream() : h.getInputStream());
        } catch (IOException e) {
            throw new IOException("cannot reach the credentials endpoint " + c.credHost + ": " + e.getMessage());
        } finally {
            h.disconnect();
        }
        if (code != 200) {
            String why = code == 403 ? "refused (403): check the IoT policy allows iot:AssumeRoleWithCertificate on the role alias"
                    : code == 404 ? "not found (404): check the role alias name" : "error " + code;
            throw new IOException("credentials " + why + " " + shorten(body));
        }
        Map<String, Object> m = Json.parseObject(body);
        @SuppressWarnings("unchecked")
        Map<String, Object> cr = (Map<String, Object>) m.get("credentials");
        if (cr == null) throw new IOException("credentials: unexpected answer " + shorten(body));
        akid = Json.str(cr, "accessKeyId", "");
        secret = Json.str(cr, "secretAccessKey", "");
        token = Json.str(cr, "sessionToken", "");
        expiresMs = parseTime(Json.str(cr, "expiration", ""));
    }

    static long parseTime(String iso) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return f.parse(iso.length() >= 19 ? iso.substring(0, 19) : iso).getTime();
        } catch (Exception e) {
            return System.currentTimeMillis() + 15 * 60000;
        }
    }

    private void put(Config c, String key, byte[] body) throws IOException {
        credentials(c);
        String host, path, url;
        if (c.s3Endpoint.isEmpty()) {
            host = c.s3Bucket + ".s3." + c.s3Region + ".amazonaws.com";
            path = "/" + SigV4.encodePath(key);
            url = "https://" + host + path;
        } else {
            URL e = new URL(c.s3Endpoint);
            host = e.getHost() + (e.getPort() > 0 ? ":" + e.getPort() : "");
            path = "/" + SigV4.encodePath(c.s3Bucket) + "/" + SigV4.encodePath(key);
            url = c.s3Endpoint + path;
        }
        Map<String, String> hd = new LinkedHashMap<>();
        hd.put("host", host);
        hd.put("content-type", "application/gzip");
        String a, s, t;
        synchronized (this) {
            a = akid;
            s = secret;
            t = token;
        }
        SigV4.sign("PUT", path, hd, body, c.s3Region, "s3", a, s, t, System.currentTimeMillis());
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(60000);
        h.setRequestMethod("PUT");
        h.setDoOutput(true);
        h.setFixedLengthStreamingMode(body.length);
        for (Map.Entry<String, String> e : hd.entrySet()) {
            if (!e.getKey().equals("host")) h.setRequestProperty(e.getKey(), e.getValue());
        }
        int code;
        String resp;
        try {
            try (OutputStream o = h.getOutputStream()) {
                o.write(body);
            }
            code = h.getResponseCode();
            resp = readAll(code >= 400 ? h.getErrorStream() : h.getInputStream());
        } catch (IOException e) {
            throw new IOException("cannot reach S3: " + e.getMessage());
        } finally {
            h.disconnect();
        }
        if (code == 403 && resp.contains("ExpiredToken")) {
            synchronized (this) {
                expiresMs = 0;
            }
        }
        if (code / 100 != 2) {
            String why = code == 403 ? "refused (403): check the role may s3:PutObject in the bucket"
                    : code == 404 ? "no such bucket (404)" : "error " + code;
            throw new IOException("S3 " + why + " " + shorten(resp));
        }
    }

    /** An S3 answer: its status and body. */
    public static final class S3Reply {
        public final int code;
        public final byte[] body;

        S3Reply(int code, byte[] body) {
            this.code = code;
            this.body = body;
        }

        public String text() { return new String(body, StandardCharsets.UTF_8); }
    }

    /**
     * Any S3 request with the car's short-lived keys (GET, PUT, DELETE), for the layout library. query is canonical
     * ("list-type=2&prefix=layouts%2F") or "". A 403 or 5xx answer is returned, not thrown; no connection throws.
     */
    public S3Reply s3(String method, String key, String query, byte[] body, String contentType) throws IOException {
        return s3(null, method, key, query, body, contentType, null);
    }

    /**
     * The same in another bucket (null: the log bucket), e.g. the apps' bucket. With to (a GET), the answer's body
     * goes to that file as it comes (an app is tens of MB) and the reply's body is empty.
     */
    public S3Reply s3(String bucket, String method, String key, String query, byte[] body, String contentType, java.io.File to) throws IOException {
        Config c = cfg;
        if (c.s3Bucket.isEmpty()) throw new IOException("no S3 bucket set (Log upload card)");
        if (!Certs.present(certDir)) throw new IOException("no certificates imported");
        if (bucket == null || bucket.isEmpty()) bucket = c.s3Bucket;
        credentials(c);
        if (body == null) body = new byte[0];
        String host, path, url;
        String k = key.isEmpty() ? "" : SigV4.encodePath(key);
        if (c.s3Endpoint.isEmpty()) {
            host = bucket + ".s3." + c.s3Region + ".amazonaws.com";
            path = "/" + k;
            url = "https://" + host + path;
        } else {
            URL e = new URL(c.s3Endpoint);
            host = e.getHost() + (e.getPort() > 0 ? ":" + e.getPort() : "");
            path = "/" + SigV4.encodePath(bucket) + "/" + k;
            url = c.s3Endpoint + path;
        }
        if (!query.isEmpty()) url += "?" + query;
        Map<String, String> hd = new LinkedHashMap<>();
        hd.put("host", host);
        if (contentType != null) hd.put("content-type", contentType);
        String a, s, t;
        synchronized (this) {
            a = akid;
            s = secret;
            t = token;
        }
        SigV4.sign(method, path, query, hd, body, c.s3Region, "s3", a, s, t, System.currentTimeMillis());
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(30000);
        h.setRequestMethod(method);
        for (Map.Entry<String, String> e : hd.entrySet()) {
            if (!e.getKey().equals("host")) h.setRequestProperty(e.getKey(), e.getValue());
        }
        try {
            if (method.equals("PUT")) {
                h.setDoOutput(true);
                h.setFixedLengthStreamingMode(body.length);
                try (OutputStream o = h.getOutputStream()) {
                    o.write(body);
                }
            }
            int code = h.getResponseCode();
            InputStream in = code >= 400 ? h.getErrorStream() : h.getInputStream();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            if (to != null && code == 200 && in != null) {
                try (InputStream x = in; OutputStream o = new java.io.FileOutputStream(to)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = x.read(buf)) > 0) o.write(buf, 0, n);
                }
                return new S3Reply(code, new byte[0]);
            }
            if (in != null) {
                try (InputStream x = in) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = x.read(buf)) > 0) b.write(buf, 0, n);
                }
            }
            if (code == 403 && b.toString("UTF-8").contains("ExpiredToken")) {
                synchronized (this) {
                    expiresMs = 0;
                }
            }
            return new S3Reply(code, b.toByteArray());
        } catch (IOException e) {
            throw new IOException("cannot reach S3: " + e.getMessage());
        } finally {
            h.disconnect();
        }
    }

    public java.io.File certDir() { return certDir; }

    public static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream x = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = x.read(buf)) > 0) b.write(buf, 0, n);
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static String shorten(String s) {
        s = s.replaceAll("\\s+", " ").trim();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("<Message>(.*?)</Message>").matcher(s);
        if (m.find()) s = m.group(1);
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }
}
