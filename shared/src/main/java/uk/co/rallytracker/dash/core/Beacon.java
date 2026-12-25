package uk.co.rallytracker.dash.core;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;

/**
 * The controller says "here I am" on the car's Wi-Fi every 2 s (a UDP broadcast), so the display tablets find it
 * without anyone typing an address, and find it again if the router gives it a new one.
 */
public final class Beacon extends Thread {
    public static final int PORT = 47101;
    private final Engine engine;
    private volatile boolean stopping;

    Beacon(Engine engine) {
        super("beacon");
        setDaemon(true);
        this.engine = engine;
    }

    /** The beacon's text: {"app":"rallydash","v":..,"dash":8080,"trip":8090,"run_id":..}. */
    public static String text(Engine e) {
        return Json.write(Json.obj("app", "rallydash", "v", Engine.VERSION, "dash", e.dashPort(), "trip", e.tripPort(),
                "run_id", e.runId));
    }

    /** Where the beacon goes: everywhere on the default network, and each local network's broadcast address. */
    public static java.util.List<InetAddress> targets() {
        java.util.List<InetAddress> out = new java.util.ArrayList<>();
        try {
            out.add(InetAddress.getByName("255.255.255.255"));
            for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || mobile(ni.getName())) continue;
                for (java.net.InterfaceAddress a : ni.getInterfaceAddresses()) {
                    InetAddress bc = a.getBroadcast();
                    if (bc != null && !out.contains(bc)) out.add(bc);
                }
            }
        } catch (Exception ignored) {
            // no interfaces to look at: the plain broadcast only
        }
        return out;
    }

    /** Mobile data, VPNs and the like (by the interface's name): not the car's network. */
    public static boolean mobile(String n) {
        return n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("v4-") || n.startsWith("clat")
                || n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("dummy") || n.startsWith("ims")
                || n.startsWith("seth") || n.startsWith("pdp") || n.startsWith("rev_rmnet");
    }

    void shutdown() {
        stopping = true;
        interrupt();
    }

    @Override
    public void run() {
        DatagramSocket s = null;
        while (!stopping) {
            try {
                if (s == null) {
                    s = new DatagramSocket();
                    s.setBroadcast(true);
                }
                byte[] b = text(engine).getBytes(StandardCharsets.UTF_8);
                // 255.255.255.255 goes out of one interface only (the default route, which is mobile data while
                // this phone is the car's hotspot), so also each local network's own broadcast address
                for (InetAddress to : targets()) {
                    try {
                        s.send(new DatagramPacket(b, b.length, to, PORT));
                    } catch (java.io.IOException ignored) {
                        // that network went away: the others still get it
                    }
                }
            } catch (Exception e) {
                // no network just now: try again next time
                if (s != null) s.close();
                s = null;
            }
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                break;
            }
        }
        if (s != null) s.close();
    }
}
