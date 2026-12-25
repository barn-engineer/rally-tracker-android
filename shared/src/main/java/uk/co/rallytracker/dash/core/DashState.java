package uk.co.rallytracker.dash.core;

import java.util.Map;

/** What the threads know, shared with the pages. Lock: synchronized on the DashState. */
public final class DashState {
    public Map<String, Object> ecu;            // the newest decoded reply
    public byte[] raw;                         // its data bytes
    public double ecuT = -1;                   // Mono time it arrived
    public double bytesSeenT = -1;
    public double rateHz;
    public Map<String, Object> counts = Json.obj("frames", 0, "rejected", 0, "junk_bytes", 0, "length", null);
    public Map<String, Object> link = Json.obj("state", "starting", "message", "Starting", "port", null);
    public String theme = "night";             // the screens' day/night, kept in settings

    public void setLink(String state, String message, String port) {
        synchronized (this) {
            if (!state.equals(link.get("state")) || !message.equals(link.get("message"))) {
                Log.i("link: " + state + ": " + message);
            }
            link = Json.obj("state", state, "message", message, "port", port != null ? port : link.get("port"));
        }
    }
}
