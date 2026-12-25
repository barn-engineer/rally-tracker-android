package uk.co.rallytracker.dash.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Speeduino's Generic Fixed List reply (command 0x6E on the secondary serial port): 6E 32 LL, then LL data bytes,
 * in the firmware's legacy order (firmware 2025.01.7). The same decoding, framing and alarms as pidash.
 */
public final class Speeduino {
    private Speeduino() {}

    public static final int HEADER_2 = 0x32;
    public static final int FULL_LENGTH = 123;
    /** Byte 2, the engine status. */
    public static final String[] ENGINE_BITS = {"running", "cranking", "after_start", "warmup", "tps_ae", "tps_de", "map_ae", "map_de"};
    /** Byte 1: injector channels on, decel fuel cut, boost fuel cut. */
    public static final String[] STATUS1_BITS = {"inj1", "inj2", "inj3", "inj4", "dfco", "boost_cut_fuel", "toothlog1", "toothlog2"};
    /** Byte 82: half sync and others. */
    public static final String[] STATUS3_BITS = {"reset_lock", "nitrous", "fuel2", "vss_refresh", "half_sync"};
    /** Byte 83: engine protection active, and why. */
    public static final String[] PROTECT_BITS = {"rpm", "map", "oil", "afr", "coolant"};
    /** Byte 106: the fan and others. */
    public static final String[] STATUS4_BITS = {"wmi_empty", "vvt1_error", "vvt2_error", "fan", "burn_pending", "staging"};
    public static final String[] STATUS2_BITS = {"launch_hard", "launch_soft", "hard_limit", "soft_limit", "boost_cut",
            "error", "idle_control", "sync"};
    /** The launch-control mod's bits in byte 74 (bit 5 clutch, 6 armed, 7 clutch sensor fault). */
    public static final int[] LAUNCH_BIT_NO = {5, 6, 7};
    public static final String[] LAUNCH_BIT_NAME = {"clutch", "armed", "fault"};

    private static double r1(double v) { return Math.round(v * 10) / 10.0; }
    private static double r3(double v) { return Math.round(v * 1000) / 1000.0; }

    /** Decodes the data bytes (the header removed). Fields past the end of a short reply are left out. */
    public static Map<String, Object> decode(byte[] b, int squirts, int launchByte) {
        int n = b.length;
        if (n < 41) throw new IllegalArgumentException("need at least 41 data bytes, got " + n);
        int[] d = new int[n];
        for (int i = 0; i < n; i++) d[i] = b[i] & 0xFF;
        int rpm = d[14] | (d[15] << 8);
        double pwMs = (d[20] | (d[21] << 8)) / 1000.0;          // PW1 is in microseconds
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("secl", d[0]);
        o.put("rpm", rpm);
        o.put("map_kpa", d[4] | (d[5] << 8));
        o.put("iat_c", d[6] - 40);
        o.put("clt_c", d[7] - 40);
        o.put("battery_v", r1(d[9] / 10.0));
        o.put("afr", r1(d[10] / 10.0));
        o.put("ego_corr_pct", d[11]);
        o.put("ve_pct", d[18]);
        o.put("afr_target", r1(d[19] / 10.0));
        o.put("pw1_ms", r3(pwMs));
        o.put("advance_deg", d[23] > 127 ? d[23] - 256 : d[23]);
        o.put("tps_pct", d[24] / 2.0);
        o.put("dwell_ms", d[3] / 10.0);
        o.put("boost_target_kpa", d[29] * 2);
        o.put("boost_duty_pct", d[30]);
        o.put("baro_kpa", d[40]);
        o.put("inj_duty_pct", r1(Math.min(100.0, pwMs * rpm * Math.max(1, squirts) / 1200.0)));
        o.put("engine", bits(d[2], ENGINE_BITS));
        o.put("status1", bits(d[1], STATUS1_BITS));
        Map<String, Object> s2 = bits(d[31], STATUS2_BITS);
        o.put("status2", s2);
        if (n > 83) {
            o.put("status3", bits(d[82], STATUS3_BITS));
            o.put("protect", bits(d[83], PROTECT_BITS));
        }
        if (n > 106) o.put("status4", bits(d[106], STATUS4_BITS));
        if (n > 110) {
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < 8; i++) out.add((d[110] & (1 << i)) != 0);
            o.put("outputs", out);              // the programmable outputs 1 to 8
        }
        if (n > 104) {
            o.put("vss", d[100] | (d[101] << 8));
            o.put("gear", d[102]);
            o.put("fuel_pressure", d[103]);
            o.put("oil_pressure", d[104]);
        }
        if (n > 111) o.put("fuel_temp_c", d[111] - 40);
        Map<String, Object> launch = new LinkedHashMap<>();
        launch.put("hard", s2.get("launch_hard"));
        launch.put("soft", s2.get("launch_soft"));
        launch.put("clutch", null);
        launch.put("armed", null);
        launch.put("fault", null);
        if (launchByte >= 0 && n > launchByte) {
            for (int i = 0; i < LAUNCH_BIT_NO.length; i++) {
                launch.put(LAUNCH_BIT_NAME[i], (d[launchByte] & (1 << LAUNCH_BIT_NO[i])) != 0);
            }
        }
        o.put("launch", launch);
        return o;
    }

    private static Map<String, Object> bits(int v, String[] names) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < names.length; i++) m.put(names[i], (v & (1 << i)) != 0);
        return m;
    }

    /** A cheap check that a candidate frame really is engine data and not bytes caught mid-stream. */
    public static boolean plausible(byte[] b) {
        if (b.length < 41) return false;
        int rpm = (b[14] & 0xFF) | ((b[15] & 0xFF) << 8);
        return rpm <= 20000 && (b[24] & 0xFF) <= 200 && (b[9] & 0xFF) <= 200 && (b[3] & 0xFF) <= 250;
    }

    // ------------------------------------------------------------------ the reverse, for the simulator and tests
    public static byte[] encode(Map<String, Object> v, int length, int launchByte) {
        byte[] d = new byte[length];
        d[0] = (byte) i(v, "secl", 0);
        d[1] = (byte) bitsOf(v.get("status1"), STATUS1_BITS);
        d[2] = (byte) bitsOf(v.get("engine"), ENGINE_BITS);
        d[3] = (byte) Math.round(n(v, "dwell_ms", 3.0) * 10);
        put16(d, 4, i(v, "map_kpa", 100));
        d[6] = (byte) (i(v, "iat_c", 20) + 40);
        d[7] = (byte) (i(v, "clt_c", 20) + 40);
        d[8] = 100;
        d[9] = (byte) Math.round(n(v, "battery_v", 12.6) * 10);
        d[10] = (byte) Math.round(n(v, "afr", 14.7) * 10);
        d[11] = d[12] = d[13] = 100;
        put16(d, 14, i(v, "rpm", 0));
        d[17] = 100;
        d[18] = (byte) i(v, "ve_pct", 60);
        d[19] = (byte) Math.round(n(v, "afr_target", 14.7) * 10);
        put16(d, 20, (int) Math.round(n(v, "pw1_ms", 0) * 1000));
        d[23] = (byte) i(v, "advance_deg", 10);
        d[24] = (byte) Math.round(n(v, "tps_pct", 0) * 2);
        d[29] = (byte) (i(v, "boost_target_kpa", 0) / 2);
        d[30] = (byte) i(v, "boost_duty_pct", 0);
        d[31] = (byte) bitsOf(v.get("status2"), STATUS2_BITS);
        d[40] = (byte) i(v, "baro_kpa", 101);
        if (launchByte >= 0 && length > launchByte) {
            Object l = v.get("launch");
            int x = 0;
            if (l instanceof Map) {
                for (int k = 0; k < LAUNCH_BIT_NO.length; k++) {
                    if (Boolean.TRUE.equals(((Map<?, ?>) l).get(LAUNCH_BIT_NAME[k]))) x |= 1 << LAUNCH_BIT_NO[k];
                }
            }
            d[launchByte] = (byte) x;
        }
        if (length > 83) {
            d[82] = (byte) bitsOf(v.get("status3"), STATUS3_BITS);
            d[83] = (byte) bitsOf(v.get("protect"), PROTECT_BITS);
        }
        if (length > 106) d[106] = (byte) bitsOf(v.get("status4"), STATUS4_BITS);
        if (length > 110 && v.get("outputs") instanceof List) {
            int x = 0;
            List<?> l = (List<?>) v.get("outputs");
            for (int k = 0; k < Math.min(8, l.size()); k++) if (Boolean.TRUE.equals(l.get(k))) x |= 1 << k;
            d[110] = (byte) x;
        }
        if (length > 104) {
            put16(d, 100, i(v, "vss", 0));
            d[102] = (byte) i(v, "gear", 0);
            d[103] = (byte) i(v, "fuel_pressure", 0);
            d[104] = (byte) i(v, "oil_pressure", 0);
        }
        if (length > 111) d[111] = (byte) (i(v, "fuel_temp_c", 25) + 40);
        return d;
    }

    public static byte[] frame(byte[] data, int cmd) {
        byte[] f = new byte[data.length + 3];
        f[0] = (byte) cmd;
        f[1] = (byte) HEADER_2;
        f[2] = (byte) data.length;
        System.arraycopy(data, 0, f, 3, data.length);
        return f;
    }

    private static int bitsOf(Object m, String[] names) {
        int x = 0;
        if (m instanceof Map) {
            for (int k = 0; k < names.length; k++) if (Boolean.TRUE.equals(((Map<?, ?>) m).get(names[k]))) x |= 1 << k;
        }
        return x;
    }

    private static void put16(byte[] d, int i, int v) {
        v = Math.max(0, Math.min(65535, v));
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) (v >> 8);
    }

    private static double n(Map<String, Object> v, String k, double dflt) {
        Object o = v.get(k);
        return o instanceof Number ? ((Number) o).doubleValue() : dflt;
    }

    private static int i(Map<String, Object> v, String k, int dflt) {
        return (int) Math.round(n(v, k, dflt));
    }

    // ------------------------------------------------------------------ finding replies in a byte stream
    /**
     * Finds whole replies (cmd 32 LL + LL bytes) in a byte stream. A reply may only start near an anchor: just after a
     * quiet gap on the line, or right after the previous reply. That stops 6E 32 inside the data from being taken for a
     * header when listening starts in the middle of a reply.
     */
    public static final class Framer {
        public static final double GAP_S = 0.04;
        static final int SLACK = 8;
        final int cmd, expect;
        final double gapS;
        byte[] b = new byte[0];
        public boolean anchored = true;
        public double lastByteT = -1;
        public int frames, rejected, junk, lastLength = -1;

        public Framer(int cmd, int expectLength, double gapS) {
            this.cmd = cmd;
            this.expect = expectLength;
            this.gapS = gapS > 0 ? gapS : GAP_S;
        }

        boolean lengthOk(int ll) {
            return expect > 0 ? ll == expect : ll >= 41 && ll <= 255;
        }

        /** Feeds bytes that arrived at time now (seconds, monotonic); returns the whole replies' data bytes. */
        public List<byte[]> feed(byte[] data, int len, double now) {
            if (lastByteT >= 0 && now - lastByteT > gapS) {
                if (b.length > 0) {
                    junk += b.length;
                    b = new byte[0];
                }
                anchored = true;
            }
            if (len > 0) {
                lastByteT = now;
                byte[] nb = new byte[b.length + len];
                System.arraycopy(b, 0, nb, 0, b.length);
                System.arraycopy(data, 0, nb, b.length, len);
                b = nb;
            }
            List<byte[]> out = new ArrayList<>();
            while (b.length > 0) {
                if (!anchored) {
                    junk += b.length;
                    b = new byte[0];
                    break;
                }
                int hit = -1;
                for (int i = 0; i < Math.min(b.length, SLACK + 1); i++) {
                    if ((b[i] & 0xFF) == cmd && i + 2 < b.length && (b[i + 1] & 0xFF) == HEADER_2
                            && lengthOk(b[i + 2] & 0xFF)) {
                        hit = i;
                        break;
                    }
                    if ((b[i] & 0xFF) == cmd && i + 2 >= b.length) {
                        hit = -2;
                        break;
                    }
                }
                if (hit == -2 || (hit == -1 && b.length <= SLACK)) break;
                if (hit == -1) {
                    anchored = false;
                    continue;
                }
                int ll = b[hit + 2] & 0xFF;
                int end = hit + 3 + ll;
                if (b.length < end) break;
                byte[] payload = new byte[ll];
                System.arraycopy(b, hit + 3, payload, 0, ll);
                junk += hit;
                byte[] rest = new byte[b.length - end];
                System.arraycopy(b, end, rest, 0, rest.length);
                b = rest;
                if (plausible(payload)) {
                    frames++;
                    lastLength = ll;
                    out.add(payload);
                    anchored = true;
                } else {
                    rejected++;
                    anchored = false;
                }
            }
            return out;
        }

        /** Drops any half reply (a new request is a fresh start). */
        public void reset() {
            b = new byte[0];
            anchored = true;
        }
    }

    // ------------------------------------------------------------------ alarms
    /** Each alarm: key (the readout to highlight), level warn or alarm, and the words to show. As pidash. */
    public static List<Map<String, Object>> alarms(Map<String, Object> e, Config c) {
        List<Map<String, Object>> out = new ArrayList<>();
        // an OBD-II car may not report some of these: missing ones raise no alarm
        int rpm = (int) num(e, "rpm", 0);
        int clt = (int) num(e, "clt_c", -100);
        int iat = (int) num(e, "iat_c", -100);
        double bat = num(e, "battery_v", 99);
        double afr = num(e, "afr", 0);
        double tps = num(e, "tps_pct", 0);
        boolean running = rpm > 400;
        if (clt >= c.coolantAlarm) add(out, "clt", "alarm", "Coolant " + clt + " °C");
        else if (clt >= c.coolantWarn) add(out, "clt", "warn", "Coolant " + clt + " °C");
        if (iat >= c.iatWarn) add(out, "iat", "warn", "Inlet air " + iat + " °C");
        if (running && bat < c.batteryLow) add(out, "bat", "warn", String.format(java.util.Locale.ROOT, "Battery %.1f V", bat));
        if (afr > c.afrLean && tps >= c.afrLeanTps && rpm >= c.afrLeanRpm) {
            add(out, "afr", "alarm", String.format(java.util.Locale.ROOT, "Lean %.1f at %d%% throttle", afr, (int) tps));
        }
        Map<?, ?> s2 = (Map<?, ?>) e.get("status2");
        if (t(s2, "hard_limit") || t(s2, "soft_limit")) add(out, "rpm", "warn", "Rev limiter");
        if (t(s2, "launch_hard") || t(s2, "launch_soft")) add(out, "rpm", "warn", "Launch control");
        Map<?, ?> l = (Map<?, ?>) e.get("launch");
        if (l != null && t(l, "fault")) add(out, "launch", "alarm", "Clutch sensor fault: launch disabled");
        if (rpm > 0 && !t(s2, "sync")) add(out, "rpm", "warn", "No crank sync");
        if (t(s2, "error")) add(out, "ecu", "warn", "ECU error flag");
        return out;
    }

    private static double num(Map<String, Object> e, String k, double missing) {
        Object o = e.get(k);
        return o instanceof Number ? ((Number) o).doubleValue() : missing;
    }

    private static boolean t(Map<?, ?> m, String k) {
        return m != null && Boolean.TRUE.equals(m.get(k));
    }

    private static void add(List<Map<String, Object>> out, String key, String level, String text) {
        out.add(Json.obj("key", key, "level", level, "text", text));
    }
}
