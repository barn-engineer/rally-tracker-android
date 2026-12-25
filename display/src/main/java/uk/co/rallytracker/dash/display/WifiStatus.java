package uk.co.rallytracker.dash.display;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import java.util.Locale;

/**
 * 2.17.0: this tablet's Wi-Fi as the app can see it: on or off, connected, the signal, the band, the speed and its
 * address. Android hides the network's name from apps that don't have location access, so the name shown comes
 * from the controller (the car's Wi-Fi, from its settings) when it can.
 */
final class WifiStatus {
    boolean on, connected;
    int rssi = -127, freqMhz, linkMbps;
    String ssid, ip;

    @SuppressWarnings("deprecation")
    static WifiStatus read(Context c) {
        WifiStatus w = new WifiStatus();
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            w.on = wm != null && wm.isWifiEnabled();
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                    if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) w.connected = true;
                }
            }
            WifiInfo i = wm == null ? null : wm.getConnectionInfo();
            if (i != null && w.connected) {
                w.rssi = i.getRssi();
                w.freqMhz = i.getFrequency();
                w.linkMbps = i.getLinkSpeed();
                String s = i.getSSID();
                if (s != null && !s.contains("<unknown ssid>")) w.ssid = s.replaceAll("^\"|\"$", "");
            }
            w.ip = uk.co.rallytracker.dash.net.NetInfo.ip();
        } catch (RuntimeException ignored) {      // a tablet without Wi-Fi, or not allowed: shown as off
        }
        return w;
    }

    /** 0 to 4 bars, as Android's own indicator roughly draws them. */
    int bars() {
        if (!connected) return 0;
        return rssi >= -55 ? 4 : rssi >= -66 ? 3 : rssi >= -77 ? 2 : rssi >= -88 ? 1 : 0;
    }

    String band() {
        return freqMhz >= 5925 ? "6 GHz" : freqMhz >= 4900 ? "5 GHz" : freqMhz > 0 ? "2.4 GHz" : "";
    }

    /** One line for the black cover, when the controller can't be found: what the Wi-Fi is doing. */
    String coverLine() {
        if (!on) return "This tablet's Wi-Fi is off: menu › Wi-Fi… to turn it on";
        if (!connected) return "This tablet isn't on a Wi-Fi network: menu › Wi-Fi… to choose the car's";
        return "On Wi-Fi" + (ssid != null ? " (" + ssid + ")" : "") + ", signal " + bars() + " of 4: is it the car's Wi-Fi, and is the controller on?";
    }

    /** The Wi-Fi page's lines (the controller's answer is added by the page). */
    String details(String carWifi) {
        StringBuilder s = new StringBuilder();
        s.append("Wi-Fi: ").append(!on ? "off" : connected ? "on, connected" : "on, not connected to a network");
        if (connected) {
            s.append("\nSignal: ").append(bars()).append(" of 4 (").append(rssi).append(" dBm)");
            if (!band().isEmpty()) s.append(" · ").append(band());
            if (linkMbps > 0) s.append(" · ").append(linkMbps).append(" Mbit/s");
            String name = ssid != null ? ssid : carWifi;
            if (name != null && !name.isEmpty())
                s.append("\nNetwork: ").append(name).append(ssid == null ? " (the car's Wi-Fi, from the controller)" : "");
            if (ip != null) s.append("\nThis tablet: ").append(ip);
        }
        return s.toString();
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "wifi on=%s connected=%s rssi=%d %s", on, connected, rssi, band());
    }
}
