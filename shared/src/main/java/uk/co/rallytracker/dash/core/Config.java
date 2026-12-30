package uk.co.rallytracker.dash.core;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The app's settings: pidash's, pitrack's and pitrip's in one place, kept as settings.json in the app's files.
 * Every field has a default, so a new install works with no file. The settings page reads public() and changes
 * them through apply(), which checks each value and refuses the whole change if any is wrong.
 */
public final class Config {
    // ---- the Speeduino link
    public String link = "bluetooth";        // bluetooth, usb, sim (made-up engine for trying the app), off
    public String btDevice = "";             // the paired module's address (or name); empty = the first HC-05/HC-06
    public int baud = 115200;                // USB adapter only: a Bluetooth module's rate is set in the module
    public String mode = "poll";             // poll: ask 0x6E poll_hz times a second; listen: something else asks
    public double pollHz = 10;
    public int replyTimeoutMs = 400;
    public int expectLength = 123;           // 0 = any plausible length
    public double staleS = 2;
    public int request = 0x6E;
    public int launchByte = 74;              // -1 = no launch-control mod
    public int squirts = 1;
    public String usbDevice = "";            // which USB adapter is the ECU's: "vvvv:pppp" or empty = find it
    // ---- the GPS
    public String gpsSource = "tablet";      // tablet (its own GPS), usb (a USB receiver), bluetooth (a Bluetooth receiver)
    public String gpsBtDevice = "";          // the paired receiver's address or name; empty = the first with GPS in its name
    public String gpsUsbDevice = "";         // "vvvv:pppp" or empty = find it by its sentences
    public int gpsBaud = 0;                  // USB receiver only; 0 = find it
    public int gpsSimHz = 5;
    /** The OBD-II adapter (link = obd): a Bluetooth address or name; empty = the first paired one with OBD in its name. */
    public String obdDevice = "";
    /**
     * 2.23.0: the CAN bus (link = can). The USB adapter ("vvvv:pppp", or empty = find it), the ECU (a ready-made list in
     * CanMap, or "custom" for the owner's own, canMap) and the bus speed in kbit/s (0 = the list's own).
     */
    public String canDevice = "";
    public String canEcu = "maxxecu";
    public int canKbit = 0;
    public List<Map<String, Object>> canMap = new ArrayList<>();
    /** The car's name, for people (the status page); its identity in AWS is the thing name. */
    public String vehicleName = "";
    /** Where to register with a code; empty = Registration.DEFAULT_URL (the Rally Tracker web app). */
    public String registerUrl = "";                 // the simulated drive's fixes a second
    // ---- log upload to S3 (through the AWS IoT credentials provider: the device certificate, no keys)
    public boolean upload = false;
    public String s3Bucket = "";
    public String s3Region = "eu-west-1";
    public String s3Prefix = "rallydash";
    public String credHost = "";             // aws iot describe-endpoint --endpoint-type iot:CredentialProvider
    public String roleAlias = "rallydash-logs";
    public double uploadEveryS = 60;
    public String s3Endpoint = "";           // tests only: http://127.0.0.1:port (path style)
    // ---- the motion sensors (accelerometer and gyro)
    public boolean motion = true;
    public int motionHz = 100;
    public List<Double> motionCal = new ArrayList<>();   // 9 (device to car rotation, rows forward/left/up) + 3 (gyro bias, rad/s)
    // ---- the screen
    public String speedSource = "gps";       // none, vss, gps
    public String speedUnit = "mph";
    public boolean showGear = false;
    /**
     * 2.26.0: each gear's rpm per km/h, 1st first (empty: not calibrated, the ECU's own gear is used), and the speed they
     * were learnt with, gps or ecu (Gears).
     */
    public List<Double> gearRatios = new ArrayList<>();
    public String gearSpeed = "gps";
    public String theme = "night";
    public double uiHz = 15;
    public double coolantWarn = 98, coolantAlarm = 105, iatWarn = 60, batteryLow = 12.0;
    public double afrLean = 15.5, afrLeanTps = 50, afrLeanRpm = 2500;
    public double shiftStart = 5500, shiftRpm = 7000, revScale = 8000;
    /**
     * The dashboard's gauges: empty = the stock eight. Otherwise 4, 8 or 12 of {"f": a field id from fields.js,
     * "warn": number or null, "alarm": number or null} (limits above, or below for fields that warn low).
     */
    public List<Map<String, Object>> dashTiles = new ArrayList<>();
    /** The first-run setup (/setup) has been done or skipped. Settings from before 1.8 count as done. */
    public boolean setupDone = false;
    /** Web browsers may pair, with the admin PIN (on by default: the controller is set up from a web page). */
    public boolean webAccess = true;
    /**
     * 2.16.0: RallyDash Dash and Trip apps on the car's Wi-Fi join without the admin PIN while the controller's
     * "add tablets" window is open (15 minutes after it starts, or after Add a tablet on its screen or in Settings).
     */
    public boolean autoJoin = true;
    /** 2.16.0: a tablet that joins becomes the car's screen by itself (kiosk mode: its home screen, pinned). */
    public boolean tabletKiosk = true;
    /** 2.16.0: the car's Wi-Fi, for the QR code on the controller's screen that joins a tablet to it. */
    public String wifiSsid = "", wifiPassword = "";
    /** The recovery code's hash (shown once when the PIN is set, to set a new PIN if it is forgotten). */
    public String adminRecovery = "";
    /** Status lights under the gauges: up to 12 of {"f": a light id from fields.js, "label": optional own name}. */
    public List<Map<String, Object>> dashLamps = new ArrayList<>();
    // ---- logging
    public String log = "running";           // off, running, always
    /** A run also starts when the car moves (GPS), and ends once it has been parked this long. */
    public double logMoveMph = 5, logParkS = 300;
    /** Messages to AWS at most this many a second; GPS fixes in between go in the message's pts list. */
    public double awsHz = 1;
    /** Motion: level automatically whenever the car is stopped, and find forward from the GPS. */
    public boolean motionAuto = true;
    /** Motion events (brake, corner, jump, impact, spin, stop, possible_off) in the AWS message's evt list. */
    public boolean events = true;
    public double evtBrakeG = 0.5, evtCornerG = 0.7, evtSpinDps = 120, evtImpactG = 3, evtOffS = 60;
    /** A "stop" event: from evt_stop_mph or more to a standstill within evt_stop_s (beyond normal braking). */
    public double evtStopMph = 50, evtStopS = 3;
    public double logEveryS = 0, logStopAfterS = 30, logFlushS = 5, logMaxMb = 2000, logMinFreeMb = 500;
    public boolean logRaw = false;
    // ---- the tracker
    public boolean tracker = false;          // off until AWS is set up: the connection to RallyDash (managing it, services)
    /** Send the car's location (2.8.1): off when installed and registered, until someone turns it on (the controller's
     *  screen, its settings, or the account site's Manage page). Positions also need the Tracking service. */
    public boolean sendLocation = false;
    /** The camera's live video address, set here (2.9.0). Empty: RallyDash's own address for this car (from its car
     *  file, with the Camera service), which the controller passes to the camera phone. */
    public String videoUrl = "";
    /** What the camera phone does (2.9.2): stream, record (to the phone) or both. */
    public String cameraDoes = "stream";
    /** Camera 2 (2.10.0): its own address (empty: RallyDash's) and what it does. */
    public String videoUrl2 = "", cameraDoes2 = "stream";
    public String awsHost = "";
    public int awsPort = 8883;
    public String thingName = "";
    public String clientId = "auto";         // auto = <thing_name>-tablet
    public String topic = "RALLY/LOC";
    public int keepaliveS = 30;
    public int batch = 20;
    public double minIntervalS = 0;
    public List<String> extraFields = new ArrayList<>(Arrays.asList("gps_ms", "alt", "sats", "hdop", "g"));
    public int ecuBytes = 0;                 // 0 = all; 40 = the ESP32's first 40
    public int maxMessages = 200000;
    // ---- the trip meter
    public String units = "km";
    public double calibration = 1.0;
    public double stillKmh = 2.5, maxGapS = 60, maxKmh = 250, maxHdop = 5;
    public int minSats = 4;
    public String timezone = "Europe/London";
    // ---- the pages
    public int dashPort = 8080;
    public int tripPort = 8090;
    public String adminPin = "";             // needed for settings changes from other devices; empty = from this one only

    public static final List<String> EXTRA = Arrays.asList("gps_ms", "alt", "sats", "hdop", "course", "g");

    public double tripStillMs() { return stillKmh / 3.6; }
    public double tripMaxMs() { return maxKmh / 3.6; }

    public String effectiveClientId() {
        if (clientId == null || clientId.trim().isEmpty() || clientId.trim().equalsIgnoreCase("auto")) {
            return (thingName.isEmpty() ? "rally_tracker" : thingName) + "-tablet";
        }
        return clientId.trim();
    }

    // ------------------------------------------------------------------ the file
    public static Config load(File f) {
        Config c = new Config();
        if (f == null || !f.exists()) return c;
        try {
            Map<String, Object> m = Json.parseObject(Files.read(f));
            c.apply(m, false);
            if (!m.containsKey("setup_done")) c.setupDone = true;      // set up by hand before the setup page existed
            // before 2.8.1 the connection sent the location whenever it was on: a car already doing so carries on
            if (!m.containsKey("send_location")) c.sendLocation = c.tracker;
        } catch (IOException | RuntimeException e) {
            Log.w("settings: cannot read " + f + " (" + e.getMessage() + "): using the defaults");
        }
        return c;
    }

    public void save(File f) throws IOException {
        Files.writeAtomic(f, Json.write(toMap(true)));
    }

    /** All settings, by their file names. secrets=false leaves out the admin PIN. */
    public Map<String, Object> toMap(boolean secrets) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("link", link); m.put("bt_device", btDevice); m.put("baud", baud); m.put("mode", mode);
        m.put("poll_hz", pollHz); m.put("reply_timeout_ms", replyTimeoutMs); m.put("expect_length", expectLength);
        m.put("stale_s", staleS); m.put("request", String.format("%02X", request)); m.put("launch_byte", launchByte);
        m.put("squirts_per_cycle", squirts); m.put("usb_device", usbDevice);
        m.put("can_device", canDevice); m.put("can_ecu", canEcu); m.put("can_kbit", canKbit == 0 ? "auto" : (Object) canKbit); m.put("can_map", new ArrayList<Object>(canMap));
        m.put("gps_source", gpsSource); m.put("gps_sim_hz", gpsSimHz); m.put("vehicle_name", vehicleName); m.put("register_url", registerUrl); m.put("obd_device", obdDevice); m.put("gps_bt_device", gpsBtDevice); m.put("gps_usb_device", gpsUsbDevice);
        m.put("gps_baud", gpsBaud == 0 ? "auto" : (Object) gpsBaud);
        m.put("upload", upload); m.put("s3_bucket", s3Bucket); m.put("s3_region", s3Region); m.put("s3_prefix", s3Prefix);
        m.put("cred_host", credHost); m.put("role_alias", roleAlias); m.put("upload_every_s", uploadEveryS);
        m.put("s3_endpoint", s3Endpoint);
        m.put("motion", motion); m.put("motion_hz", motionHz); m.put("motion_cal", new ArrayList<Object>(motionCal));
        m.put("speed_source", speedSource); m.put("speed_unit", speedUnit); m.put("show_gear", showGear);
        m.put("gear_ratios", new ArrayList<Object>(gearRatios)); m.put("gear_speed", gearSpeed);
        m.put("theme", theme); m.put("ui_hz", uiHz);
        m.put("coolant_warn", coolantWarn); m.put("coolant_alarm", coolantAlarm); m.put("iat_warn", iatWarn);
        m.put("battery_low", batteryLow); m.put("afr_lean", afrLean); m.put("afr_lean_tps", afrLeanTps);
        m.put("afr_lean_rpm", afrLeanRpm); m.put("shift_start", shiftStart); m.put("shift_rpm", shiftRpm);
        m.put("rev_scale", revScale);
        m.put("dash_tiles", new ArrayList<Object>(dashTiles));
        m.put("setup_done", setupDone);
        m.put("web_access", webAccess);
        m.put("auto_join", autoJoin); m.put("tablet_kiosk", tabletKiosk); m.put("wifi_ssid", wifiSsid); m.put("wifi_password", wifiPassword);
        m.put("dash_lamps", new ArrayList<Object>(dashLamps));
        m.put("log_move_mph", logMoveMph); m.put("log_park_s", logParkS); m.put("aws_hz", awsHz);
        m.put("motion_auto", motionAuto); m.put("events", events); m.put("evt_brake_g", evtBrakeG); m.put("evt_corner_g", evtCornerG);
        m.put("evt_spin_dps", evtSpinDps); m.put("evt_impact_g", evtImpactG); m.put("evt_off_s", evtOffS);
        m.put("evt_stop_mph", evtStopMph); m.put("evt_stop_s", evtStopS);
        m.put("log", log); m.put("log_every_s", logEveryS); m.put("log_stop_after_s", logStopAfterS);
        m.put("log_flush_s", logFlushS); m.put("log_max_mb", logMaxMb); m.put("log_min_free_mb", logMinFreeMb);
        m.put("log_raw", logRaw);
        m.put("tracker", tracker); m.put("send_location", sendLocation); m.put("video_url", secrets ? videoUrl : CamEngine.hidePassword(videoUrl)); m.put("camera_does", cameraDoes);
        m.put("video_url_2", secrets ? videoUrl2 : CamEngine.hidePassword(videoUrl2)); m.put("camera_does_2", cameraDoes2); m.put("aws_host", awsHost); m.put("aws_port", awsPort);
        m.put("thing_name", thingName); m.put("client_id", clientId); m.put("topic", topic);
        m.put("keepalive_s", keepaliveS); m.put("batch", batch); m.put("min_interval_s", minIntervalS);
        m.put("extra_fields", new ArrayList<Object>(extraFields)); m.put("ecu_bytes", ecuBytes);
        m.put("max_messages", maxMessages);
        m.put("units", units); m.put("calibration", calibration); m.put("still_kmh", stillKmh);
        m.put("max_gap_s", maxGapS); m.put("max_kmh", maxKmh); m.put("max_hdop", maxHdop); m.put("min_sats", minSats);
        m.put("timezone", timezone);
        m.put("dash_port", dashPort); m.put("trip_port", tripPort);
        if (secrets) { m.put("admin_pin", adminPin); m.put("admin_recovery", adminRecovery); }
        else m.put("admin_pin_set", !adminPin.isEmpty());
        return m;
    }

    /** What the dashboard page needs (as pidash's /api/config). */
    public Map<String, Object> dashPublic(String runId) {
        return Json.obj("run_id", runId, "theme", theme, "ui_hz", uiHz, "speed_source", speedSource,
                "speed_unit", speedUnit, "show_gear", showGear, "mode", mode, "shift_start", shiftStart,
                "shift_rpm", shiftRpm, "rev_scale", revScale, "dash_tiles", dashTiles, "dash_lamps", dashLamps, "source", source(),
                "coolant_warn", coolantWarn, "coolant_alarm", coolantAlarm, "iat_warn", iatWarn, "battery_low", batteryLow);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> tiles(Object v) {
        Object o = v instanceof String ? (((String) v).trim().isEmpty() ? new ArrayList<>() : Json.parse((String) v)) : v;
        if (o == null || "stock".equals(o)) return new ArrayList<>();
        if (!(o instanceof List)) throw new IllegalArgumentException("must be a list of gauges");
        List<Object> in = (List<Object>) o;
        if (!(in.isEmpty() || in.size() == 4 || in.size() == 8 || in.size() == 12)) throw new IllegalArgumentException("4, 8 or 12 gauges");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object x : in) {
            if (!(x instanceof Map)) throw new IllegalArgumentException("each gauge must be an object");
            Map<String, Object> t = (Map<String, Object>) x;
            String f = String.valueOf(t.get("f"));
            if (!f.matches("[a-z0-9_]{1,24}")) throw new IllegalArgumentException("bad gauge field " + f);
            Map<String, Object> r = new java.util.LinkedHashMap<>();
            r.put("f", f);
            for (String k : new String[]{"warn", "alarm"}) {
                Object n = t.get(k);
                if (n instanceof String) n = ((String) n).trim().isEmpty() ? null : Double.valueOf((String) n);
                if (n != null && !(n instanceof Number)) throw new IllegalArgumentException("bad " + k + " for " + f);
                r.put(k, n == null ? null : ((Number) n).doubleValue());
            }
            out.add(r);
        }
        return out;
    }

    /** Where the engine data comes from: speeduino, obd, can or none. The stock dash and the designer's lists follow it. */
    public String source() {
        return link.equals("obd") || link.equals("obd_sim") ? "obd" : link.equals("can") || link.equals("can_sim") ? "can" : link.equals("off") ? "none" : "speeduino";
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> lamps(Object v) {
        Object o = v instanceof String ? (((String) v).trim().isEmpty() ? new ArrayList<>() : Json.parse((String) v)) : v;
        if (o == null) return new ArrayList<>();
        if (!(o instanceof List)) throw new IllegalArgumentException("must be a list of status lights");
        List<Object> in = (List<Object>) o;
        if (in.size() > 12) throw new IllegalArgumentException("at most 12 status lights");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object x : in) {
            if (!(x instanceof Map)) throw new IllegalArgumentException("each status light must be an object");
            Map<String, Object> t = (Map<String, Object>) x;
            String f = String.valueOf(t.get("f"));
            if (!f.matches("[a-z0-9_]{1,24}")) throw new IllegalArgumentException("bad status light " + f);
            Object lb = t.get("label");
            String label = lb == null ? "" : String.valueOf(lb).trim();
            if (label.length() > 16 || !label.matches("[\\p{L}\\p{N} ._/()+-]*")) throw new IllegalArgumentException("a light's name: up to 16 letters, digits, spaces and . _ / ( ) + -");
            Map<String, Object> r = new java.util.LinkedHashMap<>();
            r.put("f", f);
            if (!label.isEmpty()) r.put("label", label);
            out.add(r);
        }
        return out;
    }

    // ------------------------------------------------------------------ changes
    /**
     * Applies the keys present in m. strict=true (a change from the settings page): any bad value refuses the whole
     * change with an IllegalArgumentException naming it, and nothing is changed. strict=false (reading the file): a
     * bad value is skipped with a warning.
     */
    public void apply(Map<String, Object> m, boolean strict) {
        Config t = strict ? copy() : this;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            try {
                t.set(e.getKey(), e.getValue());
            } catch (IllegalArgumentException ex) {
                if (strict) throw new IllegalArgumentException(e.getKey() + ": " + ex.getMessage());
                Log.w("settings: " + e.getKey() + ": " + ex.getMessage() + " (kept the default)");
            }
        }
        if (strict) copyFrom(t);
    }

    public Config copy() {
        Config c = new Config();
        c.apply(toMap(true), false);
        return c;
    }

    private void copyFrom(Config o) {
        apply(o.toMap(true), false);
    }

    private static String oneOf(Object v, String... allowed) {
        String s = v == null ? "" : v.toString().trim().toLowerCase(Locale.ROOT);
        for (String a : allowed) if (a.equals(s)) return s;
        throw new IllegalArgumentException("must be one of " + String.join(", ", allowed));
    }

    private static double numIn(Object v, double lo, double hi) {
        double d;
        if (v instanceof Number) d = ((Number) v).doubleValue();
        else {
            try { d = Double.parseDouble(String.valueOf(v).trim()); }
            catch (NumberFormatException e) { throw new IllegalArgumentException("not a number"); }
        }
        if (Double.isNaN(d) || d < lo || d > hi) {
            throw new IllegalArgumentException("must be between " + fmt(lo) + " and " + fmt(hi));
        }
        return d;
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    private static int intIn(Object v, int lo, int hi) {
        double d = numIn(v, lo, hi);
        if (d != Math.rint(d)) throw new IllegalArgumentException("must be a whole number");
        return (int) d;
    }

    private static boolean bool(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
        if (s.equals("yes") || s.equals("true") || s.equals("on") || s.equals("1")) return true;
        if (s.equals("no") || s.equals("false") || s.equals("off") || s.equals("0")) return false;
        throw new IllegalArgumentException("must be yes or no");
    }

    private static String text(Object v, int max) {
        String s = v == null ? "" : v.toString().trim();
        if (s.length() > max) throw new IllegalArgumentException("too long");
        return s;
    }

    @SuppressWarnings("unchecked")
    private void set(String k, Object v) {
        switch (k) {
            case "link": link = oneOf(v, "bluetooth", "usb", "sim", "obd", "obd_sim", "can", "can_sim", "off"); break;
            case "can_device": canDevice = text(v, 64); break;
            case "can_ecu": canEcu = oneOf(v, "maxxecu", "haltech", "megasquirt", "custom"); break;
            case "can_kbit": {
                String k2 = v == null ? "" : v.toString().trim().toLowerCase(Locale.ROOT);
                int n = k2.isEmpty() || k2.equals("auto") ? 0 : intIn(v, 0, 1000);
                if (n != 0 && n != 125 && n != 250 && n != 500 && n != 1000) throw new IllegalArgumentException("must be auto, 125, 250, 500 or 1000");
                canKbit = n;
                break;
            }
            case "can_map": canMap = CanMap.parse(v); break;
            case "obd_device": obdDevice = text(v, 64); break;
            case "bt_device": btDevice = text(v, 64); break;
            case "usb_device": usbDevice = text(v, 64); break;
            case "gps_source": gpsSource = oneOf(v, "tablet", "usb", "bluetooth", "sim"); break;
            case "gps_sim_hz": gpsSimHz = intIn(v, 1, 10); break;
            case "vehicle_name": vehicleName = text(v, 64); break;
            case "register_url": {
                String u = text(v, 300).trim();
                if (!u.isEmpty() && !u.matches("https://[^\\s]+|http://(127\\.0\\.0\\.1|localhost)(:\\d+)?/[^\\s]*"))
                    throw new IllegalArgumentException("The registration address must start https://");
                registerUrl = u;
                break;
            }
            case "gps_bt_device": gpsBtDevice = text(v, 64); break;
            case "gps_usb_device": gpsUsbDevice = text(v, 64); break;
            case "upload": upload = bool(v); break;
            case "s3_bucket": s3Bucket = text(v, 63); break;
            case "s3_region": s3Region = text(v, 32); break;
            case "s3_prefix": s3Prefix = text(v, 200).replaceAll("^/+|/+$", ""); break;
            case "cred_host": credHost = text(v, 200).replaceFirst("^https?://", "").replaceAll("/+$", ""); break;
            case "role_alias": roleAlias = text(v, 128); break;
            case "upload_every_s": uploadEveryS = numIn(v, 10, 3600); break;
            case "s3_endpoint": s3Endpoint = text(v, 200).replaceAll("/+$", ""); break;
            case "motion": motion = bool(v); break;
            case "motion_hz": motionHz = intIn(v, 10, 200); break;
            case "motion_cal": {
                List<Double> out = new ArrayList<>();
                if (v instanceof List) {
                    for (Object o : (List<Object>) v) {
                        if (!(o instanceof Number)) throw new IllegalArgumentException("not a number");
                        out.add(((Number) o).doubleValue());
                    }
                } else if (v != null && !v.toString().trim().isEmpty()) {
                    throw new IllegalArgumentException("must be a list");
                }
                if (!out.isEmpty() && out.size() != 12) throw new IllegalArgumentException("needs 12 numbers");
                motionCal = out;
                break;
            }
            case "gps_baud": {
                String g = v == null ? "" : v.toString().trim().toLowerCase(java.util.Locale.ROOT);
                gpsBaud = g.isEmpty() || g.equals("auto") || g.equals("0") ? 0 : intIn(v, 1200, 921600);
                break;
            }
            case "baud": baud = intIn(v, 1200, 2000000); break;
            case "mode": mode = oneOf(v, "poll", "listen"); break;
            case "poll_hz": pollHz = numIn(v, 0.5, 50); break;
            case "reply_timeout_ms": replyTimeoutMs = intIn(v, 50, 5000); break;
            case "expect_length": expectLength = intIn(v, 0, 255); break;
            case "stale_s": staleS = numIn(v, 0.5, 60); break;
            case "request":
                try { request = Integer.parseInt(text(v, 6).replace("0x", "").replace("0X", ""), 16); }
                catch (NumberFormatException e) { throw new IllegalArgumentException("must be a hex byte such as 6E"); }
                if (request < 0 || request > 255) throw new IllegalArgumentException("must be a hex byte such as 6E");
                break;
            case "launch_byte": launchByte = intIn(v, -1, 254); break;
            case "squirts_per_cycle": squirts = intIn(v, 1, 8); break;
            case "speed_source": speedSource = oneOf(v, "none", "vss", "gps"); break;
            case "speed_unit": speedUnit = text(v, 8); break;
            case "show_gear": showGear = bool(v); break;
            case "gear_speed": gearSpeed = oneOf(v, "gps", "ecu"); break;
            case "gear_ratios": {
                List<Double> out = new ArrayList<>();
                if (v instanceof List) {
                    for (Object o : (List<Object>) v) {
                        if (!(o instanceof Number)) throw new IllegalArgumentException("not a number");
                        double r = numIn(o, Gears.LOW_RATIO, Gears.HIGH_RATIO);
                        if (!out.isEmpty() && r >= out.get(out.size() - 1)) throw new IllegalArgumentException("each gear must be lower than the one before");
                        out.add(r);
                    }
                } else if (v != null && !v.toString().trim().isEmpty()) {
                    throw new IllegalArgumentException("must be a list");
                }
                if (out.size() == 1 || out.size() > Gears.MOST) throw new IllegalArgumentException("needs 2 to " + Gears.MOST + " gears");
                gearRatios = out;
                break;
            }
            case "theme": theme = oneOf(v, "day", "night"); break;
            case "ui_hz": uiHz = numIn(v, 1, 30); break;
            case "coolant_warn": coolantWarn = numIn(v, 0, 200); break;
            case "coolant_alarm": coolantAlarm = numIn(v, 0, 200); break;
            case "iat_warn": iatWarn = numIn(v, 0, 200); break;
            case "battery_low": batteryLow = numIn(v, 0, 20); break;
            case "afr_lean": afrLean = numIn(v, 5, 30); break;
            case "afr_lean_tps": afrLeanTps = numIn(v, 0, 100); break;
            case "afr_lean_rpm": afrLeanRpm = numIn(v, 0, 20000); break;
            case "shift_start": shiftStart = numIn(v, 0, 20000); break;
            case "shift_rpm": shiftRpm = numIn(v, 0, 20000); break;
            case "rev_scale": revScale = numIn(v, 1000, 20000); break;
            case "dash_tiles": dashTiles = tiles(v); break;
            case "setup_done": setupDone = bool(v); break;
            case "web_access": webAccess = bool(v); break;
            case "auto_join": autoJoin = bool(v); break;
            case "tablet_kiosk": tabletKiosk = bool(v); break;
            case "wifi_ssid": wifiSsid = text(v, 32); break;
            case "wifi_password": wifiPassword = text(v, 63); break;
            case "dash_lamps": dashLamps = lamps(v); break;
            case "log": log = oneOf(v, "off", "running", "always"); break;
            case "log_every_s": logEveryS = numIn(v, 0, 3600); break;
            case "log_move_mph": logMoveMph = numIn(v, 1, 30); break;
            case "log_park_s": logParkS = numIn(v, 10, 3600); break;
            case "aws_hz": awsHz = numIn(v, 0.1, 10); break;
            case "motion_auto": motionAuto = bool(v); break;
            case "events": events = bool(v); break;
            case "evt_brake_g": evtBrakeG = numIn(v, 0.1, 3); break;
            case "evt_corner_g": evtCornerG = numIn(v, 0.1, 3); break;
            case "evt_spin_dps": evtSpinDps = numIn(v, 30, 1000); break;
            case "evt_impact_g": evtImpactG = numIn(v, 1, 20); break;
            case "evt_off_s": evtOffS = numIn(v, 5, 600); break;
            case "evt_stop_mph": evtStopMph = numIn(v, 10, 150); break;
            case "evt_stop_s": evtStopS = numIn(v, 1, 10); break;
            case "log_stop_after_s": logStopAfterS = numIn(v, 1, 3600); break;
            case "log_flush_s": logFlushS = numIn(v, 0.5, 60); break;
            case "log_max_mb": logMaxMb = numIn(v, 10, 1e6); break;
            case "log_min_free_mb": logMinFreeMb = numIn(v, 0, 1e6); break;
            case "log_raw": logRaw = bool(v); break;
            case "tracker": tracker = bool(v); break;
            case "send_location": sendLocation = bool(v); break;
            case "video_url":
            case "video_url_2": {
                String u = String.valueOf(v == null ? "" : v).trim();
                if (u.contains(CamEngine.HIDDEN)) break;      // the page showed it with the password hidden: unchanged
                if (!u.isEmpty() && !u.matches("(?i)(rtsp|rtsps|srt|rtmp|rtmps)://.+"))
                    throw new IllegalArgumentException("the live video address starts rtsp://, srt:// or rtmp:// (or leave it empty for RallyDash's)");
                if (k.equals("video_url")) videoUrl = u; else videoUrl2 = u;
                break;
            }
            case "camera_does":
            case "camera_does_2": {
                String d = String.valueOf(v);
                if (!d.equals("stream") && !d.equals("record") && !d.equals("both") && !d.equals("off"))
                    throw new IllegalArgumentException("the camera streams, records, both, or is off");
                if (k.equals("camera_does")) cameraDoes = d; else cameraDoes2 = d;
                break;
            }
            case "aws_host": awsHost = text(v, 200); break;
            case "aws_port": awsPort = intIn(v, 1, 65535); break;
            case "thing_name": thingName = text(v, 128); break;
            case "client_id": clientId = text(v, 128); break;
            case "topic":
                topic = text(v, 256);
                if (topic.isEmpty() || topic.contains("#") || topic.contains("+")) {
                    throw new IllegalArgumentException("must be a topic name without wildcards");
                }
                break;
            case "keepalive_s": keepaliveS = intIn(v, 5, 1200); break;
            case "batch": batch = intIn(v, 1, 100); break;
            case "min_interval_s": minIntervalS = numIn(v, 0, 3600); break;
            case "extra_fields": {
                List<String> out = new ArrayList<>();
                Iterable<Object> items = v instanceof List ? (List<Object>) v
                        : new ArrayList<Object>(Arrays.asList(String.valueOf(v).split("[,\\s]+")));
                for (Object o : items) {
                    String s = String.valueOf(o).trim();
                    if (s.isEmpty()) continue;
                    if (!EXTRA.contains(s)) throw new IllegalArgumentException("unknown field " + s);
                    if (!out.contains(s)) out.add(s);
                }
                extraFields = out;
                break;
            }
            case "ecu_bytes": ecuBytes = intIn(v, 0, 255); if (ecuBytes != 0 && ecuBytes != 40) throw new IllegalArgumentException("must be 0 (all) or 40"); break;
            case "max_messages": maxMessages = intIn(v, 100, 2000000); break;
            case "units": units = oneOf(v, "km", "miles"); break;
            case "calibration": calibration = numIn(v, 0.8, 1.2); break;
            case "still_kmh": stillKmh = numIn(v, 0, 20); break;
            case "max_gap_s": maxGapS = numIn(v, 0, 3600); break;
            case "max_kmh": maxKmh = numIn(v, 50, 500); break;
            case "max_hdop": maxHdop = numIn(v, 0.5, 50); break;
            case "min_sats": minSats = intIn(v, 0, 30); break;
            case "timezone": timezone = text(v, 64); break;
            case "dash_port": dashPort = intIn(v, 1024, 65535); break;
            case "trip_port": tripPort = intIn(v, 1024, 65535); break;
            case "admin_pin": {
                // kept hashed; a plain PIN (typed in, or kept by an older version) is hashed here
                String pv = text(v, 200);
                adminPin = pv.isEmpty() || AdminPin.isHash(pv) ? pv : AdminPin.hash(pv);
                break;
            }
            case "admin_recovery": adminRecovery = text(v, 200); break;
            case "admin_pin_set": break;              // read-only, from toMap(false)
            default: throw new IllegalArgumentException("unknown setting");
        }
    }
}
