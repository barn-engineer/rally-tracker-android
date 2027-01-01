package uk.co.rallytracker.dash.display;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.app.admin.SystemUpdatePolicy;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Kiosk mode for a Dash or Trip tablet (2.15.0): the app is the tablet's home screen, starts when it's switched on,
 * and can't be left by accident (Android's lock task mode: no status bar, home or recent-apps buttons; the power
 * menu still works). The screen stays on while charging, Android's own updates wait, and this app's updates from
 * the controller install without asking.
 *
 * All of that needs the app to be the tablet's "device owner", set once with adb on a freshly reset tablet that
 * has no accounts on it (see {@link #adbCommand}). Without it, the menu explains how and nothing else changes.
 * The way out is the menu (hold the cover or the page) › Kiosk mode, with the kiosk PIN set when it was turned on.
 */
final class Kiosk {
    private Kiosk() {}

    /** The alias that makes the app a home screen: off unless kiosk mode is on, so it's never offered otherwise. */
    static final String HOME_ALIAS = "uk.co.rallytracker.dash.display.KioskHome";

    // Android's installers, allowed in lock task mode in case an update still asks (it shouldn't, as device owner)
    private static final String[] INSTALLERS = {"com.android.packageinstaller", "com.google.android.packageinstaller"};

    static ComponentName admin(Context c) {
        return new ComponentName(c, KioskAdmin.class);
    }

    private static DevicePolicyManager dpm(Context c) {
        return (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
    }

    /** Whether this app is the tablet's device owner (so kiosk mode can be used). */
    static boolean owner(Context c) {
        DevicePolicyManager d = dpm(c);
        return d != null && d.isDeviceOwnerApp(c.getPackageName());
    }

    /** What to run on a computer, once, to make this app the device owner. */
    static String adbCommand(Context c) {
        return "adb shell dpm set-device-owner " + c.getPackageName() + "/" + KioskAdmin.class.getName();
    }

    /** Puts kiosk mode's settings in place (on) or takes them away (off). Only as the device owner. */
    static void apply(Context c, boolean on) {
        DevicePolicyManager d = dpm(c);
        ComponentName ad = admin(c);
        String pkg = c.getPackageName();
        ComponentName home = new ComponentName(pkg, HOME_ALIAS);
        homeAlias(c, on);
        if (on) {
            String[] allowed = new String[1 + INSTALLERS.length];
            allowed[0] = pkg;
            System.arraycopy(INSTALLERS, 0, allowed, 1, INSTALLERS.length);
            d.setLockTaskPackages(ad, allowed);
            // the power menu stays, so the tablet can still be switched off; nothing else of Android's
            if (Build.VERSION.SDK_INT >= 28) d.setLockTaskFeatures(ad, DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS);
            IntentFilter f = new IntentFilter(Intent.ACTION_MAIN);
            f.addCategory(Intent.CATEGORY_HOME);
            f.addCategory(Intent.CATEGORY_DEFAULT);
            d.addPersistentPreferredActivity(ad, f, home);
            if (Build.VERSION.SDK_INT >= 23) {
                d.setKeyguardDisabled(ad, true);       // no lock screen
                d.setStatusBarDisabled(ad, true);
                // Android's own updates wait (up to 30 days at a time) rather than restarting the tablet mid-event
                d.setSystemUpdatePolicy(ad, SystemUpdatePolicy.createPostponeInstallPolicy());
            }
            d.setGlobalSetting(ad, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, String.valueOf(
                    BatteryManager.BATTERY_PLUGGED_AC | BatteryManager.BATTERY_PLUGGED_USB | BatteryManager.BATTERY_PLUGGED_WIRELESS));
        } else {
            d.clearPackagePersistentPreferredActivities(ad, pkg);
            d.setLockTaskPackages(ad, new String[0]);
            if (Build.VERSION.SDK_INT >= 23) {
                d.setKeyguardDisabled(ad, false);
                d.setStatusBarDisabled(ad, false);
                d.setSystemUpdatePolicy(ad, null);
            }
            d.setGlobalSetting(ad, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, "0");
        }
    }

    /** Gives the app permissions without Android asking (the device owner may). What Android won't give stays missing. */
    static void allow(Context c, String[] permissions) {
        for (String p : permissions) {
            try {
                dpm(c).setPermissionGrantState(admin(c), c.getPackageName(), p, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED);
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Lets the app be a home screen (kiosk mode) or not. Any app may do this to its own parts. */
    static void homeAlias(Context c, boolean on) {
        c.getPackageManager().setComponentEnabledSetting(new ComponentName(c.getPackageName(), HOME_ALIAS),
                on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
    }

    /**
     * What asks Android to make the app the home screen (simple kiosk mode, 2.16.0): its own question on Android 10
     * and later, the Home app settings before. Null when it's the home screen already.
     */
    static Intent askHome(Activity a) {
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager rm = a.getSystemService(RoleManager.class);
            if (rm == null || !rm.isRoleAvailable(RoleManager.ROLE_HOME) || rm.isRoleHeld(RoleManager.ROLE_HOME)) return null;
            return rm.createRequestRoleIntent(RoleManager.ROLE_HOME);
        }
        return new Intent(Settings.ACTION_HOME_SETTINGS);
    }

    /**
     * Locks the screen to the app, if it isn't already: with no questions as the device owner (kiosk mode), else
     * Android's screen pinning, which asks first (simple kiosk mode).
     */
    static void lock(Activity a) {
        try {
            ActivityManager am = (ActivityManager) a.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null && am.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE) return;
            a.startLockTask();
        } catch (RuntimeException ignored) {      // not allowed (yet): the next time the app comes back
        }
    }

    static void unlock(Activity a) {
        try {
            a.stopLockTask();
        } catch (RuntimeException ignored) {
        }
    }

    /** Kiosk mode off, and the app no longer the device owner: the tablet is an ordinary tablet again. */
    @SuppressWarnings("deprecation")
    static void remove(Activity a) {
        unlock(a);
        apply(a, false);
        dpm(a).clearDeviceOwnerApp(a.getPackageName());
    }

    /** The kiosk PIN as it's kept (never the PIN itself). */
    static String hash(String pin) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(("rallydash-kiosk:" + pin).getBytes(StandardCharsets.UTF_8));
            StringBuilder s = new StringBuilder();
            for (byte b : h) s.append(String.format("%02x", b & 0xff));
            return s.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Joins a Wi-Fi network (the controller's), without Android's settings: allowed for the device owner. An empty
     * password means an open network. Returns null, or why it couldn't.
     */
    @SuppressWarnings("deprecation")
    static String joinWifi(Context c, String ssid, String password) {
        WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm == null) return "This tablet has no Wi-Fi";
        if (!wm.isWifiEnabled()) wm.setWifiEnabled(true);
        WifiConfiguration w = new WifiConfiguration();
        w.SSID = "\"" + ssid + "\"";
        if (password.isEmpty()) w.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
        else w.preSharedKey = "\"" + password + "\"";
        int id = wm.addNetwork(w);
        if (id < 0) return "Android wouldn't add that network";
        wm.enableNetwork(id, true);
        wm.reconnect();
        return null;
    }

    /**
     * Installs an update of this app without Android asking (the device owner may). The app restarts into the new
     * version by itself ({@link KioskAdmin.Updated}). Returns null, or why it couldn't start.
     */
    static String installSilently(Context c, File apk) {
        try {
            PackageInstaller pi = c.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            p.setAppPackageName(c.getPackageName());
            int id = pi.createSession(p);
            try (PackageInstaller.Session s = pi.openSession(id)) {
                try (InputStream in = new FileInputStream(apk); OutputStream o = s.openWrite("update.apk", 0, apk.length())) {
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0) o.write(b, 0, n);
                    s.fsync(o);
                }
                Intent done = new Intent(c, KioskAdmin.Installed.class);
                // mutable: Android adds the result to it
                PendingIntent pend = PendingIntent.getBroadcast(c, id, done, PendingIntent.FLAG_UPDATE_CURRENT
                        | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0));
                s.commit(pend.getIntentSender());
            }
            return null;
        } catch (Exception e) {
            return "Couldn't install the update: " + e.getMessage();
        }
    }
}
