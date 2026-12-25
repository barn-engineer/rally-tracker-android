package uk.co.rallytracker.dash;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.OnNmeaMessageListener;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import uk.co.rallytracker.dash.core.Engine;
import uk.co.rallytracker.dash.core.Fix;
import uk.co.rallytracker.dash.core.Log;

/**
 * The tablet's own GPS. Each fix has the receiver's (Doppler) speed, which the trip meter needs. Height above sea
 * level, HDOP and satellites used come from the receiver's NMEA sentences ($GPGGA / $GNGGA), as the USB GPS gave.
 */
@SuppressLint("MissingPermission")
final class GpsSource implements LocationListener {
    private final Context ctx;
    private final Engine engine;
    private final LocationManager lm;
    private HandlerThread thread;
    private Handler handler;
    private volatile Double mslAlt, hdop;
    private volatile Integer satsUsed;
    private volatile long ggaAt;
    private volatile int seen, used;
    private volatile long lastFixAt;
    private Runnable watchdog;

    GpsSource(Context ctx, Engine engine) {
        this.ctx = ctx;
        this.engine = engine;
        this.lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
    }

    private final OnNmeaMessageListener nmea = (msg, ts) -> {
        // $GNGGA,hhmmss.ss,lat,N,lon,E,quality,sats,hdop,alt,M,...
        if (msg.length() < 7 || !msg.startsWith("GGA", 3)) return;
        String[] f = msg.split(",", -1);
        if (f.length < 10) return;
        try {
            if (!f[6].isEmpty() && Integer.parseInt(f[6]) > 0) {
                satsUsed = f[7].isEmpty() ? null : Integer.parseInt(f[7]);
                hdop = f[8].isEmpty() ? null : Double.parseDouble(f[8]);
                mslAlt = f[9].isEmpty() ? null : Double.parseDouble(f[9]);
                ggaAt = SystemClock.elapsedRealtime();
            }
        } catch (NumberFormatException ignored) {
        }
    };

    private final GnssStatus.Callback status = new GnssStatus.Callback() {
        @Override
        public void onSatelliteStatusChanged(GnssStatus s) {
            int u = 0;
            for (int i = 0; i < s.getSatelliteCount(); i++) if (s.usedInFix(i)) u++;
            seen = s.getSatelliteCount();
            used = u;
        }
    };

    void start() {
        if (lm == null) {
            engine.onGps("off", null, "This tablet has no GPS");
            return;
        }
        thread = new HandlerThread("gps");
        thread.start();
        handler = new Handler(thread.getLooper());
        try {
            if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                engine.onGps("off", null, "Location is switched off on the tablet");
            } else {
                engine.onGps("no_fix", null, "Waiting for a GPS fix");
            }
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0f, this, thread.getLooper());
            lm.addNmeaListener(nmea, handler);
            lm.registerGnssStatusCallback(status, handler);
        } catch (SecurityException e) {
            engine.onGps("no_permission", null, "Location not allowed: open RallyDash and allow location");
            return;
        }
        watchdog = new Runnable() {
            @Override
            public void run() {
                long age = SystemClock.elapsedRealtime() - lastFixAt;
                if (lastFixAt == 0 || age > 3000) {
                    boolean on = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
                    if (!on) engine.onGps("off", null, "Location is switched off on the tablet");
                    else engine.onGps("no_fix", seen, "Searching: " + used + " of " + seen + " satellites in use");
                }
                handler.postDelayed(this, 1000);
            }
        };
        handler.postDelayed(watchdog, 1000);
        Log.i("GPS started");
    }

    void stop() {
        try {
            lm.removeUpdates(this);
            lm.removeNmeaListener(nmea);
            lm.unregisterGnssStatusCallback(status);
        } catch (RuntimeException ignored) {
        }
        if (thread != null) thread.quitSafely();
    }

    @Override
    public void onLocationChanged(Location l) {
        lastFixAt = SystemClock.elapsedRealtime();
        boolean ggaFresh = lastFixAt - ggaAt < 2000;
        Double alt = ggaFresh && mslAlt != null ? mslAlt
                : (l.hasAltitude() ? l.getAltitude() : null);      // above the ellipsoid: about 47 m more in the UK
        Integer sats = ggaFresh && satsUsed != null ? satsUsed : (used > 0 ? used : null);
        Double hd = ggaFresh ? hdop : null;
        if (hd == null && l.hasAccuracy()) hd = Math.round(l.getAccuracy() / 5.0 * 10) / 10.0;   // rough stand-in
        engine.onFix(new Fix(l.getTime(), l.getLatitude(), l.getLongitude(), l.hasSpeed() ? l.getSpeed() : 0.0,
                l.hasBearing() ? (double) l.getBearing() : null, alt, sats, hd));
    }

    @Override public void onProviderEnabled(String p) { engine.onGps("no_fix", null, "Waiting for a GPS fix"); }
    @Override public void onProviderDisabled(String p) { engine.onGps("off", null, "Location is switched off on the tablet"); }
    @Override public void onStatusChanged(String p, int s, Bundle b) { }
}
