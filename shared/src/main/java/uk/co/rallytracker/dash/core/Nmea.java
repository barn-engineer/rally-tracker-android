package uk.co.rallytracker.dash.core;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * Turns NMEA sentences from an external receiver into fixes (as pitrack's Nmea). One fix per RMC sentence (once per
 * GPS epoch), with the satellite count, HDOP and height above sea level from the latest GGA. Any talker (GP, GN, GL,
 * GA, BD).
 */
public final class Nmea {
    public static final double KNOT_MS = 1852.0 / 3600.0;
    public Integer sats, quality;
    public Double hdop, alt;
    public String status = "no_data";          // no_data, no_fix, fix
    public long sentences, bad;
    private final Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));

    /** True when the checksum (the XOR of everything between $ and *) matches. */
    public static boolean ok(String line) {
        int star = line.indexOf('*');
        if (!line.startsWith("$") || star < 0 || star + 3 > line.length()) return false;
        int want;
        try {
            want = Integer.parseInt(line.substring(star + 1, star + 3), 16);
        } catch (NumberFormatException e) {
            return false;
        }
        int x = 0;
        for (int i = 1; i < star; i++) x ^= line.charAt(i);
        return x == want;
    }

    /** ddmm.mmmm (or dddmm.mmmm) plus N/S/E/W to signed degrees; null when empty or bad. */
    static Double coord(String v, String hemi) {
        if (v.isEmpty() || hemi.isEmpty()) return null;
        try {
            int dot = v.indexOf('.') >= 0 ? v.indexOf('.') : v.length();
            double d = Double.parseDouble(v.substring(0, dot - 2)) + Double.parseDouble(v.substring(dot - 2)) / 60.0;
            return hemi.equals("S") || hemi.equals("W") ? -d : d;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** One line; a Fix when it completes one. */
    public synchronized Fix feed(String line) {
        line = line.trim();
        if (!line.startsWith("$")) return null;
        if (!ok(line)) {
            bad++;
            return null;
        }
        sentences++;
        if (status.equals("no_data")) status = "no_fix";
        String[] f = line.substring(1, line.indexOf('*')).split(",", -1);
        String kind = f[0].length() == 5 ? f[0].substring(2) : f[0];
        if (kind.equals("GGA") && f.length > 8) {
            try {
                quality = f[6].isEmpty() ? 0 : Integer.parseInt(f[6]);
                sats = f[7].isEmpty() ? null : Integer.valueOf(f[7]);
                hdop = f[8].isEmpty() ? null : Double.valueOf(f[8]);
                alt = f.length > 10 && !f[9].isEmpty() && (f[10].equals("M") || f[10].isEmpty()) ? Double.valueOf(f[9]) : null;
            } catch (NumberFormatException ignored) {
            }
            return null;
        }
        if (!kind.equals("RMC") || f.length < 10) return null;
        if (!f[2].equals("A")) {
            status = "no_fix";
            return null;
        }
        Double lat = coord(f[3], f[4]), lon = coord(f[5], f[6]);
        long ms;
        double knots;
        Double course;
        try {
            int hh = Integer.parseInt(f[1].substring(0, 2)), mm = Integer.parseInt(f[1].substring(2, 4));
            double ss = Double.parseDouble(f[1].substring(4));
            int dd = Integer.parseInt(f[9].substring(0, 2)), mo = Integer.parseInt(f[9].substring(2, 4));
            int yy = Integer.parseInt(f[9].substring(4, 6));
            cal.clear();
            cal.set(2000 + yy, mo - 1, dd, hh, mm, (int) ss);
            ms = cal.getTimeInMillis() + Math.round((ss - Math.floor(ss)) * 1000);
            knots = f[7].isEmpty() ? 0 : Double.parseDouble(f[7]);
            course = f[8].isEmpty() ? null : Double.valueOf(f[8]);
        } catch (RuntimeException e) {
            bad++;
            return null;
        }
        if (lat == null || lon == null) {
            status = "no_fix";
            return null;
        }
        status = "fix";
        return new Fix(ms, lat, lon, knots * KNOT_MS, course, alt, sats, hdop);
    }
}
