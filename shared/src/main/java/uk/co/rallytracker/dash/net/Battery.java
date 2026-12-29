package uk.co.rallytracker.dash.net;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import java.util.Map;

import uk.co.rallytracker.dash.core.Json;

/** 2.21.0: this device's own battery, for the dashboard and the trip meter. */
public final class Battery {
    private Battery() {}

    /** {pct, charging} (charging: plugged in), or null when Android doesn't say. */
    public static Map<String, Object> read(Context c) {
        try {
            // Android keeps the last battery message: asking with no receiver just reads it
            Intent b = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b == null) return null;
            int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (level < 0 || scale <= 0) return null;
            return Json.obj("pct", Math.round(100f * level / scale), "charging", b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** As the tablets send it with their requests (Pairing.BATTERY_HEADER): "83", or "83+" while charging; or null. */
    public static String header(Context c) {
        Map<String, Object> b = read(c);
        return b == null ? null : b.get("pct") + (Boolean.TRUE.equals(b.get("charging")) ? "+" : "");
    }
}
