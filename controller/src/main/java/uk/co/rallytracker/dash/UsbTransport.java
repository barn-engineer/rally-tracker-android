package uk.co.rallytracker.dash;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.Build;

import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.driver.UsbSerialProber;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import uk.co.rallytracker.dash.core.Transport;

/**
 * A USB serial adapter (CH340, CP2102, FTDI, PL2303) on the tablet's USB port, through an OTG cable: the Speeduino's
 * adapter, a USB GPS receiver, or (2.23.0) a CAN bus adapter. With both plugged in (through a hub) each finds its own by listening: a GPS talks
 * all the time, the Speeduino's adapter is silent until asked. Or name them in Settings by vendor:product id.
 */
final class UsbTransport implements Transport {
    static final String ACTION_PERMISSION = "uk.co.rallytracker.dash.USB_PERMISSION";
    enum Role { ECU, GPS, CAN }

    /** Never open: opening an Arduino's own USB port resets it (the Speeduino would stop). */
    static final int[] ARDUINO_VIDS = {0x2341, 0x2A03, 0x1B4F};
    /** USB-to-CAN adapters known by their USB ids: the two CANables (slcan firmware). Never picked as a GPS or the Speeduino's. */
    static final Set<String> CAN_IDS = new HashSet<>(java.util.Arrays.asList("ad50:60c4", "16d0:117e"));
    private static final Set<String> claimed = new HashSet<>();
    private static final Object probing = new Object();

    private final Context ctx;
    private final int baud;
    private final Role role;
    private final String want;
    private UsbSerialPort port;
    private String claim;
    private String name = "USB";
    private final byte[] chunk = new byte[4096];
    private int chunkLen, chunkPos;

    UsbTransport(Context ctx, int baud, Role role, String want) {
        this.ctx = ctx;
        this.baud = baud;
        this.role = role;
        this.want = want == null ? "" : want.trim().toLowerCase(Locale.ROOT);
    }

    static List<UsbSerialDriver> drivers(Context ctx) {
        UsbManager m = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        return UsbSerialProber.getDefaultProber().findAllDrivers(m);
    }

    static String id(UsbDevice u) {
        return String.format(Locale.ROOT, "%04x:%04x", u.getVendorId(), u.getProductId());
    }

    static String describe(UsbSerialDriver d) {
        String kind = d.getClass().getSimpleName().replace("SerialDriver", "");
        UsbDevice u = d.getDevice();
        String product = u.getProductName() != null ? u.getProductName() : "";
        return (product.isEmpty() ? kind : product + " (" + kind + ")") + " " + id(u);
    }

    static boolean isArduino(UsbDevice u) {
        for (int v : ARDUINO_VIDS) if (u.getVendorId() == v) return true;
        return false;
    }

    static String claimedBy(UsbDevice u) {
        synchronized (claimed) {
            return claimed.contains(u.getDeviceName()) ? "in use" : null;
        }
    }

    @Override
    public void open() throws IOException {
        UsbManager m = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        synchronized (probing) {
            List<UsbSerialDriver> free = new ArrayList<>();
            for (UsbSerialDriver d : drivers(ctx)) {
                UsbDevice u = d.getDevice();
                if (claimedBy(u) != null) continue;
                if (!want.isEmpty() && !id(u).equals(want) && !u.getDeviceName().equalsIgnoreCase(want)) continue;
                if (want.isEmpty() && role != Role.ECU && isArduino(u)) continue;
                if (want.isEmpty() && role != Role.CAN && CAN_IDS.contains(id(u))) continue;
                free.add(d);
            }
            String what = role == Role.GPS ? "USB GPS" : role == Role.CAN ? "USB CAN adapter" : "USB serial adapter";
            if (free.isEmpty()) {
                throw new IOException(want.isEmpty() ? "No " + what + " plugged in (it needs an OTG cable)"
                        : "The " + what + " " + want + " is not plugged in");
            }
            if (role == Role.CAN && free.size() > 1) {
                // several: the one known to be a CAN adapter. Never guess: the others may be the Speeduino's or a GPS
                UsbSerialDriver known = null;
                for (UsbSerialDriver d : free) if (known == null && CAN_IDS.contains(id(d.getDevice()))) known = d;
                if (known == null) throw new IOException("choose which USB adapter is the CAN one (Settings, Engine link)");
                free.clear();
                free.add(known);
            }
            for (UsbSerialDriver d : free) {
                if (!m.hasPermission(d.getDevice())) {
                    int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
                    Intent i = new Intent(ACTION_PERMISSION).setPackage(ctx.getPackageName());
                    m.requestPermission(d.getDevice(), PendingIntent.getBroadcast(ctx, 0, i, flags));
                    throw new IOException("Allow RallyDash to use " + describe(d) + " (on the tablet's screen)");
                }
            }
            UsbSerialDriver pick = free.get(0);
            if (free.size() > 1) {
                // two or more: the GPS is the one that talks unasked, the Speeduino's adapter the one that doesn't
                UsbSerialDriver fallback = null;
                pick = null;
                for (UsbSerialDriver d : free) {
                    Boolean talks = talks(m, d);
                    if (talks == null) continue;
                    if (talks == (role == Role.GPS)) {
                        pick = d;
                        break;
                    }
                    if (fallback == null) fallback = d;
                }
                if (pick == null) {
                    if (role == Role.GPS) throw new IOException("None of the USB adapters sends GPS sentences");
                    pick = fallback != null ? fallback : free.get(0);
                }
            }
            name = "USB " + describe(pick);
            UsbDeviceConnection c = m.openDevice(pick.getDevice());
            if (c == null) throw new IOException("Cannot open " + name);
            UsbSerialPort p = pick.getPorts().get(0);
            try {
                p.open(c);
                p.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE);
            } catch (IOException | RuntimeException e) {
                try { p.close(); } catch (IOException ignored) {}
                throw new IOException("Cannot set up " + name + ": " + e.getMessage());
            }
            port = p;
            claim = pick.getDevice().getDeviceName();
            synchronized (claimed) {
                claimed.add(claim);
            }
            chunkLen = chunkPos = 0;
        }
    }

    /** Does it send anything within 1.2 s without being asked? null when it cannot be opened. */
    private Boolean talks(UsbManager m, UsbSerialDriver d) {
        UsbDeviceConnection c = m.openDevice(d.getDevice());
        if (c == null) return null;
        UsbSerialPort p = d.getPorts().get(0);
        try {
            p.open(c);
            p.setParameters(role == Role.GPS ? baud : 9600, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE);
            byte[] b = new byte[4096];
            long end = System.currentTimeMillis() + 1200;
            while (System.currentTimeMillis() < end) {
                if (p.read(b, 200) > 0) return true;
            }
            return false;
        } catch (IOException | RuntimeException e) {
            return null;
        } finally {
            try { p.close(); } catch (IOException ignored) {}
        }
    }

    @Override
    public int read(byte[] dst, int timeoutMs) throws IOException {
        if (port == null) throw new IOException("not open");
        if (chunkPos >= chunkLen) {
            // the library wants a buffer at least one USB packet long: read into ours and hand out from it
            int n;
            try {
                n = port.read(chunk, Math.max(1, timeoutMs));
            } catch (IOException e) {
                throw new IOException("USB adapter unplugged? " + e.getMessage());
            }
            if (n <= 0) return 0;
            chunkLen = n;
            chunkPos = 0;
        }
        int n = Math.min(dst.length, chunkLen - chunkPos);
        System.arraycopy(chunk, chunkPos, dst, 0, n);
        chunkPos += n;
        return n;
    }

    @Override
    public void write(byte[] data) throws IOException {
        if (port == null) throw new IOException("not open");
        port.write(data, 200);
    }

    @Override
    public void drain() throws IOException {
        chunkLen = chunkPos = 0;
        if (port == null) return;
        for (int i = 0; i < 20 && port.read(chunk, 5) > 0; i++) {
            // throw away what is already waiting
        }
    }

    @Override
    public void close() {
        try {
            if (port != null) port.close();
        } catch (IOException ignored) {
        }
        port = null;
        if (claim != null) {
            synchronized (claimed) {
                claimed.remove(claim);
            }
            claim = null;
        }
    }

    @Override
    public String name() {
        return name;
    }
}
