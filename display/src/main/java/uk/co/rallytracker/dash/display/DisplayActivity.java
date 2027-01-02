package uk.co.rallytracker.dash.display;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.net.http.SslCertificate;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.content.Intent;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import uk.co.rallytracker.dash.core.Engine;
import uk.co.rallytracker.dash.core.Files;
import uk.co.rallytracker.dash.core.Json;
import uk.co.rallytracker.dash.core.Tls;
import uk.co.rallytracker.dash.net.ApkInstall;
import uk.co.rallytracker.dash.net.ControllerFinder;

/**
 * RallyDash Dash and RallyDash Trip: the controller's dashboard or trip meter full screen, over the car's Wi-Fi.
 * Which one is the activity's meta-data "page" in each app's manifest ("dash" or "trip").
 *
 * The controller is found by itself (or at the address set in the menu). The first time, the controller's pairing
 * page shows (the admin PIN); its https key is remembered then, and only that key is accepted afterwards. Whenever the
 * controller doesn't answer, a black cover says so instead of leaving frozen numbers on screen.
 */
public class DisplayActivity extends Activity {
    private WebView web;
    private TextView cover;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String page = "dash";
    private String url;
    private Prefs prefs;
    private ControllerFinder finder;
    private String shownBase;          // the page's address, as last loaded
    private volatile String host;      // the controller's address, once found
    private volatile int dashPort = 8080, tripPort = 8090;
    private boolean coverUp = true;
    // remote buttons: the trip meter's address on the controller, and the keys it wants ({press, hold} each)
    private volatile String remoteBase;
    private volatile Map<String, boolean[]> remoteKeys = Collections.emptyMap();
    private volatile boolean remoteLearning;
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private int heldCode = -1;
    private boolean holdFired;
    private Runnable holdRun;
    private boolean resumed;
    private boolean setupAsked;
    private volatile boolean setupDone = true;      // the controller's answer (checkSetup); most are, so until it has answered
    private final java.util.Set<String> updateAsked = new java.util.HashSet<>();   // versions already offered this start
    private volatile boolean fetchingApp;                                // asked once per start whether to set up a new controller
    private ValueCallback<Uri[]> fileWanted;                   // the setup page's "car's file", waiting for Android's picker
    static final int PICK_FILE = 41;
    private final RemotePair remotePair = new RemotePair(this);    // pairing a Bluetooth remote (Trip only, 2.28.0)

    /** What this tablet remembers: the controller's address (empty = find it) and its key. */
    static final class Prefs {
        String controller = "";
        String pin = "";
        String pair = "";      // this tablet's pairing key, kept here too: it goes with the controller's key, not its address
        boolean kiosk;         // kiosk mode on (2.15.0): the device-owner kind
        boolean simple;        // simple kiosk mode on (2.16.0): the home screen, pinned; no device owner needed
        boolean repin;         // unpinned for Android's installer: pin again when the app is back
        String kioskPin = "";  // its PIN, hashed (Kiosk.hash)

        static File file(android.content.Context a) {
            return new File(a.getFilesDir(), "display.json");
        }

        static Prefs load(android.content.Context a) {
            Prefs p = new Prefs();
            try {
                File f = file(a);
                if (f.isFile()) {
                    Map<String, Object> m = Json.parseObject(Files.read(f));
                    p.controller = Json.str(m, "controller", "");
                    p.pin = Json.str(m, "pin", "");
                    p.pair = Json.str(m, "pair", "");
                    p.kiosk = Boolean.TRUE.equals(m.get("kiosk"));
                    p.simple = Boolean.TRUE.equals(m.get("simple_kiosk"));
                    p.repin = Boolean.TRUE.equals(m.get("repin"));
                    p.kioskPin = Json.str(m, "kiosk_pin", "");
                }
            } catch (IOException | RuntimeException ignored) {
            }
            return p;
        }

        void save(android.content.Context a) {
            try {
                Files.writeAtomic(file(a), Json.write(Json.obj("controller", controller, "pin", pin, "pair", pair,
                        "kiosk", kiosk, "kiosk_pin", kioskPin, "simple_kiosk", simple, "repin", repin)));
            } catch (IOException ignored) {
            }
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setBackgroundColor(Color.BLACK);
        page = pageName();
        prefs = Prefs.load(this);
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        // tells the controller this is a RallyDash display app, not a plain browser, when it asks to pair
        s.setUserAgentString(s.getUserAgentString() + " " + agent());
        CookieManager.getInstance().setAcceptCookie(true);      // the pairing is a cookie, kept across restarts
        s.setDomStorageEnabled(true);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.addJavascriptInterface(new Bridge(), "RallyDashApp");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return false;                  // everything stays in the app
            }

            @Override
            public void onPageFinished(WebView v, String u) {
                rememberPair(u);
                // 2.16.0: the pairing page: the controller may be adding tablets, so join without the PIN
                if (u != null && u.startsWith("https://") && "/pair".equals(Uri.parse(u).getPath())) net.execute(DisplayActivity.this::autoJoin);
                if (u != null && (onDashboard(u) || onTrip(u))) {
                    net.execute(DisplayActivity.this::checkSetup);
                    net.execute(DisplayActivity.this::checkUpdate);
                }
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame() && url != null) handler.postDelayed(() -> v.loadUrl(url), 1500);
            }

            /*
             * The controller's https certificate is its own (no authority vouches for it). The first time, its key is
             * remembered; after that only that key is accepted, so something pretending to be the controller is refused.
             */
            @Override
            public void onReceivedSslError(WebView v, SslErrorHandler h, SslError err) {
                String pin = pinOf(err.getCertificate());
                if (pin == null) { h.cancel(); return; }
                if (prefs.pin.isEmpty()) {
                    prefs.pin = pin;
                    prefs.save(DisplayActivity.this);
                    h.proceed();
                } else if (prefs.pin.equals(pin)) {
                    h.proceed();
                } else {
                    h.cancel();
                    keyChanged(pin);
                }
            }
        });
        // the pages' questions (the PIN, "Replace this car's stage list?", "End the run?"…) and the setup's file:
        // without this a WebView answers every confirm "no" and every prompt with nothing, without showing them
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView v, String u, String message, JsResult r) {
                new AlertDialog.Builder(DisplayActivity.this).setMessage(message)
                        .setPositiveButton("OK", (d, w) -> r.confirm()).setOnCancelListener(d -> r.confirm()).show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView v, String u, String message, JsResult r) {
                new AlertDialog.Builder(DisplayActivity.this).setMessage(message)
                        .setPositiveButton("OK", (d, w) -> r.confirm()).setNegativeButton("Cancel", (d, w) -> r.cancel())
                        .setOnCancelListener(d -> r.cancel()).show();
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView v, String u, String message, String def, JsPromptResult r) {
                EditText e = new EditText(DisplayActivity.this);
                if (message != null && message.contains("PIN"))
                    e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
                if (def != null) e.setText(def);
                new AlertDialog.Builder(DisplayActivity.this).setMessage(message).setView(e)
                        .setPositiveButton("OK", (d, w) -> r.confirm(e.getText().toString()))
                        .setNegativeButton("Cancel", (d, w) -> r.cancel()).setOnCancelListener(d -> r.cancel()).show();
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileWanted != null) fileWanted.onReceiveValue(null);
                fileWanted = cb;
                try {
                    startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_FILE);
                } catch (RuntimeException e) {
                    fileWanted = null;
                    cb.onReceiveValue(null);
                    toast("No file picker on this tablet");
                }
                return true;
            }
        });
        // an app from the controller's Apps page (a Download link): fetched here, then Android's installer
        web.setDownloadListener((u, ua, cd, mime, len) -> installFrom(u));
        // the dashboard has no buttons to hit by accident: hold anywhere on it for 2 s or so for the menu.
        // (The trip meter has its own holds: its menu is in its settings, "Controller settings, address…".)
        web.setLongClickable(true);
        web.setOnLongClickListener(v -> {
            String u = web.getUrl();
            if (u == null || !page.equals("dash") || !onDashboard(u)) return false;
            menu();
            return true;
        });
        cover = new TextView(this);
        cover.setBackgroundColor(Color.BLACK);
        cover.setTextColor(AMBER);
        cover.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        cover.setGravity(Gravity.CENTER);
        cover.setPadding(48, 48, 48, 48);
        cover.setOnLongClickListener(v -> {
            menu();
            return true;
        });
        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(cover, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        begin();
    }

    private String pageName() {
        try {
            ActivityInfo ai = getPackageManager().getActivityInfo(getComponentName(), PackageManager.GET_META_DATA);
            if (ai.metaData != null && ai.metaData.getString("page") != null) return ai.metaData.getString("page");
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return "dash";
    }

    private static boolean onDashboard(String u) {
        Uri x = Uri.parse(u);
        String p = x.getPath();
        return p == null || p.isEmpty() || p.equals("/") || p.equals("/dashboard") || p.equals("/dashboard.html");
    }

    private static boolean onTrip(String u) {
        Uri x = Uri.parse(u);
        String p = x.getPath();
        return p == null || p.isEmpty() || p.equals("/") || p.equals("/trip") || p.equals("/trip.html");
    }

    private String home() {
        return page.equals("trip") ? "https://" + host + ":" + tripPort + "/" : "https://" + host + ":" + dashPort + "/";
    }

    // ------------------------------------------------------------------ finding the controller
    private void begin() {
        if (finder != null) {
            finder.stop();
            finder = null;
        }
        shownBase = null;
        showCover("Looking for the controller…\n\n" + WifiStatus.read(this).coverLine() + "\n\n(hold here for the menu)");
        finder = new ControllerFinder(this, prefs.controller, new ControllerFinder.Listener() {
            @Override
            public void reachable(String h, int dash, int trip) {
                handler.post(() -> {
                    host = h;
                    dashPort = dash;
                    tripPort = trip;
                    remoteBase = "https://" + h + ":" + trip;
                    String u = home();
                    if (coverUp || !u.equals(shownBase)) {
                        shownBase = u;
                        url = u;
                        coverUp = false;
                        restorePair(u);
                        web.loadUrl(u);
                        handler.postDelayed(() -> {
                            if (!coverUp) hideCover();
                        }, 400);
                    }
                });
            }

            @Override
            public void unreachable(String message) {
                handler.post(() -> showCover(message + "\n\n" + WifiStatus.read(DisplayActivity.this).coverLine() + "\n\n(hold here for the menu)"));
            }
        });
        finder.start();
    }

    private void showCover(String text) {
        cover.setText(text);
        cover.setVisibility(View.VISIBLE);
        coverUp = true;
    }

    private void hideCover() {
        cover.setVisibility(View.GONE);
        coverUp = false;
    }

    // ------------------------------------------------------------------ the controller's key
    /** The key fingerprint of the certificate the WebView was shown (the same form as the controller's Tls.pin). */
    static String pinOf(SslCertificate sc) {
        if (sc == null) return null;
        try {
            java.security.cert.X509Certificate x;
            if (Build.VERSION.SDK_INT >= 29) {
                x = sc.getX509Certificate();
            } else {
                byte[] der = SslCertificate.saveState(sc).getByteArray("x509-certificate");
                x = der == null ? null : (java.security.cert.X509Certificate) java.security.cert.CertificateFactory.getInstance("X.509")
                        .generateCertificate(new java.io.ByteArrayInputStream(der));
            }
            return x == null ? null : Tls.pinOf(x);
        } catch (Exception e) {
            return null;
        }
    }

    private boolean askingKey;

    /** A different key from the one remembered: a new controller phone, or something pretending to be the controller. */
    private void keyChanged(String pin) {
        if (askingKey) return;
        askingKey = true;
        showCover("The controller's identity has changed.\n\n(hold here for the menu)");
        new AlertDialog.Builder(this)
                .setTitle("The controller's identity has changed")
                .setMessage("This tablet was paired with a controller whose key started " + Tls.shortPin(prefs.pin)
                        + ". The one answering now starts " + Tls.shortPin(pin) + ".\n\nIf the controller phone was replaced or reinstalled, "
                        + "trust the new one (it will ask to pair again). Otherwise, something else on the Wi-Fi may be pretending to be it.")
                .setPositiveButton("Trust the new controller", (d, w) -> {
                    askingKey = false;
                    prefs.pin = pin;
                    prefs.pair = "";                   // a new controller: pair with it afresh
                    prefs.save(this);
                    CookieManager.getInstance().removeAllCookies(null);
                    coverUp = true;
                    begin();
                })
                .setNegativeButton("Not now", (d, w) -> askingKey = false)
                .setCancelable(false)
                .show();
    }

    // ------------------------------------------------------------------ the menu
    interface Picked { void at(int which); }

    static final int AMBER = 0xFFFFB21A, DARK = 0xFF0D0904, RULE = 0xFF3A2909;

    /**
     * A list to pick from, in the dashboard's colours: the item under the finger (or chosen with a keyboard or
     * remote) is shown amber on black, so it is clear which one will be picked.
     */
    void pick(String title, String[] items, Picked on) {
        ListView lv = new ListView(this);
        lv.setDivider(new ColorDrawable(RULE));
        lv.setDividerHeight(2);
        lv.setSelector(new ColorDrawable(Color.TRANSPARENT));
        lv.setBackgroundColor(DARK);
        lv.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            @Override
            public View getView(int pos, View cv, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, cv, parent);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
                t.setPadding(44, 34, 44, 34);
                int[][] states = {{android.R.attr.state_pressed}, {android.R.attr.state_focused},
                        {android.R.attr.state_selected}, {}};
                t.setTextColor(new ColorStateList(states, new int[]{Color.BLACK, Color.BLACK, Color.BLACK, AMBER}));
                StateListDrawable bg = new StateListDrawable();
                for (int i = 0; i < 3; i++) bg.addState(states[i], new ColorDrawable(AMBER));
                bg.addState(states[3], new ColorDrawable(DARK));
                t.setBackground(bg);
                return t;
            }
        });
        AlertDialog d = new AlertDialog.Builder(this).setTitle(title).setView(lv).setNegativeButton("Close", null).create();
        lv.setOnItemClickListener((parent, v, pos, id) -> {
            d.dismiss();
            on.at(pos);
        });
        d.show();
    }

    /** Held on the dashboard or the cover, or from the trip meter's settings. */
    void menu() {
        boolean trip = page.equals("trip");
        Map<String, Runnable> m = new java.util.LinkedHashMap<>();
        // 2.29.1: the setup is for a new car or phone, so it's only at the top until it has been finished
        if (!setupDone) m.put("Set up the controller…", () -> open("/setup"));
        m.put("Settings and status", () -> open("/settings?nosetup=1"));
        m.put("Dashboard design", () -> open("/design"));
        m.put("Apps and updates…", () -> open("/apps"));
        m.put(trip ? "Back to the trip meter" : "Back to the dashboard", () -> { if (host != null) web.loadUrl(home()); });
        m.put("End the run", this::endRunAsk);
        if (trip) m.put("Pair a Bluetooth remote…", remotePair::open);
        m.put("Wi-Fi…", this::wifiPage);
        m.put("The controller's address…", this::askControllerAddress);
        m.put("Forgotten the admin PIN…", this::resetPin);
        m.put("Kiosk mode…", this::kioskMenu);
        if (setupDone) m.put("Set up a new car or restore…", () -> open("/setup"));
        String[] items = m.keySet().toArray(new String[0]);
        pick("RallyDash " + (trip ? "Trip" : "Dash") + " " + Engine.VERSION, items, which -> m.get(items[which]).run());
    }

    /** One of the controller's pages (settings, setup, design) on this tablet. */
    private void open(String path) {
        if (host == null) { toast("The controller hasn't been found yet"); return; }
        hideCover();
        restorePair("https://" + host + ":" + dashPort);
        web.loadUrl("https://" + host + ":" + dashPort + path);
    }

    /**
     * A new controller (paired, but its setup never finished): offer the setup here, once each time the app starts,
     * so no laptop is needed. "Not now" leaves it in the menu (Set up the controller…).
     */
    private void checkSetup() {
        if (host == null) return;
        String base = "https://" + host + ":" + dashPort;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(base + "/api/pair/hello").openConnection();
            paired(c, base);
            c.setConnectTimeout(2000);
            c.setReadTimeout(3000);
            Map<String, Object> m;
            try (InputStream in = c.getInputStream()) {
                m = Json.parseObject(new String(Files.readAll(in), StandardCharsets.UTF_8));
            }
            if (!Boolean.TRUE.equals(m.get("paired"))) return;
            setupDone = !Boolean.FALSE.equals(m.get("setup_done"));      // every time: the menu goes by it
            if (setupDone || setupAsked) return;
        } catch (Exception e) {
            return;
        }
        handler.post(() -> {
            if (setupAsked) return;
            setupAsked = true;
            new AlertDialog.Builder(this)
                    .setTitle("Set up this controller?")
                    .setMessage("The controller hasn't been set up yet: the car's registration code, engine data, GPS, the dashboard "
                            + "and options. It can all be done from this tablet.\n\nLater: the menu › Set up the controller.")
                    .setPositiveButton("Set it up", (d, w) -> open("/setup"))
                    .setNegativeButton("Not now", null)
                    .show();
        });
    }

    /** This app's own name on the controller's Apps page: "dash" or "trip". */
    private String myApp() { return page.equals("trip") ? "trip" : "dash"; }

    /**
     * A newer version of this app on the controller (it fetches them from RallyDash): offer it, once per version
     * each time the app starts. "Not now" leaves it in the menu (Apps and updates).
     */
    @SuppressWarnings("unchecked")
    private void checkUpdate() {
        if (host == null) return;
        String base = "https://" + host + ":" + dashPort;
        Map<String, Object> mine = null;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(base + "/api/apps").openConnection();
            paired(c, base);
            c.setConnectTimeout(2000);
            c.setReadTimeout(3000);
            if (c.getResponseCode() != 200) return;
            Map<String, Object> m;
            try (InputStream in = c.getInputStream()) {
                m = Json.parseObject(new String(Files.readAll(in), StandardCharsets.UTF_8));
            }
            if (m.get("apps") instanceof java.util.List)
                for (Object o : (java.util.List<Object>) m.get("apps"))
                    if (o instanceof Map && myApp().equals(((Map<String, Object>) o).get("app"))) mine = (Map<String, Object>) o;
        } catch (Exception e) {
            return;
        }
        if (mine == null || !Boolean.TRUE.equals(mine.get("ready"))) return;
        String v = Json.str(mine, "version", "");
        if (uk.co.rallytracker.dash.core.AppStore.compare(v, Engine.VERSION) <= 0) return;
        if (updateAsked.contains(v) || stageRunning()) return;     // asked already, or mid-stage: the next check asks
        String name = Json.str(mine, "name", "RallyDash");
        if (kioskOn()) {
            // kiosk mode: nobody to ask, and the device owner may install it quietly (never mid-stage: checked above)
            handler.post(() -> {
                if (updateAsked.add(v)) installFrom(base + "/apps/" + myApp() + ".apk");
            });
            return;
        }
        handler.post(() -> {
            if (!updateAsked.add(v)) return;
            new AlertDialog.Builder(this)
                    .setTitle("Update " + name + "?")
                    .setMessage("Version " + v + " is on the controller (this tablet has " + Engine.VERSION + "). It installs from the "
                            + "controller: nothing comes from the internet.\n\nLater: the menu › Apps and updates.")
                    .setPositiveButton("Install " + v, (d, w) -> installFrom(base + "/apps/" + myApp() + ".apk"))
                    .setNegativeButton("Not now", null)
                    .show();
        });
    }

    /** Fetches an app from the controller (only from it), then opens Android's installer. */
    private void installFrom(String url) {
        Uri u = Uri.parse(url);
        if (host == null || u == null || !host.equals(u.getHost()) || u.getPath() == null || !u.getPath().endsWith(".apk")) {
            toast("Apps install only from the controller");
            return;
        }
        if (fetchingApp) { toast("Already fetching an app"); return; }
        fetchingApp = true;
        toast("Fetching the app from the controller…");
        String base = u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        net.execute(() -> {
            String why = null;
            File f = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                paired(c, base);
                c.setConnectTimeout(3000);
                c.setReadTimeout(20000);
                int rc = c.getResponseCode();
                if (rc != 200) {
                    why = rc == 404 ? "That app isn't on the controller (yet)" : "The controller answered " + rc;
                } else {
                    String name = u.getLastPathSegment();
                    String cd = c.getHeaderField("Content-Disposition");
                    if (cd != null && cd.matches("(?s).*filename=\"[A-Za-z0-9._-]+\\.apk\".*"))
                        name = cd.replaceAll("(?s).*filename=\"([A-Za-z0-9._-]+\\.apk)\".*", "$1");
                    f = new File(ApkInstall.dir(this), name);
                    try (InputStream in = c.getInputStream(); OutputStream o = new java.io.FileOutputStream(f)) {
                        byte[] b = new byte[65536];
                        int n;
                        while ((n = in.read(b)) > 0) o.write(b, 0, n);
                    }
                    long want = c.getContentLengthLong();
                    if (want > 0 && f.length() != want) why = "The app arrived incomplete: try again";
                }
            } catch (Exception e) {
                why = "Couldn't fetch it: " + e.getMessage();
            }
            String w = why;
            File got = f;
            handler.post(() -> {
                fetchingApp = false;
                boolean quiet = kioskOn() && ("/apps/" + myApp() + ".apk").equals(u.getPath());
                if (w == null && !quiet && prefs.simple && !kioskOn()) {
                    // a pinned screen keeps Android's installer out: unpinned for it, pinned again when the app's back
                    Kiosk.unlock(this);
                    prefs.repin = true;
                    prefs.save(this);
                }
                String r = w != null ? w : quiet ? Kiosk.installSilently(this, got) : ApkInstall.install(this, got);
                if (r == null && kioskOn()) toast("Updating: the screen comes back by itself");
                if (r != null) toast(r);
            });
        });
    }

    @SuppressWarnings("deprecation")
    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == ASK_HOME) {
            Kiosk.lock(this);      // pinned: Android asks
            return;
        }
        if (request == RemotePair.ASK_ON) {
            remotePair.turnedOn(result == RESULT_OK);
            return;
        }
        if (request == PICK_FILE && fileWanted != null) {
            Uri u = result == RESULT_OK && data != null ? data.getData() : null;
            fileWanted.onReceiveValue(u == null ? null : new Uri[]{u});
            fileWanted = null;
            return;
        }
        super.onActivityResult(request, result, data);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] perms, int[] results) {
        if (request == RemotePair.ASK_ALLOW) remotePair.allowed();
    }

    private void endRunAsk() {
        // stops logging and tells the tracker (session_end), so the silence after it is known to be deliberate
        pick("End the run now?", new String[]{"Yes, end the run", "No"}, w -> {
            if (w != 0 || host == null) return;
            String base = "https://" + host + ":" + dashPort;
            net.execute(() -> {
                String m = post(base, "/api/end_run", Json.obj());
                handler.post(() -> toast(m == null ? "Run ended" : m));
            });
        });
    }

    private void askControllerAddress() {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        e.setHint("Empty: find it automatically");
        e.setText(prefs.controller);
        new AlertDialog.Builder(this)
                .setTitle("The controller's address")
                .setMessage("Leave empty to find it on the car's Wi-Fi. Or type its address, e.g. 192.168.1.50")
                .setView(e)
                .setPositiveButton("OK", (d, w) -> {
                    String c = e.getText().toString().trim().replaceFirst("^https?://", "").replaceFirst("[:/].*$", "");
                    if (!c.equals(prefs.controller)) {
                        prefs.controller = c;
                        prefs.save(this);
                        coverUp = true;
                        begin();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /**
     * The admin PIN forgotten, and the controller out of reach: this tablet (the RallyDash app, paired with the
     * controller, living in the car) may set a new one. The controller notes it and tells AWS.
     */
    void resetPin() {
        if (host == null) { toast("The controller hasn't been found yet"); return; }
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20, getResources().getDisplayMetrics());
        box.setPadding(pad, pad / 2, pad, 0);
        EditText a = new EditText(this), b = new EditText(this);
        for (EditText e : new EditText[]{a, b}) {
            e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            box.addView(e);
        }
        a.setHint("New admin PIN (6 to 12 digits)");
        b.setHint("Again");
        new AlertDialog.Builder(this)
                .setTitle("Set a new admin PIN")
                .setMessage("For when the PIN is forgotten and the controller can't be reached. The controller notes it, and tells RallyDash.")
                .setView(box)
                .setPositiveButton("Set it", (d, w) -> {
                    String p1 = a.getText().toString().trim(), p2 = b.getText().toString().trim();
                    if (!p1.matches("\\d{6,12}") || !p1.equals(p2)) {
                        toast(!p1.equals(p2) ? "The two PINs don't match" : "The PIN must be 6 to 12 digits");
                        return;
                    }
                    String base = "https://" + host + ":" + tripPort;
                    net.execute(() -> {
                        String msg;
                        String code = null;
                        try {
                            Map<String, Object> j = postJson(base, "/api/admin/reset_pin", Json.obj("pin", p1));
                            code = Boolean.TRUE.equals(j.get("ok")) ? Json.str(j, "recovery", null) : null;
                            msg = code != null ? "New PIN set." : Json.str(j, "message", "Not done");
                        } catch (Exception e) {
                            msg = "Couldn't reach the controller: " + e.getMessage();
                        }
                        String m = msg, rcode = code;
                        handler.post(() -> new AlertDialog.Builder(this)
                                .setTitle(rcode == null ? "Not done" : "New admin PIN set")
                                .setMessage(rcode == null ? m : "The new recovery code (write it down; the old one no longer works):\n\n" + rcode)
                                .setPositiveButton("OK", null)
                                .show());
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    void toast(String t) {
        android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show();
    }

    /** What the pages can ask of this tablet. */
    // ------------------------------------------------------------------ kiosk mode (2.15.0)
    private boolean kioskOn() {
        return prefs != null && prefs.kiosk && Kiosk.owner(this);
    }

    /** Menu › Kiosk mode: what can be done depends on whether the app is the device owner and the mode is on. */
    private void kioskMenu() {
        if (!Kiosk.owner(this)) {
            // 2.16.0: without the device owner, the simple kind (the home screen, pinned)
            if (prefs.simple) {
                pick("Kiosk mode (on)", new String[]{"Pin the screen again", "Turn kiosk mode off", "The locked-down kind (needs a computer)…"}, w -> {
                    if (w == 0) Kiosk.lock(this);
                    else if (w == 1) simpleOff();
                    else kioskHowTo();
                });
            } else {
                pick("Kiosk mode (off)", new String[]{"Turn kiosk mode on", "The locked-down kind (needs a computer)…"}, w -> {
                    if (w == 0) simpleOn();
                    else kioskHowTo();
                });
            }
            return;
        }
        if (!prefs.kiosk) {
            pick("Kiosk mode (off)", new String[]{"Turn kiosk mode on…", "Join a Wi-Fi network…", "Stop being the device owner"}, w -> {
                if (w == 0) kioskTurnOn();
                else if (w == 1) askWifi();
                else kioskRemoveAsk();
            });
            return;
        }
        askPin("Kiosk mode", "The kiosk PIN, set when kiosk mode was turned on", () ->
                pick("Kiosk mode (on)", new String[]{"Android's settings (until you come back)", "Join a Wi-Fi network…",
                        "Turn kiosk mode off", "Stop being the device owner"}, w -> {
                    if (w == 0) {
                        // the lock comes back when the app does (onResume): Home brings it back, as it's the home screen
                        Kiosk.unlock(this);
                        try {
                            startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        } catch (RuntimeException e) {
                            toast("Couldn't open Android's settings");
                        }
                    } else if (w == 1) {
                        askWifi();
                    } else if (w == 2) {
                        prefs.kiosk = false;
                        prefs.save(this);
                        Kiosk.unlock(this);
                        Kiosk.apply(this, false);
                        toast("Kiosk mode off");
                    } else {
                        kioskRemoveAsk();
                    }
                }));
    }

    // ------------------------------------------------------------------ joining by itself, simple kiosk mode (2.16.0)
    private volatile boolean joining;

    /**
     * On the pairing page: while the controller is adding tablets (15 minutes after it starts, or after Add a tablet),
     * the RallyDash app joins without the admin PIN, then becomes the car's screen if the controller says so.
     */
    @SuppressWarnings("unchecked")
    private void autoJoin() {
        if (joining || host == null || prefs.pin.isEmpty()) return;    // the controller's key is noted first (by the page)
        joining = true;
        try {
            String base = "https://" + host + ":" + (page.equals("trip") ? tripPort : dashPort);
            Map<String, Object> hello = getJson(base, "/api/pair/hello");
            if (hello == null || Boolean.TRUE.equals(hello.get("paired")) || !Boolean.TRUE.equals(hello.get("join_open"))) return;
            String name = (page.equals("trip") ? "Trip tablet" : "Dash tablet") + (Build.MODEL == null || Build.MODEL.isEmpty() ? "" : " · " + Build.MODEL);
            Map<String, Object> r = postJson(base, "/api/pair/auto", Json.obj("name", name));
            String token = Json.str(r, "token", "");
            if (token.isEmpty()) return;
            boolean kiosk = Boolean.TRUE.equals(r.get("kiosk"));
            String car = Json.str(hello, "vehicle", "");
            handler.post(() -> {
                CookieManager cm = CookieManager.getInstance();
                cm.setCookie("https://" + host + "/", uk.co.rallytracker.dash.core.Pairing.cookie(token));
                cm.flush();
                prefs.pair = token;
                prefs.save(this);
                toast("Joined " + (car.isEmpty() ? "the controller" : car));
                web.loadUrl(home());
                if (kiosk) startKiosk();
            });
        } catch (Exception ignored) {      // not this time: the pairing page stays, with the PIN
        } finally {
            joining = false;
        }
    }

    /** Paired with the PIN: if the car's tablets are to be its screens (the controller's setting), make this one. */
    private void kioskIfWanted() {
        if (host == null || prefs.simple || kioskOn()) return;
        String base = "https://" + host + ":" + (page.equals("trip") ? tripPort : dashPort);
        Map<String, Object> hello = getJson(base, "/api/pair/hello");
        if (hello != null && Boolean.TRUE.equals(hello.get("kiosk"))) handler.post(this::startKiosk);
    }

    /** Kiosk mode, the kind this tablet can have: the locked-down one as device owner (asks for its PIN), else simple. */
    private void startKiosk() {
        if (Kiosk.owner(this)) { if (!prefs.kiosk) kioskTurnOn(); }
        else if (!prefs.simple) simpleOn();
    }

    static final int ASK_HOME = 42;

    /**
     * Simple kiosk mode: the app becomes the tablet's home screen (Android asks once: Always), so it starts when the
     * tablet does and Home always comes back to it; then the screen is pinned to it (Android asks: Pin).
     */
    private void simpleOn() {
        prefs.simple = true;
        prefs.save(this);
        Kiosk.homeAlias(this, true);
        Intent ask = Kiosk.askHome(this);
        if (ask != null) {
            toast("Make it the home screen: Android asks, choose RallyDash and Always");
            try {
                startActivityForResult(ask, ASK_HOME);
                return;
            } catch (RuntimeException ignored) {
            }
        }
        Kiosk.lock(this);
    }

    private void simpleOff() {
        prefs.simple = false;
        prefs.save(this);
        Kiosk.unlock(this);
        Kiosk.homeAlias(this, false);
        toast("Kiosk mode off: Android's own home screen is back");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> getJson(String base, String path) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
            paired(c, base);
            c.setConnectTimeout(2000);
            c.setReadTimeout(3000);
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                return Json.parseObject(new String(Files.readAll(in), StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ Wi-Fi (2.17.0)
    private volatile String carWifi;       // the car's Wi-Fi name, from the controller

    /**
     * Menu › Wi-Fi: this tablet's Wi-Fi (on, the network, the signal, the band, its address) and whether the
     * controller answers, every 2 seconds; and choosing a network without leaving the app (Android's Wi-Fi panel,
     * over the app). In kiosk mode the screen is unlocked for it, and locked again when the app is back.
     */
    private void wifiPage() {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        t.setTextColor(AMBER);
        t.setPadding(48, 28, 48, 12);
        t.setText(WifiStatus.read(this).details(carWifi));
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Wi-Fi").setView(t)
                .setPositiveButton("Choose a network", (d, w) -> openWifiPicker())
                .setNegativeButton("Close", null);
        if (Kiosk.owner(this)) b.setNeutralButton("Join by name…", (d, w) -> askWifi());
        AlertDialog d = b.create();
        Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            if (!d.isShowing()) return;
            net.execute(() -> {
                String line = controllerLine();
                WifiStatus ws = WifiStatus.read(this);
                handler.post(() -> { if (d.isShowing()) t.setText(ws.details(carWifi) + "\n" + line); });
            });
            handler.postDelayed(tick[0], 2000);
        };
        d.setOnShowListener(x -> handler.post(tick[0]));
        d.show();
    }

    /** "Controller: answering in 12 ms at …", or why not (on the network thread). */
    private String controllerLine() {
        if (host == null) return "Controller: not found on this network yet";
        String base = "https://" + host + ":" + dashPort;
        long t0 = System.nanoTime();
        Map<String, Object> h = getJson(base, "/api/pair/hello");
        long ms = (System.nanoTime() - t0) / 1_000_000;
        if (h == null) return "Controller: not answering at " + host;
        String w = Json.str(h, "wifi_ssid", "");
        if (!w.isEmpty()) carWifi = w;
        return "Controller: answering in " + ms + " ms at " + host;
    }

    /** Android's Wi-Fi choice: a panel over the app (Android 10+), else its Wi-Fi settings. */
    private void openWifiPicker() {
        unlockForAndroid();
        try {
            startActivity(new Intent(Build.VERSION.SDK_INT >= 29 ? Settings.Panel.ACTION_WIFI : Settings.ACTION_WIFI_SETTINGS));
        } catch (RuntimeException e) {
            toast("Couldn't open Android's Wi-Fi settings");
        }
    }

    /** Kiosk mode's lock off while something of Android's shows; it's locked again on the way back (onResume). */
    void unlockForAndroid() {
        if (kioskOn()) {
            Kiosk.unlock(this);
        } else if (prefs.simple) {
            Kiosk.unlock(this);
            prefs.repin = true;
            prefs.save(this);
        }
    }

    /** Kiosk mode's lock back on, if it was taken off for something of Android's. */
    private void relock() {
        if (kioskOn()) Kiosk.lock(this);
        else if (prefs != null && prefs.simple && prefs.repin) {
            prefs.repin = false;
            prefs.save(this);
            Kiosk.lock(this);
        }
    }

    /** The same, when Android's part may have shown over the app or not at all. If it's still there, onResume does it. */
    void lockAgain() {
        if (resumed) relock();
    }

    /** One of Android's settings pages. In the locked-down kiosk mode they need its PIN, as in its menu. */
    void androidSettings(String which) {
        Runnable go = () -> {
            unlockForAndroid();
            try {
                startActivity(new Intent(which));
            } catch (RuntimeException e) {
                toast("Couldn't open Android's settings");
            }
        };
        if (kioskOn()) askPin("Android's settings", "The kiosk PIN, set when kiosk mode was turned on", go);
        else go.run();
    }

    /** Not the device owner: how to make it one (once, with a computer). */
    private void kioskHowTo() {
        String cmd = Kiosk.adbCommand(this);
        new AlertDialog.Builder(this)
                .setTitle("Kiosk mode")
                .setMessage("Kiosk mode makes this tablet run only this app: it starts when the tablet is switched on, it can't be "
                        + "left by accident, the screen stays on while charging, Android's updates wait and this app updates "
                        + "itself from the controller without asking.\n\nIt needs this app to be the tablet's device owner, set once:"
                        + "\n\n1. Reset the tablet to factory settings, and don't add a Google (or any) account."
                        + "\n2. Turn on USB debugging (Settings › About › tap Build number 7 times, then Developer options)."
                        + "\n3. Install this app, connect the tablet to a computer and run:\n\n" + cmd
                        + "\n\n4. Come back here: Menu › Kiosk mode › Turn kiosk mode on.")
                .setPositiveButton("Copy the command", (d, w) -> {
                    android.content.ClipboardManager cb = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cb != null) cb.setPrimaryClip(android.content.ClipData.newPlainText("adb", cmd));
                    toast("Copied");
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void kioskTurnOn() {
        askNewPin(pin -> {
            prefs.kioskPin = Kiosk.hash(pin);
            prefs.kiosk = true;
            prefs.save(this);
            try {
                Kiosk.apply(this, true);
            } catch (RuntimeException e) {
                prefs.kiosk = false;
                prefs.save(this);
                toast("Couldn't turn kiosk mode on: " + e.getMessage());
                return;
            }
            Kiosk.lock(this);
            toast("Kiosk mode on. To leave it: hold the screen › Kiosk mode, and the PIN");
        });
    }

    private void kioskRemoveAsk() {
        pick("Stop being the device owner?", new String[]{"Yes: an ordinary tablet again", "No"}, w -> {
            if (w != 0) return;
            prefs.kiosk = false;
            prefs.save(this);
            try {
                Kiosk.remove(this);
                toast("Done: kiosk mode needs the adb command again to come back");
            } catch (RuntimeException e) {
                toast("Couldn't: " + e.getMessage());
            }
        });
    }

    interface Got { void with(String s); }

    /** A text box in a dialog. */
    private void ask(String title, String message, int inputType, Got then) {
        EditText e = new EditText(this);
        e.setInputType(inputType);
        new AlertDialog.Builder(this).setTitle(title).setMessage(message).setView(e)
                .setPositiveButton("OK", (d, w) -> then.with(e.getText() == null ? "" : e.getText().toString().trim()))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static final int PIN_INPUT = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD;

    private void askPin(String title, String message, Runnable then) {
        ask(title, message, PIN_INPUT, pin -> {
            if (!pin.isEmpty() && Kiosk.hash(pin).equals(prefs.kioskPin)) then.run();
            else toast("That's not the kiosk PIN");
        });
    }

    private void askNewPin(Got then) {
        ask("Kiosk PIN", "4 to 8 digits. It's needed to leave kiosk mode: keep it safe (forgetting it means a factory reset).",
                PIN_INPUT, a -> {
                    if (!a.matches("[0-9]{4,8}")) { toast("4 to 8 digits"); return; }
                    ask("Kiosk PIN", "The same PIN again", PIN_INPUT, b -> {
                        if (a.equals(b)) then.with(a);
                        else toast("The two PINs weren't the same");
                    });
                });
    }

    /** The controller's Wi-Fi (its hotspot, usually), joined here: kiosk mode keeps Android's settings out of reach. */
    private void askWifi() {
        ask("Wi-Fi network", "The network's name (SSID), exactly", InputType.TYPE_CLASS_TEXT, ssid -> {
            if (ssid.isEmpty()) return;
            ask("Wi-Fi password", "For " + ssid + " (empty for an open network)",
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, pass -> {
                        String why = Kiosk.joinWifi(this, ssid, pass);
                        toast(why != null ? why : "Joining " + ssid + "…");
                        if (why == null) handler.postDelayed(this::begin, 8000);    // then look for the controller again
                    });
        });
    }

    final class Bridge {
        /** "dash" or "trip", and ":address" when the controller's address was typed in. */
        @JavascriptInterface
        public String role() {
            return page + (prefs.controller.isEmpty() ? "" : ":" + prefs.controller);
        }

        /** The trip page's "Forgotten the admin PIN…". */
        @JavascriptInterface
        public void resetPin() {
            handler.post(DisplayActivity.this::resetPin);
        }

        /** The trip page's "Controller settings, address…". */
        @JavascriptInterface
        public void menu() {
            handler.post(DisplayActivity.this::menu);
        }

        /** The Remote buttons screen's "Pair a Bluetooth remote…" (2.28.0). Only the Trip app may use Bluetooth. */
        @JavascriptInterface
        public void pairRemote() {
            handler.post(() -> { if (page.equals("trip")) remotePair.open(); });
        }

        /** This app's version, for the Apps page (is the controller's newer?). */
        @JavascriptInterface
        public String version() { return Engine.VERSION; }

        /** The Apps page's "Install": this app's update, from the controller. */
        @JavascriptInterface
        public void install(String url) { handler.post(() -> installFrom(url)); }

        /** The setup's and settings' "Back to the dashboard / trip meter": this tablet's own page. */
        @JavascriptInterface
        public void home() {
            handler.post(() -> { if (host != null) web.loadUrl(DisplayActivity.this.home()); });
        }

        /** The settings page's "The controller's address…". */
        @JavascriptInterface
        public void changeAddress() {
            handler.post(DisplayActivity.this::askControllerAddress);
        }

        /** The trip meter started learning a remote button: look now rather than at the next poll. */
        @JavascriptInterface
        public void remoteRefresh() {
            net.execute(DisplayActivity.this::remoteFetch);
        }
    }

    // ------------------------------------------------------------------ talking to the controller
    /*
     * The pairing is the cookie the controller's pages set, and a cookie belongs to an address. When the controller
     * turns up at a different address (a phone's hotspot can change its addresses each time it's turned on, the
     * Wi-Fi hands out another, or it's set by hand), the cookie isn't there and the pairing page asked for the admin
     * PIN again. So the key is also kept in display.json, with the controller's own key, and put back as the cookie
     * for wherever the controller is found. It only goes to a controller with the key it was paired with: the pages'
     * connections are checked against that key before anything is sent (onReceivedSslError), and the app's own are
     * pinned to it (paired).
     */
    private void rememberPair(String u) {
        if (u == null || !u.startsWith("https://") || prefs.pin.isEmpty()) return;
        String k = pairOf(CookieManager.getInstance().getCookie(u));
        if (k != null && !k.equals(prefs.pair)) {
            boolean first = prefs.pair.isEmpty();
            prefs.pair = k;
            prefs.save(this);
            CookieManager.getInstance().flush();
            if (first) net.execute(this::kioskIfWanted);        // newly paired (with the PIN): the car may want it as its screen
        }
    }

    private void restorePair(String u) {
        if (u == null || !u.startsWith("https://") || prefs.pin.isEmpty()) return;
        CookieManager cm = CookieManager.getInstance();
        if (pairOf(cm.getCookie(u)) != null) { rememberPair(u); return; }   // there already: the controller set it, keep that one
        if (prefs.pair.isEmpty()) return;
        Uri x = Uri.parse(u);
        cm.setCookie("https://" + x.getHost() + "/", uk.co.rallytracker.dash.core.Pairing.cookie(prefs.pair));
        cm.flush();
    }

    /** The rd_pair value in a Cookie header, or null. */
    static String pairOf(String cookies) {
        if (cookies == null) return null;
        for (String kv : cookies.split(";\\s*")) {
            String t = kv.trim();
            if (t.startsWith(uk.co.rallytracker.dash.core.Pairing.COOKIE + "=")) {
                String v = t.substring(uk.co.rallytracker.dash.core.Pairing.COOKIE.length() + 1);
                return v.isEmpty() ? null : v;
            }
        }
        return null;
    }

    /** This tablet's pairing (the cookie the pages got when it was paired) and the controller's key, on the app's own requests. */
    private void paired(HttpURLConnection c, String base) {
        restorePair(base);
        String ck = CookieManager.getInstance().getCookie(base);
        if (ck != null) c.setRequestProperty("Cookie", ck);
        c.setRequestProperty("User-Agent", agent());     // the controller tells dash and trip apart by it
        // 2.21.0: this tablet's battery, for the dashboard and trip meter (remoteFetch sends it every few seconds)
        String battery = uk.co.rallytracker.dash.net.Battery.header(this);
        if (battery != null) c.setRequestProperty(uk.co.rallytracker.dash.core.Pairing.BATTERY_HEADER, battery);
        if (c instanceof javax.net.ssl.HttpsURLConnection) {
            ((javax.net.ssl.HttpsURLConnection) c).setSSLSocketFactory(Tls.pinned(prefs.pin.isEmpty() ? null : prefs.pin, null));
            ((javax.net.ssl.HttpsURLConnection) c).setHostnameVerifier(Tls.ANY_HOST);
        }
    }

    /** What this app calls itself, and which tablet it's on, so pairing it again replaces its old entry (2.18.1). */
    @android.annotation.SuppressLint("HardwareIds")
    private String agent() {
        String t = uk.co.rallytracker.dash.core.Pairing.deviceTag(
                android.provider.Settings.Secure.getString(getContentResolver(), android.provider.Settings.Secure.ANDROID_ID));
        return "RallyDashDisplay/" + Engine.VERSION + (t == null ? "" : " RallyDashDevice/" + t);
    }

    private Map<String, Object> postJson(String base, String path, Map<String, Object> body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        paired(c, base);
        c.setConnectTimeout(3000);
        c.setReadTimeout(5000);
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", "application/json");
        try (OutputStream o = c.getOutputStream()) {
            o.write(Json.write(body).getBytes(StandardCharsets.UTF_8));
        }
        int rc = c.getResponseCode();
        InputStream in = rc < 400 ? c.getInputStream() : c.getErrorStream();
        Map<String, Object> j = in == null ? new HashMap<>() : Json.parseObject(new String(Files.readAll(in), StandardCharsets.UTF_8));
        if (rc >= 400 && !j.containsKey("ok")) j.put("ok", false);
        return j;
    }

    /** null when done; otherwise why not. */
    private String post(String base, String path, Map<String, Object> body) {
        try {
            Map<String, Object> j = postJson(base, path, body);
            return Boolean.FALSE.equals(j.get("ok")) ? Json.str(j, "message", "Not done") : null;
        } catch (Exception e) {
            return "Couldn't reach the controller: " + e.getMessage();
        }
    }

    // ------------------------------------------------------------------ remote buttons
    /*
     * A Bluetooth remote (handlebar remote, foot pedal, camera button, keyboard, ESP32) is a keyboard to Android.
     * Its keys come to the app in front, so this tablet passes the keys the controller has learnt (or any key while
     * it is learning one) to the controller's trip meter. Other keys, and the on-screen keyboard, work as usual.
     */
    private final Runnable remotePoll = new Runnable() {
        @Override
        public void run() {
            net.execute(DisplayActivity.this::remoteFetch);
            if (resumed) handler.postDelayed(this, remoteLearning ? 700 : 2500);
        }
    };

    @SuppressWarnings("unchecked")
    private void remoteFetch() {
        String base = remoteBase;
        if (base == null) return;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(base + "/api/remote").openConnection();
            paired(c, base);
            c.setConnectTimeout(1500);
            c.setReadTimeout(1500);
            Map<String, Object> m;
            try (InputStream in = c.getInputStream()) {
                m = Json.parseObject(new String(Files.readAll(in), StandardCharsets.UTF_8));
            }
            Map<String, boolean[]> keys = new HashMap<>();
            if (m.get("keys") instanceof Map) {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) m.get("keys")).entrySet()) {
                    Map<String, Object> k = (Map<String, Object>) e.getValue();
                    keys.put(e.getKey(), new boolean[]{k.containsKey("press"), k.containsKey("hold")});
                }
            }
            remoteKeys = keys;
            remoteLearning = m.get("learning") != null;
        } catch (Exception e) {
            // the controller is out of reach: keep what we had
        }
    }

    private void remoteSend(int code, String dev, String name, boolean held) {
        String base = remoteBase;
        if (base == null) return;
        net.execute(() -> {
            post(base, "/api/remote", Json.obj("action", "key", "code", code, "dev", dev, "name", name, "held", held));
            remoteFetch();
        });
    }

    /** Which remote: Android's descriptor of the input device, the same for a button each time it reconnects. */
    private static String devId(KeyEvent e) {
        InputDevice d = e.getDevice();
        String x = d == null ? null : d.getDescriptor();
        if (x == null || x.isEmpty()) return "";
        return x.length() > 12 ? x.substring(0, 12) : x;
    }

    /** As shown on the trip meter: key, remote's name and a short tag, so two identical buttons can be told apart. */
    private static String keyName(KeyEvent e) {
        String k = KeyEvent.keyCodeToString(e.getKeyCode()).replaceFirst("^KEYCODE_", "");
        InputDevice d = e.getDevice();
        String dev = d == null || d.getName() == null ? "" : d.getName().trim();
        if (dev.length() > 20) dev = dev.substring(0, 20);
        String id = devId(e);
        String tag = id.length() >= 3 ? " #" + id.substring(id.length() - 3) : "";
        return dev.isEmpty() ? k + tag : k + " · " + dev + tag;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        boolean mine = remoteBase != null && e.getDeviceId() != KeyCharacterMap.VIRTUAL_KEYBOARD && e.getDeviceId() >= 0
                && code != KeyEvent.KEYCODE_HOME && code != KeyEvent.KEYCODE_POWER && code != KeyEvent.KEYCODE_UNKNOWN;
        String dev = mine ? devId(e) : "";
        boolean[] k = null;
        if (mine) {
            Map<String, boolean[]> keys = remoteKeys;
            k = keys.get(code + "@" + dev);
            if (k == null) k = keys.get(String.valueOf(code));
        }
        if (!mine || (k == null && !remoteLearning)) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() > 0) return true;
            if (remoteLearning) {
                remoteLearning = false;            // one key per learn, even before the controller answers
                remoteSend(code, dev, keyName(e), false);
            } else if (k[1]) {
                // this key has a hold action: wait to see if it is held (0.7 s) before doing anything
                if (holdRun != null) handler.removeCallbacks(holdRun);
                heldCode = code;
                holdFired = false;
                String name = keyName(e);
                holdRun = () -> {
                    holdFired = true;
                    remoteSend(code, dev, name, true);
                };
                handler.postDelayed(holdRun, 700);
            } else {
                remoteSend(code, dev, keyName(e), false);
            }
        } else if (e.getAction() == KeyEvent.ACTION_UP && code == heldCode) {
            handler.removeCallbacks(holdRun);
            if (!holdFired && k != null && k[0]) remoteSend(code, dev, keyName(e), false);
            heldCode = -1;
        }
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (!remotePair.busy()) relock();          // mid-pairing, Android may still have a question to show
        handler.removeCallbacks(remotePoll);
        handler.post(remotePoll);
        handler.removeCallbacks(updateTimer);
        handler.postDelayed(updateTimer, UPDATE_EVERY_MS);
    }

    /** 2.12.0: besides when the page opens, ask the controller for a newer version every 15 minutes. */
    static final long UPDATE_EVERY_MS = 15 * 60 * 1000L;
    private final Runnable updateTimer = new Runnable() {
        @Override
        public void run() {
            String u = web == null ? null : web.getUrl();
            if (u != null && (onDashboard(u) || onTrip(u))) net.execute(DisplayActivity.this::checkUpdate);
            if (resumed) handler.postDelayed(this, UPDATE_EVERY_MS);
        }
    };

    /** A stage timer running on the trip meter: no update prompts then (they'd sit over the screen mid-stage). */
    @SuppressWarnings("unchecked")
    private boolean stageRunning() {
        if (host == null) return false;
        String base = "https://" + host + ":" + tripPort;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(base + "/api/state").openConnection();
            paired(c, base);
            c.setConnectTimeout(2000);
            c.setReadTimeout(3000);
            if (c.getResponseCode() != 200) return false;
            Map<String, Object> m;
            try (InputStream in = c.getInputStream()) {
                m = Json.parseObject(new String(Files.readAll(in), StandardCharsets.UTF_8));
            }
            return m.get("stage") instanceof Map && "running".equals(((Map<String, Object>) m.get("stage")).get("state"));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected void onPause() {
        CookieManager.getInstance().flush();
        resumed = false;
        handler.removeCallbacks(remotePoll);
        handler.removeCallbacks(updateTimer);
        super.onPause();
    }

    // ------------------------------------------------------------------ the window
    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) fullScreen();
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

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else if (!kioskOn() && !prefs.simple) super.onBackPressed();   // kiosk mode: the app is the home screen, nothing behind it
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        remotePair.close();
        if (finder != null) finder.stop();
        net.shutdownNow();
        web.destroy();
        super.onDestroy();
    }
}
