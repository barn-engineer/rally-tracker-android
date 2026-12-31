package uk.co.rallytracker.dash;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebViewRenderProcess;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import uk.co.rallytracker.dash.core.Files;
import uk.co.rallytracker.dash.core.Json;
import uk.co.rallytracker.dash.net.ApkInstall;

/**
 * RallyDash Controller's own screen: its status page (the setup code the first time, then the address to open on a
 * laptop, the status lights, devices asking to pair and End the run). Everything else is set up from a web page
 * on another device. The work is done by RallyService, which keeps running with the screen off.
 */
public class MainActivity extends Activity {
    private static final int ASK = 1;
    private static final String HOME = "http://127.0.0.1:8080/home";
    private WebView web;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** The screen that's open, if any (main thread only). */
    private static MainActivity open;

    /** 2.25.0: closes the screen when RallyDash is stopped: left open, it could only say it had lost touch. */
    static void close() {
        if (open != null) open.finishAndRemoveTask();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        open = this;
        codeFrom(getIntent());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setBackgroundColor(Color.BLACK);
        if (wasDisplay()) {
            notTheController();
            return;
        }
        buildWeb();
        askThenStart();
    }

    private void buildWeb() {
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        // without one, Android never shows a page's "are you sure?" and answers no for it (2.23.0)
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !"127.0.0.1".equals(r.getUrl().getHost());     // only its own pages
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                // the pages are not up yet (the app is starting): try again shortly
                if (r.isForMainFrame()) handler.postDelayed(() -> { if (v == web) v.loadUrl(HOME); }, 700);
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                // the page runs in a process of its own. Without this, Android closes the whole app with it, tracking and all (2.26.1)
                note(d.didCrash() ? "The screen's page crashed: starting it again" : "The screen's page was closed by Android or had frozen: starting it again");
                if (v == web) {
                    web = null;
                    setContentView(new View(MainActivity.this));
                    if (front) handler.postDelayed(MainActivity.this::again, 1000);      // else when it's next looked at
                }
                v.destroy();
                return true;
            }
        });
        // its own pages (127.0.0.1 only) may ask it to install its own update, which the controller keeps
        web.addJavascriptInterface(new Bridge(), "RallyDashController");
        setContentView(web, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // ------------------------------------------------------------------ 2.26.1: a page that has frozen is started again
    private static final long LOOK_MS = 5000, FROZEN_MS = 20000;
    private boolean front, focus, shown;
    private long answeredAt, lookedAt;

    /** The page again, after it was closed. The work is done by RallyService, which isn't touched. */
    private void again() {
        if (web != null || !shown || !front) return;
        buildWeb();
        answeredAt = SystemClock.elapsedRealtime();
        web.loadUrl(HOME);
    }

    /** Asks the page something every 5 s. Not while a question box is open (it has the focus): the page can't answer then. */
    private final Runnable look = new Runnable() {
        @Override
        public void run() {
            if (!front) return;
            long now = SystemClock.elapsedRealtime();
            // this activity itself was held up: that says nothing about the page
            if (web == null || !focus || now - lookedAt > 2 * LOOK_MS) answeredAt = now;
            lookedAt = now;
            if (web != null && focus) {
                if (now - answeredAt > FROZEN_MS) {
                    answeredAt = now;
                    note("The screen's page didn't answer for " + FROZEN_MS / 1000 + " seconds: closing it");
                    WebViewRenderProcess p = web.getWebViewRenderProcess();
                    if (p != null) p.terminate();          // then onRenderProcessGone
                } else {
                    web.evaluateJavascript("1", x -> answeredAt = SystemClock.elapsedRealtime());
                }
            }
            handler.postDelayed(this, LOOK_MS);
        }
    };

    private static void note(String what) {
        uk.co.rallytracker.dash.core.Engine e = RallyService.engine();
        if (e != null) new Thread(() -> e.health().add(what), "health-note").start();       // not storage on the screen's thread
        else uk.co.rallytracker.dash.core.Log.w(what);
    }

    @Override
    protected void onResume() {
        super.onResume();
        front = true;
        answeredAt = lookedAt = SystemClock.elapsedRealtime();
        handler.removeCallbacks(look);
        handler.postDelayed(look, LOOK_MS);
        again();
    }

    @Override
    protected void onPause() {
        front = false;
        handler.removeCallbacks(look);
        super.onPause();
    }

    /*
     * Before 2.2.0 one RallyDash app was the controller and the displays. This app keeps that app's identity, so on
     * a tablet that was a display it arrives as the controller: say so, rather than start a second controller.
     */
    private boolean wasDisplay() {
        File f = new File(getFilesDir(), "device.json");
        if (!f.isFile()) return false;
        try {
            Map<String, Object> m = Json.parseObject(Files.read(f));
            return "display".equals(Json.str(m, "role", ""));
        } catch (Exception e) {
            return false;
        }
    }

    private void notTheController() {
        TextView t = new TextView(this);
        t.setBackgroundColor(Color.BLACK);
        t.setTextColor(0xFFFFB21A);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        t.setGravity(Gravity.CENTER);
        t.setPadding(48, 48, 48, 48);
        t.setText("This tablet was a RallyDash display.\n\nRallyDash is now separate apps: install RallyDash Dash (the driver's "
                + "tablet) or RallyDash Trip (the co-driver's), then uninstall this one, RallyDash Controller.\n\n"
                + "(Hold here if this really is the controller.)");
        t.setOnLongClickListener(v -> {
            new AlertDialog.Builder(this)
                    .setTitle("Make this the controller?")
                    .setMessage("Only one phone in the car should be the controller: the one connected to the ECU and GPS.")
                    .setPositiveButton("Yes, the controller", (d, w) -> {
                        new File(getFilesDir(), "device.json").delete();
                        recreate();
                    })
                    .setNegativeButton("No", null)
                    .show();
            return true;
        });
        FrameLayout root = new FrameLayout(this);
        root.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
    }

    // ------------------------------------------------------------------ starting
    /** Location (GPS), Nearby devices (Bluetooth, Android 12+) and notifications (Android 13+), then start. */
    private void askThenStart() {
        List<String> want = new ArrayList<>();
        want.add(Manifest.permission.ACCESS_FINE_LOCATION);
        if (Build.VERSION.SDK_INT >= 31) {
            want.add(Manifest.permission.BLUETOOTH_CONNECT);
            want.add(Manifest.permission.BLUETOOTH_SCAN);          // Bluetooth LE OBD-II adapters
        }
        if (Build.VERSION.SDK_INT >= 33) want.add(Manifest.permission.POST_NOTIFICATIONS);
        List<String> missing = new ArrayList<>();
        for (String p : want) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (missing.isEmpty()) {
            startAndShow();
        } else {
            requestPermissions(missing.toArray(new String[0]), ASK);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == ASK) startAndShow();       // whatever was allowed: the settings page says what is missing
    }

    // ------------------------------------------------------------------ the account site's set-up link
    /** A code from rallydash://register?code=..., waiting for the controller's screen to take it (and register with it). */
    private volatile String regCode;

    private void codeFrom(Intent i) {
        Uri u = i == null ? null : i.getData();
        if (u == null || !"rallydash".equals(u.getScheme()) || !"register".equals(u.getHost())) return;
        String c = u.getQueryParameter("code");
        if (c != null && c.matches("[A-Za-z0-9-]{12,14}")) regCode = c.toUpperCase(java.util.Locale.ROOT);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        codeFrom(i);
        if (regCode != null && web != null) web.loadUrl(HOME);     // the page takes the code and registers
    }

    private void startAndShow() {
        RallyService.start(this);
        shown = true;
        handler.postDelayed(() -> { if (web != null) web.loadUrl(HOME); }, RallyService.engine() == null ? 600 : 0);
    }

    /** What the controller's own screen can ask of this activity. */
    final class Bridge {
        /** The code from the set-up link, once (the page registers with it, asking first if this is already a car). */
        @JavascriptInterface
        public String takeCode() {
            String c = regCode;
            regCode = null;
            return c;
        }

        /** A set-up code on the clipboard: the set-up page copies it when its Download button is tapped, so a newly
         *  installed controller can fill it in (2.7.8). Only something shaped like a code is ever returned. */
        @JavascriptInterface
        public String clipCode() {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                android.content.ClipData d = cm == null ? null : cm.getPrimaryClip();
                if (d == null || d.getItemCount() == 0 || d.getItemAt(0).getText() == null) return null;
                String t = d.getItemAt(0).getText().toString().trim().toUpperCase(java.util.Locale.ROOT);
                return t.matches("[A-HJ-NP-Z2-9]{4}-?[A-HJ-NP-Z2-9]{4}-?[A-HJ-NP-Z2-9]{4}") ? t : null;
            } catch (RuntimeException e) {
                return null;      // no clipboard access (not in front, or not allowed): the code is typed in instead
            }
        }

        /** After registering with a code from the clipboard: take it off (it's used up, and best not left lying around). */
        @JavascriptInterface
        public void clearClip() {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null && android.os.Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip();
            } catch (RuntimeException ignored) { }
        }

        /** Installs the controller's own update (RallyDash Controller, kept by the controller): Android asks to confirm. */
        /** 2.17.0: Android's hotspot page (the controller's screen's Turn on the hotspot). */
        @JavascriptInterface
        public void openHotspot() {
            handler.post(() -> {
                try {
                    startActivity(Hotspot.settings(MainActivity.this));
                } catch (RuntimeException e) {
                    uk.co.rallytracker.dash.core.Log.w("hotspot page: " + e.getMessage());
                }
            });
        }

        /** 2.25.0: the screen's Shut down (it has asked "are you sure?"): as the notification's Stop, and this screen closes too. */
        @JavascriptInterface
        public void shutdown() {
            handler.post(() -> {
                uk.co.rallytracker.dash.core.Log.i("shut down from the controller's screen");
                close();             // first: saving the logs can take a few seconds
                RallyService.stop(MainActivity.this);
            });
        }

        @JavascriptInterface
        public void install(String app) {
            handler.post(() -> {
                uk.co.rallytracker.dash.core.Engine e = RallyService.engine();
                File f = e == null || !"controller".equals(app) ? null : e.apps().file("controller");
                if (f == null) { toast("The update isn't on this phone yet"); return; }
                String why;
                try {
                    why = ApkInstall.install(MainActivity.this, ApkInstall.stage(MainActivity.this, f));
                } catch (java.io.IOException x) {
                    why = "Couldn't get the update ready: " + x.getMessage();
                }
                if (why != null) toast(why);
            });
        }
    }

    private void toast(String t) {
        android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show();
    }

    // ------------------------------------------------------------------ the window
    @Override
    public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        focus = has;
        answeredAt = SystemClock.elapsedRealtime();
        if (has) fullScreen();
    }

    @SuppressWarnings("deprecation")
    private void fullScreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    @Override
    protected void onDestroy() {
        if (open == this) open = null;
        handler.removeCallbacksAndMessages(null);
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
