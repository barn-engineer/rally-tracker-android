package uk.co.rallytracker.dash.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A made-up USB CAN adapter on a made-up car (Settings, link = can_sim): takes the slcan commands like a CANable
 * (silent), or like a Lawicel CANUSB (answers each one), then sends the chosen ECU's messages 20 times a second, with
 * the same engine as the other simulators. It sends nothing unless it was opened listening only.
 */
public final class SimCanTransport implements Transport {
    static final double EVERY_S = 0.05;
    private final CanMap map;
    private final boolean answers;
    private final double t0 = Mono.now();
    private final StringBuilder in = new StringBuilder(), out = new StringBuilder();
    private boolean open, listenOnly, bus;
    private double nextT;

    public final StringBuilder got = new StringBuilder();      // the commands it was sent, for the tests

    public SimCanTransport(Config c, boolean answers) {
        this.map = CanMap.of(c);
        this.answers = answers;
    }

    @Override public synchronized void open() { open = true; }
    @Override public String name() { return "CAN simulator"; }
    @Override public synchronized void close() { open = false; }
    @Override public synchronized void drain() { out.setLength(0); }

    @Override
    public synchronized void write(byte[] data) throws IOException {
        if (!open) throw new IOException("closed");
        for (byte b : data) {
            if (b != '\r') { in.append((char) b); continue; }
            String c = in.toString();
            in.setLength(0);
            if (!c.isEmpty()) got.append(c).append(' ');
            if (c.equals("V")) { out.append(answers ? "V1013\r" : "made-up CANable\r"); continue; }
            boolean ok = true;
            if (c.matches("S[0-8]")) ok = !bus;
            else if (c.equals("C")) bus = false;
            else if (c.equals("M1") && !answers) listenOnly = true;
            else if (c.equals("L") && answers) { listenOnly = true; bus = true; }
            else if (c.equals("O")) bus = true;
            else ok = c.isEmpty();
            if (answers) out.append(ok ? '\r' : '\u0007');
        }
    }

    /** A value as the ECU would send it: the opposite of CanMap.Row.value. */
    static void put(CanMap.Row r, double v, byte[] d) {
        double max = Math.pow(2, 8 * r.len - (r.signed ? 1 : 0)) - 1;
        long n = Math.round(Math.max(r.signed ? -max - 1 : 0, Math.min(max, (v - r.add) / r.mul)));
        for (int i = 0; i < r.len; i++) d[r.big ? r.at + r.len - 1 - i : r.at + i] = (byte) (n >> (8 * i));
        if (r.when >= 0) d[r.when] = (byte) r.is;
    }

    private static double made(String f, Map<String, Object> v) {
        double rpm = ((Number) v.get("rpm")).doubleValue(), tps = ((Number) v.get("tps_pct")).doubleValue(), clt = ((Number) v.get("clt_c")).doubleValue();
        switch (f) {
            case "load_pct": return 20 + 0.75 * tps;
            case "inj_duty_pct": return rpm * ((Number) v.get("pw1_ms")).doubleValue() / 1200;
            case "obd_kmh": return ((Number) v.get("vss")).doubleValue() * 1.609;
            case "oil_c": return clt - 5;
            case "fuel_temp_c": return 24;
            case "fuel_pct": return 66;
            case "boost_target_kpa": return 100;
            case "maf_gs": return 2 + rpm * tps / 2500;
            case "stft_pct": return 3 * Math.sin(rpm / 500);
            case "ltft_pct": return 1.5;
            default: return v.get(f) instanceof Number ? ((Number) v.get(f)).doubleValue() : 0;
        }
    }

    private void messages() {
        Map<String, Object> v = SimTransport.values(Mono.now() - t0);
        for (Map.Entry<Long, List<CanMap.Row>> e : map.all().entrySet()) {
            // one message for each page this ID has
            java.util.Set<Integer> pages = new java.util.TreeSet<>();
            for (CanMap.Row r : e.getValue()) pages.add(r.when < 0 ? -1 : r.is);
            for (int page : pages) {
                byte[] d = new byte[8];
                for (CanMap.Row r : e.getValue()) if ((r.when < 0 ? -1 : r.is) == page) put(r, made(r.f, v), d);
                long id = e.getKey();
                out.append((id & CanMap.EXT) != 0 ? 'T' : 't').append(CanMap.id(id)).append('8');
                for (byte b : d) out.append(String.format(Locale.ROOT, "%02X", b & 0xFF));
                out.append('\r');
            }
        }
    }

    @Override
    public int read(byte[] buf, int timeoutMs) throws IOException {
        synchronized (this) {
            if (!open) throw new IOException("closed");
            if (bus && listenOnly && Mono.now() >= nextT) {
                nextT = Mono.now() + EVERY_S;
                messages();
            }
            if (out.length() > 0) {
                int n = Math.min(buf.length, out.length());
                byte[] b = out.substring(0, n).getBytes(StandardCharsets.ISO_8859_1);
                System.arraycopy(b, 0, buf, 0, n);
                out.delete(0, n);
                return n;
            }
        }
        try { Thread.sleep(Math.min(timeoutMs, 5)); } catch (InterruptedException e) { throw new IOException("stopped"); }
        return 0;
    }
}
