package uk.co.rallytracker.dash.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Which CAN message holds which value, for each make of ECU (2.23.0). CAN says how messages travel, not what is in
 * them, so each ECU needs its own list. A row: the value (f), the message's ID in hex (id), the first byte (at, from
 * 0), how the number is stored (type), then value = number x mul + add. If one ID carries several pages, "when" is
 * the byte that numbers the page and "is" the page this row is on.
 */
public final class CanMap {
    /** The number types: bytes, signed, and which end comes first (le: smallest byte first; be: largest first). */
    static final List<String> TYPES = Arrays.asList("u8", "s8", "u16le", "u16be", "s16le", "s16be", "u32le", "u32be", "s32le", "s32be");
    static final int MAX_ROWS = 60;

    /** What a row can fill in: the name in the dashboard's data and the logs, label, unit, decimals. */
    static final Object[][] FIELDS = {
            {"rpm", "Engine rpm", "rpm", 0}, {"map_kpa", "Manifold pressure", "kPa absolute", 0}, {"tps_pct", "Throttle", "%", 1},
            {"clt_c", "Coolant", "°C", 0}, {"iat_c", "Inlet air", "°C", 0}, {"afr", "Air-fuel ratio", "AFR", 1},
            {"afr_target", "AFR target", "AFR", 1}, {"battery_v", "Battery", "V", 1}, {"advance_deg", "Ignition advance", "°", 1},
            {"load_pct", "Engine load", "%", 1}, {"inj_duty_pct", "Injector duty", "%", 1}, {"pw1_ms", "Injector pulse width", "ms", 2},
            {"obd_kmh", "Car speed", "km/h", 0}, {"gear", "Gear", "0 = neutral", 0}, {"oil_c", "Oil temperature", "°C", 0},
            {"oil_pressure", "Oil pressure", "psi", 0}, {"fuel_pressure", "Fuel pressure", "psi", 0}, {"fuel_temp_c", "Fuel temperature", "°C", 0},
            {"fuel_pct", "Fuel level", "%", 0}, {"baro_kpa", "Barometer", "kPa", 0}, {"boost_target_kpa", "Boost target", "kPa", 0},
            {"maf_gs", "Air flow", "g/s", 1}, {"stft_pct", "Fuel trim, short", "%", 1}, {"ltft_pct", "Fuel trim, long", "%", 1}};
    private static final Map<String, Integer> DECIMALS = new LinkedHashMap<>();
    static { for (Object[] f : FIELDS) DECIMALS.put((String) f[0], (Integer) f[3]); }

    /** What people call a value: for messages. */
    private static String label(String f) {
        for (Object[] x : FIELDS) if (x[0].equals(f)) return (String) x[1];
        return f;
    }

    /** One row, checked. */
    public static final class Row {
        String f, type;
        long id;                 // with EXT set for a 29-bit ID: 0x123 as 11 and as 29 bits are different messages
        int at, len, when, is;   // when = -1: every message with this ID
        boolean signed, big;
        double mul, add;

        /** The value in this message; null when the message is too short, or is another page. */
        Double value(byte[] d) {
            if (at + len > d.length || when >= d.length) return null;
            if (when >= 0 && (d[when] & 0xFF) != is) return null;
            long v = 0;
            for (int i = 0; i < len; i++) v = (v << 8) | (d[big ? at + i : at + len - 1 - i] & 0xFF);
            if (signed && (v & (1L << (8 * len - 1))) != 0) v -= 1L << (8 * len);
            return v * mul + add;
        }
    }

    public static final long EXT = 1L << 32;

    private static Map<String, Object> r(String f, String id, int at, String type, double mul, double add) {
        return Json.obj("f", f, "id", id, "at", at, "type", type, "mul", mul, "add", add);
    }

    /** A ready-made list: what to call it, the bus speed (kbit/s), and what to know about it. */
    public static final class Preset {
        public final String title, note;
        public final int kbit;
        public final List<Map<String, Object>> rows;
        @SafeVarargs Preset(String title, int kbit, String note, Map<String, Object>... rows) {
            this.title = title; this.kbit = kbit; this.note = note; this.rows = Arrays.asList(rows);
        }
    }

    private static final double PSI = 0.1450377;      // psi in a kPa
    private static final double F = 5 / 9.0;          // MegaSquirt sends Fahrenheit
    public static final Map<String, Preset> PRESETS = new LinkedHashMap<>();
    static {
        // maxxecu.com/webhelp/can-default_maxxecu_protocol.html (1.3). It has oil and fuel pressure too, but doesn't say
        // whether they include the air's own pressure: left out, as a wrong oil pressure is worse than none.
        PRESETS.put("maxxecu", new Preset("MaxxECU (its default CAN output)", 500,
                "In the MaxxECU software, set the CAN protocol to MaxxECU Default 1.3. Oil and fuel pressure aren't in this list: MaxxECU doesn't say whether they're gauge or absolute.",
                r("rpm", "520", 0, "s16le", 1, 0), r("tps_pct", "520", 2, "s16le", 0.1, 0), r("map_kpa", "520", 4, "s16le", 0.1, 0),
                r("afr", "520", 6, "s16le", 0.0147, 0), r("advance_deg", "521", 4, "s16le", 0.1, 0), r("pw1_ms", "522", 0, "u16le", 0.001, 0),
                r("inj_duty_pct", "522", 2, "s16le", 0.1, 0), r("obd_kmh", "522", 6, "s16le", 0.1, 0), r("stft_pct", "524", 2, "s16le", 0.1, 0),
                r("battery_v", "530", 0, "s16le", 0.01, 0), r("baro_kpa", "530", 2, "s16le", 0.1, 0), r("iat_c", "530", 4, "s16le", 0.1, 0),
                r("clt_c", "530", 6, "s16le", 0.1, 0), r("gear", "536", 0, "s16le", 1, 0), r("oil_c", "536", 6, "s16le", 0.1, 0)));
        // Haltech's support pages (1 Mbit/s, largest byte first, pressures absolute), with the positions from rusEFI's
        // open-source copy of the format (can_dash_haltech.cpp). Temperatures are in kelvin.
        PRESETS.put("haltech", new Preset("Haltech (Elite, Nexus: CAN broadcast V2)", 1000,
                "The Haltech sends this by itself on its own CAN connector, for its dashes.",
                r("rpm", "360", 0, "u16be", 1, 0), r("map_kpa", "360", 2, "u16be", 0.1, 0), r("tps_pct", "360", 4, "u16be", 0.1, 0),
                r("fuel_pressure", "361", 0, "u16be", 0.1 * PSI, -101.3 * PSI), r("oil_pressure", "361", 2, "u16be", 0.1 * PSI, -101.3 * PSI),
                r("inj_duty_pct", "362", 0, "u16be", 0.1, 0), r("advance_deg", "362", 4, "s16be", 0.1, 0), r("afr", "368", 0, "u16be", 0.0147, 0),
                r("obd_kmh", "370", 0, "u16be", 0.1, 0), r("battery_v", "372", 0, "u16be", 0.1, 0), r("baro_kpa", "372", 6, "u16be", 0.1, 0),
                r("clt_c", "3E0", 0, "u16be", 0.1, -273.15), r("iat_c", "3E0", 2, "u16be", 0.1, -273.15),
                r("fuel_temp_c", "3E0", 4, "u16be", 0.1, -273.15), r("oil_c", "3E0", 6, "u16be", 0.1, -273.15)));
        // msextra.com, Megasquirt_CAN_Broadcast.pdf, section 1 (IDs 1512 to 1516)
        PRESETS.put("megasquirt", new Preset("MegaSquirt (MS2, MS3, MicroSquirt: simplified dash)", 500,
                "In TunerStudio, turn on CAN realtime data broadcasting, simplified, with base identifier 1512. Not every MegaSquirt sends car speed.",
                r("map_kpa", "5E8", 0, "s16be", 0.1, 0), r("rpm", "5E8", 2, "u16be", 1, 0), r("clt_c", "5E8", 4, "s16be", 0.1 * F, -32 * F),
                r("tps_pct", "5E8", 6, "s16be", 0.1, 0), r("pw1_ms", "5E9", 0, "u16be", 0.001, 0), r("iat_c", "5E9", 4, "s16be", 0.1 * F, -32 * F),
                r("advance_deg", "5E9", 6, "s16be", 0.1, 0), r("afr_target", "5EA", 0, "u8", 0.1, 0), r("afr", "5EA", 1, "u8", 0.1, 0),
                r("battery_v", "5EB", 0, "s16be", 0.1, 0), r("obd_kmh", "5EC", 0, "u16be", 0.36, 0)));
    }

    private final Map<Long, List<Row>> byId = new LinkedHashMap<>();
    final Set<String> fields = new HashSet<>();

    CanMap(List<Map<String, Object>> rows) {
        for (Map<String, Object> m : rows) {
            Row r = row(m);
            byId.computeIfAbsent(r.id, k -> new ArrayList<>()).add(r);
            fields.add(r.f);
        }
    }

    public static CanMap of(Config c) {
        return new CanMap(rows(c));
    }

    static List<Map<String, Object>> rows(Config c) {
        Preset p = PRESETS.get(c.canEcu);
        return p == null ? c.canMap : p.rows;
    }

    /** The bus speed in kbit/s: the one set, or the ready-made list's own. */
    public static int kbit(Config c) {
        Preset p = PRESETS.get(c.canEcu);
        return c.canKbit > 0 ? c.canKbit : p == null ? 500 : p.kbit;
    }

    /** The rows for a message; null when nothing is wanted from it. */
    List<Row> of(long id) { return byId.get(id); }
    public Map<Long, List<Row>> all() { return byId; }

    /** Reads the values wanted from one message into out. True when there were any. */
    public boolean read(long id, byte[] data, Map<String, Object> out) {
        List<Row> rows = byId.get(id);
        if (rows == null) return false;
        boolean any = false;
        for (Row r : rows) {
            Double v = r.value(data);
            if (v == null) continue;
            // a sensor that isn't fitted reads as nothing: -273 °C from a Haltech, or a negative gear
            boolean none = r.f.endsWith("_c") && (v < -60 || v > 1500) || r.f.equals("gear") && v < 0;
            out.put(r.f, none ? null : round(v, DECIMALS.get(r.f)));
            any = true;
        }
        return any;
    }

    static Object round(double v, int dp) {
        if (dp == 0) return (int) Math.round(v);
        double k = dp == 1 ? 10 : 100;
        return Math.round(v * k) / k;
    }

    private static double number(Map<String, Object> m, String k, double otherwise) {
        Object v = m.get(k);
        if (v == null || v.toString().trim().isEmpty()) return otherwise;
        double d;
        try { d = v instanceof Number ? ((Number) v).doubleValue() : Double.parseDouble(v.toString().trim()); }
        catch (NumberFormatException e) { throw new IllegalArgumentException(k + " isn't a number"); }
        if (Double.isNaN(d) || Math.abs(d) > 1e9) throw new IllegalArgumentException(k + " isn't a sensible number");
        return d;
    }

    private static int whole(Map<String, Object> m, String k, int otherwise, int hi, String what) {
        double d = number(m, k, otherwise);
        if (d != Math.rint(d) || d < Math.min(0, otherwise) || d > hi) throw new IllegalArgumentException(what + " must be 0 to " + hi);
        return (int) d;
    }

    /** One row, checked. IllegalArgumentException, in words for the settings page, when it can't be right. */
    static Row row(Map<String, Object> m) {
        Row r = new Row();
        r.f = String.valueOf(m.get("f"));
        if (!DECIMALS.containsKey(r.f)) throw new IllegalArgumentException("no such value: " + r.f);
        String id = String.valueOf(m.get("id")).trim().toUpperCase(Locale.ROOT).replaceFirst("^0X", "");
        if (!id.matches("[0-9A-F]{1,8}")) throw new IllegalArgumentException(label(r.f) + ": the message ID must be in hex, such as 360");
        // three digits or fewer: an ordinary (11-bit) ID; more: a long (29-bit) one, as adapters and ECU makers write them
        long n = Long.parseLong(id, 16);
        if (id.length() <= 3 ? n > 0x7FF : n > 0x1FFFFFFFL) throw new IllegalArgumentException(label(r.f) + ": message ID " + id + " is too big");
        r.id = id.length() <= 3 ? n : n | EXT;
        r.type = String.valueOf(m.get("type"));
        if (!TYPES.contains(r.type)) throw new IllegalArgumentException(label(r.f) + ": the number type must be one of " + String.join(", ", TYPES));
        r.signed = r.type.charAt(0) == 's';
        r.big = r.type.endsWith("be");
        r.len = r.type.contains("32") ? 4 : r.type.contains("16") ? 2 : 1;
        r.at = whole(m, "at", 0, 7, label(r.f) + ": the first byte");
        if (r.at + r.len > 8) throw new IllegalArgumentException(label(r.f) + ": a message has 8 bytes (0 to 7), so this number runs off the end");
        r.mul = number(m, "mul", 1);
        if (r.mul == 0) throw new IllegalArgumentException(label(r.f) + ": multiplying by 0 always gives the same answer");
        r.add = number(m, "add", 0);
        r.when = whole(m, "when", -1, 7, label(r.f) + ": the page byte");
        r.is = whole(m, "is", 0, 255, label(r.f) + ": the page number");
        return r;
    }

    /** A list from the settings page or file, checked and tidied. */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> parse(Object v) {
        Object o = v instanceof String ? (((String) v).trim().isEmpty() ? new ArrayList<>() : Json.parse((String) v)) : v;
        if (o == null) return new ArrayList<>();
        if (!(o instanceof List)) throw new IllegalArgumentException("must be a list");
        List<Object> in = (List<Object>) o;
        if (in.size() > MAX_ROWS) throw new IllegalArgumentException("at most " + MAX_ROWS + " rows");
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object x : in) {
            if (!(x instanceof Map)) throw new IllegalArgumentException("each row must be an object");
            Row r = row((Map<String, Object>) x);
            if (!seen.add(r.f)) throw new IllegalArgumentException(label(r.f) + " is in the list twice");
            Map<String, Object> m = r(r.f, id(r.id), r.at, r.type, r.mul, r.add);
            if (r.when >= 0) { m.put("when", r.when); m.put("is", r.is); }
            out.add(m);
        }
        if (!out.isEmpty() && !seen.contains("rpm"))
            throw new IllegalArgumentException("the list needs a row for engine rpm: it starts and ends the logs");
        return out;
    }

    /** An ID as people write it: 3 hex digits, or 8 for a long one. */
    static String id(long id) {
        return String.format(Locale.ROOT, (id & EXT) != 0 ? "%08X" : "%03X", id & 0xFFFFFFFFL);
    }

    /** For the settings page: the ready-made lists, what a row can fill in, and the number types. */
    static Map<String, Object> describe() {
        Map<String, Object> ps = new LinkedHashMap<>();
        for (Map.Entry<String, Preset> e : PRESETS.entrySet()) {
            Preset p = e.getValue();
            ps.put(e.getKey(), Json.obj("title", p.title, "kbit", p.kbit, "note", p.note, "rows", p.rows));
        }
        List<Object> fs = new ArrayList<>();
        for (Object[] f : FIELDS) fs.add(Json.obj("f", f[0], "label", f[1], "unit", f[2]));
        return Json.obj("ecus", ps, "fields", fs, "types", TYPES, "max_rows", MAX_ROWS);
    }
}
