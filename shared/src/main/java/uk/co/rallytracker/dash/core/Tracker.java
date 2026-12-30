package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import javax.net.ssl.SSLSocketFactory;

/**
 * pitrack's job: one message per GPS fix (the ESP32's five fields, character for character, plus the extras), with
 * the newest ECU reply, sent to AWS IoT at QoS 1 from a queue kept on storage, oldest first.
 */
public final class Tracker {
    /** The ECU reply to send now as the ESP32's hex, or "" (no fresh data). */
    public interface EcuHex { String get(int maxBytes); }

    /** The motion summary since the last message (field "g"): g_lon, g_lat, g_vmax, g_vmin, yaw; null = no data. */
    public interface Peaks { Map<String, String> take(); }

    /** The motion events since the last message (field evt), or null. */
    public interface Events { List<Map<String, String>> take(); }

    private volatile Events events;
    private final List<Fix> pending = new java.util.ArrayList<>();

    public void setEvents(Events e) { events = e; }

    /** Whether tracking is on for this car (its subscription): off, nothing is sent or queued. */
    private volatile java.util.function.BooleanSupplier gate = () -> true;
    public void setGate(java.util.function.BooleanSupplier g) { gate = g; }
    /** 2.8.6: the car's position every fix only with this too (the "Send the car's location" switch). Messages the
     *  crew send (and the other events that go at once) don't need it: they're sent whenever the gate allows. */
    private volatile java.util.function.BooleanSupplier positions = () -> true;
    public void setPositionGate(java.util.function.BooleanSupplier g) { positions = g; }

    // ---- managing the controller from the account site (2.8.0): requests arrive on RALLY/CMD/<thing>, and the
    // replies go back on RALLY/REPLY/<thing>, over this same connection (whether or not the car has Tracking)
    public interface Requests { void request(byte[] payload); }
    private volatile Requests requests;
    private volatile Mqtt liveConn;
    private volatile String liveThing = "";
    public void onRequests(Requests r) { requests = r; }
    public static String cmdTopic(String thing) { return "RALLY/CMD/" + thing; }
    public static String replyTopic(String thing) { return "RALLY/REPLY/" + thing; }

    /** Sends one reply to the account site; false if not connected just now (the site gives up after a few seconds). */
    public boolean reply(byte[] payload) {
        Mqtt m = liveConn;
        if (m == null || !m.connected() || liveThing.isEmpty()) return false;
        try { m.publish0(replyTopic(liveThing), payload); return true; }
        catch (IOException e) { return false; }
    }

    /** Connected to RallyDash just now, so the account site can manage it. */
    public boolean managed() { Mqtt m = liveConn; return m != null && m.connected() && requests != null; }

    /** The dashboard's layout (field dash), so a web view can mirror the car's dash. "rev" changes when it does. */
    public interface Dash { Map<String, Object> get(); }

    private volatile Dash dash;
    private volatile String dashRevSent;
    private volatile double dashT = -1e9;

    public void setDash(Dash d) { dash = d; }

    private final File certDir;
    private final Outbox outbox;
    private final EcuHex ecu;
    private volatile Config cfg;
    private volatile String lastMessage;
    private volatile double lastMsgT = -1e9;
    private volatile long made;
    /** 2.19.0: connections lost since starting, and why the last one was. */
    private volatile int drops;
    private volatile String lastDrop;
    private Sender sender;
    private volatile Peaks peaks;
    private volatile Peaks live;

    /** An OBD-II car's current readings, added to each message as readable fields; null = none. */
    public void setLive(Peaks p) { live = p; }

    public void setPeaks(Peaks p) { peaks = p; }

    public Tracker(Config cfg, File queueDir, File certDir, EcuHex ecu) throws IOException {
        this.cfg = cfg;
        this.certDir = certDir;
        this.ecu = ecu;
        this.outbox = new Outbox(queueDir, cfg.maxMessages);
    }

    // ------------------------------------------------------------------ the message
    public static String message(Fix f, String ecuHex, List<String> extra) {
        return message(f, ecuHex, extra, null);
    }

    public static String message(Fix f, String ecuHex, List<String> extra, Map<String, String> g) {
        return message(f, ecuHex, extra, g, null);
    }

    public static String message(Fix f, String ecuHex, List<String> extra, Map<String, String> g, Map<String, String> obd) {
        return message(f, ecuHex, extra, g, obd, null, null, false);
    }

    /** The fixes before f since the last message, as "ms after f (so negative),lat,long,mph;..." (field pts). */
    static String pts(Fix f, List<Fix> before) {
        StringBuilder sb = new StringBuilder();
        for (Fix p : before) {
            if (sb.length() > 0) sb.append(';');
            sb.append(p.utcMs - f.utcMs).append(String.format(Locale.ROOT, ",%.6f,%.6f,%.1f", p.lat, p.lon, p.speedMph()));
        }
        return sb.toString();
    }

    /**
     * With an OBD-II car's readings (obd): readable fields right after the ESP32's ones. Then pts (the fixes since
     * the last message), evt (motion events, a list of objects) and test ("1": simulated data).
     */
    public static String message(Fix f, String ecuHex, List<String> extra, Map<String, String> g, Map<String, String> obd,
                                 List<Fix> before, List<Map<String, String>> evt, boolean test) {
        return message(f, ecuHex, extra, g, obd, before, evt, test, null);
    }

    /** And the dashboard's layout (dash), at the start, when it changes, and once a minute. */
    public static String message(Fix f, String ecuHex, List<String> extra, Map<String, String> g, Map<String, String> obd,
                                 List<Fix> before, List<Map<String, String>> evt, boolean test, Map<String, Object> dashLayout) {
        Calendar u = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT);
        u.setTimeInMillis(f.utcMs);
        String ts = String.format(Locale.ROOT, "%d/%d/%d,%d:%d:%d", u.get(Calendar.YEAR), u.get(Calendar.MONTH) + 1,
                u.get(Calendar.DAY_OF_MONTH), u.get(Calendar.HOUR_OF_DAY), u.get(Calendar.MINUTE), u.get(Calendar.SECOND));
        boolean pos = !Double.isNaN(f.lat);
        StringBuilder more = new StringBuilder();
        if (obd != null) {
            for (Map.Entry<String, String> e : obd.entrySet()) {
                more.append(",\"").append(e.getKey()).append("\":\"").append(e.getValue()).append('"');
            }
        }
        for (String name : extra) {
            String v = null;
            switch (name) {
                case "gps_ms": v = String.valueOf(f.utcMs); break;
                case "alt": if (!pos) break; v = f.alt == null ? null : String.format(Locale.ROOT, "%.1f", f.alt); break;
                case "sats": v = f.sats == null ? null : String.valueOf(f.sats); break;
                case "hdop": v = f.hdop == null ? null : String.format(Locale.ROOT, "%.1f", f.hdop); break;
                case "course": v = f.course == null ? null : String.format(Locale.ROOT, "%.1f", f.course); break;
                case "g":
                    if (g != null) {
                        for (Map.Entry<String, String> e : g.entrySet()) {
                            more.append(",\"").append(e.getKey()).append("\":\"").append(e.getValue()).append('"');
                        }
                    }
                    break;
                default: break;
            }
            if (v != null) more.append(",\"").append(name).append("\":\"").append(v).append('"');
        }
        if (pos && before != null && !before.isEmpty()) more.append(",\"pts\":\"").append(pts(f, before)).append('"');
        if (evt != null && !evt.isEmpty()) more.append(",\"evt\":").append(Json.write(evt));
        if (test) more.append(",\"test\":\"1\"");
        if (dashLayout != null) more.append(",\"dash\":").append(Json.write(dashLayout));
        if (!pos) {
            // no current fix (a crew message, say): no position rather than 0,0 or an old one passed off as now
            return String.format(Locale.ROOT, "{\"time_stamp\":\"%s\",\"ecu\":\"%s\"%s}", ts, ecuHex, more);
        }
        return String.format(Locale.ROOT, "{\"time_stamp\":\"%s\",\"lat\":\"%.6f\",\"long\":\"%.6f\",\"ecu\":\"%s\",\"speed\":\"%.6f\"%s}",
                ts, f.lat, f.lon, ecuHex, f.speedMph(), more);
    }

    /** Every fix: a message (subject to min_interval_s), queued for AWS. */
    public void onFix(Fix f) {
        Config c = cfg;
        if (!c.tracker || !gate.getAsBoolean() || !positions.getAsBoolean()) return;
        double now = Mono.now();
        // one message at most every 1/aws_hz s (and min_interval_s); the fixes in between go in its pts
        double gap = Math.max(c.minIntervalS, 1 / c.awsHz) - 0.05;
        List<Fix> before;
        synchronized (pending) {
            if (now - lastMsgT < gap) {
                if (pending.size() < 50) pending.add(f);
                return;
            }
            before = new java.util.ArrayList<>(pending);
            pending.clear();
        }
        lastMsgT = now;
        make(f, before);
    }

    /** A fix older than this is not "where the car is now". */
    static final double FRESH_S = 5;

    /**
     * A message now, whatever the rate, for events that shouldn't wait for the next fix (crew_msg, crew_ok,
     * session_end). With a current fix its position is that fix, with gps_ms moved on to now so it can't replace
     * that fix's item in DynamoDB. Without one (no fix yet, or none for FRESH_S) it has no lat/long at all, and
     * gps_ms is the device clock: it is sent (or queued until there is signal) all the same.
     */
    public void sendNow(Fix last) {
        Config c = cfg;
        if (!c.tracker || !gate.getAsBoolean()) return;
        boolean fresh = last != null && Mono.now() - last.mono <= FRESH_S;
        long ms = fresh ? Math.max(last.utcMs + 1, System.currentTimeMillis()) : System.currentTimeMillis();
        Fix f = fresh ? new Fix(ms, last.lat, last.lon, last.speedMs, last.course, last.alt, last.sats, last.hdop)
                : new Fix(ms, Double.NaN, Double.NaN, 0, null, null, null, null);
        List<Fix> before;
        synchronized (pending) {
            before = new java.util.ArrayList<>(pending);
            pending.clear();
        }
        lastMsgT = Mono.now();
        make(f, before);
    }

    /** Waits up to ms for the queue to be sent (closing the app), while connected. */
    public void waitSent(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && outbox.size() > 0 && awsOk()) {
            try { Thread.sleep(100); } catch (InterruptedException e) { return; }
        }
    }

    // gps_ms of the messages made lately (sent or still queued): the DynamoDB sort key, so never used twice
    private final java.util.LinkedHashSet<Long> usedMs = new java.util.LinkedHashSet<>();

    synchronized long uniqueMs(long ms) {
        while (usedMs.contains(ms)) ms++;
        usedMs.add(ms);
        if (usedMs.size() > 2000) {
            java.util.Iterator<Long> it = usedMs.iterator();
            it.next();
            it.remove();
        }
        return ms;
    }

    private void make(Fix f, List<Fix> before) {
        Config c = cfg;
        long ms = uniqueMs(f.utcMs);
        if (ms != f.utcMs) f = new Fix(ms, f.lat, f.lon, f.speedMs, f.course, f.alt, f.sats, f.hdop);
        Peaks p = peaks;
        Map<String, String> g = p != null && c.extraFields.contains("g") ? p.take() : null;
        List<String> extra = c.extraFields;
        if (c.topic.startsWith("RALLY/LOC/") && !extra.contains("gps_ms")) {
            // a per-car topic: its IoT rule sorts by gps_ms, so it must always be there
            extra = new java.util.ArrayList<>(extra);
            extra.add(0, "gps_ms");
        }
        Peaks lv = live;
        Events ev = events;
        boolean test = c.gpsSource.equals("sim") || c.link.equals("sim") || c.link.equals("obd_sim") || c.link.equals("can_sim");
        List<Map<String, String>> evt = ev == null ? null : ev.take();
        if (test && evt != null) for (Map<String, String> e : evt) e.put("test", "1");
        Map<String, Object> dl = null;
        Dash ds = dash;
        if (ds != null) {
            Map<String, Object> d = ds.get();
            String rv = d == null ? null : String.valueOf(d.get("rev"));
            double now = Mono.now();
            if (d != null && (!rv.equals(dashRevSent) || now - dashT >= 60)) {
                dl = d;
                dashRevSent = rv;
                dashT = now;
            }
        }
        String m = message(f, ecu.get(c.ecuBytes == 0 ? 255 : c.ecuBytes), extra, g, lv == null ? null : lv.take(),
                before, evt, test, dl);
        made++;
        lastMessage = m;
        outbox.put(m);
    }

    // ------------------------------------------------------------------ sending
    public synchronized void start() {
        if (sender == null) {
            sender = new Sender();
            sender.start();
        }
    }

    public synchronized void reconfigure(Config c) {
        cfg = c;
        outbox.setMax(c.maxMessages);
        if (sender != null) sender.restart = true;
    }

    public synchronized void stop() {
        if (sender != null) {
            sender.stopping = true;
            sender.interrupt();
            try { sender.join(3000); } catch (InterruptedException ignored) {}
            sender = null;
        }
        outbox.flush();
        outbox.close();
    }

    public Map<String, Object> status() {
        Sender s = sender;
        Config c = cfg;
        boolean paid = gate.getAsBoolean(), where = positions.getAsBoolean();
        return Json.obj("enabled", c.tracker, "state", !paid ? "not_subscribed" : s == null ? "stopped" : s.state,
                "message", !paid ? "Tracking isn't subscribed for this car (RallyDash account › Services)"
                        : !where ? "The car's location isn't being sent (Send the car's location: off). Crew messages still go." + (s == null || s.msg.isEmpty() ? "" : " " + s.msg)
                        : s == null ? "" : s.msg,
                "positions", where,
                "host", c.awsHost, "client_id", c.effectiveClientId(), "topic", c.topic,
                "queue", outbox.size(), "dropped", outbox.dropped(), "made", made,
                "drops", drops, "last_drop", lastDrop, "sent", s == null ? 0 : s.sent, "last_message", lastMessage,
                "certs", Certs.present(certDir));
    }

    /** 2.22.0: when a position last reached RallyDash (acknowledged), as Mono; -1: not since the app started. */
    private volatile double positionSentT = -1;

    /**
     * 2.22.0: what is really happening to the car's position, for the controller's own screen: {state, queue, sent_s}.
     * "sending" only when RallyDash has acknowledged one lately: being connected, or switched on, isn't enough.
     */
    public Map<String, Object> positionStatus(boolean gps) {
        Config c = cfg;
        double t = positionSentT, ago = t < 0 ? -1 : Mono.now() - t;
        double gap = Math.max(c.minIntervalS, 1 / c.awsHz);
        String state = !positions.getAsBoolean() ? "off"
                : !gate.getAsBoolean() ? "unpaid"
                : !c.tracker ? "disabled"
                : !awsOk() ? "offline"
                : !gps ? "no_gps"
                : ago >= 0 && ago < 10 + 2 * gap ? "sending" : "starting";
        return Json.obj("state", state, "gps", gps, "queue", outbox.size(), "sent_s", ago < 0 ? null : Math.round(ago));
    }

    public boolean awsOk() {
        Sender s = sender;
        return s != null && "connected".equals(s.state);
    }

    final class Sender extends Thread {
        volatile boolean stopping, restart;
        volatile String state = "starting", msg = "";
        volatile long sent;

        Sender() {
            super("aws");
            setDaemon(true);
        }

        void set(String st, String m) {
            if (!st.equals(state) || !m.equals(msg)) Log.i("aws: " + st + (m.isEmpty() ? "" : ": " + m));
            state = st;
            msg = m;
        }

        @Override
        public void run() {
            double backoff = 2;
            while (!stopping) {
                restart = false;
                Config c = cfg;
                outbox.flushEvery(5);
                if (!c.tracker) { set("off", "The tracker is off (Settings)"); nap(1000); continue; }
                if (c.awsHost.isEmpty()) { set("no_settings", "No server address set (Settings)"); nap(2000); continue; }
                if (!Certs.present(certDir)) { set("no_certs", "No certificates: import Secrets.h (Settings)"); nap(2000); continue; }
                SSLSocketFactory tls;
                try {
                    tls = Certs.socketFactory(certDir);
                } catch (Exception e) {
                    set("bad_certs", "The certificates do not load: " + e.getMessage());
                    nap(5000);
                    continue;
                }
                Mqtt m = new Mqtt(c.awsHost, c.awsPort, c.effectiveClientId(), c.keepaliveS, tls);
                set("connecting", c.awsHost + ":" + c.awsPort);
                try {
                    m.connect(15000);
                } catch (IOException e) {
                    set("offline", "Cannot connect: " + e.getMessage() + " (queued: " + outbox.size() + ")");
                    nap((long) (backoff * 1000));
                    backoff = Math.min(30, backoff * 2);
                    continue;
                }
                backoff = 2;
                set("connected", "as " + c.effectiveClientId());
                if (requests != null && !c.thingName.isEmpty()) {
                    Requests r = requests;
                    m.onMessage((topic, payload) -> r.request(payload));
                    try {
                        m.subscribe(cmdTopic(c.thingName));
                        liveThing = c.thingName;
                        liveConn = m;
                    } catch (IOException e) {
                        Log.w("aws: couldn't listen for the account site: " + e.getMessage());
                    }
                }
                try {
                    while (!stopping && !restart && m.connected()) {
                        outbox.flushEvery(5);
                        m.keepAlive();
                        List<Object[]> batch = outbox.peek(c.batch);
                        if (batch.isEmpty()) {
                            outbox.waitFor(500);
                            continue;
                        }
                        Set<Integer> ids = new HashSet<>();
                        for (Object[] b : batch) ids.add(m.publish(c.topic, ((String) b[0]).getBytes(StandardCharsets.UTF_8)));
                        if (!m.waitAcked(ids, 15000)) {
                            throw new IOException(m.connected() ? "no acknowledgement from RallyDash" : m.closeReason());
                        }
                        outbox.ack((Long) batch.get(batch.size() - 1)[1], batch.size());
                        sent += batch.size();
                        // crew messages can go without a position: they don't count as the car being shown
                        for (Object[] b : batch) if (((String) b[0]).contains("\"lat\"")) { positionSentT = Mono.now(); break; }
                    }
                    if (!stopping && !restart) throw new IOException(m.closeReason());
                } catch (IOException e) {
                    drops++;
                    lastDrop = new java.text.SimpleDateFormat("HH:mm:ss", Locale.UK).format(new java.util.Date()) + ": " + e.getMessage();
                    set("offline", "Connection lost: " + e.getMessage() + " (queued: " + outbox.size() + ")");
                } finally {
                    if (liveConn == m) { liveConn = null; liveThing = ""; }
                    m.close();
                }
                if (!stopping && !restart) nap(2000);
            }
            set("stopped", "");
        }

        private void nap(long ms) {
            long end = System.currentTimeMillis() + ms;
            while (!stopping && !restart && System.currentTimeMillis() < end) {
                outbox.flushEvery(5);
                try { Thread.sleep(Math.min(250, ms)); } catch (InterruptedException e) { return; }
            }
        }
    }
}
