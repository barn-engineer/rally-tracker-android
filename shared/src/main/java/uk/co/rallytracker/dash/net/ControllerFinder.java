package uk.co.rallytracker.dash.net;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import uk.co.rallytracker.dash.core.Beacon;
import uk.co.rallytracker.dash.core.Json;

/**
 * For a display: finds the controller (its beacon, or the address typed in) and checks once a second that it
 * answers, so the screen never shows frozen numbers as if they were live.
 */
public final class ControllerFinder {
    public interface Listener {
        /** Called on a background thread: reachable (host, ports) or not (message). */
        void reachable(String host, int dashPort, int tripPort);
        void unreachable(String message);
    }

    private final Context ctx;
    private final String manual;
    private final Listener listener;
    private volatile boolean stopping;
    private volatile String beaconHost;
    private volatile int beaconDash = 8080, beaconTrip = 8090;
    private Thread checker, listenerThread;
    private DatagramSocket sock;
    private WifiManager.MulticastLock lock;

    public ControllerFinder(Context ctx, String manual, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.manual = manual == null ? "" : manual.trim();
        this.listener = listener;
    }

    public void start() {
        WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            // some phones drop broadcasts unless an app asks for them
            lock = wm.createMulticastLock("RallyDash:find");
            lock.setReferenceCounted(false);
            lock.acquire();
        }
        listenerThread = new Thread(this::listen, "find-listen");
        listenerThread.setDaemon(true);
        listenerThread.start();
        checker = new Thread(this::check, "find-check");
        checker.setDaemon(true);
        checker.start();
    }

    public void stop() {
        stopping = true;
        if (sock != null) sock.close();
        if (checker != null) checker.interrupt();
        if (lock != null && lock.isHeld()) lock.release();
    }

    private void listen() {
        byte[] b = new byte[1024];
        while (!stopping) {
            try {
                if (sock == null) {
                    sock = new DatagramSocket(null);
                    sock.setReuseAddress(true);
                    sock.bind(new InetSocketAddress(Beacon.PORT));
                }
                DatagramPacket p = new DatagramPacket(b, b.length);
                sock.receive(p);
                Map<String, Object> m = Json.parseObject(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8));
                if (!"rallydash".equals(m.get("app"))) continue;
                beaconDash = (int) Json.num(m, "dash", 8080);
                beaconTrip = (int) Json.num(m, "trip", 8090);
                beaconHost = p.getAddress().getHostAddress();
            } catch (Exception e) {
                if (stopping) return;
                if (sock != null) sock.close();
                sock = null;
                sleep(2000);
            }
        }
    }

    private void check() {
        int fails = 0, tries = 0;
        String lastHost = null;
        boolean wasUp = false;
        while (!stopping) {
            if (manual.isEmpty() && beaconHost == null && tries++ % 3 == 0) {
                // no beacon heard: this tablet may be on the controller's own hotspot, where the controller is the
                // Wi-Fi's gateway (and some phones don't pass broadcasts on to the hotspot)
                String gw = wifiGateway();
                if (gw != null && answers(gw, 8080)) beaconHost = gw;
            }
            String host = manual.isEmpty() ? beaconHost : manual;
            int dash = manual.isEmpty() ? beaconDash : 8080, trip = manual.isEmpty() ? beaconTrip : 8090;
            if (host == null) {
                listener.unreachable("Looking for the controller on this Wi-Fi…\n"
                        + "Is the controller on, and this tablet on the car's Wi-Fi (or the controller's hotspot)?");
            } else {
                if (!host.equals(lastHost)) {
                    fails = 0;
                    lastHost = host;
                }
                if (answers(host, dash)) {
                    fails = 0;
                    wasUp = true;
                    listener.reachable(host, dash, trip);
                } else if (++fails >= 2 || !wasUp) {
                    wasUp = false;
                    listener.unreachable("Controller not reachable at " + host + "\n"
                            + (manual.isEmpty() ? "Waiting for it to answer…" : "Check the address in this device's settings"));
                }
            }
            sleep(1000);
        }
    }

    private static boolean answers(String host, int port) {
        HttpURLConnection c = null;
        try {
            // https (any key: this only checks it answers; the pages and the apps' requests check the paired key)
            c = (HttpURLConnection) new URL("https://" + host + ":" + port + "/api/pair/hello").openConnection();
            if (c instanceof javax.net.ssl.HttpsURLConnection) {
                ((javax.net.ssl.HttpsURLConnection) c).setSSLSocketFactory(uk.co.rallytracker.dash.core.Tls.pinned(null, null));
                ((javax.net.ssl.HttpsURLConnection) c).setHostnameVerifier(uk.co.rallytracker.dash.core.Tls.ANY_HOST);
            }
            c.setConnectTimeout(1500);
            c.setReadTimeout(1500);
            c.setUseCaches(false);
            if (c.getResponseCode() != 200) return false;
            java.io.ByteArrayOutputStream got = new java.io.ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] b = new byte[4096];
                for (int n; (n = in.read(b)) > 0 && got.size() < 65536; ) got.write(b, 0, n);
            }
            // a RallyDash controller, not some other device answering on the same port
            return "RallyDash".equals(Json.parseObject(got.toString("UTF-8")).get("app"));
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** The gateway of the Wi-Fi this tablet is on (the controller, when it is the car's hotspot), or null. */
    private String wifiGateway() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return null;
            for (android.net.Network n : cm.getAllNetworks()) {
                android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null || !nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) continue;
                android.net.LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                for (android.net.RouteInfo r : lp.getRoutes()) {
                    java.net.InetAddress g = r.getGateway();
                    if (r.isDefaultRoute() && g instanceof java.net.Inet4Address && !g.isAnyLocalAddress()) return g.getHostAddress();
                }
            }
        } catch (RuntimeException ignored) {
            // no permission or no Wi-Fi: the beacon only
        }
        return null;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
