package dev;

import uk.co.rallytracker.dash.core.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** A GPS receiver that talks at trueBaud, 5 fixes a second, driving round a loop; garbage at any other speed. */
public final class SimNmeaTransport implements Transport {
    final int trueBaud, baud;
    final double hz;
    final long t0 = System.currentTimeMillis();
    long nextAt;
    int n;
    byte[] pending = new byte[0];
    final Random rnd = new Random(1);
    volatile boolean open;

    public SimNmeaTransport(int trueBaud, int baud, double hz) {
        this.trueBaud = trueBaud;
        this.baud = baud;
        this.hz = hz;
    }

    static String nmea(String body) {
        int x = 0;
        for (char c : body.toCharArray()) x ^= c;
        return String.format("$%s*%02X\r\n", body, x);
    }

    byte[] epoch() {
        long ms = t0 + Math.round(n * 1000 / hz);
        double s = n / hz;
        n++;
        double v = 25, r = 1000 / (2 * Math.PI), ang = v * s / r;
        double lat = 52.6 + r * Math.sin(ang) / 111320.0, lon = 1.3 + r * (1 - Math.cos(ang)) / 67700.0;
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.setTimeInMillis(ms);
        String hms = String.format(Locale.ROOT, "%02d%02d%02d.%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE),
                c.get(Calendar.SECOND), c.get(Calendar.MILLISECOND) / 10);
        String date = String.format(Locale.ROOT, "%02d%02d%02d", c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1,
                c.get(Calendar.YEAR) % 100);
        String la = String.format(Locale.ROOT, "%02d%07.4f", (int) lat, (lat % 1) * 60);
        String lo = String.format(Locale.ROOT, "%03d%07.4f", (int) lon, (lon % 1) * 60);
        String out = nmea("GNGGA," + hms + "," + la + ",N," + lo + ",E,1,12,0.7,41.0,M,47.0,M,,")
                + nmea(String.format(Locale.ROOT, "GNRMC,%s,A,%s,N,%s,E,%.2f,%.1f,%s,,,A", hms, la, lo, v / Nmea.KNOT_MS,
                (Math.toDegrees(ang) + 90) % 360, date));
        byte[] b = out.getBytes(StandardCharsets.US_ASCII);
        if (baud != trueBaud) for (int i = 0; i < b.length; i++) b[i] = (byte) rnd.nextInt(256);
        return b;
    }

    @Override public void open() { open = true; nextAt = System.currentTimeMillis(); }
    @Override public void write(byte[] d) {}
    @Override public void drain() { pending = new byte[0]; }
    @Override public void close() { open = false; }
    @Override public String name() { return "simulated GPS"; }

    @Override
    public int read(byte[] buf, int timeoutMs) throws IOException {
        if (!open) throw new IOException("closed");
        long end = System.currentTimeMillis() + timeoutMs;
        while (pending.length == 0) {
            long now = System.currentTimeMillis();
            if (now >= nextAt) {
                pending = epoch();
                nextAt += Math.round(1000 / hz);
                break;
            }
            if (now >= end) return 0;
            try { Thread.sleep(Math.min(end, nextAt) - now); } catch (InterruptedException e) { return 0; }
        }
        int k = Math.min(buf.length, pending.length);
        System.arraycopy(pending, 0, buf, 0, k);
        pending = Arrays.copyOfRange(pending, k, pending.length);
        return k;
    }
}
