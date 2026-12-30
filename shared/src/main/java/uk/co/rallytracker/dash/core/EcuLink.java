package uk.co.rallytracker.dash.core;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Opens the link, asks the Speeduino for its reply (poll) or reads what arrives (listen), and reconnects after any
 * failure. As pidash's EcuLink, with a Transport instead of a serial port.
 */
public final class EcuLink extends Thread implements EngineLink {
    public interface Listener { void reply(Map<String, Object> decoded, byte[] raw, double now); }

    private final DashState st;
    private final Transport.Factory factory;
    private final Listener listener;
    private volatile Config cfg;
    private volatile boolean stopping, restart;
    private Transport t;
    private Speeduino.Framer framer;
    private double lastFrameT = -1, openedT, bytesNoFrameT = -1;

    public EcuLink(Config cfg, DashState st, Transport.Factory factory, Listener listener) {
        super("ecu");
        setDaemon(true);
        this.cfg = cfg;
        this.st = st;
        this.factory = factory;
        this.listener = listener;
    }

    /** New settings: the link is opened again with them. */
    @Override
    public void reconfigure(Config c) {
        cfg = c;
        restart = true;
        Transport x = t;
        if (x != null) x.close();
    }

    /** New settings that do not need the link opened again. */
    @Override
    public void reconfigureQuiet(Config c) {
        cfg = c;
    }

    @Override
    public void shutdown() {
        stopping = true;
        Transport x = t;
        if (x != null) x.close();
        interrupt();
    }

    private void pause(double s) {
        try { Thread.sleep((long) (s * 1000)); } catch (InterruptedException ignored) {}
    }

    @Override
    public void run() {
        while (!stopping) {
            restart = false;
            Config c = cfg;
            if (c.link.equals("off")) {
                st.setLink("off", "The engine link is off (Settings)", null);
                pause(1);
                continue;
            }
            Transport x;
            try {
                x = factory.make(c);
            } catch (IOException e) {
                st.setLink("no_port", e.getMessage(), null);
                pause(3);
                continue;
            }
            if (x == null) {
                st.setLink("no_port", "No link to the Speeduino set (Settings)", null);
                pause(2);
                continue;
            }
            String name = x.name();
            try {
                x.open();
            } catch (IOException e) {
                st.setLink("no_port", "Cannot open " + name + ": " + e.getMessage(), name);
                x.close();
                pause(3);
                continue;
            }
            t = x;
            framer = new Speeduino.Framer(c.request, c.expectLength,
                    c.mode.equals("poll") ? Math.max(Speeduino.Framer.GAP_S, c.replyTimeoutMs / 1000.0) : 0);
            openedT = Mono.now();
            bytesNoFrameT = -1;
            st.setLink("waiting", "Waiting for the ECU on " + name + " (" + c.mode + " mode)", name);
            try {
                if (c.mode.equals("poll")) poll(c, x, name);
                else listen(x, name);
            } catch (IOException e) {
                if (!stopping && !restart) {
                    st.setLink("no_port", "Lost the link " + name + ": " + e.getMessage(), name);
                    pause(1);
                }
            } catch (RuntimeException e) {
                Log.e("ECU link: unexpected error", e);
                st.setLink("error", "ECU link error on " + name + ": " + e, name);
                pause(2);
            } finally {
                t = null;
                x.close();
            }
        }
    }

    private void listen(Transport x, String name) throws IOException {
        byte[] buf = new byte[512];
        x.drain();
        framer.anchored = false;                 // we may have opened half way through a reply
        framer.lastByteT = Mono.now();
        while (!stopping && !restart) {
            int n = x.read(buf, 50);
            take(buf, n, name);
        }
    }

    private void poll(Config c, Transport x, String name) throws IOException {
        double period = 1.0 / c.pollHz;
        byte[] req = {(byte) c.request};
        byte[] buf = new byte[512];
        while (!stopping && !restart) {
            double t0 = Mono.now();
            x.drain();
            framer.reset();
            x.write(req);
            boolean got = false;
            while (Mono.now() - t0 < c.replyTimeoutMs / 1000.0 && !stopping && !restart) {
                int n = x.read(buf, 20);
                if (take(buf, n, name)) {
                    got = true;
                    break;
                }
            }
            if (!got) take(buf, 0, name);
            double left = period - (Mono.now() - t0);
            if (left > 0) pause(left);
        }
    }

    private boolean take(byte[] data, int n, String name) {
        double now = Mono.now();
        List<byte[]> frames = framer.feed(data, Math.max(0, n), now);
        Config c = cfg;
        synchronized (st) {
            if (n > 0) st.bytesSeenT = now;
            st.counts = Json.obj("frames", framer.frames, "rejected", framer.rejected, "junk_bytes", framer.junk,
                    "length", framer.lastLength < 0 ? null : framer.lastLength);
            for (byte[] f : frames) {
                st.ecu = st.withGear(Speeduino.decode(f, c.squirts, c.launchByte), now);
                st.raw = f;
                st.ecuT = now;
                if (lastFrameT >= 0) {
                    double dt = Math.max(1e-3, now - lastFrameT);
                    st.rateHz = st.rateHz == 0 ? 1.0 / dt : st.rateHz * 0.85 + (1.0 / dt) * 0.15;
                }
                lastFrameT = now;
            }
        }
        if (!frames.isEmpty()) {
            if (listener != null) {
                Map<String, Object> e;
                byte[] raw;
                synchronized (st) {
                    e = st.ecu;
                    raw = st.raw;
                }
                try { listener.reply(e, raw, now); } catch (RuntimeException ex) { Log.e("ECU listener", ex); }
            }
            bytesNoFrameT = -1;
            st.setLink("ok", "ECU replying on " + name, name);
            return true;
        }
        if (n > 0 && bytesNoFrameT < 0) bytesNoFrameT = now;
        judge(now, name, c);
        return false;
    }

    /** Turns silence or bad data into a message that says what to check. */
    private void judge(double now, String name, Config c) {
        double last;
        double seenT;
        synchronized (st) {
            last = st.ecuT;
            seenT = st.bytesSeenT;
        }
        if (last >= 0 && now - last < c.staleS) return;
        if (now - openedT < 1.5) return;
        boolean seen = seenT >= 0 && now - seenT < 2.0 && bytesNoFrameT >= 0 && now - bytesNoFrameT > 1.0;
        String who = c.mode.equals("listen") ? "nothing else is asking the Speeduino (listen mode)"
                : String.format("the Speeduino is not answering 0x%02X", c.request);
        if (seen) {
            st.setLink("bad_data", "Bytes arriving on " + name + " but no Speeduino reply in them: check the baud rate, "
                    + "that the secondary port is in Generic Fixed List mode, and the wiring", name);
        } else if (last < 0) {
            st.setLink("waiting", "Nothing received on " + name + " yet: " + who, name);
        } else {
            st.setLink("stale", String.format("No ECU data for %d s on %s: %s", (int) (now - last), name, who), name);
        }
    }
}
