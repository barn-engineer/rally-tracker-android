package uk.co.rallytracker.dash;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import com.hoho.android.usbserial.driver.UsbSerialDriver;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import uk.co.rallytracker.dash.core.BtPairing;
import uk.co.rallytracker.dash.core.Config;
import uk.co.rallytracker.dash.core.Json;
import uk.co.rallytracker.dash.core.Platform;
import uk.co.rallytracker.dash.core.SimTransport;
import uk.co.rallytracker.dash.core.Transport;

final class AndroidPlatform implements Platform {
    private final Context ctx;
    private final BtPairing pairing;

    AndroidPlatform(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        pairing = new BtPairing(new BtRadio(this.ctx));
    }

    @Override public File filesDir() { return ctx.getFilesDir(); }

    /** Android/data/uk.co.rallytracker.dash/files/logs: reachable from a computer over USB, kept until uninstalled. */
    @Override
    public File logDir() {
        File ext = ctx.getExternalFilesDir(null);
        return new File(ext != null ? ext : ctx.getFilesDir(), "logs");
    }

    @Override
    public byte[] asset(String path) throws IOException {
        try (InputStream in = ctx.getAssets().open("web/" + path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    /** The address other devices on the car's Wi-Fi use: the first private IPv4 address on an interface that is up. */
    @Override
    public String localIp() {
        return uk.co.rallytracker.dash.net.NetInfo.ip();
    }

    @Override
    public boolean networkUp() {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        Network n = cm.getActiveNetwork();
        NetworkCapabilities c = n == null ? null : cm.getNetworkCapabilities(n);
        return c != null && (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                || c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR));
    }

    @SuppressWarnings("deprecation")
    @Override
    public Map<String, Object> network() {
        boolean wifi = false, mobile = false;
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm != null) {
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities c = cm.getNetworkCapabilities(n);
                if (c == null) continue;
                if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) wifi = true;
                if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) mobile = true;
            }
        }
        return Json.obj("hotspot", hotspotOn(), "wifi", wifi, "mobile", mobile);
    }

    /**
     * Whether this phone's hotspot is on. Android's own answer where it still gives it to apps; otherwise a hotspot's
     * network interface with a local address (ap0, swlan0, softap0, a second wlan).
     */
    private boolean hotspotOn() {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            Object r = wm.getClass().getMethod("isWifiApEnabled").invoke(wm);
            if (r instanceof Boolean) return (Boolean) r;
        } catch (Exception | LinkageError ignored) {
        }
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String n = ni.getName();
                if (!ni.isUp() || n.equals("wlan0") || !uk.co.rallytracker.dash.net.NetInfo.hotspot(n)) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @Override
    public Map<String, Object> battery() { return uk.co.rallytracker.dash.net.Battery.read(ctx); }

    @SuppressLint("MissingPermission")
    @Override
    public List<Map<String, Object>> btDevices() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a == null || !a.isEnabled()) return out;
            for (BluetoothDevice d : a.getBondedDevices()) out.add(Json.obj("name", d.getName(), "address", d.getAddress()));
        } catch (SecurityException ignored) {
            // Nearby devices not allowed yet
        }
        return out;
    }

    @Override public BtPairing bluetooth() { return pairing; }

    @Override
    public List<Map<String, Object>> usbDevices() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (UsbSerialDriver d : UsbTransport.drivers(ctx)) {
                out.add(Json.obj("name", UsbTransport.describe(d), "id", UsbTransport.id(d.getDevice())));
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    @Override
    public Transport.Factory transports() {
        return c -> {
            switch (c.link) {
                case "bluetooth": return new BtTransport(c.btDevice, false);
                case "usb": return new UsbTransport(ctx, c.baud, UsbTransport.Role.ECU, c.usbDevice);
                case "can": return new UsbTransport(ctx, c.baud, UsbTransport.Role.CAN, c.canDevice);
                case "sim": return new SimTransport(c.launchByte);
                case "obd":
                    // "ble:<address>" = a Bluetooth LE adapter found by a scan; otherwise a paired (classic) one
                    return c.obdDevice.startsWith("ble:") ? new BleTransport(ctx, c.obdDevice.substring(4))
                            : new BtTransport(c.obdDevice, false, true);
                default: return null;
            }
        };
    }

    @Override
    public Transport.Factory gpsTransports() {
        return c -> {
            switch (c.gpsSource) {
                case "bluetooth": return new BtTransport(c.gpsBtDevice, true);
                case "usb": return new UsbTransport(ctx, c.gpsBaud > 0 ? c.gpsBaud : 9600, UsbTransport.Role.GPS, c.gpsUsbDevice);
                default: return null;
            }
        };
    }

    @SuppressLint("MissingPermission")
    @Override
    public List<Map<String, Object>> bleScan(int ms) {
        final Map<String, Map<String, Object>> found = new java.util.LinkedHashMap<>();
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled() || a.getBluetoothLeScanner() == null) return new ArrayList<>(found.values());
        android.bluetooth.le.BluetoothLeScanner sc = a.getBluetoothLeScanner();
        android.bluetooth.le.ScanCallback cb = new android.bluetooth.le.ScanCallback() {
            @Override
            public void onScanResult(int type, android.bluetooth.le.ScanResult r) {
                BluetoothDevice d = r.getDevice();
                String n = d.getName();
                if (n == null && r.getScanRecord() != null) n = r.getScanRecord().getDeviceName();
                if (n == null || n.isEmpty()) return;
                synchronized (found) { found.put(d.getAddress(), Json.obj("name", n, "address", d.getAddress(), "rssi", r.getRssi())); }
            }
        };
        try {
            sc.startScan(cb);
            Thread.sleep(ms);
            sc.stopScan(cb);
        } catch (SecurityException e) {
            uk.co.rallytracker.dash.core.Log.w("Bluetooth LE scan not allowed: open RallyDash and allow Nearby devices");
        } catch (InterruptedException ignored) {
        }
        List<Map<String, Object>> out;
        synchronized (found) { out = new ArrayList<>(found.values()); }
        // likely OBD-II adapters first
        out.sort((x, y) -> Boolean.compare(BtPairing.looksLikeObd((String) y.get("name")), BtPairing.looksLikeObd((String) x.get("name"))));
        return out;
    }

    @Override
    public void settingsChanged(Config c) {
        RallyService.settingsChanged(c);
    }
}
