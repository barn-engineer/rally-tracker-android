package uk.co.rallytracker.dash.display;

import android.app.admin.DeviceAdminReceiver;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;

/**
 * What makes the app able to be the tablet's device owner (for kiosk mode, see {@link Kiosk}). It asks for no
 * policies of its own: being the device owner is what kiosk mode needs.
 */
public class KioskAdmin extends DeviceAdminReceiver {

    /** The result of a silent update ({@link Kiosk#installSilently}). */
    public static class Installed extends BroadcastReceiver {
        @SuppressWarnings("deprecation")
        @Override
        public void onReceive(Context c, Intent i) {
            int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                // Android wants it confirmed after all (not the device owner any more?): show its screen
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else if (st != PackageInstaller.STATUS_SUCCESS) {
                Log.w("RallyDash", "update not installed: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            }
        }
    }

    /** After an update of this app: straight back to the screen, in either kind of kiosk mode. */
    public static class Updated extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) return;
            DisplayActivity.Prefs p = DisplayActivity.Prefs.load(c);
            if (!p.kiosk && !p.simple) return;
            Intent go = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
            if (go != null) c.startActivity(go.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }
}
