package uk.co.rallytracker.dash.core;

/** One GPS fix. From Android's location service (and its NMEA sentences for HDOP and height above sea level). */
public final class Fix {
    public final long utcMs;            // the fix time, UTC
    public final double lat, lon;
    public final double speedMs;        // from the receiver (Doppler), m/s
    public final Double course;         // degrees from north, or null
    public final Double alt;            // metres above mean sea level, or null
    public final Integer sats;          // satellites used, or null
    public final Double hdop;           // or null
    public final double mono;           // Mono time it arrived

    public Fix(long utcMs, double lat, double lon, double speedMs, Double course, Double alt, Integer sats, Double hdop) {
        this.utcMs = utcMs;
        this.lat = lat;
        this.lon = lon;
        this.speedMs = speedMs;
        this.course = course;
        this.alt = alt;
        this.sats = sats;
        this.hdop = hdop;
        this.mono = Mono.now();
    }

    /** With the time it arrived given (tests, replays). */
    public Fix(long utcMs, double lat, double lon, double speedMs, Double course, Double alt, Integer sats, Double hdop, double mono) {
        this.utcMs = utcMs;
        this.lat = lat;
        this.lon = lon;
        this.speedMs = speedMs;
        this.course = course;
        this.alt = alt;
        this.sats = sats;
        this.hdop = hdop;
        this.mono = mono;
    }

    public double speedMph() { return speedMs * 3600 / 1609.344; }
}
