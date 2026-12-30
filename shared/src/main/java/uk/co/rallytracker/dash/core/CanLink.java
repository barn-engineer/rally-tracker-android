package uk.co.rallytracker.dash.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Reads an ECU's CAN bus through a USB adapter that speaks "slcan", the usual simple text commands (2.23.0;
 * experimental: not yet tried with a real adapter). It only ever listens. The adapter is opened in its listen-only
 * mode, so it doesn't even acknowledge messages, and nothing here can send one: a dash must not be able to upset a car.
 *
 * Two families of adapter, told apart by whether they answer commands:
 * - CANable and its copies answer nothing but V (their version). Listen-only is M1, then O opens.
 * - Lawicel's CANUSB and its copies answer every command, with a return for yes or a bell for no. Listen-only is L,
 *   which opens as well. If one refuses L it isn't used: O would open it as a full member of the bus.
 */
public final class CanLink extends Thread implements EngineLink {
    static final double PUBLISH_S = 0.05;       // 20 times a second at most: messages come far faster than a dash needs
    static final int MAX_SEEN = 64;

    private final DashState st;
    private final Transport.Factory factory;
    private final EcuLink.Listener listener;
    private volatile Config cfg;
    private volatile boolean stopping, restart;
    private volatile Transport t;
    private volatile String adapter = "";
    private volatile int kbit;
    private final byte[] buf = new byte[4096];
    private final StringBuilder line = new StringBuilder();

    /** One message ID seen on the bus: for the settings page, to work out what an unknown ECU sends. */
    private static final class Seen { long count; double first, last; byte[] data; boolean used; }
    private final Map<Long, Seen> seen = new TreeMap<>();

    public CanLink(Config cfg, DashState st, Transport.Factory factory, EcuLink.Listener listener) {
        super("can");
        setDaemon(true);
        this.cfg = cfg;
        this.st = st;
        this.factory = factory;
        this.listener = listener;
    }

    @Override public void reconfigure(Config c) { cfg = c; restart = true; Transport x = t; if (x != null) x.close(); }
    @Override public void reconfigureQuiet(Config c) { cfg = c; }
    @Override public void shutdown() { stopping = true; Transport x = t; if (x != null) x.close(); interrupt(); }

    /** For the status page. */
    public Map<String, Object> info() {
        List<Object> ids = new ArrayList<>();
        synchronized (seen) {
            for (Map.Entry<Long, Seen> e : seen.entrySet()) {
                Seen s = e.getValue();
                double dt = s.last - s.first;
                ids.add(Json.obj("id", CanMap.id(e.getKey()), "hz", dt > 0.2 ? Math.round((s.count - 1) / dt * 10) / 10.0 : null,
                        "data", hex(s.data), "used", s.used));
            }
        }
        return Json.obj("adapter", adapter.isEmpty() ? null : adapter, "kbit", kbit == 0 ? null : kbit, "messages", ids);
    }

    private static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(sb.length() > 0 ? " " : "").append(String.format(Locale.ROOT, "%02X", b & 0xFF));
        return sb.toString();
    }

    private void pause(double s) {
        try { Thread.sleep((long) (s * 1000)); } catch (InterruptedException ignored) {}
    }

    @Override
    public void run() {
        while (!stopping) {
            restart = false;
            Config c = cfg;
            Transport x;
            try {
                x = factory.make(c);
            } catch (IOException e) {
                st.setLink("no_port", e.getMessage(), null);
                pause(3);
                continue;
            }
            if (x == null) {
                st.setLink("no_port", "No CAN adapter set (Settings)", null);
                pause(2);
                continue;
            }
            try {
                x.open();
            } catch (IOException e) {
                st.setLink("no_port", "CAN adapter: " + e.getMessage(), null);
                x.close();
                pause(3);
                continue;
            }
            String name = x.name();      // a USB adapter's is known once it's open
            t = x;
            boolean ours = false;
            try {
                ours = setUp(x, name, c);
                if (ours) listen(x, name, c);
            } catch (IOException e) {
                if (!stopping && !restart) {
                    st.setLink("no_port", "Lost the CAN adapter " + name + ": " + e.getMessage(), name);
                    pause(1);
                }
            } catch (RuntimeException e) {
                Log.e("CAN link: unexpected error", e);
                st.setLink("error", "CAN link error on " + name + ": " + e, name);
                pause(2);
            } finally {
                t = null;
                try { if (ours) x.write(bytes("C")); } catch (IOException | RuntimeException ignored) {}
                x.close();
            }
        }
    }

    private static byte[] bytes(String cmd) {
        return (cmd + "\r").getBytes(StandardCharsets.US_ASCII);
    }

    /** Sends a setting command. Its answer up to the return or bell that ends it (kept on the end); "" for none. */
    private String cmd(Transport x, String c, int ms) throws IOException {
        x.drain();
        x.write(bytes(c));
        StringBuilder sb = new StringBuilder();
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && !stopping && !restart && sb.length() < 500) {
            int n = x.read(buf, 50);
            for (int i = 0; i < n; i++) {
                char ch = (char) (buf[i] & 0xFF);
                sb.append(ch);
                if (ch == '\r' || ch == 7) return sb.toString();
            }
        }
        return sb.toString();
    }

    static String speed(int kbit) {
        return kbit == 125 ? "S4" : kbit == 250 ? "S5" : kbit == 1000 ? "S8" : "S6";
    }

    /** Finds out what the adapter is and opens it, listening only. False: try again later. */
    private boolean setUp(Transport x, String name, Config c) throws IOException {
        kbit = 0;
        synchronized (seen) { seen.clear(); }
        st.setLink("waiting", "Setting up the CAN adapter " + name, name);
        // it may still be open from before, and in full flow: close it, and let what's on its way go past
        x.write(bytes("\r\rC"));
        pause(0.15);
        String v = cmd(x, "V", 700).replaceAll("[^\\x20-\\x7E]", "").trim();
        if (stopping || restart) return false;
        // something that isn't an slcan adapter mustn't be sent any more: it might be the Speeduino's
        if (v.isEmpty() || v.startsWith("$")) {
            st.setLink("bad_data", "No answer from " + name + ": is it a CAN adapter with slcan firmware?", name);
            pause(3);
            return false;
        }
        adapter = v.length() > 60 ? v.substring(0, 60) : v;
        int k = CanMap.kbit(c);
        String s = cmd(x, speed(k), 300);
        if (s.endsWith("\u0007")) {
            st.setLink("error", "The CAN adapter refused " + k + " kbit/s", name);
            pause(3);
            return false;
        }
        if (s.endsWith("\r")) {
            if (!cmd(x, "L", 500).endsWith("\r")) {
                st.setLink("error", "This CAN adapter can't just listen, so RallyDash won't use it (" + adapter + ")", name);
                pause(5);
                return false;
            }
        } else {
            x.write(bytes("M1"));
            x.write(bytes("O"));
        }
        kbit = k;
        Log.i("CAN: " + adapter + ", listening at " + k + " kbit/s");
        return true;
    }

    /** One line from the adapter as {id, data}; null when it isn't an ordinary data message. */
    public static Object[] frame(CharSequence s) {
        if (s.length() < 5) return null;
        char c = s.charAt(0);
        int digits = c == 't' ? 3 : c == 'T' ? 8 : 0;
        if (digits == 0 || s.length() < 2 + digits) return null;
        long id = 0;
        for (int i = 1; i <= digits; i++) {
            int h = Character.digit(s.charAt(i), 16);
            if (h < 0) return null;
            id = id << 4 | h;
        }
        if (id > (c == 't' ? 0x7FF : 0x1FFFFFFFL)) return null;
        int n = s.charAt(1 + digits) - '0', p = 2 + digits;
        if (n < 0 || n > 8 || s.length() < p + 2 * n) return null;
        byte[] d = new byte[n];
        for (int i = 0; i < n; i++) {
            int a = Character.digit(s.charAt(p + 2 * i), 16), b = Character.digit(s.charAt(p + 2 * i + 1), 16);
            if (a < 0 || b < 0) return null;
            d[i] = (byte) (a << 4 | b);
        }
        return new Object[]{c == 'T' ? id | CanMap.EXT : id, d};      // anything after is the adapter's own clock
    }

    private void listen(Transport x, String name, Config c) throws IOException {
        CanMap map = CanMap.of(c);
        Map<String, Object> now = new LinkedHashMap<>();
        Map<String, Double> when = new LinkedHashMap<>();
        Map<String, Object> one = new LinkedHashMap<>();
        double opened = Mono.now(), lastAny = -1, lastOut = -1;
        boolean fresh = false;
        long frames = 0;
        line.setLength(0);
        st.setLink("waiting", "Listening for the ECU's CAN messages (ignition on?)", name);
        while (!stopping && !restart) {
            int n = x.read(buf, 50);
            double t1 = Mono.now();
            for (int i = 0; i < n; i++) {
                char ch = (char) (buf[i] & 0xFF);
                if (ch != '\r' && ch != 7) {
                    if (line.length() < 200) line.append(ch);
                    continue;
                }
                Object[] f = frame(line);
                line.setLength(0);
                if (f == null) continue;
                frames++;
                lastAny = t1;
                one.clear();
                boolean used = map.read((Long) f[0], (byte[]) f[1], one);
                note((Long) f[0], (byte[]) f[1], used, t1);
                for (Map.Entry<String, Object> e : one.entrySet()) {
                    now.put(e.getKey(), e.getValue());
                    when.put(e.getKey(), t1);
                }
                fresh |= used;
            }
            // a value whose message has stopped goes blank, rather than showing its last reading for ever
            double old = Math.max(1.5, cfg.staleS);
            for (Map.Entry<String, Double> e : when.entrySet()) if (t1 - e.getValue() > old) now.remove(e.getKey());
            if (fresh && now.get("rpm") != null && t1 - lastOut >= PUBLISH_S) {
                publish(now, name, frames, lastOut < 0 ? -1 : t1 - lastOut, t1);
                lastOut = t1;
                fresh = false;
            }
            double quiet = t1 - Math.max(opened, lastOut);
            if (quiet > 3) {
                if (lastAny < 0 || t1 - lastAny > 3)
                    st.setLink("waiting", "The CAN adapter works, but no messages are coming at " + kbit
                            + " kbit/s: check the ignition, the two CAN wires and the speed", name);
                else
                    st.setLink("no_match", "CAN messages are coming, but none with the engine's rpm where this list expects it: "
                            + "check which ECU is chosen", name);
            }
        }
    }

    private void note(long id, byte[] d, boolean used, double t1) {
        synchronized (seen) {
            Seen s = seen.get(id);
            if (s == null) {
                if (seen.size() >= MAX_SEEN) return;
                seen.put(id, s = new Seen());
                s.first = t1;
            }
            s.count++;
            s.last = t1;
            s.data = d;
            s.used |= used;
        }
    }

    private void publish(Map<String, Object> now, String name, long frames, double dt, double t1) {
        Map<String, Object> e = new LinkedHashMap<>();
        for (Map.Entry<String, Object> v : now.entrySet()) if (v.getValue() != null) e.put(v.getKey(), v.getValue());
        e = Obd.asEcu(e);              // the same shape as an OBD-II car's
        e.put("source", "can");
        st.withGear(e, t1);
        synchronized (st) {
            st.ecu = e;
            st.raw = null;
            st.ecuT = t1;
            st.bytesSeenT = t1;
            if (dt > 0) st.rateHz = st.rateHz == 0 ? 1.0 / dt : st.rateHz * 0.85 + (1.0 / dt) * 0.15;
            st.counts = Json.obj("frames", frames, "values", e.size(), "adapter", adapter);
        }
        st.setLink("ok", "Receiving CAN messages through " + name + " (" + kbit + " kbit/s)", name);
        if (listener != null) {
            try { listener.reply(e, null, t1); } catch (RuntimeException ex) { Log.e("CAN listener", ex); }
        }
    }
}
