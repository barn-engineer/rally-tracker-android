package uk.co.rallytracker.dash.core;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** OBD-II mode 01 PIDs: which ones RallyDash asks for, and how their replies turn into values. */
public final class Obd {
    private Obd() {
    }

    /** Asked for every cycle (when the car supports them): rpm, speed, throttle, manifold pressure. */
    public static final int[] FAST = {0x0C, 0x0D, 0x11, 0x0B};
    /** One of these each cycle, in turn: coolant, inlet air, load, timing, MAF, trims, lambda, oil, fuel, baro, volts. */
    public static final int[] SLOW = {0x05, 0x0F, 0x04, 0x0E, 0x10, 0x06, 0x07, 0x24, 0x34, 0x5C, 0x2F, 0x33, 0x42};

    /**
     * The value a PID's data bytes stand for, under the key the dashboard and logs use; null if not a PID we know.
     * Returns {key, value}.
     */
    public static Object[] decode(int pid, int[] d) {
        if (d.length < 1) return null;
        int a = d[0], b = d.length > 1 ? d[1] : 0;
        switch (pid) {
            case 0x04: return new Object[]{"load_pct", r1(a * 100 / 255.0)};
            case 0x05: return new Object[]{"clt_c", a - 40};
            case 0x06: return new Object[]{"stft_pct", r1(a * 100 / 128.0 - 100)};
            case 0x07: return new Object[]{"ltft_pct", r1(a * 100 / 128.0 - 100)};
            case 0x0B: return new Object[]{"map_kpa", a};
            case 0x0C: return d.length < 2 ? null : new Object[]{"rpm", (256 * a + b) / 4};
            case 0x0D: return new Object[]{"obd_kmh", a};
            case 0x0E: return new Object[]{"advance_deg", r1(a / 2.0 - 64)};
            case 0x0F: return new Object[]{"iat_c", a - 40};
            case 0x10: return d.length < 2 ? null : new Object[]{"maf_gs", r1((256 * a + b) / 100.0)};
            case 0x11: return new Object[]{"tps_pct", r1(a * 100 / 255.0)};
            // wideband O2 sensor 1: lambda in the first two bytes, as an air-fuel ratio for petrol
            case 0x24: case 0x34: return d.length < 2 ? null : new Object[]{"afr", r1((256 * a + b) * 2.0 / 65536 * 14.7)};
            case 0x2F: return new Object[]{"fuel_pct", r1(a * 100 / 255.0)};
            case 0x33: return new Object[]{"baro_kpa", a};
            case 0x42: return d.length < 2 ? null : new Object[]{"battery_v", r1((256 * a + b) / 1000.0)};
            case 0x5C: return new Object[]{"oil_c", a - 40};
            default: return null;
        }
    }

    static double r1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    /** The data bytes of a mode 01 reply to pid in an ELM327 answer (any spacing, several lines), or null. */
    public static int[] parse(String reply, int pid) {
        String want = String.format(Locale.ROOT, "41%02X", pid);
        for (String line : reply.split("[\\r\\n]+")) {
            String h = line.replaceAll("[^0-9A-Fa-f]", "").toUpperCase(Locale.ROOT);
            int i = h.indexOf(want);
            // with headers off a line starts with the answer; a CAN line may start with a byte count (e.g. 04 41 0C ..)
            if (i < 0 || i > 2) continue;
            String data = h.substring(i + 4);
            int n = data.length() / 2;
            int[] out = new int[n];
            for (int k = 0; k < n; k++) out[k] = Integer.parseInt(data.substring(2 * k, 2 * k + 2), 16);
            return out;
        }
        return null;
    }

    /** The PIDs a car answers, from the 0100 / 0120 / 0140 bitmaps. */
    public static boolean supported(long[] maps, int pid) {
        if (pid == 0) return true;
        int block = (pid - 1) / 32;
        if (block >= maps.length) return false;
        int bit = 31 - ((pid - 1) % 32);
        return ((maps[block] >> bit) & 1) == 1;
    }

    /** The decoded values in the shape the dashboard, logs and alarms use for a Speeduino. */
    public static Map<String, Object> asEcu(Map<String, Object> v) {
        Map<String, Object> e = new LinkedHashMap<>(v);
        int rpm = v.get("rpm") instanceof Number ? ((Number) v.get("rpm")).intValue() : 0;
        e.put("rpm", rpm);
        if (v.get("obd_kmh") instanceof Number) e.put("vss", (int) Math.round(((Number) v.get("obd_kmh")).doubleValue() * 0.621371));
        e.put("engine", Json.obj("running", rpm > 400, "cranking", false, "warmup", false));
        e.put("status2", Json.obj("sync", true));
        e.put("source", "obd");
        return e;
    }

    /** What goes to AWS for an OBD car: readable fields (strings, as the rest of the message). */
    public static Map<String, String> forAws(Map<String, Object> e) {
        Map<String, String> m = new LinkedHashMap<>();
        String[][] keys = {{"rpm", "rpm"}, {"obd_kmh", "kmh"}, {"clt_c", "clt_c"}, {"iat_c", "iat_c"}, {"tps_pct", "tps_pct"},
                {"map_kpa", "map_kpa"}, {"load_pct", "load_pct"}, {"battery_v", "batt_v"}, {"afr", "afr"},
                {"advance_deg", "advance_deg"}, {"maf_gs", "maf_gs"}, {"oil_c", "oil_c"}};
        for (String[] k : keys) {
            Object o = e.get(k[0]);
            if (o instanceof Number) {
                double d = ((Number) o).doubleValue();
                m.put(k[1], d == Math.rint(d) ? String.valueOf((long) d) : String.format(Locale.ROOT, "%.1f", d));
            }
        }
        return m;
    }
}
