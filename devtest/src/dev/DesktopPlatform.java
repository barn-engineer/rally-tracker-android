package dev;

import uk.co.rallytracker.dash.core.*;
import java.io.*;
import java.net.*;
import java.util.*;

/** Runs the engine on a plain computer: assets from the source tree, the simulator as the only link. */
public final class DesktopPlatform implements Platform {
    final File files, logs, web;
    public DesktopPlatform(File files, File web) {
        this.files = files; this.logs = new File(files, "logs"); this.web = web;
        files.mkdirs();
    }
    public File filesDir() { return files; }
    public File logDir() { return logs; }
    public byte[] asset(String p) throws IOException { return java.nio.file.Files.readAllBytes(new File(web, p).toPath()); }
    public String localIp() { return "127.0.0.1"; }
    public Map<String, Object> battery = null;
    public Map<String, Object> battery() { return battery; }
    public boolean networkUp() { return true; }
    public List<Map<String, Object>> btDevices() {
        return Collections.singletonList(Json.obj("name", "HC-05", "address", "98:D3:31:F5:12:34"));
    }
    public List<Map<String, Object>> usbDevices() { return new ArrayList<>(Arrays.asList(Json.obj("name", "u-blox GNSS receiver (Cdc) 1546:01a8", "id", "1546:01a8"), Json.obj("name", "USB-Serial Controller (Ch34x) 1a86:7523", "id", "1a86:7523"))); }
    public Transport.Factory transports() {
        return c -> {
            if (c.link.equals("off")) return null;
            if (c.link.equals("sim")) return new SimTransport(c.launchByte);
            throw new IOException("no " + c.link + " on this computer");
        };
    }
    /** An external receiver, simulated: a 10 Hz GPS at 38400 baud whichever source is chosen. */
    public Transport.Factory gpsTransports() {
        return c -> new SimNmeaTransport(38400, c.gpsSource.equals("usb") ? c.gpsBaud : 38400, 10);
    }
    public List<Map<String, Object>> bleScan(int ms) {
        return new ArrayList<>(Arrays.asList(Json.obj("name", "IOS-Vlink", "address", "C0:01:02:03:04:05")));
    }
    public void settingsChanged(Config c) {}
}
