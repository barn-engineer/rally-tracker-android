package uk.co.rallytracker.dash;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;

import uk.co.rallytracker.dash.core.Log;
import uk.co.rallytracker.dash.core.Transport;

/**
 * A Bluetooth LE OBD-II adapter (Vgate iCar Pro BLE, Veepeak BLE, OBDLink CX, the generic ones): an ELM327 behind
 * a "serial port" GATT service. Finds the service by the usual UUIDs, or any service with one characteristic to
 * write to and one that notifies, then behaves like a serial link.
 */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation")
final class BleTransport implements Transport {
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    /** {service, notify, write} as the common adapters have them. */
    static final String[][] KNOWN = {
            {"0000fff0-0000-1000-8000-00805f9b34fb", "0000fff1-0000-1000-8000-00805f9b34fb", "0000fff2-0000-1000-8000-00805f9b34fb"},
            {"000018f0-0000-1000-8000-00805f9b34fb", "00002af0-0000-1000-8000-00805f9b34fb", "00002af1-0000-1000-8000-00805f9b34fb"},
            {"0000ffe0-0000-1000-8000-00805f9b34fb", "0000ffe1-0000-1000-8000-00805f9b34fb", "0000ffe1-0000-1000-8000-00805f9b34fb"},
            {"e7810a71-73ae-499d-8c15-faa9aef0c3f2", "bef8d6c9-9c21-4c9e-b632-bd58c1009f9f", "bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"}};

    private final Context ctx;
    private final String address;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic tx, rx;
    private String name;
    private final Object lock = new Object();
    private int state;                  // 0 connecting, 1 connected, 2 services found, 3 ready, -1 failed
    private boolean writeDone = true;
    private int mtu = 23;
    private byte[] buf = new byte[4096];
    private int len;
    private IOException failed;

    BleTransport(Context ctx, String address) {
        this.ctx = ctx.getApplicationContext();
        this.address = address;
        this.name = "Bluetooth LE " + address;
    }

    private final BluetoothGattCallback cb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            synchronized (lock) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    state = 1;
                    g.discoverServices();
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    failed = new IOException("the adapter disconnected" + (status != 0 ? " (status " + status + ")" : ""));
                    state = -1;
                }
                lock.notifyAll();
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            synchronized (lock) {
                state = status == BluetoothGatt.GATT_SUCCESS ? 2 : -1;
                if (state < 0) failed = new IOException("could not read the adapter's services (status " + status + ")");
                lock.notifyAll();
            }
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            synchronized (lock) {
                state = 3;
                lock.notifyAll();
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int m, int status) {
            synchronized (lock) {
                if (status == BluetoothGatt.GATT_SUCCESS) mtu = m;
                lock.notifyAll();
            }
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            synchronized (lock) {
                writeDone = true;
                lock.notifyAll();
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            received(c.getValue());
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            received(value);
        }
    };

    private void received(byte[] v) {
        if (v == null) return;
        synchronized (lock) {
            if (len + v.length > buf.length) {
                if (len + v.length > 65536) len = 0;
                else buf = Arrays.copyOf(buf, Math.max(buf.length * 2, len + v.length));
            }
            System.arraycopy(v, 0, buf, len, v.length);
            len += v.length;
            lock.notifyAll();
        }
    }

    private void waitFor(int want, long ms, String what) throws IOException {
        long end = System.currentTimeMillis() + ms;
        synchronized (lock) {
            while (state < want) {
                if (state < 0) throw failed != null ? failed : new IOException(what + " failed");
                long left = end - System.currentTimeMillis();
                if (left <= 0) throw new IOException("timed out " + what);
                try { lock.wait(left); } catch (InterruptedException e) { throw new IOException("stopped"); }
            }
        }
    }

    @Override
    public void open() throws IOException {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) throw new IOException("Bluetooth is off");
        BluetoothDevice d;
        try {
            d = a.getRemoteDevice(address);
            if (d.getName() != null) name = d.getName() + " (Bluetooth LE)";
        } catch (IllegalArgumentException e) {
            throw new IOException("not a Bluetooth address: " + address);
        } catch (SecurityException e) {
            throw new IOException("Bluetooth not allowed: open RallyDash and allow Nearby devices");
        }
        synchronized (lock) { state = 0; failed = null; len = 0; }
        gatt = d.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) throw new IOException("cannot connect to " + name);
        waitFor(1, 15000, "connecting to " + name + " (is it plugged in, and not connected to another app?)");
        waitFor(2, 10000, "reading the adapter's services");
        if (!choose()) throw new IOException(name + " has no serial service an ELM327 would use: is it an OBD-II adapter?");
        gatt.setCharacteristicNotification(rx, true);
        BluetoothGattDescriptor cccd = rx.getDescriptor(CCCD);
        if (cccd != null) {
            boolean indicate = (rx.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0;
            cccd.setValue(indicate ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            gatt.writeDescriptor(cccd);
            waitFor(3, 5000, "turning on notifications");
        } else {
            synchronized (lock) { state = 3; }
        }
        gatt.requestMtu(185);
        try { Thread.sleep(300); } catch (InterruptedException ignored) {}
        Log.i("OBD: connected to " + name + " (service " + rx.getService().getUuid() + ")");
    }

    /** The adapter's serial characteristics: a known pair, or any write + notify pair in one service. */
    private boolean choose() {
        for (String[] k : KNOWN) {
            BluetoothGattService s = gatt.getService(UUID.fromString(k[0]));
            if (s == null) continue;
            BluetoothGattCharacteristic n = s.getCharacteristic(UUID.fromString(k[1])), w = s.getCharacteristic(UUID.fromString(k[2]));
            if (n != null && w != null) {
                rx = n;
                tx = w;
                return true;
            }
        }
        for (BluetoothGattService s : gatt.getServices()) {
            String u = s.getUuid().toString();
            if (u.startsWith("00001800") || u.startsWith("00001801") || u.startsWith("0000180a")) continue;   // generic ones
            BluetoothGattCharacteristic n = null, w = null;
            for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                int p = c.getProperties();
                if (n == null && (p & (BluetoothGattCharacteristic.PROPERTY_NOTIFY | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) n = c;
                if (w == null && (p & (BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) w = c;
            }
            if (n != null && w != null) {
                rx = n;
                tx = w;
                return true;
            }
        }
        return false;
    }

    @Override
    public int read(byte[] dst, int timeoutMs) throws IOException {
        long end = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (len == 0) {
                if (state < 0) throw failed != null ? failed : new IOException("disconnected");
                long left = end - System.currentTimeMillis();
                if (left <= 0) return 0;
                try { lock.wait(left); } catch (InterruptedException e) { return 0; }
            }
            int n = Math.min(dst.length, len);
            System.arraycopy(buf, 0, dst, 0, n);
            System.arraycopy(buf, n, buf, 0, len - n);
            len -= n;
            return n;
        }
    }

    @Override
    public void write(byte[] data) throws IOException {
        boolean noResp = (tx.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) == 0;
        int chunk = Math.max(20, mtu - 3);
        for (int i = 0; i < data.length; i += chunk) {
            byte[] part = Arrays.copyOfRange(data, i, Math.min(data.length, i + chunk));
            synchronized (lock) {
                if (state < 0) throw failed != null ? failed : new IOException("disconnected");
                writeDone = false;
            }
            tx.setWriteType(noResp ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            tx.setValue(part);
            if (!gatt.writeCharacteristic(tx)) {
                try { Thread.sleep(20); } catch (InterruptedException ignored) {}
                if (!gatt.writeCharacteristic(tx)) throw new IOException("could not send to the adapter");
            }
            long end = System.currentTimeMillis() + 1000;
            synchronized (lock) {
                while (!writeDone && System.currentTimeMillis() < end) {
                    try { lock.wait(50); } catch (InterruptedException e) { break; }
                }
            }
        }
    }

    @Override
    public void drain() {
        synchronized (lock) { len = 0; }
    }

    @Override
    public void close() {
        BluetoothGatt g = gatt;
        gatt = null;
        if (g != null) {
            try {
                g.disconnect();
                g.close();
            } catch (RuntimeException ignored) {
            }
        }
        synchronized (lock) {
            state = -1;
            if (failed == null) failed = new IOException("closed");
            lock.notifyAll();
        }
    }

    @Override
    public String name() {
        return name;
    }
}
