package uk.co.rallytracker.dash.camera;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import uk.co.rallytracker.dash.core.Log;

/**
 * RallyDash Camera starts when the phone starts, so a phone wired to the car's power comes back on its
 * own after the battery switch or a crash, as camstream's systemd service did on the Pi.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(i.getAction()) && !"android.intent.action.LOCKED_BOOT_COMPLETED".equals(i.getAction())) return;
        try {
            CameraService.start(c);
        } catch (RuntimeException e) {
            Log.w("camera: could not start at boot: " + e.getMessage());
        }
    }
}
