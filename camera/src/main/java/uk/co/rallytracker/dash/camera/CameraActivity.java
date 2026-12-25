package uk.co.rallytracker.dash.camera;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.widget.Toast;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.ArrayList;
import java.util.List;

import java.io.File;

import uk.co.rallytracker.dash.core.CamEngine;
import uk.co.rallytracker.dash.net.ApkInstall;

/**
 * RallyDash Camera's screen: the camera's control page (served by CameraService on this phone, port 8100),
 * full screen. Asks for the camera and notifications, then starts the service, which keeps running with the
 * screen off and starts again when the phone starts.
 */
public final class CameraActivity extends Activity {
    static final int ASK = 44, ASK_LOCATION = 45;
    static final String URL = "http://127.0.0.1:" + CamEngine.PORT + "/";
    /** 2.12.0: opened from the update notification: fetch the update from the controller and install it. */
    static final String ACTION_INSTALL = "uk.co.rallytracker.dash.CAMERA_INSTALL_UPDATE";

    /** This screen while it's showing (Android's installer opens only from it). */
    private static volatile CameraActivity shown;
    private volatile boolean fetching;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebView web;
    private int tries;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web = new WebView(this);
        web.setBackgroundColor(0xFF000000);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                // the service is still starting: try again shortly (for up to a minute)
                if (r.isForMainFrame() && tries++ < 60) handler.postDelayed(() -> web.loadUrl(URL), 1000);
            }
        });
        setContentView(web);
        askThenStart();
        if (ACTION_INSTALL.equals(getIntent().getAction())) handler.postDelayed(this::installUpdate, 1500);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (ACTION_INSTALL.equals(i.getAction())) installUpdate();
    }

    @Override
    protected void onResume() {
        super.onResume();
        shown = this;
    }

    @Override
    protected void onPause() {
        if (shown == this) shown = null;
        super.onPause();
    }

    /** The control page's Install: true when this screen is showing and has started it. */
    static boolean installNow() {
        CameraActivity a = shown;
        if (a == null) return false;
        a.handler.post(a::installUpdate);
        return true;
    }

    /**
     * 2.18.0: Android names the Wi-Fi only to apps allowed Location: asked for when someone chooses the Wi-Fi to upload on,
     * not before. False when this screen isn't showing (Android asks only from a screen).
     */
    static boolean askLocation() {
        CameraActivity a = shown;
        if (a == null) return false;
        a.handler.post(() -> a.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION}, ASK_LOCATION));
        return true;
    }

    /** Fetches the newer RallyDash Camera from the controller, then Android's installer (which asks to confirm). */
    private void installUpdate() {
        CamEngine e = CameraService.engine();
        if (e == null || e.update() == null) { toast("No update on the controller"); return; }
        if (fetching) return;
        fetching = true;
        toast("Fetching RallyDash Camera " + e.update().get("version") + " from the controller…");
        new Thread(() -> {
            String why = null;
            File f = null;
            try {
                f = e.downloadUpdate(ApkInstall.dir(this));
            } catch (Exception x) {
                why = "Couldn't fetch the update: " + x.getMessage();
            }
            String w = why;
            File got = f;
            handler.post(() -> {
                fetching = false;
                String r = w != null ? w : ApkInstall.install(this, got);
                if (r != null) toast(r);
            });
        }, "camera-update").start();
    }

    private void toast(String m) {
        Toast.makeText(this, m, Toast.LENGTH_LONG).show();
    }

    private void askThenStart() {
        List<String> missing = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) missing.add(Manifest.permission.CAMERA);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (missing.isEmpty()) start();
        else requestPermissions(missing.toArray(new String[0]), ASK);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == ASK) start();       // whatever was allowed: a USB webcam needs neither
        // the service takes the new permission up, so it can still read the name with the screen off
        else if (code == ASK_LOCATION) CameraService.start(this);
    }

    private void start() {
        boolean was = CameraService.isRunning();
        CameraService.start(this);
        tries = 0;
        handler.postDelayed(() -> web.loadUrl(URL), was ? 0 : 800);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        web.destroy();
        super.onDestroy();
    }
}
