package uk.co.rallytracker.dash;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.function.BooleanSupplier;

import uk.co.rallytracker.dash.core.BtPairing;
import uk.co.rallytracker.dash.core.Log;

/** This phone's Bluetooth, for finding and pairing the car's adapters from RallyDash's pages (2.29.0). */
@SuppressLint("MissingPermission")      // notReady() checks them first
final class BtRadio implements BtPairing.Radio {
    private static final int LE_MS = 5000, ROUND_MS = 15_000, PAIR_MS = 40_000;

    private final Context ctx;
    private final Object lock = new Object();
    private boolean roundOver;                           // guarded by lock, as is bond
    private int bond;                                    // 0 waiting, else BOND_BONDED or BOND_NONE

    BtRadio(Context ctx) { this.ctx = ctx; }

    @Override
    public String notReady() {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null) return "This phone has no Bluetooth.";
        String[] want = Build.VERSION.SDK_INT >= 31 ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        for (String p : want)
            if (ctx.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED)
                return "Not allowed to use Bluetooth: open RallyDash on the controller phone and allow "
                        + (Build.VERSION.SDK_INT >= 31 ? "Nearby devices." : "Location.");
        if (!a.isEnabled()) return "Bluetooth is off on the controller phone: switch it on, then search again.";
        if (Build.VERSION.SDK_INT < 31) {
            // Android 11 finds nothing at all while Location is off, and doesn't say why
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm != null && !lm.isLocationEnabled()) return "Location is off on the controller phone, and Android can't search without it: switch it on.";
        }
        return null;
    }

    @Override
    public void search(BtPairing.Found found, BooleanSupplier wanted) throws IOException {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        Set<BluetoothDevice> paired = a.getBondedDevices();
        if (paired != null) for (BluetoothDevice d : paired) tell(found, d, null, false);
        lowEnergy(a, found, wanted);
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            @SuppressWarnings("deprecation")
            public void onReceive(Context c, Intent i) {
                if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(i.getAction())) {
                    synchronized (lock) { roundOver = true; lock.notifyAll(); }
                    return;
                }
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d != null) tell(found, d, i.getStringExtra(BluetoothDevice.EXTRA_NAME), d.getType() == BluetoothDevice.DEVICE_TYPE_LE);
            }
        };
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothDevice.ACTION_NAME_CHANGED);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        // only Android can send these, so no exported flag is needed; "not exported" can keep Bluetooth's own out
        ctx.registerReceiver(r, f);
        try {
            // twice: the engine link may have been in the middle of trying to connect, which spoils the first
            for (int round = 0; round < 2; round++) {
                synchronized (lock) {
                    if (!wanted.getAsBoolean()) return;
                    roundOver = false;
                }
                if (!a.startDiscovery()) throw new IOException("Android wouldn't search just now. Try again in a minute.");
                long until = System.nanoTime() + ROUND_MS * 1_000_000L;
                synchronized (lock) { while (wanted.getAsBoolean() && !roundOver && left(until) > 0) lock.wait(left(until)); }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            a.cancelDiscovery();
            ctx.unregisterReceiver(r);
        }
    }

    private void lowEnergy(BluetoothAdapter a, BtPairing.Found found, BooleanSupplier wanted) {
        BluetoothLeScanner sc = a.getBluetoothLeScanner();
        if (sc == null) return;
        ScanCallback cb = new ScanCallback() {
            @Override
            public void onScanResult(int type, ScanResult r) {
                String n = r.getScanRecord() == null ? null : r.getScanRecord().getDeviceName();
                tell(found, r.getDevice(), n, true);
            }
        };
        try {
            sc.startScan(cb);
            long until = System.nanoTime() + LE_MS * 1_000_000L;
            synchronized (lock) { while (wanted.getAsBoolean() && left(until) > 0) lock.wait(left(until)); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            Log.w("Bluetooth LE search: " + e.getMessage());      // the classic search may still work
        } finally {
            try { sc.stopScan(cb); } catch (RuntimeException ignored) {}
        }
    }

    private static void tell(BtPairing.Found found, BluetoothDevice d, String told, boolean le) {
        String n = told != null && !told.isEmpty() ? told : d.getName();
        found.device(d.getAddress(), n, le, d.getBondState() == BluetoothDevice.BOND_BONDED);
    }

    /** Whole milliseconds left, never rounded down to 0 (which would wait for ever). */
    private static long left(long until) {
        long ns = until - System.nanoTime();
        return ns <= 0 ? 0 : ns / 1_000_000 + 1;
    }

    @Override
    public void stopSearch() {
        synchronized (lock) { lock.notifyAll(); }
    }

    @Override
    public BtPairing.Result pair(String address, String pin, Runnable asking) throws IOException {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        a.cancelDiscovery();                             // pairing often fails during a search
        BluetoothDevice dev = a.getRemoteDevice(address);
        if (dev.getBondState() == BluetoothDevice.BOND_BONDED) return BtPairing.Result.PAIRED;
        boolean[] pinAsked = {false};
        synchronized (lock) { bond = 0; }
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            @SuppressWarnings("deprecation")
            public void onReceive(Context c, Intent i) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d == null || !address.equals(d.getAddress())) return;
                if (BluetoothDevice.ACTION_PAIRING_REQUEST.equals(i.getAction())) {
                    int how = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1);
                    if (how == BluetoothDevice.PAIRING_VARIANT_PIN && d.setPin(pin.getBytes(StandardCharsets.UTF_8))) {
                        synchronized (lock) { pinAsked[0] = true; }
                        if (isOrderedBroadcast()) abortBroadcast();      // answered: Android needn't ask on the screen
                    } else {
                        asking.run();
                    }
                    return;
                }
                int s = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0);
                if (s == BluetoothDevice.BOND_BONDED || s == BluetoothDevice.BOND_NONE)
                    synchronized (lock) { bond = s; lock.notifyAll(); }
            }
        };
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_PAIRING_REQUEST);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.setPriority(999);                              // before Android's own question
        ctx.registerReceiver(r, f);
        try {
            Thread.sleep(700);                           // a search just stopped, or the PIN before this one just refused
            if (!dev.createBond()) return BtPairing.Result.FAILED;
            long until = System.nanoTime() + PAIR_MS * 1_000_000L;
            synchronized (lock) {
                while (bond == 0 && left(until) > 0) lock.wait(left(until));
                if (bond == BluetoothDevice.BOND_BONDED) { Log.i("Bluetooth: paired with " + dev.getName()); return BtPairing.Result.PAIRED; }
                // asked for a PIN, then said no: that PIN was wrong. Anything else isn't about the PIN
                return bond == BluetoothDevice.BOND_NONE && pinAsked[0] ? BtPairing.Result.WRONG_PIN : BtPairing.Result.FAILED;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return BtPairing.Result.FAILED;
        } finally {
            ctx.unregisterReceiver(r);
        }
    }
}
