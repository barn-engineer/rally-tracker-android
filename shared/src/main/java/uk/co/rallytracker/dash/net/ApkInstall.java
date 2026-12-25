package uk.co.rallytracker.dash.net;

import android.app.Activity;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Installing a RallyDash app this app has downloaded (from the controller, or the controller's own update): hands
 * the file to Android's installer, which asks the person to confirm (Android always does; an app can't install
 * silently). The file is passed through {@link Provider}, declared in the app's manifest with the authority
 * "&lt;package&gt;.apks", which serves only the .apk files in this app's cache/apks folder.
 *
 * The first time, Android may want this app allowed to install apps (Settings › Install unknown apps): that page
 * opens, and the person taps Install again after allowing it.
 */
public final class ApkInstall {
    private ApkInstall() {}

    /** Where downloaded apps are kept until installed. */
    public static File dir(Activity a) {
        File d = new File(a.getCacheDir(), "apks");
        d.mkdirs();
        return d;
    }

    /** Opens Android's installer for the file (in dir()). Returns null, or why it couldn't. */
    @SuppressWarnings("deprecation")
    public static String install(Activity a, File apk) {
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            try {
                a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName())));
            } catch (RuntimeException ignored) {
                // no such page on this phone: the installer says so itself below
            }
            return "Allow RallyDash to install apps (the page that just opened), then tap Install again.";
        }
        Uri u = Uri.parse("content://" + a.getPackageName() + ".apks/" + Uri.encode(apk.getName()));
        Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(u, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            a.startActivity(i);
            return null;
        } catch (RuntimeException e) {
            return "Android's installer didn't open: " + e.getMessage();
        }
    }

    /** Copies a file (the controller's own kept update) into dir(), for install(). */
    public static File stage(Activity a, File from) throws IOException {
        File to = new File(dir(a), from.getName());
        try (java.io.InputStream in = new java.io.FileInputStream(from); java.io.OutputStream o = new java.io.FileOutputStream(to)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
        }
        return to;
    }

    /** Serves cache/apks/*.apk, read only, to the installer. */
    public static final class Provider extends ContentProvider {
        @Override public boolean onCreate() { return true; }

        private File file(Uri u) throws FileNotFoundException {
            String name = u.getLastPathSegment();
            if (name == null || !name.endsWith(".apk") || name.contains("/") || name.contains("..")) throw new FileNotFoundException();
            File f = new File(new File(getContext().getCacheDir(), "apks"), name);
            if (!f.isFile()) throw new FileNotFoundException();
            return f;
        }

        @Override
        public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
            if (!"r".equals(mode)) throw new FileNotFoundException("read only");
            return ParcelFileDescriptor.open(file(u), ParcelFileDescriptor.MODE_READ_ONLY);
        }

        @Override public String getType(Uri u) { return "application/vnd.android.package-archive"; }
        @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        @Override public Uri insert(Uri u, ContentValues v) { return null; }
        @Override public int delete(Uri u, String s, String[] a) { return 0; }
        @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
    }
}
