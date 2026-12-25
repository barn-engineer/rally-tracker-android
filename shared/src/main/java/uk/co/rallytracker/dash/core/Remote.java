package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Remote buttons for the trip meter, like a Terratrip's hand or foot zero switch. Every Bluetooth remote (a rally
 * handlebar remote, a page-turner foot pedal, a camera button, a keyboard, an ESP32 acting as a keyboard) sends key
 * presses, so the buttons are learnt rather than built in: choose an action, press the button, done.
 *
 * Keys are told apart by key code and by which remote sent them (Android's descriptor of the input device), so
 * two or three identical camera-shutter buttons can each do their own job. A key learnt without a device (or from
 * an older version) matches that code from any remote.
 *
 * Each key can have two actions: one for a press and one for a hold (0.7 s or more). The device the remote is
 * paired to (the controller or a display) sends its key presses here; the mapping lives on the controller, so any
 * screen in the car can learn or use it. Kept in remote.json and in the car's backup.
 */
public final class Remote {
    /** The actions a button can do, in the order the trip meter lists them. */
    public static final Map<String, String> ACTIONS = new LinkedHashMap<>();
    static {
        ACTIONS.put("zero", "Zero the intermediate");
        ACTIONS.put("undo", "Undo the last zero");
        ACTIONS.put("plus", "+10 m (+0.01 mile)");
        ACTIONS.put("minus", "−10 m (−0.01 mile)");
        ACTIONS.put("freeze", "Freeze / unfreeze");
        ACTIONS.put("startstop", "Stage timer start / stop (one button)");
        ACTIONS.put("arm", "Arm / disarm the stage timer");
        ACTIONS.put("start", "Start the stage timer now");
        ACTIONS.put("finish", "Finish the stage");
        ACTIONS.put("sw", "Stopwatch start / stop");
        ACTIONS.put("cd", "Countdown start / pause");
        ACTIONS.put("reg", "Regularity start / stop");
        ACTIONS.put("cal", "Calibration 1 / 2");
        ACTIONS.put("theme", "Day / night screen");
        ACTIONS.put("ok", "We're OK (after a possible off)");
        ACTIONS.put("msg_at_start", "Message: at the stage start");
        ACTIONS.put("msg_clear", "Message: stage clear");
    }
    static final double LEARN_S = 20, BOUNCE_S = 0.25;

    private final File file;
    /** "code" or "code@device" → {name, press, hold}. */
    private final Map<String, Map<String, String>> keys = new LinkedHashMap<>();
    private String learnAction, learnKind;
    private double learnUntil;
    private Map<String, Object> last;
    private int seq;
    private String lastId = "";
    private double lastT = -1e9;

    public Remote(File file) {
        this.file = file;
        load();
    }

    /** Wait for the next key press, and give it this action (kind: press or hold). */
    public synchronized String learn(String action, String kind) {
        if (!ACTIONS.containsKey(action)) throw new IllegalArgumentException("unknown action " + action);
        if (!"press".equals(kind) && !"hold".equals(kind)) throw new IllegalArgumentException("kind must be press or hold");
        learnAction = action;
        learnKind = kind;
        learnUntil = Mono.now() + LEARN_S;
        return (kind.equals("hold") ? "Hold" : "Press") + " the remote's button for " + ACTIONS.get(action);
    }

    public synchronized void cancel() { learnAction = null; }

    private boolean learning(double now) {
        if (learnAction != null && now > learnUntil) learnAction = null;
        return learnAction != null;
    }

    /** Forget what one action is on (every key), or with action null, everything. */
    public synchronized String clear(String action) {
        if (action == null || action.isEmpty()) {
            keys.clear();
            save();
            return "All remote buttons cleared";
        }
        for (Map<String, String> k : keys.values()) {
            if (action.equals(k.get("press"))) k.remove("press");
            if (action.equals(k.get("hold"))) k.remove("hold");
        }
        keys.values().removeIf(k -> !k.containsKey("press") && !k.containsKey("hold"));
        save();
        return "Cleared";
    }

    /**
     * A key from the remote. Returns the action to do (null: nothing; "" when it was learnt). With held false and
     * the key having only a hold action, nothing happens (and the other way round).
     */
    public synchronized String key(int code, String name, boolean held) { return key(code, null, name, held); }

    static String id(int code, String dev) { return dev == null || dev.isEmpty() ? String.valueOf(code) : code + "@" + dev; }

    public synchronized String key(int code, String dev, String name, boolean held) {
        double now = Mono.now();
        String id = id(code, dev);
        String r;
        if (learning(now)) {
            // one action per button and kind: take it off any other key first
            for (Map<String, String> k : keys.values()) if (learnAction.equals(k.get(learnKind))) k.remove(learnKind);
            keys.values().removeIf(k -> !k.containsKey("press") && !k.containsKey("hold"));
            Map<String, String> k = keys.computeIfAbsent(id, c -> new LinkedHashMap<>());
            k.put("name", name == null || name.isEmpty() ? "key " + code : name);
            k.put(learnKind, learnAction);
            last = Json.obj("key", k.get("name"), "action", learnAction, "learnt", true, "seq", ++seq);
            Log.i("remote: " + k.get("name") + (learnKind.equals("hold") ? " (held)" : "") + " is now " + learnAction);
            learnAction = null;
            save();
            return "";
        }
        if (id.equals(lastId) && now - lastT < BOUNCE_S) return null;
        lastId = id;
        lastT = now;
        Map<String, String> k = keys.get(id);
        // learnt without a device (1.12.0) matches that key from any remote; browser key codes are a different set
        if (k == null && !"browser".equals(dev)) k = keys.get(String.valueOf(code));
        r = k == null ? null : k.get(held ? "hold" : "press");
        last = Json.obj("key", k == null ? (name == null ? "key " + code : name) : k.get("name"), "action", r, "seq", ++seq);
        return r;
    }

    /** For the devices: which keys to take ({code: {press, hold}}), and whether one is being learnt. */
    public synchronized Map<String, Object> state() {
        boolean l = learning(Mono.now());
        Map<String, Object> ks = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, String>> e : keys.entrySet()) ks.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        List<Map<String, Object>> acts = new ArrayList<>();
        for (Map.Entry<String, String> a : ACTIONS.entrySet()) {
            String press = null, hold = null;
            for (Map<String, String> k : keys.values()) {
                if (a.getKey().equals(k.get("press"))) press = k.get("name");
                if (a.getKey().equals(k.get("hold"))) hold = k.get("name");
            }
            acts.add(Json.obj("action", a.getKey(), "label", a.getValue(), "press", press, "hold", hold));
        }
        return Json.obj("keys", ks, "actions", acts,
                "learning", l ? Json.obj("action", learnAction, "kind", learnKind, "label", ACTIONS.get(learnAction),
                        "left_s", (int) Math.ceil(learnUntil - Mono.now())) : null,
                "last", last);
    }

    /** Short form for the trip meter's stream: learning and the last press. */
    public synchronized Map<String, Object> brief() {
        boolean l = learning(Mono.now());
        return Json.obj("learning", l ? Json.obj("action", learnAction, "kind", learnKind, "label", ACTIONS.get(learnAction)) : null,
                "last", last, "count", keys.size());
    }

    // ------------------------------------------------------------------ keeping it
    /** As kept in the backup: [{code, dev, name, press, hold}]. */
    public synchronized List<Map<String, Object>> all() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> e : keys.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            int at = e.getKey().indexOf('@');
            m.put("code", Integer.parseInt(at < 0 ? e.getKey() : e.getKey().substring(0, at)));
            if (at >= 0) m.put("dev", e.getKey().substring(at + 1));
            m.putAll(e.getValue());
            out.add(m);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public synchronized int setAll(Object v) {
        if (!(v instanceof List)) throw new IllegalArgumentException("remote: not a list");
        Map<String, Map<String, String>> n = new LinkedHashMap<>();
        for (Object o : (List<Object>) v) {
            if (!(o instanceof Map)) continue;
            Map<String, Object> m = (Map<String, Object>) o;
            if (!(m.get("code") instanceof Number)) continue;
            Map<String, String> k = new LinkedHashMap<>();
            k.put("name", Json.str(m, "name", "key"));
            for (String kind : new String[]{"press", "hold"}) {
                Object a = m.get(kind);
                if (a instanceof String && ACTIONS.containsKey(a)) k.put(kind, (String) a);
            }
            if (k.size() > 1) n.put(id(((Number) m.get("code")).intValue(), Json.str(m, "dev", "")), k);
        }
        keys.clear();
        keys.putAll(n);
        save();
        return n.size();
    }

    private void save() {
        if (file == null) return;
        try {
            Files.writeAtomic(file, Json.write(all()));
        } catch (IOException e) {
            Log.w("remote: cannot save: " + e.getMessage());
        }
    }

    private void load() {
        if (file == null || !file.isFile()) return;
        try {
            Object v = Json.parse(Files.read(file));
            setAll(v);
        } catch (IOException | RuntimeException e) {
            Log.w("remote: could not read " + file.getName() + ": " + e.getMessage());
        }
    }
}
