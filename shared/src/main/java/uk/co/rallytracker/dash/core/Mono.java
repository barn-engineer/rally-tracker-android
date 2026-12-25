package uk.co.rallytracker.dash.core;

/** Seconds from a steady clock that never jumps (unlike the wall clock, which GPS and the network can set). */
public final class Mono {
    private Mono() {}
    private static final long T0 = System.nanoTime();

    public static double now() {
        return (System.nanoTime() - T0) / 1e9;
    }
}
