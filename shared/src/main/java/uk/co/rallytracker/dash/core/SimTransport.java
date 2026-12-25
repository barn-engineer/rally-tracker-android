package uk.co.rallytracker.dash.core;

import java.io.IOException;
import java.util.Map;

/**
 * A made-up Speeduino (Settings, link = sim): idle and warm-up, then runs through the gears with lifts and braking,
 * repeating every 36 s. Answers each 0x6E as the real one does, so everything after the link is exercised.
 */
public final class SimTransport implements Transport {
    private final double t0 = Mono.now();
    private final int launchByte;
    private byte[] pending = new byte[0];
    private boolean open;

    public SimTransport(int launchByte) {
        this.launchByte = launchByte;
    }

    @Override public void open() { open = true; }
    @Override public String name() { return "simulator"; }
    @Override public void close() { open = false; }

    @Override
    public synchronized void drain() {
        pending = new byte[0];
    }

    @Override
    public synchronized void write(byte[] data) throws IOException {
        if (!open) throw new IOException("closed");
        for (byte b : data) {
            if ((b & 0xFF) == 0x6E) {
                byte[] f = Speeduino.frame(Speeduino.encode(values(Mono.now() - t0), Speeduino.FULL_LENGTH, launchByte), 0x6E);
                byte[] n = new byte[pending.length + f.length];
                System.arraycopy(pending, 0, n, 0, pending.length);
                System.arraycopy(f, 0, n, pending.length, f.length);
                pending = n;
            }
        }
    }

    @Override
    public int read(byte[] buf, int timeoutMs) throws IOException {
        if (!open) throw new IOException("closed");
        synchronized (this) {
            if (pending.length > 0) {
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

    /** The engine at t seconds: as pidash's SimEngine, plus a launch at the start of each lap. */
    public static Map<String, Object> values(double t) {
        double clt = Math.min(92.0, 30 + t * 1.2);
        double u = t % 36.0;
        double rpm, tps;
        int gear;
        boolean crank = false, launch = false;
        if (t < 6) {
            if (t < 1.2) { rpm = 250; tps = 0; gear = 0; crank = true; }
            else { rpm = 950 + 40 * Math.sin(t * 3); tps = 2; gear = 0; }
        } else if (u < 24) {
            int g = (int) (u / 4.8);
            double p = (u % 4.8) / 4.8;
            rpm = 3600 + 3700 * Math.pow(p, 0.8); tps = 100; gear = g + 1;
        } else if (u < 30) {
            double p = (u - 24) / 6;
            rpm = 6500 - 3300 * p; tps = p < .7 ? 0 : 30; gear = p < .5 ? 3 : 2;
        } else {
            double p = (u - 30) / 6;
            rpm = 3300 + 2800 * p; tps = 70; gear = 2;
            launch = false;
        }
        boolean running = rpm > 400;
        double load = tps / 100.0;
        double pw = (2.2 + 9.0 * load) * (running ? 1.0 : 2.5);
        double[] spk = {0, 5.6, 8.4, 11.1, 13.9, 16.4};
        return Json.obj(
                "secl", ((int) t) & 0xFF, "rpm", (int) rpm, "map_kpa", (int) (30 + 70 * load + (running ? 0 : 70)),
                "iat_c", (int) (28 + 4 * load), "clt_c", (int) clt, "battery_v", running ? 14.1 : 12.3,
                "afr", running ? Math.round((14.7 - 2.2 * load + 0.15 * Math.sin(t * 7)) * 10) / 10.0 : 0.0,
                "afr_target", Math.round((14.7 - 2.1 * load) * 10) / 10.0, "ve_pct", (int) (55 + 35 * load),
                "pw1_ms", pw, "advance_deg", (int) (12 + 18 * (rpm / 7000.0) - 6 * load), "tps_pct", tps,
                "dwell_ms", 3.0, "baro_kpa", 101,
                "engine", Json.obj("running", running, "cranking", crank, "warmup", clt < 70, "after_start", t > 1.2 && t < 8,
                        "tps_ae", t >= 6 && u < 24 && (u % 4.8) < 0.4),
                "status1", Json.obj("dfco", t >= 6 && u >= 24 && u < 30 && tps == 0 && rpm > 1500),
                "status3", Json.obj("half_sync", crank),
                "status4", Json.obj("fan", clt >= 90),
                "outputs", java.util.Arrays.asList(running, false, false, false, false, false, false, false),
                "status2", Json.obj("sync", running || crank, "soft_limit", rpm > 7200, "launch_hard", launch),
                "launch", Json.obj("clutch", launch, "armed", launch, "fault", false),
                "vss", (int) (spk[gear] * rpm / 1000.0), "gear", gear, "oil_pressure", (int) (15 + rpm / 120),
                "fuel_pressure", 43);
    }
}
