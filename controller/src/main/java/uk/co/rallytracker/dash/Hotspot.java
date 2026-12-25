package uk.co.rallytracker.dash;

import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/**
 * 2.17.0: Android's own hotspot page. No app may switch the hotspot on (Android keeps that to its settings), so the
 * controller opens the page where it's one tap. Phones call the page different things: the first that's there.
 */
final class Hotspot {
    private Hotspot() {}

    private static final String[] PAGES = {
            "com.android.settings.Settings$TetherSettingsActivity",
            "com.android.settings.TetherSettings",
            "com.android.settings.Settings$WifiTetherSettingsActivity",
    };

    static Intent settings(Context c) {
        for (String page : PAGES) {
            Intent i = new Intent(Intent.ACTION_MAIN).setClassName("com.android.settings", page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (c.getPackageManager().resolveActivity(i, 0) != null) return i;
        }
        return new Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
