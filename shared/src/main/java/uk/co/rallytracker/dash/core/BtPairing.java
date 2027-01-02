package uk.co.rallytracker.dash.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Finding and pairing the car's Bluetooth parts from RallyDash's own pages (2.29.0): an OBD-II adapter, the Speeduino's
 * HC-05, a GPS receiver. The controller phone is usually hidden in the car, so the page can be on a tablet or a laptop:
 * it asks for a search or a pairing, then asks how it's going.
 *
 * These parts nearly all have a fixed PIN, 1234 or 0000. Both are tried before asking anyone. Bluetooth LE adapters
 * aren't paired at all: they're only chosen. The phone's own Bluetooth is behind {@link Radio}, so this can be tested.
 */
public final class BtPairing {
    /** The phone's Bluetooth. Each call waits until it's done; they come one at a time, never on the web server's threads. */
    public interface Radio {
        /** Null when it can search and pair, or what to do about it. */
        String notReady();

        /** Searches, telling of each device as it's found (again when its name arrives), until done or no longer wanted. */
        void search(Found found, java.util.function.BooleanSupplier wanted) throws IOException;

        /** From another thread: a search going on should look at once at whether it's still wanted. */
        void stopSearch();

        /** Pairs, answering a question about a PIN with this one. asking: Android wants a tap on the phone's own screen. */
        Result pair(String address, String pin, Runnable asking) throws IOException;
    }

    public interface Found { void device(String address, String name, boolean le, boolean paired); }

    public enum Result { PAIRED, WRONG_PIN, FAILED }

    /** Searching or pairing: links that aren't connected wait, as each try to connect stops a search. */
    public static volatile boolean busy;

    private static final String[] USUAL_PINS = {"1234", "0000"};

    private final Radio radio;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "bt-pairing");
        t.setDaemon(true);
        return t;
    });
    // all guarded by "this"; never held while calling the radio
    private final Map<String, Map<String, Object>> devices = new LinkedHashMap<>();
    private String state = "idle", message = "", address = "";
    private boolean askPin;
    private volatile int turn;             // what was asked for last: an older search or pairing no longer says anything

    public BtPairing(Radio radio) { this.radio = radio; }

    // ------------------------------------------------------------------ what a name suggests
    public static boolean looksLikeObd(String n) {
        return has(n, "OBD", "ELM", "VLINK", "V-LINK", "VGATE", "ICAR", "VEEPEAK", "KONNWEI", "MAXI", "AUTEL");
    }

    public static boolean looksLikeGps(String n) {
        return has(n, "GPS", "GNSS", "GLO", "BAD ELF", "QSTARZ", "BT-Q", "DUAL XGPS", "RACEBOX");
    }

    public static boolean looksLikeEcu(String n) {
        String u = n == null ? "" : n.toUpperCase(Locale.ROOT);
        return u.startsWith("HC-0") || u.startsWith("HC0") || u.contains("SPEEDUINO");
    }

    private static boolean has(String n, String... words) {
        String u = n == null ? "" : n.toUpperCase(Locale.ROOT);
        for (String w : words) if (u.contains(w)) return true;
        return false;
    }

    // ------------------------------------------------------------------ what the page asks
    /** {action: search | pair (address, pin) | stop}. Returns at once: status() says how it goes. */
    public Map<String, Object> command(Map<String, Object> body) {
        switch (Json.str(body, "action", "")) {
            case "search": search(); break;
            case "pair": pair(Json.str(body, "address", ""), Json.str(body, "pin_code", "").trim()); break;
            case "stop": stop(); break;
            default: throw new IllegalArgumentException("unknown action");
        }
        return status();
    }

    public synchronized Map<String, Object> status() {
        List<Object> list = new ArrayList<>();
        for (Map<String, Object> d : devices.values()) list.add(new LinkedHashMap<>(d));
        return Json.obj("ok", true, "state", state, "message", message, "address", address, "ask_pin", askPin, "devices", list);
    }

    private synchronized boolean say(int mine, String st, String msg) {
        if (mine != turn) return false;
        state = st;
        message = msg;
        busy = st.equals("searching") || st.equals("pairing");
        return true;
    }

    private void search() {
        int mine;
        synchronized (this) {
            if (state.equals("pairing")) throw new IllegalArgumentException("It's pairing: wait for that to finish");
            if (state.equals("searching")) return;
            mine = ++turn;
            devices.clear();
            address = "";
            askPin = false;
            say(mine, "searching", "Searching for about half a minute…");
        }
        worker.execute(() -> {
            try {
                String no = radio.notReady();
                if (no != null) { say(mine, "failed", no); return; }
                radio.search((a, n, le, paired) -> found(mine, a, n, le, paired), () -> mine == turn);
                say(mine, "idle", "Search finished.");
            } catch (IOException | RuntimeException e) {
                say(mine, "failed", "The search didn't work: " + e.getMessage());
            }
        });
    }

    private synchronized void found(int mine, String a, String n, boolean le, boolean paired) {
        if (mine != turn || a == null || n == null || n.trim().isEmpty()) return;
        Map<String, Object> was = devices.get(a);
        // one that's both kinds is used as the classic kind: that's the one these adapters do best
        boolean l = le && (was == null || Boolean.TRUE.equals(was.get("le")));
        List<Object> fits = new ArrayList<>();
        if (looksLikeObd(n)) fits.add("obd");
        if (looksLikeEcu(n)) fits.add("ecu");
        if (looksLikeGps(n)) fits.add("gps");
        devices.put(a, Json.obj("address", a, "name", n.trim(), "le", l, "paired", paired, "fits", fits));
    }

    private void stop() {
        synchronized (this) {
            if (!state.equals("searching")) return;
            say(++turn, "idle", "Search stopped.");
        }
        radio.stopSearch();
    }

    private void pair(String a, String typed) {
        int mine;
        String name;
        synchronized (this) {
            if (state.equals("pairing")) throw new IllegalArgumentException("It's pairing already");
            Map<String, Object> d = devices.get(a);
            // only what the search found: the page can't make the phone pair with anything else
            if (d == null) throw new IllegalArgumentException("Search for it first");
            if (Boolean.TRUE.equals(d.get("le"))) throw new IllegalArgumentException("A Bluetooth LE adapter isn't paired: just choose it");
            if (!typed.isEmpty() && !typed.matches("[ -~]{1,16}")) throw new IllegalArgumentException("A PIN is up to 16 letters or digits");
            name = String.valueOf(d.get("name"));
            mine = ++turn;
            address = a;
            askPin = false;
            say(mine, "pairing", "Pairing with " + name + "…");
        }
        radio.stopSearch();
        worker.execute(() -> {
            try {
                String no = radio.notReady();
                if (no != null) { say(mine, "failed", no); return; }
                Result r = Result.FAILED;
                for (String pin : typed.isEmpty() ? USUAL_PINS : new String[]{typed}) {
                    r = radio.pair(a, pin, () -> say(mine, "pairing", "Android is asking on the controller phone's own screen: tap Pair there."));
                    if (r != Result.WRONG_PIN) break;
                }
                if (r == Result.PAIRED) {
                    synchronized (this) {
                        Map<String, Object> d = devices.get(a);
                        if (mine == turn && d != null) d.put("paired", true);
                    }
                    say(mine, "paired", name + " is paired.");
                } else if (r == Result.WRONG_PIN) {
                    synchronized (this) { if (mine == turn) askPin = true; }
                    say(mine, "failed", typed.isEmpty() ? "It didn't take the usual PINs, 1234 and 0000. Its leaflet or label may give another."
                            : "It didn't take that PIN.");
                } else {
                    say(mine, "failed", name + " didn't pair. Check it has power and isn't connected to another phone, then try again.");
                }
            } catch (IOException | RuntimeException e) {
                say(mine, "failed", "It didn't pair: " + e.getMessage());
            }
        });
    }
}
