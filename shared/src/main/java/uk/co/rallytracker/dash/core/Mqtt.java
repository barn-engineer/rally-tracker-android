package uk.co.rallytracker.dash.core;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import javax.net.SocketFactory;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * A small MQTT 3.1.1 client, enough for AWS IoT Core: connect over TLS with a client certificate, publish at QoS 1 and
 * wait for the broker's acknowledgements, keep the connection alive. No library needed.
 */
public final class Mqtt {
    private final String host;
    private final int port;
    private final String clientId;
    private final int keepaliveS;
    private final SSLSocketFactory tls;          // null = plain TCP (tests only)
    private Socket sock;
    private OutputStream out;
    private Thread reader;
    private final Set<Integer> acked = new HashSet<>();
    private int nextId = 1;
    private volatile boolean connected;
    private volatile String closeReason = "";
    private volatile double lastSendT, lastHeardT;
    private double pingT = -1;               // a ping sent and not answered yet
    /** 2.19.0: how long to wait for any sign of life after a ping. */
    public static double PING_WAIT_S = 20;
    /** Messages from the broker on the topics subscribed to (2.8.0: the account site's requests). */
    public interface Incoming { void message(String topic, byte[] payload); }
    private volatile Incoming incoming;
    public void onMessage(Incoming f) { incoming = f; }

    public Mqtt(String host, int port, String clientId, int keepaliveS, SSLSocketFactory tls) {
        this.host = host;
        this.port = port;
        this.clientId = clientId;
        this.keepaliveS = keepaliveS;
        this.tls = tls;
    }

    public boolean connected() { return connected; }
    public String closeReason() { return closeReason; }

    // ------------------------------------------------------------------ connecting
    public void connect(int timeoutMs) throws IOException {
        Socket s = SocketFactory.getDefault().createSocket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setSoTimeout(timeoutMs);
            s.setTcpNoDelay(true);
            if (tls != null) {
                // TLS over the connected socket, given the host name: it is sent in the handshake (SNI), as AWS needs
                s = tls.createSocket(s, host, port, true);
                ((SSLSocket) s).startHandshake();
            }
            OutputStream o = s.getOutputStream();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream v = new ByteArrayOutputStream();
            str(v, "MQTT");
            v.write(4);                              // protocol level 3.1.1
            v.write(0x02);                           // clean session
            v.write(keepaliveS >> 8);
            v.write(keepaliveS & 0xFF);
            str(v, clientId);
            o.write(packet(0x10, v.toByteArray()));
            o.flush();
            int type = in.read();
            if (type < 0) throw new EOFException("the broker closed the connection (check the car's identity and the server's policy)");
            int len = readLen(in);
            byte[] body = readN(in, len);
            if ((type & 0xF0) != 0x20 || len != 2) throw new IOException("unexpected reply to CONNECT");
            if (body[1] != 0) {
                String[] why = {"", "protocol refused", "client id refused", "server unavailable", "bad user name or password",
                        "not authorised (the server's policy does not allow this client id)"};
                int rc = body[1] & 0xFF;
                throw new IOException("connection refused: " + (rc < why.length ? why[rc] : "code " + rc));
            }
            s.setSoTimeout(0);
            sock = s;
            out = o;
            connected = true;
            closeReason = "";
            lastSendT = lastHeardT = Mono.now();
            pingT = -1;
            synchronized (acked) { acked.clear(); }
            reader = new Thread(() -> readLoop(in), "mqtt-read");
            reader.setDaemon(true);
            reader.start();
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw e;
        }
    }

    public void close() {
        connected = false;
        Socket s = sock;
        if (s != null) {
            try {
                synchronized (this) {
                    if (out != null) out.write(new byte[]{(byte) 0xE0, 0});
                }
            } catch (IOException ignored) {}
            try { s.close(); } catch (IOException ignored) {}
        }
        sock = null;
    }

    // ------------------------------------------------------------------ publishing
    /** Sends a QoS 1 PUBLISH; returns its packet id. */
    public int publish(String topic, byte[] payload) throws IOException {
        if (!connected) throw new IOException("not connected");
        int id;
        synchronized (this) {
            id = nextId;
            nextId = nextId >= 65535 ? 1 : nextId + 1;
            ByteArrayOutputStream v = new ByteArrayOutputStream(payload.length + topic.length() + 8);
            str(v, topic);
            v.write(id >> 8);
            v.write(id & 0xFF);
            v.write(payload, 0, payload.length);
            write(packet(0x32, v.toByteArray()));     // PUBLISH, QoS 1
        }
        return id;
    }

    /** Publishes without waiting to be told it arrived (QoS 0): replies to the account site, which retries if one is lost. */
    public void publish0(String topic, byte[] payload) throws IOException {
        if (!connected) throw new IOException("not connected");
        synchronized (this) {
            ByteArrayOutputStream v = new ByteArrayOutputStream(payload.length + topic.length() + 4);
            str(v, topic);
            v.write(payload, 0, payload.length);
            write(packet(0x30, v.toByteArray()));     // PUBLISH, QoS 0
        }
    }

    /** Subscribes to one topic (QoS 1). The broker's SUBACK isn't waited for: a refused subscription just brings nothing. */
    public void subscribe(String topic) throws IOException {
        if (!connected) throw new IOException("not connected");
        synchronized (this) {
            int id = nextId;
            nextId = nextId >= 65535 ? 1 : nextId + 1;
            ByteArrayOutputStream v = new ByteArrayOutputStream(topic.length() + 5);
            v.write(id >> 8);
            v.write(id & 0xFF);
            str(v, topic);
            v.write(1);                              // QoS 1
            write(packet(0x82, v.toByteArray()));     // SUBSCRIBE
        }
    }

    /** Waits until every id has been acknowledged; false on timeout or a lost connection. */
    public boolean waitAcked(Set<Integer> ids, int timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        synchronized (acked) {
            while (true) {
                if (acked.containsAll(ids)) {
                    acked.removeAll(ids);
                    return true;
                }
                long left = end - System.currentTimeMillis();
                if (left <= 0 || !connected) return false;
                try { acked.wait(Math.min(left, 200)); } catch (InterruptedException e) { return false; }
            }
        }
    }

    /**
     * A PINGREQ if nothing has been sent, or nothing heard, for half the keepalive; and if a ping isn't answered, the
     * connection is dead and is dropped (2.19.0). A phone that changes network, or whose mobile network forgets the
     * connection, isn't told: it went on believing it was connected, for minutes, while the website got no answers.
     */
    public void keepAlive() throws IOException {
        if (!connected) return;
        double now = Mono.now();
        if (pingT >= 0 && lastHeardT >= pingT) pingT = -1;
        if (pingT >= 0 && now - pingT > PING_WAIT_S) {
            lost("no answer to a ping");
            throw new IOException("no answer to a ping");
        }
        if (pingT < 0 && Math.max(now - lastSendT, now - lastHeardT) > keepaliveS / 2.0) {
            synchronized (this) { write(new byte[]{(byte) 0xC0, 0}); }
            pingT = now;
        }
    }

    private void write(byte[] p) throws IOException {
        try {
            out.write(p);
            out.flush();
            lastSendT = Mono.now();
        } catch (IOException e) {
            lost("send failed: " + e.getMessage());
            throw e;
        }
    }

    private void lost(String why) {
        if (connected) {
            connected = false;
            closeReason = why;
            Socket s = sock;
            if (s != null) try { s.close(); } catch (IOException ignored) {}
        }
        synchronized (acked) { acked.notifyAll(); }
    }

    private void readLoop(InputStream in) {
        try {
            while (connected) {
                int type = in.read();
                if (type < 0) throw new EOFException("the broker closed the connection");
                int len = readLen(in);
                byte[] body = readN(in, len);
                lastHeardT = Mono.now();
                if ((type & 0xF0) == 0x40 && len >= 2) {          // PUBACK
                    int id = ((body[0] & 0xFF) << 8) | (body[1] & 0xFF);
                    synchronized (acked) {
                        acked.add(id);
                        acked.notifyAll();
                    }
                }
                if ((type & 0xF0) == 0x30 && len >= 2) {         // PUBLISH from the broker (a subscribed topic)
                    int tl = ((body[0] & 0xFF) << 8) | (body[1] & 0xFF);
                    if (2 + tl > len) continue;
                    String topic = new String(body, 2, tl, StandardCharsets.UTF_8);
                    int at = 2 + tl, qos = (type >> 1) & 3;
                    if (qos > 0) {
                        if (at + 2 > len) continue;
                        int id = ((body[at] & 0xFF) << 8) | (body[at + 1] & 0xFF);
                        at += 2;
                        synchronized (this) { write(new byte[]{0x40, 2, (byte) (id >> 8), (byte) (id & 0xFF)}); }   // PUBACK
                    }
                    byte[] payload = java.util.Arrays.copyOfRange(body, at, len);
                    Incoming f = incoming;
                    if (f != null) {
                        try { f.message(topic, payload); } catch (RuntimeException e) { Log.w("mqtt: a message wasn't handled: " + e); }
                    }
                    continue;
                }
                // SUBACK (0x90), PINGRESP (0xD0) and anything else: nothing to do
            }
        } catch (IOException e) {
            lost(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    // ------------------------------------------------------------------ the wire format
    static byte[] packet(int first, byte[] body) {
        ByteArrayOutputStream p = new ByteArrayOutputStream(body.length + 5);
        p.write(first);
        int n = body.length;
        do {
            int d = n % 128;
            n /= 128;
            if (n > 0) d |= 0x80;
            p.write(d);
        } while (n > 0);
        p.write(body, 0, body.length);
        return p.toByteArray();
    }

    private static void str(ByteArrayOutputStream o, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        o.write(b.length >> 8);
        o.write(b.length & 0xFF);
        o.write(b, 0, b.length);
    }

    private static int readLen(InputStream in) throws IOException {
        int mult = 1, v = 0;
        for (int i = 0; i < 4; i++) {
            int d = in.read();
            if (d < 0) throw new EOFException("connection closed");
            v += (d & 0x7F) * mult;
            if ((d & 0x80) == 0) return v;
            mult *= 128;
        }
        throw new IOException("bad packet length");
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int got = 0;
        while (got < n) {
            int r = in.read(b, got, n - got);
            if (r < 0) throw new EOFException("connection closed");
            got += r;
        }
        return b;
    }
}
