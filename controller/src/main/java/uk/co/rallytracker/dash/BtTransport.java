package uk.co.rallytracker.dash;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Set;
import java.util.UUID;

import uk.co.rallytracker.dash.core.Log;
import uk.co.rallytracker.dash.core.Transport;

/** The HC-05 / HC-06 on the Speeduino's secondary serial, over Bluetooth's serial port profile. */
@SuppressLint("MissingPermission")
final class BtTransport implements Transport {
    static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final String want;
    private final boolean gps, obd;
    private BluetoothSocket sock;
    private InputStream in;
    private OutputStream out;
    private String name = "Bluetooth";
    private Thread reader;
    // bytes received, waiting for read(): a simple growable buffer guarded by "this"
    private byte[] buf = new byte[4096];
    private int len;
    private IOException failed;

    BtTransport(String want, boolean gps) {
        this(want, gps, false);
    }

    /** obd: an ELM327 OBD-II adapter (found by its name when none is chosen). */
    BtTransport(String want, boolean gps, boolean obd) {
        this.want = want == null ? "" : want.trim();
        this.gps = gps;
        this.obd = obd;
    }

    static boolean looksLikeObd(String n) {
        String u = n.toUpperCase(java.util.Locale.ROOT);
        return u.contains("OBD") || u.contains("ELM") || u.contains("VLINK") || u.contains("V-LINK") || u.contains("VGATE")
                || u.contains("ICAR") || u.contains("VEEPEAK") || u.contains("KONNWEI") || u.contains("MAXI") || u.contains("AUTEL");
    }

    static boolean looksLikeGps(String n) {
        String u = n.toUpperCase(java.util.Locale.ROOT);
        return u.contains("GPS") || u.contains("GNSS") || u.contains("GLO") || u.contains("BAD ELF")
                || u.contains("QSTARZ") || u.contains("BT-Q") || u.contains("DUAL XGPS") || u.contains("RACEBOX");
    }

    /**
     * The paired device named in the settings (address or name); otherwise for the engine the first called
     * HC-05 / HC-06, for a GPS the first with GPS (or a known receiver's name) in its name.
     */
    static BluetoothDevice pick(BluetoothAdapter a, String want, boolean gps) throws IOException {
        Set<BluetoothDevice> paired = a.getBondedDevices();
        if (paired == null || paired.isEmpty()) {
            throw new IOException(gps ? "No Bluetooth devices paired: pair the GPS receiver in Android's Bluetooth settings"
                    : "No Bluetooth devices paired: pair the HC-05 in Android's Bluetooth settings (PIN 1234)");
        }
        for (BluetoothDevice d : paired) {
            String n = d.getName() == null ? "" : d.getName();
            if (!want.isEmpty() && (d.getAddress().equalsIgnoreCase(want) || n.equalsIgnoreCase(want))) return d;
        }
        if (!want.isEmpty()) throw new IOException(want + " is not paired with this tablet");
        if (gps) {
            for (BluetoothDevice d : paired) if (d.getName() != null && looksLikeGps(d.getName())) return d;
            throw new IOException("Choose the GPS receiver in Settings (none of the paired devices is called GPS)");
        }
        for (BluetoothDevice d : paired) {
            String n = d.getName() == null ? "" : d.getName().toUpperCase();
            if (n.startsWith("HC-0") || n.startsWith("HC0") || n.contains("SPEEDUINO")) return d;
        }
        throw new IOException("No HC-05 / HC-06 paired: pair it, or choose it in Settings");
    }

    static BluetoothDevice pickObd(BluetoothAdapter a, String want) throws IOException {
        Set<BluetoothDevice> paired = a.getBondedDevices();
        if (paired != null) {
            for (BluetoothDevice d : paired) {
                String n = d.getName() == null ? "" : d.getName();
                if (want.isEmpty() ? looksLikeObd(n) : (d.getAddress().equalsIgnoreCase(want) || n.equalsIgnoreCase(want))) return d;
            }
        }
        throw new IOException(want.isEmpty()
                ? "No OBD-II adapter paired: pair it in Android's Bluetooth settings (PIN 1234 or 0000), or for a Bluetooth LE one, scan for it in Settings"
                : want + " is not paired with this device");
    }

    @Override
    public void open() throws IOException {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null) throw new IOException("This tablet has no Bluetooth");
        if (!a.isEnabled()) throw new IOException("Bluetooth is switched off");
        BluetoothDevice d;
        try {
            d = obd ? pickObd(a, want) : pick(a, want, gps);
        } catch (SecurityException e) {
            throw new IOException("Bluetooth not allowed: open RallyDash and allow Nearby devices");
        }
        name = (d.getName() == null ? "Bluetooth" : d.getName()) + " (" + d.getAddress() + ")";
        a.cancelDiscovery();
        BluetoothSocket s = d.createRfcommSocketToServiceRecord(SPP);
        try {
            s.connect();                    // up to about 12 s when the module is off
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new IOException("Cannot connect to " + name + (gps ? ": is the GPS switched on? (" : obd ? ": is it plugged into the car? (" : ": is the ECU powered? (")
                    + e.getMessage() + ")");
        }
        sock = s;
        in = s.getInputStream();
        out = s.getOutputStream();
        synchronized (this) { len = 0; failed = null; }
        reader = new Thread(this::readLoop, "bt-read");
        reader.setDaemon(true);
        reader.start();
        Log.i("Bluetooth connected to " + name);
    }

    private void readLoop() {
        byte[] b = new byte[1024];
        try {
            while (true) {
                int n = in.read(b);
                if (n < 0) throw new IOException("the module closed the link");
                synchronized (this) {
                    if (len + n > buf.length) {
                        if (len + n > 65536) len = 0;          // nobody is reading: drop the backlog
                        else buf = java.util.Arrays.copyOf(buf, Math.max(buf.length * 2, len + n));
                    }
                    System.arraycopy(b, 0, buf, len, n);
                    len += n;
                    notifyAll();
                }
            }
        } catch (IOException e) {
            synchronized (this) {
                failed = e;
                notifyAll();
            }
        }
    }

    @Override
    public synchronized int read(byte[] dst, int timeoutMs) throws IOException {
        long end = System.currentTimeMillis() + timeoutMs;
        while (len == 0) {
            if (failed != null) throw new IOException("Bluetooth link lost: " + failed.getMessage());
            long left = end - System.currentTimeMillis();
            if (left <= 0) return 0;
            try {
                wait(left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return 0;
            }
        }
        int n = Math.min(dst.length, len);
        System.arraycopy(buf, 0, dst, 0, n);
        System.arraycopy(buf, n, buf, 0, len - n);
        len -= n;
        return n;
    }

    @Override
    public void write(byte[] data) throws IOException {
        synchronized (this) {
            if (failed != null) throw new IOException("Bluetooth link lost: " + failed.getMessage());
        }
        out.write(data);
        out.flush();
    }

    @Override
    public synchronized void drain() {
        len = 0;
    }

    @Override
    public void close() {
        try {
            if (sock != null) sock.close();
        } catch (IOException ignored) {
        }
        sock = null;
    }

    @Override
    public String name() {
        return name;
    }
}
