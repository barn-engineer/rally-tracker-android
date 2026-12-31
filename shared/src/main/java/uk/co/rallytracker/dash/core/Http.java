package uk.co.rallytracker.dash.core;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A small HTTP/1.1 server for the pages: one thread per connection, one request per connection (Connection: close),
 * and server-sent events for the live data. Listens on all addresses, so other devices on the car's Wi-Fi can open
 * the pages too.
 */
public final class Http extends Thread {
    public interface Handler { void handle(Request req, Response res) throws IOException; }

    public static final class Request {
        public String method, path, query = "";
        public final Map<String, String> headers = new LinkedHashMap<>();
        public byte[] body = new byte[0];
        public InetAddress remote;
        /** Came over HTTPS (always, from other devices, once the server has a certificate). */
        public boolean secure;
        /** Who it is, once let in: "local" (this phone), or a paired device's type (dash, trip, camera, browser). */
        public String who;
        /** The paired device itself (null for this phone): a live screen keeps its "last seen" up to date (2.18.1). */
        Pairing.Device device;
        /** 2.18.1: from the account site, with RallyDash's own admin signed in: it's shown the server addresses. */
        boolean admin;

        /** From this device itself (the app's own screens), not another device on the Wi-Fi. */
        public boolean local() { return remote != null && remote.isLoopbackAddress(); }

        public String param(String k) {
            for (String kv : query.split("&")) {
                int i = kv.indexOf('=');
                String key = i < 0 ? kv : kv.substring(0, i);
                if (key.equals(k)) {
                    try { return i < 0 ? "" : URLDecoder.decode(kv.substring(i + 1), "UTF-8"); }
                    catch (java.io.UnsupportedEncodingException e) { return ""; }
                }
            }
            return null;
        }

        public String text() { return new String(body, StandardCharsets.UTF_8); }
    }

    public static final class Response {
        private final OutputStream out;
        boolean sent;

        Response(OutputStream out) { this.out = out; }

        public void send(int code, String ctype, byte[] body, Map<String, String> extra) throws IOException {
            StringBuilder h = new StringBuilder();
            h.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
            h.append("Content-Type: ").append(ctype).append("\r\n");
            h.append("Content-Length: ").append(body.length).append("\r\n");
            h.append("Connection: close\r\n");
            boolean cache = extra != null && extra.containsKey("Cache-Control");
            if (!cache) h.append("Cache-Control: no-store\r\n");
            if (extra != null) for (Map.Entry<String, String> e : extra.entrySet()) h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            h.append("\r\n");
            out.write(h.toString().getBytes(StandardCharsets.UTF_8));
            out.write(body);
            out.flush();
            sent = true;
        }

        public void json(int code, Object obj) throws IOException {
            send(code, "application/json", Json.write(obj).getBytes(StandardCharsets.UTF_8), null);
        }

        public void text(int code, String ctype, String body) throws IOException {
            send(code, ctype, body.getBytes(StandardCharsets.UTF_8), null);
        }

        /** Starts a server-sent event stream; write "data: ...\n\n" to the stream it returns. */
        public OutputStream stream() throws IOException {
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            sent = true;
            return out;
        }

        /** A file of unknown length (a log being written): sends what is there now. */
        public void file(java.io.File f, String ctype, String downloadName) throws IOException {
            long size = f.length();
            StringBuilder h = new StringBuilder("HTTP/1.1 200 OK\r\nContent-Type: " + ctype + "\r\nContent-Length: " + size
                    + "\r\nConnection: close\r\nCache-Control: no-store\r\n");
            if (downloadName != null) h.append("Content-Disposition: attachment; filename=\"").append(downloadName).append("\"\r\n");
            h.append("\r\n");
            out.write(h.toString().getBytes(StandardCharsets.UTF_8));
            try (InputStream in = new java.io.FileInputStream(f)) {
                byte[] buf = new byte[65536];
                long left = size;
                while (left > 0) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n <= 0) break;
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
            out.flush();
            sent = true;
        }

        /**
         * Several files as one zip, packed as it's sent (2.27.0): nothing is kept on the phone, and little in memory. Each file is
         * what is there now, as one may still be being written. readme goes in as README.txt.
         */
        public void zip(java.util.List<java.io.File> files, String readme, String downloadName) throws IOException {
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nConnection: close\r\nCache-Control: no-store\r\n"
                    + "Content-Disposition: attachment; filename=\"" + downloadName + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            sent = true;
            java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(new java.io.BufferedOutputStream(out, 65536));
            z.setLevel(java.util.zip.Deflater.BEST_SPEED);
            byte[] buf = new byte[65536];
            for (java.io.File f : files) {
                long left = f.length();
                java.util.zip.ZipEntry e = new java.util.zip.ZipEntry(f.getName());
                e.setTime(f.lastModified());
                try (InputStream in = new java.io.FileInputStream(f)) {
                    z.putNextEntry(e);
                    while (left > 0) {
                        int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                        if (n <= 0) break;
                        z.write(buf, 0, n);
                        left -= n;
                    }
                    z.closeEntry();
                } catch (java.io.FileNotFoundException gone) {
                    // cleared out to make room since the page was opened: the rest still go
                }
            }
            z.putNextEntry(new java.util.zip.ZipEntry("README.txt"));
            z.write(readme.getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            z.finish();
            z.flush();
        }
    }

    static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 301: return "Moved Permanently";
            case 302: return "Found";
            case 401: return "Unauthorized";
            case 400: return "Bad Request";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 409: return "Conflict";
            case 413: return "Payload Too Large";
            default: return code >= 500 ? "Server Error" : "Status";
        }
    }

    private final int port;
    private final Handler handler;
    private final String name;
    private volatile ServerSocket server;
    private volatile boolean stopping;
    private volatile javax.net.ssl.SSLContext tls;

    /**
     * Serve HTTPS on the same port: TLS is spotted from the first byte. Plain http from another device is sent to
     * the https address; plain http from this device itself (its own screen, 127.0.0.1) is still served.
     */
    public Http tls(javax.net.ssl.SSLContext ctx) {
        tls = ctx;
        return this;
    }

    public Http(String name, int port, Handler handler) {
        super("http-" + name);
        setDaemon(true);
        this.name = name;
        this.port = port;
        this.handler = handler;
    }

    /** Binds now (so a busy port is reported at once), then serves on its own thread. */
    public void bindAndStart() throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(port));
        server = s;
        start();
        Log.i(name + " page on port " + port);
    }

    public int port() { return server.getLocalPort(); }

    public void shutdown() {
        stopping = true;
        try { if (server != null) server.close(); } catch (IOException ignored) {}
    }

    @Override
    public void run() {
        int failed = 0;
        while (!stopping) {
            final Socket c;
            try {
                c = server.accept();
            } catch (IOException e) {
                // 2.26.1: too many connections at once, say. It used to give up here, and no page answered until the app was restarted
                if (stopping) return;
                if (failed++ == 0) trouble.accept("The " + name + " web server had an error, and is trying again: " + e.getMessage());
                try { Thread.sleep(500); } catch (InterruptedException x) { return; }
                if (server.isClosed()) reopen();
                continue;
            }
            if (failed > 0) trouble.accept("The " + name + " web server is working again");
            failed = 0;
            try {
                Thread t = new Thread(() -> serve(c), name + "-conn");
                t.setDaemon(true);
                t.start();
            } catch (OutOfMemoryError e) {          // no room for another thread: turn this one away, not the whole server
                try { c.close(); } catch (IOException ignored) {}
            }
        }
    }

    private volatile java.util.function.Consumer<String> trouble = Log::w;

    /** Told, in words, when the server has an error and when it's working again. */
    public void onTrouble(java.util.function.Consumer<String> t) { trouble = t; }

    private void reopen() {
        try {
            ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(server.getLocalPort()));
            server = s;
            if (stopping) s.close();
        } catch (IOException e) {
            Log.w(name + ": cannot open the port again yet: " + e.getMessage());
        }
    }

    /** Looks at a connection's first byte without consuming it (Android: uk.co.rallytracker.dash.net.SocketPeek). */
    public interface Peeker {
        /** The first byte, still left on the socket; -1 if the client closed. */
        int peek(Socket s, int timeoutMs) throws IOException;
    }

    /** Set on Android (found by name, so the core needs no Android classes); null on desktop Java. */
    public static volatile Peeker PEEK = findPeeker();

    private static Peeker findPeeker() {
        try {
            Class.forName("android.system.Os");
            return (Peeker) Class.forName("uk.co.rallytracker.dash.net.SocketPeek").getDeclaredConstructor().newInstance();
        } catch (Throwable e) {
            return null;
        }
    }

    private void serve(Socket c) {
        Socket s = c;
        try {
            c.setSoTimeout(15000);
            InputStream in;
            java.io.OutputStream out;
            boolean secure = false;
            javax.net.ssl.SSLContext t = tls;
            if (t != null) {
                Peeker pk = PEEK;
                if (pk != null) {
                    // Android: look at the first byte without taking it, then layer TLS on the untouched socket
                    int first = pk.peek(c, 15000);
                    if (first < 0) return;
                    if (first == 0x16) {        // a TLS handshake
                        javax.net.ssl.SSLSocket ss = (javax.net.ssl.SSLSocket) t.getSocketFactory()
                                .createSocket(c, c.getInetAddress().getHostAddress(), c.getPort(), true);
                        ss.setUseClientMode(false);
                        s = ss;
                        secure = true;
                        in = new BufferedInputStream(ss.getInputStream());
                        out = ss.getOutputStream();
                    } else {
                        in = new BufferedInputStream(c.getInputStream());
                        out = c.getOutputStream();
                    }
                } else {
                    // desktop Java: read the first byte, and hand it back to the TLS layer (Java 8's
                    // createSocket(Socket, InputStream, boolean), which Android doesn't have: called by reflection)
                    InputStream raw = c.getInputStream();
                    int first = raw.read();
                    if (first < 0) return;
                    byte[] one = {(byte) first};
                    if (first == 0x16) {
                        javax.net.ssl.SSLSocketFactory f = t.getSocketFactory();
                        javax.net.ssl.SSLSocket ss;
                        try {
                            ss = (javax.net.ssl.SSLSocket) javax.net.ssl.SSLSocketFactory.class.getMethod("createSocket", Socket.class, InputStream.class, boolean.class)
                                    .invoke(f, c, new java.io.ByteArrayInputStream(one), true);
                        } catch (ReflectiveOperationException e) {
                            throw new IOException("https not supported here: " + e);
                        }
                        ss.setUseClientMode(false);
                        s = ss;
                        secure = true;
                        in = new BufferedInputStream(ss.getInputStream());
                        out = ss.getOutputStream();
                    } else {
                        in = new BufferedInputStream(new java.io.SequenceInputStream(new java.io.ByteArrayInputStream(one), raw));
                        out = c.getOutputStream();
                    }
                }
            } else {
                in = new BufferedInputStream(c.getInputStream());
                out = c.getOutputStream();
            }
            Request req = new Request();
            req.remote = c.getInetAddress();
            req.secure = secure;
            String line = readLine(in);
            if (line == null || line.isEmpty()) return;
            String[] p = line.split(" ");
            if (p.length < 2) return;
            req.method = p[0].toUpperCase(Locale.ROOT);
            String target = p[1];
            int q = target.indexOf('?');
            req.path = q < 0 ? target : target.substring(0, q);
            if (q >= 0) req.query = target.substring(q + 1);
            String h;
            while ((h = readLine(in)) != null && !h.isEmpty()) {
                int i = h.indexOf(':');
                if (i > 0) req.headers.put(h.substring(0, i).trim().toLowerCase(Locale.ROOT), h.substring(i + 1).trim());
            }
            int len = 0;
            try { len = Integer.parseInt(req.headers.getOrDefault("content-length", "0")); } catch (NumberFormatException ignored) {}
            Response res = new Response(out);
            if (t != null && !secure && !req.local()) {
                // plain http from another device: to the https address (same port)
                String host = req.headers.getOrDefault("host", "");
                String loc = "https://" + host + req.path + (req.query.isEmpty() ? "" : "?" + req.query);
                res.send(301, "text/plain; charset=utf-8", ("This page is at " + loc).getBytes(StandardCharsets.UTF_8),
                        java.util.Collections.singletonMap("Location", loc));
                return;
            }
            if (len > 2_000_000) {
                res.json(413, Json.obj("ok", false, "message", "too large"));
                return;
            }
            if (len > 0) {
                byte[] b = new byte[len];
                int got = 0;
                while (got < len) {
                    int n = in.read(b, got, len - got);
                    if (n < 0) break;
                    got += n;
                }
                req.body = b;
            }
            s.setSoTimeout(0);
            handler.handle(req, res);
            if (!res.sent) res.json(404, Json.obj("ok", false, "message", "not found"));
        } catch (IOException ignored) {
            // the browser went away (or refused the certificate)
        } catch (RuntimeException e) {
            Log.e(name + ": request failed", e);
        } finally {
            try { s.close(); } catch (IOException ignored) {}
            if (s != c) try { c.close(); } catch (IOException ignored) {}
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(128);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("line too long");
        }
        if (c < 0 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }
}
