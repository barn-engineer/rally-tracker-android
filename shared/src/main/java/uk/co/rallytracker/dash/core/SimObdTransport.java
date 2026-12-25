package uk.co.rallytracker.dash.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/**
 * A made-up ELM327 OBD-II adapter plugged into a made-up car (Settings, link = obd_sim): answers the AT commands
 * and the mode 01 PIDs RallyDash uses, with the same engine as the Speeduino simulator, like a real adapter
 * (echo on until ATE0, "SEARCHING..." on the first request, the '>' prompt, NO DATA for PIDs the car hasn't got).
 */
public final class SimObdTransport implements Transport {
    private final double t0 = Mono.now();
    private final StringBuilder line = new StringBuilder();
    private byte[] pending = new byte[0];
    private boolean open, echo = true, spaces = true, searched;
    private long readyAt;            // a real adapter and car take 20-50 ms to answer

    /** This car answers these PIDs (as a typical petrol car with a narrowband lambda: no 0x24/0x34). */
    static final long[] MAPS = {0xBE3FA811L, 0x80022001L, 0x40000010L};

    @Override public void open() { open = true; }
    @Override public String name() { return "OBD-II simulator"; }
    @Override public void close() { open = false; }
    @Override public synchronized void drain() { pending = new byte[0]; }

    @Override
    public synchronized void write(byte[] data) throws IOException {
        if (!open) throw new IOException("closed");
        for (byte b : data) {
            char c = (char) (b & 0xFF);
            if (c == '\r') {
                String cmd = line.toString().trim().toUpperCase(Locale.ROOT).replace(" ", "");
                line.setLength(0);
                String out = (echo ? cmd + "\r" : "") + answer(cmd) + "\r\r>";
                add(out);
                readyAt = System.currentTimeMillis() + (cmd.startsWith("AT") ? 5 : 30);
            } else if (c != '\n') {
                line.append(c);
            }
        }
    }

    private void add(String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        byte[] n = new byte[pending.length + b.length];
        System.arraycopy(pending, 0, n, 0, pending.length);
        System.arraycopy(b, 0, n, pending.length, b.length);
        pending = n;
    }

    private String hex(int... bytes) {
        StringBuilder sb = new StringBuilder();
        for (int x : bytes) {
            if (sb.length() > 0 && spaces) sb.append(' ');
            sb.append(String.format(Locale.ROOT, "%02X", x & 0xFF));
        }
        return sb.toString();
    }

    private String answer(String cmd) {
        if (cmd.equals("ATZ") || cmd.equals("ATWS")) { echo = true; spaces = true; return "\rELM327 v1.5"; }
        if (cmd.equals("ATE0")) { echo = false; return "OK"; }
        if (cmd.equals("ATS0")) { spaces = false; return "OK"; }
        if (cmd.equals("ATRV")) return "14.1V";
        if (cmd.equals("ATDPN")) return "A6";
        if (cmd.equals("ATDP")) return "AUTO, ISO 15765-4 (CAN 11/500)";
        if (cmd.startsWith("AT")) return "OK";
        if (!cmd.matches("01[0-9A-F]{2}1?")) return "?";
        int pid = Integer.parseInt(cmd.substring(2, 4), 16);
        String pre = searched ? "" : "SEARCHING...\r";
        searched = true;
        if (pid == 0x00 || pid == 0x20 || pid == 0x40) {
            long m = MAPS[pid / 32];
            return pre + hex(0x41, pid, (int) (m >> 24), (int) (m >> 16), (int) (m >> 8), (int) m);
        }
        if (!Obd.supported(MAPS, pid)) return pre + "NO DATA";
        Map<String, Object> v = SimTransport.values(Mono.now() - t0);
        double rpm = ((Number) v.get("rpm")).doubleValue(), tps = ((Number) v.get("tps_pct")).doubleValue();
        int kmh = (int) Math.round(((Number) v.get("vss")).doubleValue() * 1.609);
        int[] d;
        switch (pid) {
            case 0x04: d = new int[]{(int) Math.round((20 + 0.75 * tps) * 2.55)}; break;
            case 0x05: d = new int[]{((Number) v.get("clt_c")).intValue() + 40}; break;
            case 0x06: d = new int[]{128 + (int) (3 * Math.sin(rpm / 500))}; break;
            case 0x07: d = new int[]{130}; break;
            case 0x0B: d = new int[]{((Number) v.get("map_kpa")).intValue()}; break;
            case 0x0C: { int r = (int) (rpm * 4); d = new int[]{r >> 8, r & 0xFF}; break; }
            case 0x0D: d = new int[]{kmh}; break;
            case 0x0E: d = new int[]{(int) ((((Number) v.get("advance_deg")).doubleValue() + 64) * 2)}; break;
            case 0x0F: d = new int[]{((Number) v.get("iat_c")).intValue() + 40}; break;
            case 0x10: { int m = (int) ((2 + rpm * tps / 2500) * 100); d = new int[]{m >> 8, m & 0xFF}; break; }
            case 0x11: d = new int[]{(int) Math.round(tps * 2.55)}; break;
            case 0x2F: d = new int[]{170}; break;
            case 0x33: d = new int[]{101}; break;
            case 0x42: { int mv = rpm > 400 ? 14100 : 12400; d = new int[]{mv >> 8, mv & 0xFF}; break; }
            case 0x5C: d = new int[]{((Number) v.get("clt_c")).intValue() + 35}; break;
            default: d = new int[]{0, 0}; break;
        }
        int[] all = new int[d.length + 2];
        all[0] = 0x41;
        all[1] = pid;
        System.arraycopy(d, 0, all, 2, d.length);
        return pre + hex(all);
    }

    @Override
    public int read(byte[] buf, int timeoutMs) throws IOException {
        if (!open) throw new IOException("closed");
        long wait;
        synchronized (this) { wait = readyAt - System.currentTimeMillis(); }
        if (wait > 0) {
            try { Thread.sleep(Math.min(wait, timeoutMs)); } catch (InterruptedException e) { throw new IOException("stopped"); }
        }
        synchronized (this) {
            if (pending.length > 0 && System.currentTimeMillis() >= readyAt) {
                int n = Math.min(buf.length, pending.length);
                System.arraycopy(pending, 0, buf, 0, n);
                byte[] rest = new byte[pending.length - n];
                System.arraycopy(pending, n, rest, 0, rest.length);
                pending = rest;
                return n;
            }
        }
        try { Thread.sleep(Math.min(timeoutMs, 5)); } catch (InterruptedException e) { throw new IOException("stopped"); }
        return 0;
    }
}
