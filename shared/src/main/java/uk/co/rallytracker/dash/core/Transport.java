package uk.co.rallytracker.dash.core;

import java.io.IOException;

/** A serial link to the Speeduino's secondary port: a Bluetooth module, a USB adapter, or the simulator. */
public interface Transport {
    /** Opens it. IOException with a message for the screen when it cannot. */
    void open() throws IOException;

    /** Up to buf.length bytes, waiting at most timeoutMs; 0 when nothing came. IOException when the link is gone. */
    int read(byte[] buf, int timeoutMs) throws IOException;

    void write(byte[] data) throws IOException;

    /** Throws away bytes already received (before a new request). */
    void drain() throws IOException;

    void close();

    /** A short name for the screen: "HC-05 (98:D3:...)", "USB CH340". */
    String name();

    /** Makes a Transport for the current settings; null when the link is off. */
    interface Factory {
        Transport make(Config cfg) throws IOException;
    }
}
