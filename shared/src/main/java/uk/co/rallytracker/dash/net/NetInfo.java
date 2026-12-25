package uk.co.rallytracker.dash.net;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

/**
 * This device's address on the car's Wi-Fi (or Ethernet), as shown to people for the pages' addresses. That is the
 * car's router's Wi-Fi, or this phone's own hotspot when it is the car's Wi-Fi; never mobile data's address (which
 * can look local too: carriers often use 10.x addresses).
 */
public final class NetInfo {
    private NetInfo() {}

    public static String ip() {
        try {
            String best = null, hotspot = null;
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName();
                if (mobile(n)) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    if (n.startsWith("wlan0") || n.startsWith("eth")) return a.getHostAddress();
                    if (hotspot == null && hotspot(n)) hotspot = a.getHostAddress();
                    if (best == null) best = a.getHostAddress();
                }
            }
            return hotspot != null ? hotspot : best;
        } catch (Exception e) {
            return null;
        }
    }

    /** A hotspot's (or a second Wi-Fi's) interface: the names phones use for it. */
    public static boolean hotspot(String n) {
        return n.startsWith("wlan") || n.startsWith("swlan") || n.startsWith("ap") || n.startsWith("softap")
                || n.startsWith("wigig");
    }

    /** Mobile data, VPNs and the like: not the car's network. */
    public static boolean mobile(String n) {
        return uk.co.rallytracker.dash.core.Beacon.mobile(n);
    }
}
