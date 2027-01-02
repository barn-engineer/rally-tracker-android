package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/** What the engine needs from the device it runs on (Android, or a plain computer in the tests). */
public interface Platform {
    /** Private storage: settings, the trip, the AWS queue and certificates. */
    File filesDir();

    /** Where the engine logs go (on Android: a folder the user can reach over USB). */
    File logDir();

    /** A file from the bundled web pages: "dashboard.html", "fonts/...". */
    byte[] asset(String path) throws IOException;

    /** This device's address on the car's network, or null. */
    String localIp();

    /** Joined to a network (Wi-Fi or other)? */
    boolean networkUp();

    /**
     * 2.17.0: how this phone is connected: {"hotspot": its own hotspot is on, "wifi": joined to a Wi-Fi network,
     * "mobile": mobile data}. Empty where it can't tell (a computer).
     */
    default Map<String, Object> network() { return new java.util.LinkedHashMap<>(); }

    /** 2.21.0: this device's battery: {pct, charging}, or null where it has none or can't tell (a computer). */
    default Map<String, Object> battery() { return null; }

    /** The paired Bluetooth devices: [{name, address}], empty when Bluetooth is off or not allowed. */
    List<Map<String, Object>> btDevices();

    /** 2.29.0: finding and pairing Bluetooth adapters from RallyDash's pages, or null where there's no Bluetooth. */
    default BtPairing bluetooth() { return null; }

    /** USB serial adapters plugged in: [{name, id}]. */
    List<Map<String, Object>> usbDevices();

    /** Makes the link to the Speeduino for the settings (Bluetooth, USB or the simulator). */
    Transport.Factory transports();

    /** Makes the link to an external GPS receiver (gps_source usb or bluetooth; gps_baud is set for USB). */
    Transport.Factory gpsTransports();

    /** Bluetooth LE devices nearby with a name (OBD-II adapters that don't pair), from a scan of about ms. */
    List<Map<String, Object>> bleScan(int ms);

    /** Settings that need the device to act (start or stop GPS, for example) have changed. */
    void settingsChanged(Config c);
}
