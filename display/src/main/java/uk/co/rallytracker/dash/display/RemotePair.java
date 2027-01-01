package uk.co.rallytracker.dash.display;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.drawable.ColorDrawable;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pairing a Bluetooth remote from the Trip app (2.28.0), so nobody has to find Android's Bluetooth settings: it lists
 * what's nearby, pairs with the one tapped, waits until Android takes it as a set of buttons, then shows each button
 * as it's pressed. What a button does is still chosen on the trip meter's Remote buttons screen.
 *
 * Android lets an app pair a remote but not connect it or forget it: it normally connects by itself once paired.
 * When it doesn't, Android's own Bluetooth page is one tap away.
 */
@SuppressLint("MissingPermission")      // open() checks them before anything else here runs
final class RemotePair {
    static final int ASK_ALLOW = 43, ASK_ON = 44;

    private static final int SEARCHES = 8;                    // of about 12 s each: searching slows the tablet's Wi-Fi
    private static final long PAIR_MS = 45_000, CONNECT_MS = 20_000;

    private final DisplayActivity a;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();

    private final List<BluetoothDevice> devices = new ArrayList<>();
    private final List<String> rows = new ArrayList<>();
    private ArrayAdapter<String> adapter;
    private AlertDialog list, progress;
    private TextView text;
    private int searches;
    private boolean listening;
    private BluetoothDevice chosen;
    private Set<String> before = new HashSet<>();             // the buttons and keyboards there already were
    private boolean busy;                                     // Android may need to ask something: the screen is unlocked

    RemotePair(DisplayActivity a) { this.a = a; }

    /** Android may be asking about the pairing: kiosk mode mustn't lock the screen again yet. */
    boolean busy() { return busy; }

    // ------------------------------------------------------------------ before searching
    void open() {
        if (bt == null) { a.toast("This tablet has no Bluetooth"); return; }
        String[] missing = missing();
        if (missing.length > 0 && Kiosk.owner(a)) {
            Kiosk.allow(a, missing);                          // kiosk mode's device owner needn't ask
            missing = missing();
        }
        if (missing.length > 0) { a.requestPermissions(missing, ASK_ALLOW); return; }
        if (!bt.isEnabled()) {
            try {
                a.startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), ASK_ON);
            } catch (RuntimeException e) {
                a.toast("Turn the tablet's Bluetooth on first");
            }
            return;
        }
        if (Build.VERSION.SDK_INT < 31) {
            // Android 11 finds no Bluetooth devices at all while Location is off, and doesn't say why
            LocationManager lm = (LocationManager) a.getSystemService(Context.LOCATION_SERVICE);
            if (lm != null && !lm.isLocationEnabled()) {
                new AlertDialog.Builder(a).setTitle("Turn Location on")
                        .setMessage("On Android 11, a tablet can only look for Bluetooth devices while its Location is on. "
                                + "RallyDash Trip doesn't use where the tablet is. Turn it on, come back, and try again.")
                        .setPositiveButton("Location settings", (d, w) -> a.androidSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                        .setNegativeButton("Cancel", null).show();
                return;
            }
        }
        search();
    }

    private String[] missing() {
        String[] want = Build.VERSION.SDK_INT >= 31
                ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        List<String> m = new ArrayList<>();
        for (String p : want) if (a.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) m.add(p);
        return m.toArray(new String[0]);
    }

    /** Android's answer about the permission. */
    void allowed() {
        if (missing().length == 0) { open(); return; }
        String what = Build.VERSION.SDK_INT >= 31 ? "Nearby devices" : "Location (precise)";
        new AlertDialog.Builder(a).setTitle("Not allowed")
                .setMessage("To look for a remote, RallyDash Trip needs Android's \"" + what + "\" permission. If Android no longer "
                        + "asks, allow it in Android's settings › Apps › RallyDash Trip › Permissions. Or pair the remote in "
                        + "Android's Bluetooth settings instead.")
                .setPositiveButton("Android's Bluetooth", (d, w) -> a.androidSettings(Settings.ACTION_BLUETOOTH_SETTINGS))
                .setNegativeButton("Cancel", null).show();
    }

    /** Back from Android's "Turn on Bluetooth?". */
    void turnedOn(boolean yes) {
        if (yes) open();
    }

    // ------------------------------------------------------------------ the list
    private void search() {
        close();
        devices.clear();
        rows.clear();
        searches = 0;
        TextView top = label("Put the remote in pairing mode: its leaflet says how, and a light usually flashes. Then tap it here "
                + "when it appears.\n\nSearching…");
        ListView lv = new ListView(a);
        lv.setBackgroundColor(DisplayActivity.DARK);
        lv.setDivider(new ColorDrawable(DisplayActivity.RULE));
        lv.setDividerHeight(2);
        lv.addHeaderView(top, null, false);
        adapter = new ArrayAdapter<String>(a, android.R.layout.simple_list_item_1, rows) {
            @Override
            public View getView(int pos, View cv, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, cv, parent);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
                t.setTextColor(DisplayActivity.AMBER);
                t.setPadding(44, 34, 44, 34);
                return t;
            }
        };
        lv.setAdapter(adapter);
        lv.setOnItemClickListener((parent, v, pos, id) -> {
            int i = pos - 1;                                  // the words at the top are the first row
            if (i >= 0 && i < devices.size()) pair(devices.get(i));
        });
        Set<BluetoothDevice> bonded = bt.getBondedDevices();
        if (bonded != null) for (BluetoothDevice d : bonded) if (remoteLike(d) || input(d, null) != null) seen(d, null);
        AlertDialog d = new AlertDialog.Builder(a).setTitle("Pair a Bluetooth remote").setView(lv)
                .setNeutralButton("Android's Bluetooth…", (x, w) -> a.androidSettings(Settings.ACTION_BLUETOOTH_SETTINGS))
                .setNegativeButton("Close", null).create();
        d.setOnDismissListener(x -> { if (list == d) { list = null; stopSearch(); } });
        list = d;
        text = top;
        listen();
        d.show();
        startSearch();
    }

    private void startSearch() {
        searches++;
        if (!bt.startDiscovery() && text != null) text.setText("Android wouldn't search just now. Close this and try again, or use Android's Bluetooth.");
    }

    private void stopSearch() {
        bt.cancelDiscovery();
        if (chosen == null) unlisten();
    }

    /** Rows are only ever added at the end, so a finger on its way to one doesn't land on another. */
    private void seen(BluetoothDevice d, String told) {
        if (d == null) return;
        String name = told != null && !told.trim().isEmpty() ? told.trim() : d.getName();
        boolean named = name != null && !name.trim().isEmpty();
        if (!named && !remoteLike(d)) return;                 // the many nameless things around: not a remote
        String row = (named ? name.trim() : "No name (" + d.getAddress() + ")")
                + (d.getBondState() == BluetoothDevice.BOND_BONDED ? input(d, null) != null ? "  ·  paired, connected" : "  ·  paired"
                : remoteLike(d) ? "  ·  remote or keyboard" : "");
        int i = devices.indexOf(d);
        if (i < 0) {
            devices.add(d);
            rows.add(row);
        } else {
            rows.set(i, row);
        }
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private static boolean remoteLike(BluetoothDevice d) {
        BluetoothClass c = d.getBluetoothClass();
        return c != null && c.getMajorDeviceClass() == BluetoothClass.Device.Major.PERIPHERAL;
    }

    // ------------------------------------------------------------------ pairing
    private void pair(BluetoothDevice d) {
        chosen = d;                                           // first: closing the list then leaves the receiver on
        before = inputs();
        if (list != null) list.dismiss();
        bt.cancelDiscovery();                                 // pairing often fails during a search
        text = label("");
        AlertDialog p = new AlertDialog.Builder(a).setTitle(nameOf(d)).setView(text)
                .setNeutralButton("Android's Bluetooth…", (x, w) -> a.androidSettings(Settings.ACTION_BLUETOOTH_SETTINGS))
                .setPositiveButton("Done", null).create();
        p.setOnDismissListener(x -> { if (progress == p) finish(); });
        // the buttons, as they're pressed: shown here, and not allowed to press this box's own
        p.setOnKeyListener((x, code, e) -> {
            InputDevice in = e.getDevice();
            if (in == null || !in.isExternal()) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0 && ready) {
                say(readyText() + "\n\n✓ " + KeyEvent.keyCodeToString(code).replaceFirst("^KEYCODE_", "").replace('_', ' '));
            }
            return true;
        });
        bonded = ready = false;
        progress = p;
        p.show();
        if (d.getBondState() == BluetoothDevice.BOND_BONDED) { paired(); return; }
        say("Pairing…\n\nIf Android asks, tap Pair.");
        busy = true;
        a.unlockForAndroid();                                 // its question can't show over a locked screen
        handler.postDelayed(pairSlow, PAIR_MS);
        if (!d.createBond()) failed();
    }

    private boolean bonded, ready;
    private final Runnable pairSlow = this::failed;

    private void failed() {
        handler.removeCallbacks(pairSlow);
        say("It didn't pair.\n\nPut the remote in pairing mode again, close to the tablet, and try once more. If it has been paired with "
                + "another phone or tablet, turn Bluetooth off on that one first.");
        settle();
    }

    private void paired() {
        bonded = true;                                        // even if it took so long that we'd said it hadn't
        handler.removeCallbacks(pairSlow);
        settle();
        say("Paired. Connecting…");
        long until = System.nanoTime() + CONNECT_MS * 1_000_000;
        BluetoothDevice d = chosen;
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (progress == null || chosen != d) return;
                InputDevice in = input(d, before);
                if (in != null) {
                    ready = true;
                    say((in.getSources() & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD ? readyText()
                            : "It's connected, but it acts as a mouse or a finger on the screen, not as buttons. RallyDash can't use that kind. "
                            + "If it has more than one mode, try another.");
                    return;
                }
                if (System.nanoTime() > until)
                    say("Paired, but not connected yet.\n\nPress a button on the remote to wake it. If nothing happens, open Android's "
                            + "Bluetooth and tap the remote there; if that doesn't help, forget it there and pair it again.");
                handler.postDelayed(this, 500);               // keeps looking: a button press may wake it
            }
        });
    }

    private String readyText() {
        return "Connected.\n\nPress each of its buttons: each one that RallyDash can use shows here. Then tap Done, and choose what they do "
                + "in SET › Remote buttons.";
    }

    /** Android has nothing more to ask: kiosk mode's lock goes back on. */
    private void settle() {
        if (!busy) return;
        busy = false;
        a.lockAgain();
    }

    private void finish() {
        progress = null;
        chosen = null;
        handler.removeCallbacksAndMessages(null);
        unlisten();
        settle();
    }

    /** The app is closing, or starting again. */
    void close() {
        AlertDialog l = list, p = progress;
        list = progress = null;                               // so their own tidying up, later, leaves a new search alone
        chosen = null;
        if (l != null) l.dismiss();
        if (p != null) p.dismiss();
        stopLooking();
        unlisten();
        handler.removeCallbacksAndMessages(null);
        settle();
    }

    private void stopLooking() {
        if (listening) bt.cancelDiscovery();
    }

    // ------------------------------------------------------------------ what Android says
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        @SuppressWarnings("deprecation")
        public void onReceive(Context c, Intent i) {
            String what = String.valueOf(i.getAction());
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (BluetoothDevice.ACTION_FOUND.equals(what) || BluetoothDevice.ACTION_NAME_CHANGED.equals(what)) {
                if (list != null) seen(d, i.getStringExtra(BluetoothDevice.EXTRA_NAME));
            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(what)) {
                if (list == null) return;
                if (searches < SEARCHES) startSearch();
                else if (text != null) text.setText("Stopped searching. Close this and open it again to search some more.");
            } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(what) && !bonded && d != null && d.equals(chosen)) {
                int s = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_BONDING);
                if (s == BluetoothDevice.BOND_BONDED) paired();
                else if (s == BluetoothDevice.BOND_NONE) failed();
            }
        }
    };

    private void listen() {
        if (listening) return;
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothDevice.ACTION_NAME_CHANGED);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        // only Android can send these, so no exported flag is needed; "not exported" can keep Bluetooth's own out
        a.registerReceiver(receiver, f);
        listening = true;
    }

    private void unlisten() {
        if (!listening) return;
        listening = false;
        a.unregisterReceiver(receiver);
    }

    // ------------------------------------------------------------------ is it a set of buttons yet?
    private static Set<String> inputs() {
        Set<String> s = new HashSet<>();
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && d.isExternal()) s.add(d.getDescriptor());
        }
        return s;
    }

    /**
     * The remote among Android's buttons and keyboards: by its name, or (with the ones there were before) the one that's
     * new. A remote can show as several, such as a mouse and a keyboard: the keyboard is the one wanted.
     */
    private static InputDevice input(BluetoothDevice d, Set<String> before) {
        String name = d.getName();
        InputDevice other = null;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice in = InputDevice.getDevice(id);
            if (in == null || !in.isExternal()) continue;
            if (!sameName(name, in.getName()) && (before == null || before.contains(in.getDescriptor()))) continue;
            if ((in.getSources() & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD) return in;
            other = in;
        }
        return other;
    }

    /** Android adds words to the remote's name, such as "N27 Keyboard" or "N27 Consumer Control". */
    static boolean sameName(String remote, String input) {
        if (remote == null || input == null || remote.trim().isEmpty()) return false;
        return input.trim().toLowerCase(Locale.ROOT).startsWith(remote.trim().toLowerCase(Locale.ROOT));
    }

    // ------------------------------------------------------------------ small things
    private static String nameOf(BluetoothDevice d) {
        String n = d.getName();
        return n == null || n.trim().isEmpty() ? "The remote" : n.trim();
    }

    private void say(String s) {
        if (text != null) text.setText(s);
    }

    private TextView label(String s) {
        TextView t = new TextView(a);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        t.setTextColor(DisplayActivity.AMBER);
        t.setPadding(48, 28, 48, 28);
        t.setText(s);
        return t;
    }
}
