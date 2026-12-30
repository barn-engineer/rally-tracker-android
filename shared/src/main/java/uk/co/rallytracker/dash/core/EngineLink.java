package uk.co.rallytracker.dash.core;

/** The link to the engine: a Speeduino (EcuLink) or any car's OBD-II port through an ELM327 adapter
 * (ObdLink), or an ECU's CAN bus through a USB adapter (CanLink). */
public interface EngineLink {
    void start();
    void reconfigure(Config c);
    void reconfigureQuiet(Config c);
    void shutdown();
}
