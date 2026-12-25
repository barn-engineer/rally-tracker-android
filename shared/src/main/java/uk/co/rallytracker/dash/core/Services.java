package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What this car has paid for, from the RallyDash account (cars/<thing>/car.json, read with the car's name by
 * CarName): {"managed": true, "services": {"dashboard": {"until_ms", "renews"}, ...}, "grace_days"}.
 *
 * A service is on while it's paid up, and for grace_days after (the status shows a warning). After that it goes
 * off, but never while the car is moving: only once it has been stopped for a minute, or when the controller
 * starts. A paid service comes on straight away.
 *
 * Kept in services.json, so the controller knows without signal (and after a restart). A car that isn't managed by
 * an account (set up from a Secrets.h file, before accounts) has everything on. A car registered with a code is
 * managed from then on: until its first check it has nothing.
 */
public final class Services {
    public static final List<String> ALL = Arrays.asList("dashboard", "trip", "camera", "tracking", "logging", "pacenotes");
    static final Map<String, String> NAMES = new LinkedHashMap<>();
    static {
        NAMES.put("dashboard", "Dashboard"); NAMES.put("trip", "Trip meter"); NAMES.put("camera", "Camera");
        NAMES.put("tracking", "Tracking"); NAMES.put("logging", "Data logging"); NAMES.put("pacenotes", "Pacenotes");
    }
    static final long DAY_MS = 86400000L, STOPPED_MS = 60000L;
    static final double MOVING_MS = 2.0;           // above this (about 4.5 mph) the car is moving

    private final File file;
    private boolean managed;
    private Map<String, Object> services = new LinkedHashMap<>();
    private int graceDays = 7;
    private long checkedMs;
    private final Map<String, Boolean> applied = new LinkedHashMap<>();
    private boolean started;
    private long stoppedSinceMs = -1;

    public Services(File file) {
        this.file = file;
        load();
    }

    public static String name(String id) { return NAMES.getOrDefault(id, id); }

    // ---------------------------------------------------------------- what the account says
    /** A car.json from the account (null or without "services": not managed by an account, nothing changes). */
    @SuppressWarnings("unchecked")
    public synchronized boolean update(Map<String, Object> doc, long nowMs) {
        if (doc == null || !(doc.get("services") instanceof Map)) return false;
        managed = true;
        services = new LinkedHashMap<>((Map<String, Object>) doc.get("services"));
        Object g = doc.get("grace_days");
        if (g instanceof Number) graceDays = Math.max(0, Math.min(60, ((Number) g).intValue()));
        checkedMs = nowMs;
        save();
        return true;
    }

    /** Registered with a code: from now on the account says what this car may use (nothing until its first check). */
    public synchronized void markManaged() {
        if (managed) return;
        managed = true;
        services = new LinkedHashMap<>();
        save();
    }

    public synchronized boolean managed() { return managed; }

    // ---------------------------------------------------------------- what's on
    /** On by the account right now (ignoring the never-while-moving rule). */
    public synchronized boolean paid(String id, long nowMs) {
        if (!managed) return true;
        long until = untilMs(id);
        return until > 0 && nowMs < until + graceDays * DAY_MS;
    }

    private long untilMs(String id) {
        Object x = services.get(id);
        if (!(x instanceof Map)) return 0;
        Object u = ((Map<?, ?>) x).get("until_ms");
        return u instanceof Number ? ((Number) u).longValue() : 0;
    }

    /**
     * Once a second, with the car's speed (m/s, or null without a fix): what is on. Coming on is at once; going
     * off waits until the car has been stopped for a minute (or it's the first look since the controller started).
     * Returns the services that changed, for the log.
     */
    public synchronized List<String> tick(long nowMs, Double speedMs) {
        boolean moving = speedMs != null && speedMs > MOVING_MS;
        if (moving) stoppedSinceMs = -1;
        else if (stoppedSinceMs < 0) stoppedSinceMs = nowMs;
        boolean stopped = !moving && nowMs - stoppedSinceMs >= STOPPED_MS;
        List<String> changed = new java.util.ArrayList<>();
        for (String id : ALL) {
            boolean want = paid(id, nowMs);
            Boolean was = applied.get(id);
            if (was == null || (want && !was) || (!want && was && (stopped || !started))) {
                if (was != null && was != want) changed.add(id);
                applied.put(id, want);
            }
        }
        started = true;
        return changed;
    }

    /** Whether the service is on now (as applied by tick). */
    public synchronized boolean on(String id) {
        Boolean a = applied.get(id);
        return a != null ? a : paid(id, System.currentTimeMillis());
    }

    /** For the status page: each service's state and a line about it. */
    public synchronized Map<String, Object> status(long nowMs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String id : ALL) {
            long until = untilMs(id);
            boolean on = on(id);
            String st, msg;
            if (!managed) { st = "on"; msg = "Not managed by an account"; }
            else if (until == 0) { st = on ? "stopping" : "off"; msg = "Not subscribed"; }
            else if (nowMs < until) {
                st = "on";
                Object x = services.get(id);
                boolean renews = !(x instanceof Map) || !Boolean.FALSE.equals(((Map<?, ?>) x).get("renews"));
                msg = (renews ? "Renews " : "Paid until ") + day(until) + (renews ? "" : ", then stops");
            } else if (nowMs < until + graceDays * DAY_MS) {
                st = "grace";
                msg = "Payment overdue: works until " + day(until + graceDays * DAY_MS) + ", then stops";
            } else {
                st = on ? "stopping" : "off";
                msg = on ? "Payment overdue: stops once the car has stopped" : "Stopped: payment overdue";
            }
            out.put(id, Json.obj("name", name(id), "on", on, "state", st, "message", msg, "until_ms", until == 0 ? null : until));
        }
        return Json.obj("managed", managed, "checked_ms", checkedMs == 0 ? null : checkedMs, "grace_days", graceDays, "services", out);
    }

    /** Why a service is off, for the pages that show instead of it. */
    public String whyOff(String id) {
        return name(id) + " isn't subscribed for this car. Add it on the RallyDash account site (Services), "
                + "then this comes back on by itself within a few minutes.";
    }

    static String day(long ms) {
        return new java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.UK).format(new java.util.Date(ms));
    }

    // ---------------------------------------------------------------- kept on the phone
    @SuppressWarnings("unchecked")
    private void load() {
        try {
            if (file == null || !file.isFile()) return;
            Map<String, Object> m = Json.parseObject(new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            managed = Boolean.TRUE.equals(m.get("managed"));
            if (m.get("services") instanceof Map) services = new LinkedHashMap<>((Map<String, Object>) m.get("services"));
            if (m.get("grace_days") instanceof Number) graceDays = ((Number) m.get("grace_days")).intValue();
            if (m.get("checked_ms") instanceof Number) checkedMs = ((Number) m.get("checked_ms")).longValue();
        } catch (IOException | RuntimeException e) {
            Log.w("services: " + e.getMessage());
        }
    }

    private void save() {
        if (file == null) return;
        try {
            Files.writeAtomic(file, Json.write(Json.obj("managed", managed, "services", services, "grace_days", graceDays,
                    "checked_ms", checkedMs)).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w("services not saved: " + e.getMessage());
        }
    }
}
