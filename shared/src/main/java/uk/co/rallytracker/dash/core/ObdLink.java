package uk.co.rallytracker.dash.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads any car's OBD-II port through an ELM327 adapter (Bluetooth or Bluetooth LE, or the simulator): sets the
 * adapter up, finds which values the car offers, then asks for them in turn as fast as the car answers, and
 * reconnects after any failure. The values go to the dashboard, logs and AWS under the same names as a Speeduino's.
 */
public final class ObdLink extends Thread implements EngineLink {
    private final DashState st;
    private final Transport.Factory factory;
    private final EcuLink.Listener listener;
    private volatile Config cfg;
    private volatile boolean stopping, restart;
    private volatile Transport t;
    private final StringBuilder in = new StringBuilder();
    private final byte[] buf = new byte[1024];

    private volatile String adapter = "", protocol = "";
    private volatile int pids;
    private final Map<String, Object> values = new LinkedHashMap<>();

    public ObdLink(Config cfg, DashState st, Transport.Factory factory, EcuLink.Listener listener) {
        super("obd");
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
        return Json.obj("adapter", adapter.isEmpty() ? null : adapter, "protocol", protocol.isEmpty() ? null : protocol,
                "pids", pids == 0 ? null : pids);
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
                st.setLink("no_port", "No OBD-II adapter set (Settings)", null);
                pause(2);
                continue;
            }
            String name = x.name();
            try {
                x.open();
            } catch (IOException e) {
                st.setLink("no_port", "Cannot open " + name + ": " + e.getMessage(), name);
                x.close();
                pause(3);
                continue;
            }
            t = x;
            try {
                if (setUp(x, name)) readCar(x, name);
            } catch (IOException e) {
                if (!stopping && !restart) {
                    st.setLink("no_port", "Lost the adapter " + name + ": " + e.getMessage(), name);
                    pause(1);
                }
            } catch (RuntimeException e) {
                Log.e("OBD link: unexpected error", e);
                st.setLink("error", "OBD link error on " + name + ": " + e, name);
                pause(2);
            } finally {
                t = null;
                x.close();
            }
        }
    }

    /** Sends one command and returns the adapter's answer, without the echo and the '>' prompt. */
    String cmd(Transport x, String c, int timeoutMs) throws IOException {
        in.setLength(0);
        x.drain();
        x.write((c + "\r").getBytes(StandardCharsets.US_ASCII));
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end && !stopping && !restart) {
            int n = x.read(buf, 50);
            for (int i = 0; i < n; i++) in.append((char) (buf[i] & 0xFF));
            int p = in.indexOf(">");
            if (p >= 0) {
                String s = in.substring(0, p).replace("\u0000", "");
                // drop the echo: the first line, if it is the command itself
                String[] lines = s.split("\r", 2);
                if (lines.length > 1 && lines[0].trim().replace(" ", "").equalsIgnoreCase(c)) s = lines[1];
                return s.trim();
            }
        }
        return null;
    }

    /** Wakes the adapter, sets it up, and finds the car's protocol and values. False: try again later. */
    private boolean setUp(Transport x, String name) throws IOException {
        st.setLink("waiting", "Waking the OBD-II adapter on " + name, name);
        String z = cmd(x, "ATZ", 2500);
        if (z == null) z = cmd(x, "ATZ", 2500);          // some wake up on the second
        if (z == null) {
            st.setLink("bad_data", "No answer from " + name + ": is it an ELM327 OBD-II adapter, and plugged into the car?", name);
            pause(3);
            return false;
        }
        String id = z.replaceAll("[\\r\\n]+", " ").trim();
        adapter = id.contains("ELM") ? id.substring(id.indexOf("ELM")).trim() : id;
        for (String s : new String[]{"ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0"}) {
            if (cmd(x, s, 1500) == null) throw new IOException("the adapter stopped answering at " + s);
        }
        st.setLink("waiting", "Adapter " + adapter + " found: asking the car (ignition on?)", name);
        String r = cmd(x, "0100", 12000);
        int[] d = r == null ? null : Obd.parse(r, 0x00);
        if (d == null || d.length < 4) {
            String why = r == null ? "no answer" : r.replaceAll("[\\r\\n]+", " ").trim();
            st.setLink("no_car", "Adapter " + adapter + " answers, but not the car (" + why + "): is the ignition on?", name);
            pause(5);
            return false;
        }
        long[] maps = new long[3];
        maps[0] = bitmap(d);
        for (int b = 1; b < 3 && Obd.supported(maps, 0x20 * b); b++) {
            int[] e = Obd.parse(cmd(x, String.format(Locale.ROOT, "01%02X", 0x20 * b), 3000) + "", 0x20 * b);
            if (e == null || e.length < 4) break;
            maps[b] = bitmap(e);
        }
        String p = cmd(x, "ATDP", 1500);
        protocol = p == null ? "" : p.replace("AUTO, ", "").trim();
        fast.clear();
        slow.clear();
        for (int pid : Obd.FAST) if (Obd.supported(maps, pid)) fast.add(pid);
        for (int pid : Obd.SLOW) if (Obd.supported(maps, pid)) slow.add(pid);
        if (slow.contains(0x24)) slow.remove(Integer.valueOf(0x34));
        pids = fast.size() + slow.size();
        // "010C1": expect one answer, so the adapter needn't wait out its timeout (most ELM327s, v1.3 on)
        String q = cmd(x, "010C1", 2000);
        countSuffix = q != null && Obd.parse(q, 0x0C) != null;
        Log.i("OBD: " + adapter + ", " + protocol + ", " + pids + " values" + (countSuffix ? "" : " (no reply count)"));
        return true;
    }

    private final List<Integer> fast = new ArrayList<>(), slow = new ArrayList<>();
    private boolean countSuffix;

    static long bitmap(int[] d) {
        return ((long) d[0] << 24) | ((long) d[1] << 16) | ((long) d[2] << 8) | d[3];
    }

    private void readCar(Transport x, String name) throws IOException {
        int turn = 0, misses = 0;
        Map<Integer, Integer> noData = new LinkedHashMap<>();
        double lastCycle = -1, voltsT = 0;
        synchronized (values) { values.clear(); }
        while (!stopping && !restart) {
            Config c = cfg;
            List<Integer> ask = new ArrayList<>(fast);
            if (!slow.isEmpty()) ask.add(slow.get(turn++ % slow.size()));
            for (int pid : ask) {
                String r = cmd(x, String.format(Locale.ROOT, "01%02X%s", pid, countSuffix ? "1" : ""), Math.max(600, c.replyTimeoutMs * 2));
                int[] d = r == null ? null : Obd.parse(r, pid);
                Object[] kv = d == null ? null : Obd.decode(pid, d);
                if (kv != null) {
                    synchronized (values) { values.put((String) kv[0], kv[1]); }
                    misses = 0;
                    noData.remove(pid);
                } else if (r != null && r.contains("NO DATA")) {
                    // asked but never answered: stop asking after three tries
                    int k = noData.merge(pid, 1, Integer::sum);
                    if (k >= 3) { fast.remove(Integer.valueOf(pid)); slow.remove(Integer.valueOf(pid)); pids = fast.size() + slow.size(); }
                } else if (++misses > 12) {
                    throw new IOException("the car stopped answering" + (r == null ? "" : " (" + r.replaceAll("\\s+", " ") + ")"));
                }
            }
            double now = Mono.now();
            if (!fast.contains(0x0C) && slow.isEmpty() && fast.isEmpty()) {
                st.setLink("no_car", "The car offers none of the values RallyDash reads", name);
                pause(5);
                return;
            }
            if (!slow.contains(0x42) && now - voltsT > 5) {
                voltsT = now;
                String v = cmd(x, "ATRV", 1000);           // the adapter's own reading of the battery
                if (v != null) {
                    try {
                        double volts = Double.parseDouble(v.replaceAll("[^0-9.]", ""));
                        synchronized (values) { values.put("battery_v", Obd.r1(volts)); }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            Map<String, Object> e;
            synchronized (values) { e = Obd.asEcu(values); }
            st.withGear(e, now);
            synchronized (st) {
                st.ecu = e;
                st.raw = null;
                st.ecuT = now;
                st.bytesSeenT = now;
                if (lastCycle >= 0) {
                    double dt = Math.max(1e-3, now - lastCycle);
                    st.rateHz = st.rateHz == 0 ? 1.0 / dt : st.rateHz * 0.85 + (1.0 / dt) * 0.15;
                }
                st.counts = Json.obj("values", pids, "protocol", protocol, "adapter", adapter);
            }
            lastCycle = now;
            st.setLink("ok", "Car answering through " + name + " (" + protocol + ")", name);
            if (listener != null) {
                try { listener.reply(e, null, now); } catch (RuntimeException ex) { Log.e("OBD listener", ex); }
            }
        }
    }
}
