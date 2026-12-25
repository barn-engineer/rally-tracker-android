package uk.co.rallytracker.dash.core;

import java.io.IOException;
import java.util.Locale;

/**
 * An external GPS receiver (USB or Bluetooth): reads its sentences, finds a USB receiver's baud rate, reconnects
 * after unplugging, and passes each fix and the receiver's state to the engine.
 */
public final class NmeaGps extends Thread {
    public interface Sink {
        void fix(Fix f);
        void state(String state, Integer sats, String message);
    }

    static final int[] BAUDS = {9600, 4800, 38400, 115200, 57600};
    private final Transport.Factory factory;
    private final Sink sink;
    private volatile Config cfg;
    private volatile boolean stopping;
    private volatile Transport t;
    private int foundBaud;                 // kept so a reconnect does not search again
    private volatile double rateHz;
    public volatile String name = "";

    public NmeaGps(Config cfg, Transport.Factory factory, Sink sink) {
        super("gps-ext");
        setDaemon(true);
        this.cfg = cfg;
        this.factory = factory;
        this.sink = sink;
    }

    public double rateHz() { return rateHz; }

    public void shutdown() {
        stopping = true;
        Transport x = t;
        if (x != null) x.close();
        interrupt();
    }

    private void pause(double s) {
        try {
            Thread.sleep((long) (s * 1000));
        } catch (InterruptedException ignored) {
        }
    }

    @Override
    public void run() {
        while (!stopping) {
            Config c = cfg;
            boolean usb = c.gpsSource.equals("usb");
            int baud = usb ? (c.gpsBaud > 0 ? c.gpsBaud : foundBaud) : 0;
            if (usb && baud == 0) {
                baud = findBaud(c);
                if (stopping) return;
                if (baud == 0) {
                    pause(3);
                    continue;
                }
                foundBaud = baud;
            }
            Transport x = open(c, baud);
            if (x == null) {
                pause(3);
                continue;
            }
            t = x;
            try {
                read(x);
            } catch (IOException e) {
                if (!stopping) {
                    sink.state("no_gps", null, "Lost the GPS " + name + ": " + e.getMessage());
                    Log.w("GPS: lost " + name + ": " + e.getMessage());
                    if (usb && c.gpsBaud == 0) foundBaud = 0;
                    pause(1);
                }
            } finally {
                t = null;
                x.close();
            }
        }
    }

    private Transport open(Config c, int baud) {
        Config cc = c.copy();
        cc.gpsBaud = baud;
        Transport x;
        try {
            x = factory.make(cc);
            if (x == null) return null;
            x.open();
        } catch (IOException e) {
            sink.state("no_gps", null, e.getMessage());
            return null;
        }
        name = x.name() + (baud > 0 ? " at " + baud + " baud" : "");
        return x;
    }

    /** Tries each usual speed until valid sentences arrive. */
    private int findBaud(Config c) {
        boolean heard = false;
        for (int b : BAUDS) {
            if (stopping) return 0;
            Transport x = open(c, b);
            if (x == null) return 0;
            t = x;
            sink.state("no_gps", null, "Finding the GPS's speed: trying " + b + " baud on " + x.name());
            try {
                int good = 0, n = 0;
                StringBuilder line = new StringBuilder();
                byte[] buf = new byte[512];
                long end = System.currentTimeMillis() + 1600;
                while (System.currentTimeMillis() < end && good < 2) {
                    int k = x.read(buf, 200);
                    n += k;
                    for (int i = 0; i < k; i++) {
                        char ch = (char) (buf[i] & 0xFF);
                        if (ch == '\n') {
                            if (Nmea.ok(line.toString().trim())) good++;
                            line.setLength(0);
                        } else if (line.length() < 200) line.append(ch);
                    }
                }
                if (good >= 2) {
                    Log.i("GPS: sentences at " + b + " baud on " + x.name());
                    return b;
                }
                if (n == 0 && !heard) {
                    sink.state("no_gps", null, "Nothing from " + x.name() + ": is it the GPS? (a GPS talks without being asked)");
                    return 0;
                }
                heard |= n > 0;
            } catch (IOException e) {
                sink.state("no_gps", null, "Lost " + x.name() + ": " + e.getMessage());
                return 0;
            } finally {
                t = null;
                x.close();
            }
        }
        sink.state("no_gps", null, "Bytes arrive but never GPS sentences at " + join(BAUDS) + " baud: set the speed in Settings");
        return 0;
    }

    static String join(int[] a) {
        StringBuilder sb = new StringBuilder();
        for (int x : a) sb.append(sb.length() > 0 ? "/" : "").append(x);
        return sb.toString();
    }

    private void read(Transport x) throws IOException {
        Nmea nmea = new Nmea();
        sink.state("no_fix", null, "Reading " + name + ": waiting for a fix");
        Log.i("GPS: reading " + name);
        StringBuilder line = new StringBuilder();
        byte[] buf = new byte[1024];
        double lastData = Mono.now(), lastState = 0, lastFix = -1, rateT0 = Mono.now();
        int fixesSince = 0;
        while (!stopping) {
            int n = x.read(buf, 300);
            double now = Mono.now();
            if (n > 0) lastData = now;
            for (int i = 0; i < n; i++) {
                char ch = (char) (buf[i] & 0xFF);
                if (ch == '\n') {
                    Fix f = nmea.feed(line.toString());
                    line.setLength(0);
                    if (f != null) {
                        lastFix = now;
                        fixesSince++;
                        sink.fix(f);
                    }
                } else if (ch != '\r' && line.length() < 200) {
                    line.append(ch);
                }
            }
            if (now - rateT0 >= 5) {
                rateHz = fixesSince / (now - rateT0);
                fixesSince = 0;
                rateT0 = now;
            }
            if (now - lastData > 5) throw new IOException("no sentences for 5 s");
            if ((lastFix < 0 || now - lastFix > 3) && now - lastState > 1) {
                lastState = now;
                sink.state("no_fix", nmea.sats, String.format(Locale.ROOT, "%s: no fix yet%s", name,
                        nmea.sats == null ? "" : " (" + nmea.sats + " satellites)"));
            }
        }
    }

    public void reconfigure(Config c) {
        Config old = cfg;
        cfg = c;
        if (!old.gpsSource.equals(c.gpsSource) || !old.gpsBtDevice.equals(c.gpsBtDevice)
                || !old.gpsUsbDevice.equals(c.gpsUsbDevice) || old.gpsBaud != c.gpsBaud) {
            foundBaud = 0;
            Transport x = t;
            if (x != null) x.close();
        }
    }
}
