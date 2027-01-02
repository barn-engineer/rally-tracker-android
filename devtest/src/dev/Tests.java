package dev;

import uk.co.rallytracker.dash.core.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * java dev.Tests <fixtures dir> [<pki dir with ca.pem, Secrets.h> <broker port>]
 * Checks the app's core against what the Pi programs do with the same input, and the AWS upload against a broker
 * that wants client certificates (as AWS IoT does).
 */
public final class Tests {
    static int run, failed;

    static Pairing.Device dev(String type) {
        Pairing.Device d = new Pairing.Device();
        d.type = type;
        return d;
    }

    static void check(boolean ok, String what) {
        run++;
        if (!ok) {
            failed++;
            System.out.println("FAIL " + what);
        }
    }

    static String read(File f) throws IOException {
        return new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static byte[] hex(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    /** The same JSON value, numbers equal to 2e-6 (the JSON writer keeps 6 decimals). */
    static String same(Object a, Object b, String path) {
        if (a instanceof Number && b instanceof Number) {
            return Math.abs(((Number) a).doubleValue() - ((Number) b).doubleValue()) < 2e-6 ? null : path + ": " + a + " vs " + b;
        }
        if (a instanceof Map && b instanceof Map) {
            Map<?, ?> x = (Map<?, ?>) a, y = (Map<?, ?>) b;
            if (!x.keySet().equals(y.keySet())) return path + ": keys " + x.keySet() + " vs " + y.keySet();
            for (Object k : x.keySet()) {
                String r = same(x.get(k), y.get(k), path + "." + k);
                if (r != null) return r;
            }
            return null;
        }
        if (a instanceof List && b instanceof List) {
            List<?> x = (List<?>) a, y = (List<?>) b;
            if (x.size() != y.size()) return path + ": length";
            for (int i = 0; i < x.size(); i++) {
                String r = same(x.get(i), y.get(i), path + "[" + i + "]");
                if (r != null) return r;
            }
            return null;
        }
        return Objects.equals(a, b) ? null : path + ": " + a + " vs " + b;
    }

    public static void main(String[] a) throws Exception {
        File fx = new File(a[0]);
        decode(fx);
        messages(fx);
        trip(fx);
        nmea(fx);
        extGps();
        btPairing();
        motion();
        simDrive();
        obd();
        gears();
        gearsEndToEnd();
        runLogs();
        parkedKeepsGoing();
        keepsAnswering();
        runsPage();
        batching();
        events();
        autoCal();
        motionLearns();
        eventsWalking();
        motionHandled();
        fixFilter();
        dashTiles();
        statusLamps();
        tripStages();
        remoteButtons();
        stageClear();
        camera();
        pairing();
        autoJoin();
        network();
        tls();
        adminPin();
        registration();
        setupAndSource();
        secretsExtras();
        outbox();
        framer();
        config();
        canLists();
        canLink();
        manage();
        sendLocation();
        openApps();
        locationOffMessagesGo();
        videoFromController();
        cameraDoes();
        twoCameras();
        cameraUpdate();
        recSwitch();
        whoIsHere();
        batteries();
        deadConnection();
        adminOnly();
        camUpload();
        tripTools();
        stageLog();
        pacenotes();
        if (a.length >= 3) aws(new File(a[1]), Integer.parseInt(a[2]));
        if (a.length >= 5) {
            upload(new File(a[1]), Integer.parseInt(a[3]), Integer.parseInt(a[4]));
            layouts(new File(a[1]), Integer.parseInt(a[3]), Integer.parseInt(a[4]));
            apps(new File(a[1]), Integer.parseInt(a[3]), Integer.parseInt(a[4]));
        }
        if (a.length >= 6) clientCertAlwaysSent(new File(a[1]), Integer.parseInt(a[5]));
        System.out.println(run + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    @SuppressWarnings("unchecked")
    static void decode(File fx) throws IOException {
        List<Object> all = (List<Object>) Json.parse(read(new File(fx, "decode.json")));
        for (Object o : all) {
            Map<String, Object> c = (Map<String, Object>) o;
            byte[] b = hex((String) c.get("hex"));
            int lb = ((Number) c.get("launch_byte")).intValue();
            Map<String, Object> d = Speeduino.decode(b, ((Number) c.get("squirts")).intValue(), lb);
            // the same as pidash's decode for everything pidash has (RallyDash adds the status bytes)
            String diff = same(only(Json.parse(Json.write(d)), c.get("decoded")), c.get("decoded"), "decode");
            check(diff == null, String.valueOf(diff));
            check(Speeduino.plausible(b) == (Boolean) c.get("plausible"), "plausible " + c.get("hex"));
        }
    }

    /** got, keeping only the keys want has (at every level). */
    @SuppressWarnings("unchecked")
    static Object only(Object got, Object want) {
        if (!(got instanceof Map) || !(want instanceof Map)) return got;
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Object> e : ((Map<String, Object>) got).entrySet()) {
            if (((Map<String, Object>) want).containsKey(e.getKey())) out.put(e.getKey(), only(e.getValue(), ((Map<String, Object>) want).get(e.getKey())));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static void messages(File fx) throws IOException {
        List<Object> all = (List<Object>) Json.parse(read(new File(fx, "messages.json")));
        for (Object o : all) {
            Map<String, Object> m = (Map<String, Object>) o;
            Fix f = new Fix(((Number) m.get("ms")).longValue(), ((Number) m.get("lat")).doubleValue(),
                    ((Number) m.get("lon")).doubleValue(), ((Number) m.get("speed_ms")).doubleValue(),
                    m.get("course") == null ? null : ((Number) m.get("course")).doubleValue(),
                    m.get("alt") == null ? null : ((Number) m.get("alt")).doubleValue(),
                    m.get("sats") == null ? null : ((Number) m.get("sats")).intValue(),
                    m.get("hdop") == null ? null : ((Number) m.get("hdop")).doubleValue());
            List<String> extra = new ArrayList<>();
            for (Object x : (List<Object>) m.get("extra")) extra.add((String) x);
            String got = Tracker.message(f, (String) m.get("ecu"), extra);
            check(got.equals(m.get("expect")), "message\n  got    " + got + "\n  pitrack " + m.get("expect"));
        }
    }

    @SuppressWarnings("unchecked")
    static void trip(File fx) throws IOException {
        Map<String, Object> t = (Map<String, Object>) Json.parse(read(new File(fx, "trip.json")));
        File tmp = File.createTempFile("trip", ".json");
        tmp.delete();
        Trip trip = new Trip(new Config(), tmp, null);
        for (Object o : (List<Object>) t.get("fixes")) {
            Map<String, Object> f = (Map<String, Object>) o;
            trip.feed(new Fix(((Number) f.get("ms")).longValue(), ((Number) f.get("lat")).doubleValue(),
                    ((Number) f.get("lon")).doubleValue(), ((Number) f.get("speed_ms")).doubleValue(), null, null,
                    ((Number) f.get("sats")).intValue(), ((Number) f.get("hdop")).doubleValue()));
        }
        double want = ((Number) t.get("total_m")).doubleValue();
        check(Math.abs(trip.total() - want) < 1e-6, "trip total " + trip.total() + " vs pitrip " + want);
        // kept across a restart
        trip.save();
        Trip again = new Trip(new Config(), tmp, null);
        check(Math.abs(again.total() - want) < 1e-6, "trip total after a restart " + again.total());
        tmp.delete();
    }

    /** The admin PIN: hashed, checked, an older plain PIN still works, the recovery code. */
    /** Registering with a code: the code's form, the certificate request (signed with the phone's own key), sending it. */
    static void registration() throws Exception {
        check(Registration.normCode(" abcd-efgh jkmn ").equals("ABCDEFGHJKMN"), "code typed with spaces and dashes");
        check(Registration.plausible("ABCD-EFGH-JKMN") && !Registration.plausible("ABCD-EFGH") && !Registration.plausible(null), "code length");
        Registration.Request r = Registration.newRequest();
        check(r.csrPem.startsWith("-----BEGIN CERTIFICATE REQUEST-----") && r.keyPem.startsWith("-----BEGIN PRIVATE KEY-----"), "PEM forms");
        // the request: SEQUENCE { info, algorithm, BIT STRING signature }; the signature checks with the key inside
        byte[] der = Base64.getDecoder().decode(r.csrPem.replaceAll("-----[A-Z ]+-----|\\s", ""));
        int[] p = {0};
        int[] outer = tlv(der, p);
        int infoStart = p[0];
        int[] info = tlv(der, p);
        p[0] = info[1] + info[2];
        byte[] infoBytes = Arrays.copyOfRange(der, infoStart, info[1] + info[2]);
        int[] alg = tlv(der, p);
        p[0] = alg[1] + alg[2];
        int[] sig = tlv(der, p);
        byte[] sigBytes = Arrays.copyOfRange(der, sig[1] + 1, sig[1] + sig[2]);
        java.security.Signature v = java.security.Signature.getInstance("SHA256withECDSA");
        v.initVerify(r.keys.getPublic());
        v.update(infoBytes);
        check(outer[0] == 0x30 && v.verify(sigBytes), "the request is signed with this phone's key");
        check(Certs.key(r.keyPem).getAlgorithm().equals("EC"), "the key loads for the tracker");
        // sending: a stand-in service
        final String[] got = new String[1];
        Http svc = new Http("reg-test", 0, (q, res) -> {
            got[0] = q.text();
            Map<String, Object> b = Json.parseObject(q.text());
            if (!"ABCDEFGHJKMN".equals(Json.str(b, "code", ""))) res.json(404, Json.obj("ok", false, "message", "wrong code"));
            else res.json(200, Json.obj("ok", true, "thing_name", "veh-x"));
        });
        svc.bindAndStart();
        String url = "http://127.0.0.1:" + svc.port() + "/register";
        Map<String, Object> ok = Registration.send(url, "abcd-efgh-jkmn", r, "test");
        check(Boolean.TRUE.equals(ok.get("ok")) && got[0].contains("CERTIFICATE REQUEST") && !got[0].contains("PRIVATE"), "sent code and request, never the key");
        Map<String, Object> no = Registration.send(url, "ZZZZ-ZZZZ-ZZZZ", r, "test");
        check(Boolean.FALSE.equals(no.get("ok")) && "wrong code".equals(no.get("message")), "a refusal comes back as a message");
        boolean refused = false;
        try { Registration.send("http://example.com/register", "ABCDEFGHJKMN", r, "test"); } catch (IOException e) { refused = true; }
        check(refused, "plain http only to this device");
        svc.shutdown();
    }

    /** One DER item at p: {tag, start of contents, length}; p moves to the contents. */
    static int[] tlv(byte[] d, int[] p) {
        int tag = d[p[0]++] & 0xff, n = d[p[0]++] & 0xff;
        if (n >= 0x80) {
            int k = n & 0x7f;
            n = 0;
            for (int i = 0; i < k; i++) n = (n << 8) | (d[p[0]++] & 0xff);
        }
        return new int[]{tag, p[0], n};
    }

    /** The beacon reaches the car's Wi-Fi, and this phone's hotspot; mobile data's interfaces are left out. */
    static void network() throws Exception {
        java.util.List<java.net.InetAddress> t = Beacon.targets();
        check(!t.isEmpty() && t.get(0).getHostAddress().equals("255.255.255.255"), "beacon: the plain broadcast first: " + t);
        check(t.size() == new java.util.HashSet<>(t).size(), "beacon: each address once");
        for (String n : new String[]{"rmnet_data0", "rmnet0", "ccmni1", "v4-rmnet_data0", "clat4", "tun0", "ppp0", "dummy0"})
            check(Beacon.mobile(n), "not the car's network: " + n);
        for (String n : new String[]{"wlan0", "wlan1", "swlan0", "ap0", "softap0", "eth0"})
            check(!Beacon.mobile(n), "the car's network: " + n);
    }

    static void adminPin() {
        String h = AdminPin.hash("123456");
        check(AdminPin.isHash(h) && !h.contains("123456"), "kept hashed: " + h);
        check(AdminPin.verify(h, "123456") && !AdminPin.verify(h, "123457") && !AdminPin.verify(h, ""), "checked");
        check(!AdminPin.hash("123456").equals(h), "salted: a different hash each time");
        check(AdminPin.verify("4321", "4321") && !AdminPin.verify("4321", "1234"), "an older version's plain PIN still works");
        check(AdminPin.valid("123456") && AdminPin.valid("123456789012") && !AdminPin.valid("12345") && !AdminPin.valid("1234567890123")
                && !AdminPin.valid("12a456"), "6 to 12 digits");
        String r = AdminPin.newRecovery();
        check(r.matches("[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}") && !r.matches(".*[01IOL].*"), "recovery code " + r);
        String rh = AdminPin.hash(AdminPin.normRecovery(r));
        check(AdminPin.verify(rh, AdminPin.normRecovery(r.toLowerCase().replace("-", " "))), "recovery code typed in lower case with spaces");
        Config c = new Config();
        c.apply(Json.obj("admin_pin", "654321"), true);
        check(AdminPin.isHash(c.adminPin) && AdminPin.verify(c.adminPin, "654321"), "settings hash a PIN typed in");
        Config again = new Config();
        again.apply(c.toMap(true), true);
        check(again.adminPin.equals(c.adminPin), "a hash kept as it is");
        check(!c.toMap(false).containsKey("admin_pin") && Boolean.TRUE.equals(c.toMap(false).get("admin_pin_set")), "never sent to pages");
        check(new Config().webAccess, "browser access on to start with");
    }

    /** HTTPS: the controller's own certificate, an app pinned to its key, a wrong key refused, renewal keeps the key. */
    static void tls() throws Exception {
        File f = File.createTempFile("tls", ".p12");
        f.delete();
        long now = System.currentTimeMillis(), day = 86_400_000L;
        Tls old = Tls.load(f, "Micra", now - 700 * day);           // made nearly two years ago
        Tls t = Tls.load(f, "Micra", now);
        check(t.pin().equals(old.pin()), "renewed with the same key: same pin");
        check(t.certificate().getNotAfter().getTime() > now + 700 * day && old.certificate().getNotAfter().getTime() < now + 40 * day,
                "renewed: valid two more years (was " + old.certificate().getNotAfter() + ")");
        t.certificate().checkValidity();
        t.certificate().verify(t.certificate().getPublicKey());
        check(t.certificate().getSubjectX500Principal().getName().contains("RallyDash Micra"), "named: " + t.certificate().getSubjectX500Principal());
        check(Tls.load(f, "Micra").pin().equals(t.pin()), "loaded again: same pin");
        Http h = new Http("tls-test", 0, (q, r) -> r.json(200, Json.obj("ok", true, "secure", q.secure, "local", q.local())));
        h.tls(t.context());
        h.bindAndStart();
        int port = h.port();
        // pinned to the right key
        javax.net.ssl.HttpsURLConnection c = (javax.net.ssl.HttpsURLConnection) new java.net.URL("https://127.0.0.1:" + port + "/x").openConnection();
        Tls.Seen seen = new Tls.Seen();
        c.setSSLSocketFactory(Tls.pinned(t.pin(), seen));
        c.setHostnameVerifier(Tls.ANY_HOST);
        String body = new String(Files.readAll(c.getInputStream()), "UTF-8");
        check(c.getResponseCode() == 200 && body.contains("\"secure\":true"), "https with the pinned key: " + body);
        check(t.pin().equals(seen.pin), "the key seen is reported");
        // first use (not paired yet): accepted, and the key reported to remember
        c = (javax.net.ssl.HttpsURLConnection) new java.net.URL("https://127.0.0.1:" + port + "/x").openConnection();
        Tls.Seen first = new Tls.Seen();
        c.setSSLSocketFactory(Tls.pinned(null, first));
        c.setHostnameVerifier(Tls.ANY_HOST);
        check(c.getResponseCode() == 200 && t.pin().equals(first.pin), "first use: accepted, key noted");
        // another key: refused
        File f2 = File.createTempFile("tls2", ".p12");
        f2.delete();
        String other = Tls.load(f2, "Impostor").pin();
        c = (javax.net.ssl.HttpsURLConnection) new java.net.URL("https://127.0.0.1:" + port + "/x").openConnection();
        c.setSSLSocketFactory(Tls.pinned(other, null));
        c.setHostnameVerifier(Tls.ANY_HOST);
        boolean refused = false;
        try { c.getResponseCode(); } catch (javax.net.ssl.SSLException e) { refused = true; }
        check(refused, "a different key is refused");
        // plain http from this device itself is still served (the phone's own screen)
        java.net.HttpURLConnection p = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + port + "/x").openConnection();
        body = new String(Files.readAll(p.getInputStream()), "UTF-8");
        check(body.contains("\"secure\":false") && body.contains("\"local\":true"), "plain http on this device: " + body);
        // Android's way: the first byte is only peeked (left on the socket), and TLS layered on the untouched socket.
        // A stand-in peeker (desktop Java can't peek) says what the test client is about to send.
        final boolean[] tlsNext = {true};
        Http.PEEK = (s, ms) -> tlsNext[0] ? 0x16 : 'G';
        try {
            c = (javax.net.ssl.HttpsURLConnection) new java.net.URL("https://127.0.0.1:" + port + "/x").openConnection();
            c.setSSLSocketFactory(Tls.pinned(t.pin(), null));
            c.setHostnameVerifier(Tls.ANY_HOST);
            body = new String(Files.readAll(c.getInputStream()), "UTF-8");
            check(body.contains("\"secure\":true"), "Android path: https on an unread socket: " + body);
            tlsNext[0] = false;
            p = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + port + "/x").openConnection();
            body = new String(Files.readAll(p.getInputStream()), "UTF-8");
            check(body.contains("\"secure\":false"), "Android path: plain http, nothing lost: " + body);
        } finally {
            Http.PEEK = null;
        }
        h.shutdown();
        check(Tls.shortPin(t.pin()).matches("([0-9A-F]{2}:){7}[0-9A-F]{2}"), "short pin " + Tls.shortPin(t.pin()));
        f.delete();
        f2.delete();
    }

    /** Pairing: ask, show the code, allow, the key once, checked by hash, kept, removed; refusals. */
    @SuppressWarnings("unchecked")
    static void pairing() throws Exception {
        File f = File.createTempFile("pairing", ".json");
        f.delete();
        Pairing pr = new Pairing(f);
        Map<String, Object> rq = pr.request("Trip tablet", "trip", "192.168.8.20");
        String id = (String) rq.get("id"), code = (String) rq.get("code");
        check(code.matches("\\d{6}"), "a 6-digit code: " + code);
        check("waiting".equals(pr.status(id).get("state")) && pr.pending().size() == 1
                && code.equals(pr.pending().get(0).get("code")), "waiting, listed with its code");
        check(pr.check("not-a-real-key-at-all", null) == null, "an unknown key is refused");
        pr.approve(id);
        Map<String, Object> st = pr.status(id);
        String token = (String) st.get("token");
        check("approved".equals(st.get("state")) && token != null && token.length() >= 40, "approved, with a key");
        check("expired".equals(pr.status(id).get("state")), "the key is given only once");
        Pairing.Device d = pr.check(token, "192.168.8.21");
        check(d != null && d.type.equals("trip") && d.name.equals("Trip tablet") && "192.168.8.21".equals(d.ip), "the key lets it in: " + (d == null ? null : d.name));
        check(!Files.read(f).contains(token) && Files.read(f).contains(d.hash), "only the key's hash is kept");
        Pairing again = new Pairing(f);
        check(again.check(token, null) != null && again.devices().size() == 1, "kept in pairing.json");
        // a second request from the same address replaces the first; refused requests say so
        String a1 = (String) pr.request("Laptop", "browser", "192.168.8.30").get("id");
        String a2 = (String) pr.request("Laptop", "browser", "192.168.8.30").get("id");
        check(pr.pending().size() == 1 && "expired".equals(pr.status(a1).get("state")), "asking again replaces the earlier request");
        pr.deny(a2);
        check("denied".equals(pr.status(a2).get("state")), "refused");
        boolean bad = false;
        try { pr.request("x", "spaceship", "1.2.3.4"); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "unknown device type refused");
        bad = false;
        try { pr.approve("nope"); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "approving a request that isn't there");
        for (int i = 0; i < 8; i++) pr.request("d" + i, "browser", "10.0.0." + i);
        bad = false;
        try { pr.request("one too many", "browser", "10.0.1.1"); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "at most 8 waiting at once");
        // the key from a header, the cookie, or ?pair=
        Http.Request q = new Http.Request();
        q.headers.put("cookie", "theme=night; rd_pair=" + token + "; x=1");
        check(token.equals(Pairing.token(q)), "key from the cookie");
        q.headers.put(Pairing.HEADER, "abc");
        check("abc".equals(Pairing.token(q)), "the app header comes first");
        // types: the camera app, the display app (by which page server), anything else a browser
        Http.Request cam = new Http.Request();
        cam.headers.put(Pairing.APP_HEADER, "camera");
        Http.Request disp = new Http.Request();
        disp.headers.put("user-agent", "Mozilla/5.0 (Linux; Android 14) Chrome/131 RallyDashDisplay/2.0.0");
        Http.Request br = new Http.Request();
        br.headers.put("user-agent", "Mozilla/5.0 (Windows NT 10.0) Chrome/131");
        check(Engine.typeOf(cam, "dash").equals("camera") && Engine.typeOf(disp, "trip").equals("trip")
                && Engine.typeOf(disp, "dash").equals("dash") && Engine.typeOf(br, "trip").equals("browser"), "device types");
        check(Pairing.cookie("k").contains("rd_pair=k") && Pairing.cookie("k").contains("HttpOnly"), "the cookie");
        Map<String, Object> counts = pr.counts();
        check(Integer.valueOf(1).equals(counts.get("trip")), "counts by type: " + counts);
        check(pr.remove(d.id) && pr.check(token, null) == null, "removed: the key no longer works");
        f.delete();
    }

    /** 2.16.0: tablets joining by themselves, the kiosk setting, and the Wi-Fi QR code. */
    static void autoJoin() throws Exception {
        File f = File.createTempFile("pairauto", ".json");
        f.delete();
        Pairing pr = new Pairing(f);
        String auto = pr.addAuto("Trip tablet · SM-T510", "trip", "192.168.8.40");
        String pin = pr.add("Dash tablet", "dash", "192.168.8.41");
        check(pr.check(auto, null).auto && !pr.check(pin, null).auto, "joined by itself: marked (it can't reset the PIN)");
        Pairing again = new Pairing(f);
        check(again.check(auto, null).auto && !again.check(pin, null).auto, "the mark is kept in pairing.json");
        check(pr.devices().stream().anyMatch(d -> Boolean.TRUE.equals(d.get("auto")) && "trip".equals(d.get("type"))), "shown in Settings › Pairing");
        f.delete();
        check(Engine.tabletApp("dash") && Engine.tabletApp("trip") && Engine.tabletApp("display")
                && !Engine.tabletApp("camera") && !Engine.tabletApp("browser"), "only the Dash and Trip apps join by themselves");
        Config c = new Config();
        check(c.autoJoin && c.tabletKiosk && c.wifiSsid.isEmpty(), "joining by themselves and kiosk mode: on to start with");
        check(Engine.wifiQr(c) == null, "no Wi-Fi QR without the network's name");
        c.apply(Json.obj("wifi_ssid", "RallyDash 51", "wifi_password", "pa;ss:wo,rd\\x", "auto_join", false, "tablet_kiosk", false), true);
        check(!c.autoJoin && !c.tabletKiosk, "both can be switched off");
        String q = Engine.wifiQr(c);
        check("WIFI:T:WPA;S:RallyDash 51;P:pa\\;ss\\:wo\\,rd\\\\x;;".equals(q), "Wi-Fi QR, with ; : , \\ escaped: " + q);
        c.apply(Json.obj("wifi_password", ""), true);
        check("WIFI:T:nopass;S:RallyDash 51;;".equals(Engine.wifiQr(c)), "an open network");
        Config back = new Config();
        back.apply(c.toMap(true), true);
        check("RallyDash 51".equals(back.wifiSsid) && !back.autoJoin && !back.tabletKiosk, "kept in the settings");
    }

    /** A pretend camera phone: records what the camera engine asks of it. */
    static final class FakeCam implements CamEngine.Platform {
        final List<String> calls = new ArrayList<>();
        final File dir;
        boolean openOk = true;
        Map<String, Object> overlay;
        int overlays;
        FakeCam(File dir) { this.dir = dir; }
        Map<String, Object> wifi = Json.obj("on", false), device = Json.obj("battery", 80);
        public Map<String, Object> wifi() { return wifi; }
        public boolean open(CamEngine.Settings s) { calls.add("open " + s.source + " " + s.width + "x" + s.height); return openOk; }
        public void close() { calls.add("close"); }
        public void startStream(String url) { calls.add("stream " + url); }
        public void stopStream() { calls.add("stopstream"); }
        public void startRecord(File f) { calls.add("record " + f.getName()); try { f.createNewFile(); } catch (IOException e) { throw new RuntimeException(e); } }
        public void stopRecord() { calls.add("stoprecord"); }
        public void setMaxBitrate(int bps) { calls.add("bitrate " + bps); }
        public void setOverlay(Map<String, Object> o) { overlay = o; overlays++; }
        public byte[] snapshot() { return null; }
        public List<Map<String, Object>> sources() { return new ArrayList<>(); }
        public Map<String, Object> device() { return device; }
        public File filesDir() { return dir; }
        public File recordDir() { return new File(dir, "rec"); }
        String base;
        Map<String, Object> offered = Json.obj();
        int offers;
        public String controllerBase() { return base; }
        public void offerUpdate(Map<String, Object> u) { offered = u; offers++; }
        public java.io.InputStream asset(String name) throws IOException { throw new IOException("none"); }
        public String lastError() { return "no camera"; }
        boolean has(String c) { return calls.contains(c); }
        String last() { return calls.isEmpty() ? "" : calls.get(calls.size() - 1); }
    }

    /** The camera phone: on and off by mode, reconnecting, bitrate held down, files, settings, the overlay. */
    @SuppressWarnings("unchecked")
    static void camera() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("cam").toFile();
        FakeCam fc = new FakeCam(dir);
        CamEngine ce = new CamEngine(fc);
        String url = "rtsp://pistream:secret@rally-tracker.co.uk:8554/cam";
        ce.change(Json.obj("url", url, "does", "both", "segment_min", 1, "keep_free_mb", 200));
        ce.tick(100);
        check(fc.has("open usb 1280x720") && fc.has("stream " + url) && fc.calls.stream().anyMatch(x -> x.startsWith("record cam-"))
                && fc.has("bitrate 1500000"), "always: opens, streams, records: " + fc.calls);
        check("connecting".equals(ce.status().get("state")), "connecting");
        ce.connected();
        check("live".equals(ce.status().get("state")), "live");
        // the signal drops: try again after 2 s, then 4 s
        ce.failed("timeout", false);
        check(fc.last().equals("stopstream") && Math.abs(ce.retryAt() - 102) < 0.01, "retry in 2 s: " + ce.retryAt());
        fc.calls.clear();
        ce.tick(101);
        check(!fc.calls.stream().anyMatch(x -> x.startsWith("stream ")), "waits for the retry");
        ce.tick(102.1);
        check(fc.has("stream " + url), "retried");
        ce.failed("timeout", false);
        check(Math.abs(ce.retryAt() - 106.1) < 0.01, "then 4 s: " + ce.retryAt());
        ce.tick(107);
        ce.connected();
        // messages waiting at the controller: hold the bitrate at the lowest, then back up
        fc.calls.clear();
        ce.setFeed(Json.obj("queue", 3), 107, "http://x");
        ce.tick(107.5);
        check(fc.has("bitrate 300000"), "held down while messages wait: " + fc.calls);
        ce.setFeed(Json.obj("queue", 0), 108, "http://x");
        ce.tick(108.5);
        check(fc.last().equals("bitrate 1500000"), "back up when they've gone: " + fc.calls);
        // a new file each minute
        fc.calls.clear();
        ce.tick(160.6);
        check(fc.calls.size() >= 2 && fc.calls.get(0).equals("stoprecord") && fc.calls.get(1).startsWith("record cam-"), "new file: " + fc.calls);
        // a changed resolution reopens the camera
        fc.calls.clear();
        ce.change(Json.obj("res", "854x480"));
        ce.tick(161);
        check(fc.calls.indexOf("close") >= 0 && fc.calls.contains("open usb 854x480"), "reopened: " + fc.calls);
        // stop (any mode) and start
        ce.command("stop");
        fc.calls.clear();
        ce.tick(162);
        check(fc.has("close") && "off".equals(ce.status().get("state")), "stopped: " + fc.calls);
        ce.command("start");
        ce.tick(163);
        check(fc.calls.contains("open usb 854x480"), "started again");
        // stage mode: on while armed or running, and 30 s after the finish
        ce.change(Json.obj("mode", "stage"));
        Map<String, Object> idle = Json.obj("queue", 0, "stage", Json.obj("state", "idle"));
        ce.setFeed(idle, 170, "x");
        ce.tick(170);
        check("off".equals(ce.status().get("state")), "stage mode, no stage: off");
        ce.setFeed(Json.obj("queue", 0, "stage", Json.obj("state", "running", "elapsed_s", 12.3)), 180, "x");
        ce.tick(180);
        check(!"off".equals(ce.status().get("state")), "on in the stage");
        ce.setFeed(Json.obj("queue", 0, "stage", Json.obj("state", "stopped")), 200, "x");
        ce.tick(200);
        ce.setFeed(Json.obj("queue", 0, "stage", Json.obj("state", "stopped")), 225, "x");
        ce.tick(225);
        boolean tailOn = !"off".equals(ce.status().get("state"));
        ce.setFeed(Json.obj("queue", 0, "stage", Json.obj("state", "stopped")), 231, "x");
        ce.tick(231);
        check(tailOn && "off".equals(ce.status().get("state")), "30 s after the finish, then off");
        // no camera: an error, tried again in 5 s
        ce.change(Json.obj("mode", "always"));
        fc.openOk = false;
        fc.calls.clear();
        ce.tick(240);
        ce.tick(242);
        check("error".equals(ce.status().get("state")) && fc.calls.stream().filter(x -> x.startsWith("open")).count() == 1,
                "camera missing: error, tried again later: " + fc.calls);
        fc.openOk = true;
        ce.tick(245.5);
        // settings: bad values refused, the password never shown
        boolean bad = false;
        try { ce.change(Json.obj("url", "http://nope")); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "a web address refused");
        Map<String, Object> st = (Map<String, Object>) ce.status().get("settings");
        check("rtsp://pistream:••••@rally-tracker.co.uk:8554/cam".equals(st.get("url")), "password hidden: " + st.get("url"));
        ce.change(Json.obj("url", st.get("url"), "label", "Car 42"));
        check(ce.settings().url.equals(url), "hidden password left as it was");
        check(CamEngine.hidePassword("srt://h:8890?streamid=publish:cam:pistream:pw").equals("srt://h:8890?streamid=publish:cam:pistream:••••"), "srt password hidden");
        // the overlay, from the controller's feed
        ce.setFeed(Json.obj("queue", 0, "speed", 63.0, "speed_unit", "mph", "rpm", 6400, "rev_scale", 8000, "shift_rpm", 6200,
                "shift_start", 5500, "dist_unit", "miles", "inter_m", 3218.7, "local", "14:02:11", "vehicle", "Micra",
                "g", Json.obj("long_g", -0.8, "lat_g", 0.4),
                "stage", Json.obj("state", "running", "name", "SS3 Sweet Lamb", "elapsed_s", 184.56, "togo_m", 4023.4)), 250, "x");
        int before = fc.overlays;
        ce.tick(250);
        Map<String, Object> o = fc.overlay;
        check(o != null && "63".equals(o.get("speed")) && Boolean.TRUE.equals(o.get("shift")) && "SS3 Sweet Lamb".equals(o.get("stage_name"))
                && "3:04.6".equals(o.get("stage_time")) && "2.50 mi".equals(o.get("togo")) && "Car 42".equals(o.get("label"))
                && "14:02:11".equals(o.get("clock")) && Math.abs(((Number) o.get("rpm_frac")).doubleValue() - 0.8) < 0.001, "overlay: " + o);
        ce.tick(250.5);
        check(fc.overlays == before + 1, "not drawn again when nothing changed");
        ce.tick(254);
        check(Boolean.TRUE.equals(fc.overlay.get("offline")) && fc.overlay.get("speed") == null, "controller gone: OFFLINE, no frozen numbers: " + fc.overlay);
        // recordings: oldest deleted to keep space free (never the newest two)
        File rd = fc.recordDir();
        for (int i = 0; i < 4; i++) new File(rd, "cam-2026010" + i + "-000000.mp4").createNewFile();
        ce.change(Json.obj("keep_free_mb", 100000));
        ce.keepFree(rd);
        File[] left = rd.listFiles();
        check(left != null && left.length == 2, "oldest deleted, newest two kept: " + Arrays.toString(left));
        // the overlay draws (through a painter that counts) and leaves out what it has no data for
        final int[] texts = {0};
        uk.co.rallytracker.dash.core.OverlayArt.Painter cnt = new uk.co.rallytracker.dash.core.OverlayArt.Painter() {
            public void rect(float x, float y, float w, float h, int c, float r) {}
            public void text(String t, float x, float b, float sz, int c, boolean bold, int al) { texts[0]++; check(x >= 0 && x <= 1280 && sz > 0, "text in the band: " + t + " at " + x); }
            public float width(String t, float sz, boolean bold) { return t.length() * sz * 0.5f; }
            public void circle(float x, float y, float r, int c, boolean f, float st) {}
            public void line(float a1, float b1, float a2, float b2, int c, float st) {}
        };
        uk.co.rallytracker.dash.core.OverlayArt.draw(cnt, o, 1280, uk.co.rallytracker.dash.core.OverlayArt.height(1280, 720, "m"));
        check(texts[0] >= 9, "overlay drew its items: " + texts[0]);
        check(CamEngine.clockTime(3725) .equals("1:02:05") && CamEngine.dist(12345, false).equals("12.35 km"), "formats");
    }

    /** Clear: timer at zero, no stage chosen, list kept. */
    @SuppressWarnings("unchecked")
    static void stageClear() {
        Trip trip = new Trip(new Config(), null, new Trip.Clock("Europe/London", () -> 1797399960.0));
        trip.command(Json.obj("cmd", "stages_set", "stages", Arrays.asList(Json.obj("name", "SS1", "len_m", 2000, "bogey_s", 120))));
        trip.command(Json.obj("cmd", "stage_start"));
        trip.command(Json.obj("cmd", "stage_stop"));
        trip.command(Json.obj("cmd", "stage_clear"));
        Map<String, Object> snap = trip.snapshot();
        Map<String, Object> st = (Map<String, Object>) snap.get("stage");
        check("idle".equals(st.get("state")) && st.get("name") == null && st.get("len_m") == null && st.get("bogey_s") == null
                && st.get("idx") == null && st.get("last") == null && ((List<?>) snap.get("stages")).size() == 1, "stage cleared: " + st);
    }

    /** Remote buttons: learn, press and hold, bounce, moving an action, kept, backed up, cleared. */
    @SuppressWarnings("unchecked")
    static void remoteButtons() throws Exception {
        File tmp = File.createTempFile("remote", ".json");
        tmp.delete();
        Remote r = new Remote(tmp);
        check(r.key(66, "ENTER", false) == null, "an unknown key does nothing");
        r.learn("zero", "press");
        check("".equals(r.key(66, "ENTER", false)), "learning takes the next key");
        r.learn("undo", "hold");
        check("".equals(r.key(66, "ENTER", true)), "a hold learnt on the same key");
        Thread.sleep(300);
        check("zero".equals(r.key(66, "ENTER", false)), "press zeros");
        Thread.sleep(300);
        check("undo".equals(r.key(66, "ENTER", true)), "hold undoes");
        check(r.key(66, "ENTER", false) == null, "a bounce within 0.25 s is ignored");
        r.learn("zero", "press");
        r.key(24, "VOLUME_UP", false);
        Map<String, Object> keys = (Map<String, Object>) r.state().get("keys");
        check(!((Map<String, Object>) keys.get("66")).containsKey("press") && "zero".equals(((Map<String, Object>) keys.get("24")).get("press")),
                "an action moves to the new key: " + keys);
        boolean bad = false;
        try { r.learn("launch_missiles", "press"); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "unknown action refused");
        Remote again = new Remote(tmp);
        check(Json.write(again.all()).equals(Json.write(r.all())), "kept in remote.json: " + Json.write(again.all()));
        Map<String, Object> b = Backup.snapshot(new Config(), new Layouts(null), "t", null, r.all());
        Remote fresh = new Remote(null);
        check(fresh.setAll(Json.parse(Json.write(b.get("remote")))) == 2, "restored from the backup");
        r.clear("undo");
        check(r.all().size() == 1, "clearing undo leaves one key: " + Json.write(r.all()));
        r.clear(null);
        check(r.all().isEmpty(), "all cleared");
        // three identical camera-shutter buttons: same key, different remotes
        r.learn("zero", "press"); r.key(24, "aaa111", "VOLUME_UP · AB Shutter3 #111", false);
        r.learn("startstop", "press"); r.key(24, "bbb222", "VOLUME_UP · AB Shutter3 #222", false);
        r.learn("freeze", "press"); r.key(24, "ccc333", "VOLUME_UP · AB Shutter3 #333", false);
        check("zero".equals(r.key(24, "aaa111", "x", false)) && "startstop".equals(r.key(24, "bbb222", "x", false))
                && "freeze".equals(r.key(24, "ccc333", "x", false)), "identical buttons told apart");
        check(r.key(24, "ddd444", "x", false) == null, "a fourth identical button does nothing");
        Remote back = new Remote(null);
        back.setAll(Json.parse(Json.write(r.all())));
        Thread.sleep(300);
        check("startstop".equals(back.key(24, "bbb222", "x", false)), "kept with the remote: " + Json.write(r.all()));
        tmp.delete();
    }

    /** The stage list: choose a stage, arm, start on moving off (snapped to the minute), bogey, the finish prompt, Finish, the next stage. */
    @SuppressWarnings("unchecked")
    static void tripStages() throws IOException {
        final double[] w = {1797399960.0};           // a whole minute
        Trip.Clock clock = new Trip.Clock("Europe/London", () -> w[0]);
        File tmp = File.createTempFile("trip", ".json");
        tmp.delete();
        Trip trip = new Trip(new Config(), tmp, clock);
        trip.command(Json.obj("cmd", "stages_set", "stages", Arrays.asList(Json.obj("name", "SS1 Chipping", "len_m", 2000, "bogey_s", 120),
                Json.obj("name", "SS2", "len_m", 5000, "bogey_s", 300))));
        Map<String, Object> st = (Map<String, Object>) trip.snapshot().get("stage");
        check("SS1 Chipping".equals(st.get("name")) && ((Number) st.get("len_m")).intValue() == 2000 && ((Number) st.get("bogey_s")).intValue() == 120,
                "first stage chosen: " + st);
        boolean bad = false;
        try { trip.command(Json.obj("cmd", "stages_set", "stages", Arrays.asList(Json.obj("name", "x", "len_m", -5)))); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "a negative length refused");
        trip.command(Json.obj("cmd", "stage_arm"));
        double t0 = w[0];
        // waiting at the start line, then away 3 s after the minute
        for (int i = 0; i <= 63; i++) {
            w[0] = t0 + i;
            trip.feed(new Fix((long) (w[0] * 1000), 52.6, 1.3, i < 63 ? 0.0 : 3.0, null, null, 9, 0.9));
        }
        st = (Map<String, Object>) trip.snapshot().get("stage");
        check("running".equals(st.get("state")) && ((Number) st.get("start")).doubleValue() == t0 + 60 && "on the minute".equals(st.get("how")),
                "started on the minute: " + st);
        Object promptNear = null, promptAt = null, promptMid = "unset";
        for (int i = 64; i < 200; i++) {
            w[0] = t0 + i;
            trip.feed(new Fix((long) (w[0] * 1000), 52.6, 1.3, 20, null, null, 9, 0.9));
            Map<String, Object> now = (Map<String, Object>) trip.snapshot().get("stage");
            if (i == 110) {
                double vs = ((Number) now.get("vs_bogey_s")).doubleValue();
                check(vs < -5 && vs > -30, "quicker than bogey pace half way: " + vs);
                promptMid = now.get("prompt");
            }
            if (i == 155) promptNear = now.get("prompt");        // about 1.82 km of 2 km
            if (i == 175) promptAt = now.get("prompt");          // past 2 km
        }
        check(promptMid == null && "near".equals(promptNear) && "at_length".equals(promptAt),
                "the navigator is prompted: nothing half way, near the end, then at the stage length: " + promptMid + ", " + promptNear + ", " + promptAt);
        st = (Map<String, Object>) trip.snapshot().get("stage");
        check("running".equals(st.get("state")) && ((Number) st.get("togo_m")).doubleValue() < -500,
                "the timer never stops by itself: still running well past the stage length: " + st.get("togo_m"));
        trip.command(Json.obj("cmd", "auto_finish", "on", true));      // an older page: no effect
        trip.command(Json.obj("cmd", "stage_stop"));                     // the navigator presses Finish at the board
        st = (Map<String, Object>) trip.snapshot().get("stage");
        Map<String, Object> last = (Map<String, Object>) st.get("last");
        check(last != null && "SS1 Chipping".equals(last.get("name")) && Math.abs(((Number) last.get("time_s")).doubleValue() - 139) < 0.15
                && !Boolean.TRUE.equals(last.get("auto")), "finished where Finish was pressed: " + last);
        check("SS2".equals(st.get("name")) && ((Number) st.get("idx")).intValue() == 1, "on to the next stage: " + st.get("name"));
        // armed, moving off at no particular time: from the last standstill
        trip.command(Json.obj("cmd", "stage_arm"));
        double t1 = t0 + 430;
        for (int i = 0; i <= 25; i++) {
            w[0] = t1 + i;
            trip.feed(new Fix((long) (w[0] * 1000), 52.6, 1.3, i < 25 ? 0.0 : 4.0, null, null, 9, 0.9));
        }
        st = (Map<String, Object>) trip.snapshot().get("stage");
        check("running".equals(st.get("state")) && ((Number) st.get("start")).doubleValue() == t1 + 24 && "on moving off".equals(st.get("how")),
                "started from the last standstill (not near a minute): " + st);
        trip.command(Json.obj("cmd", "stage_stop"));
        check(trip.csv().contains("SS1 Chipping") && trip.csv().contains(",2:00"), "the log has the stage and its bogey");
        List<Map<String, String>> evs = trip.takeEvents();
        StringBuilder types = new StringBuilder();
        if (evs != null) for (Map<String, String> e : evs) types.append(e.get("type")).append(' ');
        check(types.toString().equals("stage_start stage_finish stage_start stage_finish ") && "SS1 Chipping".equals(evs.get(1).get("stage"))
                && "139.0".equals(evs.get(1).get("time_s")) && "120".equals(evs.get(1).get("bogey_s")) && "0".equals(evs.get(1).get("auto"))
                && "minute".equals(evs.get(0).get("how")), "stage events for the tracker: " + evs);
        Map<String, String> aws = trip.forAws();
        check(aws != null && "SS2".equals(aws.get("stage")) && "stopped".equals(aws.get("stage_state")) && "300".equals(aws.get("stage_bogey_s")),
                "the stage in the AWS message: " + aws);
        trip.save();
        Trip again = new Trip(new Config(), tmp, clock);
        Map<String, Object> st2 = (Map<String, Object>) again.snapshot().get("stage");
        check(((List<Object>) again.snapshot().get("stages")).size() == 2 && ((Number) st2.get("count")).intValue() == 2, "the stage list kept across a restart");
        tmp.delete();
    }

    @SuppressWarnings("unchecked")
    static void nmea(File fx) throws IOException {
        Map<String, Object> t = (Map<String, Object>) Json.parse(read(new File(fx, "nmea.json")));
        Nmea p = new Nmea();
        List<Fix> got = new ArrayList<>();
        for (Object l : (List<Object>) t.get("lines")) {
            Fix f = p.feed((String) l);
            if (f != null) got.add(f);
        }
        List<Object> want = (List<Object>) t.get("fixes");
        check(got.size() == want.size(), "nmea: " + got.size() + " fixes vs pitrack " + want.size());
        for (int i = 0; i < Math.min(got.size(), want.size()); i++) {
            Map<String, Object> w = (Map<String, Object>) want.get(i);
            Fix f = got.get(i);
            Map<String, Object> mine = Json.obj("ms", f.utcMs, "lat", f.lat, "lon", f.lon, "speed_mph", f.speedMph(),
                    "course", f.course, "sats", f.sats, "hdop", f.hdop, "alt", f.alt);
            String diff = same(Json.parse(Json.write(mine)), w, "nmea[" + i + "]");
            check(diff == null, String.valueOf(diff));
        }
    }

    /** A USB receiver at an unknown speed: found, then read at 10 fixes a second. */
    static void extGps() throws Exception {
        Config c = new Config();
        c.apply(Json.obj("gps_source", "usb"), true);
        List<Fix> fixes = Collections.synchronizedList(new ArrayList<Fix>());
        List<String> states = Collections.synchronizedList(new ArrayList<String>());
        NmeaGps g = new NmeaGps(c, cc -> new SimNmeaTransport(4800, cc.gpsBaud, 10), new NmeaGps.Sink() {
            public void fix(Fix f) { fixes.add(f); }
            public void state(String s, Integer sats, String m) { states.add(s + ": " + m); }
        });
        g.start();
        long end = System.currentTimeMillis() + 12000;
        while (System.currentTimeMillis() < end && fixes.size() < 30) Thread.sleep(100);
        g.shutdown();
        check(fixes.size() >= 30, "external GPS gave " + fixes.size() + " fixes; " + states);
        check(g.name.endsWith("at 4800 baud"), "found the speed: " + g.name);
        if (fixes.size() >= 2) {
            Fix a = fixes.get(0), b = fixes.get(1);
            check(b.utcMs - a.utcMs == 100 && Math.abs(a.speedMs - 25) < 0.01 && a.sats == 12 && a.alt == 41.0,
                    "external GPS fixes: " + (b.utcMs - a.utcMs) + " ms apart, " + a.speedMs + " m/s");
        }
    }

    /** Rotates car-frame vectors into a device mounted at an odd angle (rows: device axes in car terms). */
    static double[] dev(double[][] m, double[] v) {
        return new double[]{m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2], m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
                m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2]};
    }

    /** Calibrates a device mounted at an odd angle, then checks braking, a left bend and a bump come out right. */
    @SuppressWarnings("unchecked")
    static void motion() throws Exception {
        // the device: tilted 30 degrees back and turned 120 degrees from the car's forward
        double a = Math.toRadians(120), b = Math.toRadians(30);
        double[][] rz = {{Math.cos(a), -Math.sin(a), 0}, {Math.sin(a), Math.cos(a), 0}, {0, 0, 1}};
        double[][] rx = {{1, 0, 0}, {0, Math.cos(b), -Math.sin(b)}, {0, Math.sin(b), Math.cos(b)}};
        double[][] carToDev = new double[3][3];
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) for (int k = 0; k < 3; k++) carToDev[i][j] += rx[i][k] * rz[k][j];
        File dir = java.nio.file.Files.createTempDirectory("mot").toFile();
        final List<Double>[] saved = new List[1];
        final double[] spd = {15};
        final String[] stamp = {"20261214-120000"};
        Config c = new Config();
        Motion m = new Motion(c, dir, () -> stamp[0], () -> spd[0], cal -> saved[0] = cal);
        double t = 0, G = Motion.G;
        Random rnd = new Random(3);
        double[] bias = {0.01, -0.02, 0.005};
        m.command("calibrate");
        // car-frame specific force f = a + up*g; gyro in car frame (rad/s)
        for (int i = 0; i < 1000; i++) {                       // 10 s of samples at 100 Hz
            t += 0.01;
            double[] fCar, wCar = {0, 0, 0};
            if (t < 4) fCar = new double[]{0, 0, G};                       // still
            else if (t < 5) fCar = new double[]{0, 0, G};                  // rolling, steady
            else if (t < 6.5) { fCar = new double[]{-0.6 * G, 0, G}; spd[0] -= 0.06; }   // braking
            else fCar = new double[]{0, 0, G};
            double[] fd = dev(carToDev, fCar), wd = dev(carToDev, wCar);
            m.gyro(wd[0] + bias[0], wd[1] + bias[1], wd[2] + bias[2]);
            m.accel(1.8e12 + t * 1000, t, fd[0] + rnd.nextGaussian() * 0.03, fd[1] + rnd.nextGaussian() * 0.03, fd[2] + rnd.nextGaussian() * 0.03);
        }
        check(saved[0] != null && saved[0].size() == 12, "motion calibrated: " + m.status().get("cal"));
        if (saved[0] == null) return;
        c.apply(Json.obj("motion_cal", saved[0]), true);
        m.reconfigure(c);
        m.takePeaks();
        // a left bend: 0.8 g to the left, turning left at 30 deg/s; then a bump of 2.5 g
        for (int i = 0; i < 100; i++) {
            t += 0.01;
            double[] fCar = i == 50 ? new double[]{0, 0.8 * G, 2.5 * G} : new double[]{0, 0.8 * G, G};
            double[] wCar = {0, 0, Math.toRadians(30)};
            double[] fd = dev(carToDev, fCar), wd = dev(carToDev, wCar);
            m.gyro(wd[0] + bias[0], wd[1] + bias[1], wd[2] + bias[2]);
            m.accel(1.8e12 + t * 1000, t, fd[0], fd[1], fd[2]);
        }
        Map<String, Object> now = (Map<String, Object>) m.status().get("now");
        check(now != null && Math.abs(((Number) now.get("lat_g")).doubleValue() - 0.8) < 0.03
                        && Math.abs(((Number) now.get("long_g")).doubleValue()) < 0.03
                        && Math.abs(((Number) now.get("yaw")).doubleValue() - 30) < 1,
                "left bend comes out as +0.8 g lateral, +30 deg/s yaw: " + now);
        Map<String, String> pk = m.takePeaks();
        // smoothed: the bend's steady 0.8 g counts, a single-sample jolt doesn't
        check(pk != null && pk.get("g_lat").equals("0.80") && Double.parseDouble(pk.get("g_vmax")) < 1.3 && pk.get("yaw").startsWith("30."),
                "peaks (smoothed): " + pk);
        // braking comes out negative
        for (int i = 0; i < 60; i++) {
            t += 0.01;
            double[] fd = dev(carToDev, new double[]{-0.7 * G, 0, G}), wd = dev(carToDev, new double[]{0, 0, 0});
            m.gyro(wd[0] + bias[0], wd[1] + bias[1], wd[2] + bias[2]);
            m.accel(1.8e12 + t * 1000, t, fd[0], fd[1], fd[2]);
        }
        pk = m.takePeaks();
        check(pk != null && pk.get("g_lon").equals("-0.70"), "braking peak: " + pk);
        m.tick(t);
        stamp[0] = null;
        m.accel(1.8e12 + t * 1000, t, 0, 0, G);
        File log = new File(dir, "motion-20261214-120000.csv");
        List<String> lines = java.nio.file.Files.readAllLines(log.toPath());
        check(lines.size() == 1 + 1000 + 100 + 60 && lines.get(0).startsWith("time,t_ms,ax,ay,az"), "motion log rows: " + lines.size());
        check(lines.get(lines.size() - 1).split(",", -1).length == 15 && lines.get(0).endsWith(",yaw_dps,mounted") && lines.get(5).endsWith(",1")
                && Math.abs(Long.parseLong(lines.get(5).split(",")[1]) - (long) (1.8e12 + 0.05 * 1000)) <= 1, "motion log columns, t_ms");
        // the message carries the peaks
        String msg = Tracker.message(new Fix(1797000000000L, 52.6, 1.3, 10, null, null, null, null), "", Arrays.asList("gps_ms", "g"),
                pkMap("0.12", "-0.80", "1.40", "0.60", "-25.0"));
        check(msg.endsWith(",\"gps_ms\":\"1797000000000\",\"g_lon\":\"0.12\",\"g_lat\":\"-0.80\",\"g_vmax\":\"1.40\",\"g_vmin\":\"0.60\",\"yaw\":\"-25.0\"}"),
                "message with g: " + msg);
    }

    /** Logs to a stand-in S3 through a stand-in credentials provider; the parts joined are the logs exactly. */
    @SuppressWarnings("unchecked")
    static void upload(File pki, int credPort, int s3Port) throws Exception {
        Map<String, String> s = Certs.parseSecrets(read(new File(pki, "Secrets.h")));
        File dir = java.nio.file.Files.createTempDirectory("up").toFile();
        File certs = new File(dir, "certs"), logs = new File(dir, "logs");
        logs.mkdirs();
        Certs.write(certs, s.get("ca"), s.get("cert"), s.get("key"));
        Config c = new Config();
        c.apply(Json.obj("upload", true, "s3_bucket", "rally-logs", "cred_host", "localhost:" + credPort,
                "thing_name", "rally_tracker", "s3_endpoint", "http://127.0.0.1:" + s3Port), true);
        final String[] run = {"20261214-101500"};
        File eng = new File(logs, "pidash-20261214-101500.csv"), mot = new File(logs, "motion-20261214-101500.csv"),
                old = new File(logs, "pidash-20261213-090000.csv");
        StringBuilder e1 = new StringBuilder("time,rpm\n"), m1 = new StringBuilder(Motion.HEAD);
        for (int i = 0; i < 500; i++) e1.append("2026-12-14 10:15:").append(i).append(",").append(3000 + i).append('\n');
        for (int i = 0; i < 5000; i++) m1.append("2026-12-14 10:15:00.000,0.1,0.2,9.8,0,0,0,0.01,0.02,1.0,0,0,").append(i).append('\n');
        java.nio.file.Files.write(old.toPath(), "time,rpm\nold,1\n".getBytes(StandardCharsets.UTF_8));
        java.nio.file.Files.write(eng.toPath(), (e1 + "2026-12-14 10:16:00,40").getBytes(StandardCharsets.UTF_8));   // a line being written
        java.nio.file.Files.write(mot.toPath(), m1.toString().getBytes(StandardCharsets.UTF_8));
        java.nio.file.Files.write(new File(logs, "stage-20261214-101500.csv").toPath(), StageLog.HEAD.getBytes(StandardCharsets.UTF_8));
        Uploader u = new Uploader(c, logs, certs, new File(dir, "upload.json"), () -> run[0]);
        u.uploadOnce();
        check("ok".equals(u.status().get("state")), "upload round 1: " + u.status());
        // more data; the run ends; a fresh Uploader (as after a restart) carries on from upload.json
        try (FileOutputStream o = new FileOutputStream(eng, true)) {
            o.write("00\n2026-12-14 10:16:01,4100\n".getBytes(StandardCharsets.UTF_8));
        }
        run[0] = null;
        Uploader u2 = new Uploader(c, logs, certs, new File(dir, "upload.json"), () -> run[0]);
        u2.uploadOnce();
        u2.uploadOnce();                                     // nothing new: nothing sent
        check(((Number) u2.status().get("parts")).intValue() == 1, "round 2 sent one part: " + u2.status());
        java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + s3Port + "/").openConnection();
        Map<String, Object> got = Json.parseObject(Uploader.readAll(h.getInputStream()));
        Map<String, Object> objs = (Map<String, Object>) got.get("objects");
        check(((List<Object>) got.get("problems")).isEmpty(), "S3 signature checks (botocore): " + got.get("problems"));
        check(objs.keySet().equals(new HashSet<>(Arrays.asList(
                "/rally-logs/rallydash/rally_tracker/20261214-101500/engine-0001.csv.gz",
                "/rally-logs/rallydash/rally_tracker/20261214-101500/engine-0002.csv.gz",
                "/rally-logs/rallydash/rally_tracker/20261214-101500/motion-0001.csv.gz",
                "/rally-logs/rallydash/rally_tracker/20261214-101500/stage-0001.csv.gz",
                "/rally-logs/rallydash/rally_tracker/20261213-090000/engine-0001.csv.gz"))), "S3 keys: " + objs.keySet());
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        for (String k : new String[]{"engine-0001", "engine-0002"}) {
            joined.write(Base64.getDecoder().decode((String) objs.get("/rally-logs/rallydash/rally_tracker/20261214-101500/" + k + ".csv.gz")));
        }
        String whole = new String(gunzip(joined.toByteArray()), StandardCharsets.UTF_8);
        check(whole.equals(read(eng)), "the engine log's parts joined are the log exactly");
        String m = new String(gunzip(Base64.getDecoder().decode((String) objs.get(
                "/rally-logs/rallydash/rally_tracker/20261214-101500/motion-0001.csv.gz"))), StandardCharsets.UTF_8);
        check(m.equals(read(mot)), "the motion log arrived whole");
    }

    /** The credentials endpoint lists other authorities when it asks for a certificate: ours must still go. */
    static void clientCertAlwaysSent(File pki, int port) throws Exception {
        Map<String, String> s = Certs.parseSecrets(read(new File(pki, "Secrets.h")));
        File certs = java.nio.file.Files.createTempDirectory("cc").toFile();
        Certs.write(certs, s.get("ca"), s.get("cert"), s.get("key"));
        javax.net.ssl.HttpsURLConnection h = (javax.net.ssl.HttpsURLConnection) new java.net.URL("https://localhost:" + port + "/").openConnection();
        h.setSSLSocketFactory(Certs.clientFactory(certs));
        String r;
        try {
            r = "HTTP " + h.getResponseCode();
        } catch (IOException e) {
            r = e.toString();
        }
        check(r.equals("HTTP 200"), "device certificate sent to a server listing other authorities: " + r);
    }

    static byte[] gunzip(byte[] b) throws IOException {
        try (java.util.zip.GZIPInputStream g = new java.util.zip.GZIPInputStream(new ByteArrayInputStream(b))) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = g.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }

    /** The simulated drive: a closed lap, sensible speeds, fixes flowing. */
    static void simDrive() throws Exception {
        List<Fix> got = Collections.synchronizedList(new ArrayList<Fix>());
        SimDrive d = new SimDrive(52.6, 1.3, 10, new NmeaGps.Sink() {
            public void fix(Fix f) { got.add(f); }
            public void state(String st, Integer sats, String m) { }
        });
        double lap = d.lapM();
        check(lap > 3000 && lap < 4000, "lap length " + lap);
        double vmin = 1e9, vmax = 0, worstJump = 0;
        double[] prev = d.at(lap - 1);
        for (double s = 0; s < lap; s += 1) {
            double[] p = d.at(s);
            if (s > 50 && s < lap - 50) { vmin = Math.min(vmin, p[3]); vmax = Math.max(vmax, p[3]); }
            worstJump = Math.max(worstJump, Math.hypot(p[0] - prev[0], p[1] - prev[1]));
            prev = p;
        }
        check(worstJump < 2.1, "the lap joins up: biggest step " + worstJump + " m");
        check(vmax <= SimDrive.VMAX + 1e-9 && vmax > 25 && vmin > 6 && vmin < 20, "speeds " + vmin + "–" + vmax + " m/s");
        d.start();
        Thread.sleep(1500);
        d.shutdown();
        check(got.size() >= 10 && got.get(0).sats == 12, "simulated fixes: " + got.size());
    }

    /** A Secrets.h from new-vehicle.ps1 also carries the client ID, the topic and the vehicle's name. */
    static void secretsExtras() {
        String h = "#define THINGNAME \"veh-3f9c\"\nconst char CLIENT_ID[] = \"veh-3f9c\";\n"
                + "const char AWS_IOT_PUBLISH_TOPIC[] = \"RALLY/LOC/veh-3f9c\";\nconst char AWS_IOT_SUBSCRIBE_TOPIC[] = \"esp32/sub\";\n"
                + "const char VEHICLE_NAME[] = \"Micra K11\";\n";
        Map<String, String> s = Certs.parseSecrets(h);
        check("veh-3f9c".equals(s.get("thing")) && "veh-3f9c".equals(s.get("client_id")) && "RALLY/LOC/veh-3f9c".equals(s.get("topic"))
                && "Micra K11".equals(s.get("vehicle_name")), "Secrets.h extras: " + s);
    }

    /**
     * 2.26.1: parking ends the run, and mustn't stop anything else. The logger, ending it, waited for the motion sensors, and
     * they waited for the logger: GPS, tracking and the controller's screen then stopped for good.
     */
    static void parkedKeepsGoing() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("parked").toFile();
        java.nio.file.Files.write(new File(dir, "settings.json").toPath(), ("{\"dash_port\": 48184, \"trip_port\": 48194, \"link\": \"off\","
                + " \"tracker\": true, \"gps_source\": \"tablet\", \"log_park_s\": 10, \"log_stop_after_s\": 1}").getBytes(StandardCharsets.UTF_8));
        Engine e = controller(dir);
        final boolean[] on = {true};
        final java.util.concurrent.atomic.AtomicLong fixes = new java.util.concurrent.atomic.AtomicLong(), answers = new java.util.concurrent.atomic.AtomicLong();
        final String[] run = {null, null};
        Thread sensors = new Thread(() -> {
            while (on[0]) {
                synchronized (e.motion()) {           // held a little longer than on a phone, so that it's caught every time
                    e.motion().accel(System.currentTimeMillis(), Mono.now(), 0, 0, 9.81);
                    try { Thread.sleep(3); } catch (InterruptedException x) { return; }
                    e.motion().accel(System.currentTimeMillis(), Mono.now(), 0, 0, 9.81);
                }
                try { Thread.sleep(1); } catch (InterruptedException x) { return; }
            }
        });
        Thread gps = new Thread(() -> {
            double lat = 52.34;
            for (int i = 0; on[0]; i++) {
                boolean moving = i < 40;       // 4 s: a run starts after 3 (2.27.2)
                if (moving) lat += 1e-5;
                e.onFix(new Fix(System.currentTimeMillis(), lat, 1.67, moving ? 10 : 0, 0.0, 30.0, 9, 0.9));
                fixes.incrementAndGet();
                try { Thread.sleep(100); } catch (InterruptedException x) { return; }
            }
        });
        Thread page = new Thread(() -> {
            while (on[0]) {
                Object r = ((Map<?, ?>) e.status().get("log")).get("run");
                if (r != null) run[0] = r.toString();
                else if (run[0] != null) run[1] = "ended";
                answers.incrementAndGet();
                try { Thread.sleep(100); } catch (InterruptedException x) { return; }
            }
        });
        for (Thread t : new Thread[]{sensors, gps, page}) { t.setDaemon(true); t.start(); }
        // the run ends after 10 s parked, looked at every 2 s
        for (int i = 0; i < 200 && run[1] == null; i++) Thread.sleep(100);
        Thread.sleep(500);
        long f = fixes.get(), n = answers.get();
        Thread.sleep(1500);
        long[] stuck = java.lang.management.ManagementFactory.getThreadMXBean().findDeadlockedThreads();
        check(run[0] != null, "parked: a run started");
        check(stuck == null, "parked: nothing waits for itself for ever: " + (stuck == null ? 0 : stuck.length) + " threads stuck");
        check(fixes.get() > f + 5, "parked: GPS fixes are still taken after the run ends (" + (fixes.get() - f) + ")");
        check(answers.get() > n + 5 && run[1] != null, "parked: the screen is still answered (" + (answers.get() - n) + ")");
        on[0] = false;
        if (stuck == null) e.stop();
    }

    /** 2.26.1: the web server carries on after an error, and the history of troubles notes gaps and anything stuck. */
    /** 2.27.0: the runs listed, and a whole run as one zip, exactly as on the phone. */
    @SuppressWarnings("unchecked")
    static void runsPage() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("runs").toFile(), logs = new File(dir, "logs");
        logs.mkdirs();
        String a = "20261214-101500", b = "20261215-090000";
        Map<String, byte[]> was = new LinkedHashMap<>();
        StringBuilder motion = new StringBuilder(Motion.HEAD);
        for (int i = 0; i < 40000; i++) motion.append("2026-12-14 10:15:00.000,").append(1765707300000L + i * 10L).append(",0.1,0.2,9.8,,,,0.1,").append(i % 7).append(",1.0,,,,1\n");
        was.put("gps-" + a + ".csv", DataLogger.GPS_HEAD.getBytes(StandardCharsets.UTF_8));
        was.put("motion-" + a + ".csv", motion.toString().getBytes(StandardCharsets.UTF_8));
        was.put("stage-" + a + ".csv", StageLog.HEAD.getBytes(StandardCharsets.UTF_8));
        for (Map.Entry<String, byte[]> f : was.entrySet()) java.nio.file.Files.write(new File(logs, f.getKey()).toPath(), f.getValue());
        java.nio.file.Files.write(new File(logs, "pidash-" + b + ".csv").toPath(), "x\n".getBytes(StandardCharsets.UTF_8));
        java.nio.file.Files.write(new File(logs, "secret.txt").toPath(), "x".getBytes(StandardCharsets.UTF_8));
        java.nio.file.Files.write(new File(dir, "runs.html").toPath(), "the page".getBytes(StandardCharsets.UTF_8));
        long start = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").parse(a).getTime();
        for (String n : was.keySet()) new File(logs, n).setLastModified(start + (n.startsWith("motion") ? 400000 : 100000));
        Engine e = controller(dir);
        try {
            String at = "http://127.0.0.1:48080";
            Map<String, Object> all = null;
            for (int i = 0; i < 50 && all == null; i++) {
                try (java.io.InputStream in = new java.net.URL(at + "/api/runs").openStream()) { all = Json.parseObject(new String(all(in), StandardCharsets.UTF_8)); }
                catch (IOException x) { Thread.sleep(100); }
            }
            List<Object> runs = (List<Object>) all.get("runs");
            Map<String, Object> r = (Map<String, Object>) runs.get(1), files = (Map<String, Object>) r.get("files");
            check(runs.size() == 2 && b.equals(((Map<String, Object>) runs.get(0)).get("run")) && a.equals(r.get("run")), "runs: newest first: " + runs);
            check(files.size() == 3 && ((Number) ((Map<String, Object>) files.get("motion")).get("bytes")).intValue() == motion.length()
                    && ((Number) r.get("seconds")).intValue() == 400, "runs: its files, and how long it lasted: " + r);
            Map<String, byte[]> got = new LinkedHashMap<>();
            try (java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new java.net.URL(at + "/logs/" + a + ".zip").openStream())) {
                for (java.util.zip.ZipEntry x; (x = z.getNextEntry()) != null; ) got.put(x.getName(), all(z));
            }
            boolean same = got.size() == 4 && got.containsKey("README.txt");
            for (String n : was.keySet()) same &= Arrays.equals(was.get(n), got.get(n));
            check(same, "runs: the zip holds that run's files, whole, and no others: " + got.keySet());
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(at + "/logs/20200101-000000.zip").openConnection();
            check(c.getResponseCode() == 404, "runs: no such run");
            c = (java.net.HttpURLConnection) new java.net.URL(at + "/logs/secret.txt").openConnection();
            check(c.getResponseCode() == 404, "runs: only the logs can be fetched");
            c = (java.net.HttpURLConnection) new java.net.URL(at + "/logs/viewer").openConnection();
            check(String.valueOf(c.getHeaderField("Content-Disposition")).contains("rallydash-viewer.html") && "the page".equals(new String(all(c.getInputStream()), StandardCharsets.UTF_8)),
                    "runs: the page, to keep");
            // 2.27.1: with a download attribute, browsers check the car's own certificate afresh, and refuse it
            StringBuilder bad = new StringBuilder();
            File[] pages = new File("controller/src/main/assets/web").listFiles((d, n) -> n.endsWith(".html"));
            for (File p : pages == null ? new File[0] : pages) {
                String s = new String(java.nio.file.Files.readAllBytes(p.toPath()), StandardCharsets.UTF_8);
                if (s.matches("(?s).*<a\\b[^>]*\\sdownload\\b(?!=\"' \\+).*") || p.getName().equals("runs.html") && s.contains(".download =")) bad.append(p.getName()).append(' ');
            }
            check(pages != null && pages.length > 5 && bad.length() == 0, "pages: no download attribute on links to the controller: " + bad);
        } finally {
            e.stop();
        }
        // through the account site: a long log is stopped as soon as it's too big, not read into memory first
        int[] sent = {0};
        Manage m = new Manage(new Manage.Pages() {
            @Override public void dash(Http.Request q, Http.Response r) throws IOException {
                java.io.OutputStream o = r.stream();
                for (int i = 0; i < 1000; i++) { o.write(new byte[100000]); sent[0]++; }
            }
            @Override public void trip(Http.Request q, Http.Response r) { }
        }, p -> true);
        String said = new String(m.run(Json.obj("id", "z", "path", "/logs/x"), System.currentTimeMillis()).get(0), StandardCharsets.UTF_8);
        check(said.contains("413") && said.contains("Too big") && sent[0] < 20, "manage: too big, stopped after " + sent[0] + " parts");
    }

    static byte[] all(java.io.InputStream in) throws IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        return o.toByteArray();
    }

    static void keepsAnswering() throws Exception {
        Http h = new Http("again-test", 0, (q, r) -> r.json(200, Json.obj("ok", true)));
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        h.onTrouble(said::add);
        h.bindAndStart();
        int port = h.port();
        java.lang.reflect.Field f = Http.class.getDeclaredField("server");
        f.setAccessible(true);
        ((java.net.ServerSocket) f.get(h)).close();         // as if Android had taken it away
        String got = null;
        for (int i = 0; i < 50 && got == null; i++) {
            Thread.sleep(100);
            try (java.io.InputStream in = new java.net.URL("http://127.0.0.1:" + port + "/").openStream()) {
                byte[] b = new byte[100];
                got = new String(b, 0, Math.max(0, in.read(b)), StandardCharsets.UTF_8);
            } catch (IOException ignored) { }
        }
        h.shutdown();
        check(got != null && got.contains("true"), "web server: answers again after an error: " + got);
        check(said.size() == 2 && said.get(1).contains("working again"), "web server: and says so " + said);

        File dir = java.nio.file.Files.createTempDirectory("health").toFile();
        String[] state = {"sending"};
        Object lock = new Object();
        java.lang.reflect.Field[] times = {Health.class.getDeclaredField("EVERY_S"), Health.class.getDeclaredField("GAP_S"), Health.class.getDeclaredField("STUCK_S")};
        double[] was = new double[3], quick = {0.05, 0.4, 0.4};
        for (int i = 0; i < 3; i++) { times[i].setAccessible(true); was[i] = times[i].getDouble(null); times[i].setDouble(null, quick[i]); }
        Health t = new Health(dir, () -> state[0], () -> { synchronized (lock) { state.clone(); } });
        try {
            t.start();
            Thread.sleep(700);
            check(t.text().isEmpty(), "health: nothing wrong, nothing noted: " + t.text());
            state[0] = "off";
            Thread.sleep(700);
            check(t.text().isEmpty(), "health: tracking switched off isn't trouble: " + t.text());
            state[0] = "offline";
            Thread.sleep(900);
            state[0] = "sending";
            Thread.sleep(300);
            String x = t.text();
            check(x.split("\n").length == 2 && x.contains("not connected to RallyDash") && x.contains("sent again"), "health: a gap, noted once, and its end: " + x);
            synchronized (lock) { Thread.sleep(1000); }
            Thread.sleep(300);
            x = t.text();
            check(x.contains("STUCK") && x.contains("health-probe waits at Tests.java") && x.contains("No longer stuck"), "health: what is stuck, and where: " + x);
            StringBuilder big = new StringBuilder();
            for (int i = 0; i < 100; i++) big.append("0123456789");
            for (int i = 0; i < 150; i++) t.add(i + " " + big);
            check(new File(dir, "app-health.txt").length() < 70000 && t.text().contains("149 0123"), "health: kept short, newest kept");
        } finally {
            t.shutdown();
            for (int i = 0; i < 3; i++) times[i].setDouble(null, was[i]);
        }
    }

    /** A run starts when the car moves with no engine data; the GPS log; the run ends once parked. */
    static void runLogs() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("runs").toFile();
        Config c = new Config();
        c.apply(Json.obj("log_park_s", 60), true);
        DataLogger lg = new DataLogger(c, dir);
        long t0 = 1797400000000L;
        lg.gps(new Fix(t0, 52.34, 1.67, 0, null, null, 9, 0.9, 0), true, 0);
        check(lg.currentStamp() == null, "no run while parked");
        // 2.27.2: a parked phone's GPS jumping about, as a real one did: one fast fix, or a few with slow ones between
        DataLogger still = new DataLogger(c, java.nio.file.Files.createTempDirectory("runs").toFile());
        for (int i = 0; i < 60; i++) still.gps(new Fix(t0 + i * 1000, 52.34, 1.67, i % 4 == 3 ? 0 : 6, null, null, 7, 1.8, i), true, i);
        check(still.currentStamp() == null, "no run from a parked phone's GPS jumping about");
        still.gps(new Fix(t0 + 60000, 52.34, 1.67, 9, null, null, 7, 1.8, 60), true, 60);
        still.gps(new Fix(t0 + 61000, 52.34, 1.67, 0, null, null, 3, 12.0, 61), false, 61);
        still.gps(new Fix(t0 + 62000, 52.34, 1.67, 9, null, null, 7, 1.8, 62), true, 62);
        check(still.currentStamp() == null, "no run yet after 2 s of moving");
        still.gps(new Fix(t0 + 63000, 52.34, 1.67, 9, null, null, 7, 1.8, 63), true, 63);
        check(still.currentStamp() != null && ((Number) still.status().get("gps_rows")).intValue() == 3, "a run after 3 s, with the fixes since it moved: " + still.status());
        // 2.27.3: nor does the jumping about keep a run going once parked
        for (int i = 64; i < 200; i++) { still.gps(new Fix(t0 + i * 1000, 52.34, 1.67, i % 20 == 0 ? 6 : 0, null, null, 7, 1.8, i), true, i); still.tick(i); }
        check(still.currentStamp() == null, "the run ends though the parked phone's GPS jumps about: " + still.status());
        for (int i = 200; i < 209; i++) still.gps(new Fix(t0 + i * 1000, 52.34, 1.67, i == 200 ? 0 : 3, null, null, 7, 1.8, i), true, i);
        check(still.currentStamp() == null, "no run from 8 s of drifting at 7 mph");
        still.gps(new Fix(t0 + 240000, 52.34, 1.67, 3, null, null, 7, 1.8, 240), true, 240);
        check(still.currentStamp() == null, "nor from a gap in the GPS between two of those");
        for (int i = 241; i <= 250; i++) still.gps(new Fix(t0 + i * 1000, 52.34, 1.67, 3, null, null, 7, 1.8, i), true, i);
        check(still.currentStamp() != null && ((Number) still.status().get("gps_rows")).intValue() == 11, "a run from 10 s of going slowly, with all its fixes: " + still.status());
        still.close();
        for (int i = 1; i <= 20; i++) lg.gps(new Fix(t0 + i * 1000, 52.34 + i * 1e-4, 1.67, 10, 0.0, 30.0, 9, 0.9, i), true, i);
        lg.gps(new Fix(t0 + 21000, 52.9, 1.67, 10, null, null, 3, 12.0, 21), false, 21);
        String run = lg.currentStamp();
        check(run != null, "a run started when the car moved (no engine data)");
        lg.tick(30);
        check(lg.currentStamp() != null, "still a run 10 s after stopping");
        lg.tick(85);
        check(lg.currentStamp() == null, "run ended once parked for log_park_s: " + lg.status());
        if (run == null) return;
        List<String> g = java.nio.file.Files.readAllLines(new File(dir, "gps-" + run + ".csv").toPath());
        check(g.size() == 22 && g.get(0).equals(DataLogger.GPS_HEAD.trim()) && g.get(1).split(",")[2].equals(String.valueOf(t0 + 1000))
                && g.get(21).endsWith(",3,12.0,0") && g.get(20).endsWith(",1"), "GPS log: " + g.size() + " " + g.get(1));
        check(!new File(dir, "pidash-" + run + ".csv").exists(), "no engine log without engine data");
        check(DataLogger.runs(dir).equals(Arrays.asList(run)), "runs listed");
        // with engine data: the engine log has t_ms
        Map<String, Object> e = Obd.asEcu(Json.obj("rpm", 3000));
        lg.add(e, null, 100, 30.0);
        lg.add(e, null, 100.1, 30.0);
        String r2 = lg.currentStamp();
        lg.close();
        List<String> el = java.nio.file.Files.readAllLines(new File(dir, "pidash-" + r2 + ".csv").toPath());
        check(el.get(0).startsWith("time,t_ms,elapsed_s,rpm") && Math.abs(Long.parseLong(el.get(1).split(",")[1]) - System.currentTimeMillis()) < 5000,
                "engine log t_ms: " + el.get(1));
    }

    /** The run's stage marks: armed before the run, on the phone's clock, edits, a run that ends mid-stage, clearing. */
    static void stageLog() throws IOException {
        File dir = java.nio.file.Files.createTempDirectory("stagelog").toFile();
        final double[] w = {1797399957.0};           // the phone's clock: 3 s behind the GPS's
        Trip trip = new Trip(new Config(), null, new Trip.Clock("Europe/London", () -> w[0]));
        StageLog log = new StageLog(dir);
        String r1 = "20261216-080000", r2 = "20261216-081000", r3 = "20261216-090000";
        double lat = 52.6;
        trip.feed(new Fix((long) ((w[0] + 3) * 1000), lat, 1.3, 0, null, null, 9, 0.9, 0));
        trip.command(Json.obj("cmd", "stages_set", "stages", Arrays.asList(Json.obj("name", "SS1 \"Long\", north", "len_m", 2000), Json.obj("name", "SS2"))));
        trip.command(Json.obj("cmd", "stage_arm"));
        long armedMs = Math.round(w[0] * 1000);
        log.tick(trip, null);
        check(dir.list().length == 0, "stage log: nothing written with no run");
        // away on the minute by the GPS, which starts the run too
        double t0 = w[0];
        for (int i = 1; i <= 90; i++) {
            w[0] = t0 + i;
            if (i > 60) lat += 10 / 111195.0;
            trip.feed(new Fix((long) ((w[0] + 3) * 1000), lat, 1.3, i <= 60 ? 0 : 10, null, null, 9, 0.9, i));
            log.tick(trip, i <= 60 ? null : r1);
        }
        trip.command(Json.obj("cmd", "stage_length", "m", 2100));
        trip.command(Json.obj("cmd", "theme", "theme", "day"));             // nothing to do with the stage: no row
        log.tick(trip, r1);
        List<String> a = java.nio.file.Files.readAllLines(new File(dir, "stage-" + r1 + ".csv").toPath());
        long startMs = 1797399957000L + 60000;
        String nm = ",\"SS1 \"\"Long\"\", north\",";
        check(a.size() == 4 && (a.get(0) + "\n").equals(StageLog.HEAD), "stage log: a header and three rows: " + a);
        check(a.get(1).endsWith("," + armedMs + ",armed" + nm + "2000,0.0,0"), "armed before the run started: " + a.get(1));
        check(a.get(2).endsWith("," + startMs + ",start" + nm + "2000,0.0,0"), "started on the minute, by the phone's clock: " + a.get(2));
        check(a.get(3).contains(",edited" + nm + "2100,30.0,"), "the length changed on the stage: " + a.get(3));
        // the run ends and another starts, still on the stage: the new file says when it started
        log.tick(trip, null);
        log.tick(trip, r2);
        w[0] += 10;
        trip.command(Json.obj("cmd", "stage_stop"));
        trip.command(Json.obj("cmd", "stage_reset"));                   // clears the screen, not the stage just done
        log.tick(trip, r2);
        List<String> b = java.nio.file.Files.readAllLines(new File(dir, "stage-" + r2 + ".csv").toPath());
        check(b.size() == 3 && b.get(1).contains("," + startMs + ",start" + nm + "2100,"), "a new run in the same stage: " + b);
        String[] f = b.get(2).split(",");
        check(b.get(2).contains(",finish" + nm + "2100,40.0,") && Math.abs(Double.parseDouble(f[f.length - 1]) - 300) < 15, "finished: its own name, time and distance: " + b.get(2));
        // on to SS2: armed, then cleared; started, then abandoned
        for (String cmd : new String[]{"stage_arm", "stage_reset", "stage_start", "stage_clear"}) {
            trip.command(Json.obj("cmd", cmd));
            log.tick(trip, r3);
        }
        StringBuilder ev = new StringBuilder();
        for (String l : java.nio.file.Files.readAllLines(new File(dir, "stage-" + r3 + ".csv").toPath())) ev.append(l.split(",")[2]).append(' ').append(l.split(",")[3]).append(';');
        check(ev.toString().equals("event stage_name;armed SS2;cleared SS2;start SS2;cleared SS2;"), "armed, cleared, started, abandoned: " + ev);
        check(DataLogger.isLog("stage-" + r1 + ".csv") && DataLogger.runs(dir).equals(Arrays.asList(r3, r2, r1)), "stage logs are cleared out and uploaded with the rest");
    }

    /** Fixes in between messages go in pts; simulated data is marked test. */
    static void batching() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("bat").toFile();
        Config c = new Config();
        c.apply(Json.obj("tracker", true, "aws_hz", 1, "gps_source", "sim"), true);
        Tracker t = new Tracker(c, new File(dir, "queue"), new File(dir, "certs"), n -> "");
        long t0 = 1797400000000L;
        for (int i = 0; i <= 5; i++) {
            t.onFix(new Fix(t0 + i * 200, 52.6 + i * 1e-5, 1.3, 20, null, null, 9, 0.9));
            if (i < 5) Thread.sleep(205);
        }
        String m = (String) t.status().get("last_message");
        check(m != null && m.contains("\"gps_ms\":\"" + (t0 + 1000) + "\"") && m.contains("\"pts\":\"-800,52.600010,1.300000,44.7;-600,")
                && m.split(";").length == 4 && m.endsWith(",\"test\":\"1\"}") && ((Number) t.status().get("made")).intValue() == 2,
                "batched message: " + m);
        // the dash layout goes once, then again only when it changes (or after a minute)
        final String[] rv = {"r1"};
        t.setDash(() -> Json.obj("rev", rv[0], "tiles", "stock"));
        t.sendNow(new Fix(t0 + 2000, 52.6, 1.3, 20, null, null, 9, 0.9));
        String d1 = (String) t.status().get("last_message");
        t.sendNow(new Fix(t0 + 3000, 52.6, 1.3, 20, null, null, 9, 0.9));
        String d2 = (String) t.status().get("last_message");
        rv[0] = "r2";
        t.sendNow(new Fix(t0 + 4000, 52.6, 1.3, 20, null, null, 9, 0.9));
        String d3 = (String) t.status().get("last_message");
        check(d1.contains("\"dash\":{\"rev\":\"r1\",\"tiles\":\"stock\"}") && !d2.contains("\"dash\"") && d3.contains("\"rev\":\"r2\""),
                "dash layout sent at the start and on change: " + d1);
        t.setDash(null);
        t.setEvents(() -> new ArrayList<>(Arrays.asList(new java.util.LinkedHashMap<>(java.util.Collections.singletonMap("type", "brake")))));
        t.sendNow(new Fix(t0 + 1000, 52.6, 1.3, 20, null, null, 9, 0.9));
        String now = (String) t.status().get("last_message");
        check(now.contains("\"evt\":[{\"type\":\"brake\",\"test\":\"1\"}]") && !now.contains("\"gps_ms\":\"" + (t0 + 1000) + "\""),
                "sendNow: events marked test, gps_ms moved on: " + now);
        // no GPS fix: still sent, no lat/long, gps_ms from the device clock, and never a gps_ms already used
        t.setEvents(() -> {
            Map<String, String> e = new java.util.LinkedHashMap<>();
            e.put("type", "crew_msg"); e.put("code", "stopped_ok"); e.put("lat", "52.600000"); e.put("long", "1.300000"); e.put("fix_age_s", "95");
            return new ArrayList<>(Arrays.asList(e));
        });
        long before = System.currentTimeMillis();
        t.sendNow(null);
        String nf = (String) t.status().get("last_message");
        Map<String, Object> nm = Json.parseObject(nf);
        long gm = Long.parseLong((String) nm.get("gps_ms"));
        check(!nm.containsKey("lat") && !nm.containsKey("long") && !nm.containsKey("speed") && !nm.containsKey("pts")
                && Math.abs(gm - before) < 2000 && nf.contains("\"type\":\"crew_msg\"") && nf.contains("\"fix_age_s\":\"95\""),
                "crew message with no fix: " + nf);
        t.setEvents(null);
        t.sendNow(null);
        long gm2 = Long.parseLong((String) Json.parseObject((String) t.status().get("last_message")).get("gps_ms"));
        check(gm2 != gm, "two messages in the same ms get different gps_ms: " + gm + " " + gm2);
        Thread.sleep(1100);
        t.onFix(new Fix(gm, 52.6, 1.3, 20, null, null, 9, 0.9));
        String pf = (String) t.status().get("last_message");
        check(pf.contains("\"lat\"") && !pf.contains("\"gps_ms\":\"" + gm + "\"") && !pf.contains("\"gps_ms\":\"" + gm2 + "\""),
                "a fix with a gps_ms already used is moved on: " + pf);
        t.stop();
    }

    /** Brake, corner, spin, jump, impact, stop and possible_off from made-up readings and fixes. */
    static void events() {
        Config c = new Config();
        MotionEvents ev = new MotionEvents(c);
        long ms0 = 1797400000000L;
        double t = 0;
        ev.fix(new Fix(ms0, 52.6, 1.3, 20, null, null, 9, 0.9, 0));
        double[][] seq = {
                {-0.8, 0, 1, 0, 0, 0, 80},     // braking 0.8 s
                {0, 0, 1, 0, 0, 0, 20},
                {0, -0.9, 1, 0, 0, -20, 70},   // right-hand bend 0.7 s
                {0, 0, 1, 0, 0, 0, 20},
                {0, 0, 1, 0, 0, 150, 40},      // spin left
                {0, 0, 1, 0, 0, 0, 20},
                {0, 0, 0.05, 0, 0, 0, 30},     // airborne 0.3 s
                {0, 0, 3.2, 0, 0, 0, 5},       // landing
                {0, 0, 1, 0, 0, 0, 100},
                {3.5, 0, 1, 0, 0, 0, 2},       // impact
                {0, 0, 1, 0, 0, 0, 50}};
        for (double[] s : seq) {
            for (int i = 0; i < s[6]; i++) {
                t += 0.01;
                double[] v = {s[0], s[1], s[2], s[3], s[4], s[5]};
                ev.sample(t, ms0 + (long) (t * 1000), v, v);
            }
        }
        List<Map<String, String>> got = ev.take();
        StringBuilder types = new StringBuilder();
        if (got != null) for (Map<String, String> e : got) types.append(e.get("type")).append(' ');
        check(types.toString().equals("brake corner spin jump impact "), "events: " + types + got);
        if (got != null && got.size() == 5) {
            check(got.get(0).get("g").equals("-0.80") && got.get(0).get("dur").equals("0.8") && got.get(0).get("v_in").equals("45")
                    && got.get(0).get("lat").equals("52.600000"), "brake event: " + got.get(0));
            check(got.get(1).get("dir").equals("right") && got.get(2).get("dir").equals("left") && got.get(3).get("air_s").equals("0.30")
                    && got.get(3).get("g").equals("3.2"), "corner, spin, jump: " + got.subList(1, 4));
        }
        // ordinary braking, 45 mph to a stop over 6 s, then parked: no stop, no possible_off
        c.apply(Json.obj("evt_off_s", 10), true);
        double m0 = 1000;
        for (int i = 0; i <= 6; i++) ev.fix(new Fix(ms0 + 50000 + i * 1000, 52.6, 1.3, 20 - i * 3.3, null, null, 9, 0.9, m0 - 100 + i));
        for (int i = 7; i < 30; i++) ev.fix(new Fix(ms0 + 50000 + i * 1000, 52.6, 1.3, 0.1, null, null, 9, 0.9, m0 - 100 + i));
        check(ev.take() == null, "ordinary braking to a stop and parking: no events");
        // a hard jolt just before, then 56 mph to a standstill in 3 s, then no movement: stop, then possible_off
        ev.setEngine(() -> "running");
        double[] jolt = {-2.0, 0, 1, 0, 0, 0};
        ev.sample(m0 - 1, ms0, jolt, jolt);
        double[] calm = {0, 0, 1, 0, 0, 0};
        ev.sample(m0 - 0.9, ms0, calm, calm);
        double[] sp = {25, 15, 6, 0.2};
        for (int i = 0; i < 4; i++) ev.fix(new Fix(ms0 + 100000 + i * 1000, 52.6, 1.3, sp[i], null, null, 9, 0.9, m0 + i));
        for (int i = 4; i < 20; i++) ev.fix(new Fix(ms0 + 100000 + i * 1000, 52.6, 1.3, 0.2, null, null, 9, 0.9, m0 + i));
        got = ev.take();
        check(got != null && got.size() == 2 && got.get(0).get("type").equals("stop") && got.get(1).get("type").equals("possible_off")
                && got.get(1).get("after").equals("stop") && got.get(1).get("engine").equals("running") && got.get(1).get("peak_g").equals("2.0"),
                "stop, then possible_off with engine and peak_g: " + got);
        Map<String, Object> al = ev.alert(m0 + 20);
        check(al != null && al.get("ref_ms").equals(String.valueOf(ms0 + 100000 + 13000)), "OK button shown: " + al);
        check(ev.alert(m0 + 80) == null, "OK button gone after 60 s");
        check(ev.crewOk(m0 + 21, ms0 + 121000), "crew OK");
        List<Map<String, String>> ok = ev.take();
        check(ok != null && ok.get(0).get("type").equals("crew_ok") && ok.get(0).get("ref_ms").equals(String.valueOf(ms0 + 113000))
                && ev.alert(m0 + 22) == null, "crew_ok event: " + ok);
        // moving off again: resumed
        ev.fix(new Fix(ms0 + 125000, 52.6, 1.3, 1.0, null, null, 9, 0.9, m0 + 25));
        ev.fix(new Fix(ms0 + 126000, 52.6006, 1.3, 2.0, null, null, 9, 0.9, m0 + 26));
        got = ev.take();
        check(got != null && got.size() == 1 && got.get(0).get("type").equals("resumed") && got.get(0).get("ref_ms").equals(String.valueOf(ms0 + 113000)),
                "resumed after moving 67 m: " + got);
        // the crew ends the run: session_end, and a sudden stop just after it raises no possible_off
        ev.sessionEnd("crew", m0 + 30, ms0 + 130000);
        for (int i = 0; i < 4; i++) ev.fix(new Fix(ms0 + 131000 + i * 1000, 52.6, 1.3, sp[i], null, null, 9, 0.9, m0 + 31 + i));
        for (int i = 4; i < 20; i++) ev.fix(new Fix(ms0 + 131000 + i * 1000, 52.6, 1.3, 0.2, null, null, 9, 0.9, m0 + 31 + i));
        got = ev.take();
        check(got != null && got.size() == 2 && got.get(0).get("type").equals("session_end") && got.get(0).get("reason").equals("crew")
                && got.get(1).get("type").equals("stop"), "session_end, then no possible_off: " + got);
        // and Tracker puts them in the message as a list
        String msg = Tracker.message(new Fix(ms0, 52.6, 1.3, 10, null, null, null, null), "", Arrays.asList("gps_ms"), null, null,
                null, got, false);
        Map<String, Object> pm = Json.parseObject(msg);
        check(pm.get("evt") instanceof List && ((List<?>) pm.get("evt")).size() == 2, "evt list in the message: " + msg);
    }

    /** Recorded for real: events from a phone in a pocket while walking, and a 1,476 s "jump". Neither now. */
    static void eventsWalking() {
        Config c = new Config();
        MotionEvents ev = new MotionEvents(c);
        long ms0 = 1797400000000L;
        // walking at 3 mph, phone in a pocket: big swings on every axis, and lying on its side (vertical ~0) for minutes
        java.util.Random rnd = new java.util.Random(3);
        double t = 0;
        for (int sec = 0; sec < 300; sec++) {
            ev.fix(new Fix(ms0 + sec * 1000L, 52.34 + sec * 1e-5, 1.67, 1.4, null, null, 9, 0.9, sec));
            for (int i = 0; i < 100; i++) {
                t = sec + i * 0.01;
                double[] v = {rnd.nextGaussian() * 0.9, rnd.nextGaussian() * 0.9 + 0.95, 0.05, 0, 0, rnd.nextGaussian() * 150};
                ev.sample(t, ms0 + (long) (t * 1000), v, v);
            }
        }
        List<Map<String, String>> got = ev.take();
        check(got == null, "walking with the phone in a pocket: no events: " + got);
        // no GPS at all: no g events
        MotionEvents ev2 = new MotionEvents(c);
        for (int i = 0; i < 200; i++) { double[] v = {-0.9, 0, 1, 0, 0, 0}; ev2.sample(i * 0.01, ms0, v, v); }
        check(ev2.take() == null, "no GPS fix: no braking event");
        // a real jump at 45 mph: the whole phone weightless for 0.4 s, then a 2.6 g landing
        MotionEvents ev3 = new MotionEvents(c);
        ev3.fix(new Fix(ms0, 52.6, 1.3, 20, null, null, 9, 0.9, 0));
        double[][] seq = {{0, 0, 1, 20}, {0.05, 0.05, 0.1, 40}, {0, 0, 2.6, 5}, {0, 0, 1, 60}};
        double tt = 0;
        for (double[] q : seq) for (int i = 0; i < q[3]; i++) { tt += 0.01; double[] v = {q[0], q[1], q[2], 0, 0, 0}; ev3.sample(tt, ms0 + (long) (tt * 1000), v, v); }
        got = ev3.take();
        check(got != null && got.size() == 1 && got.get(0).get("type").equals("jump") && got.get(0).get("air_s").equals("0.40"), "a real jump: " + got);
        // weightless for 3 s (dropped down a stairwell?): not a jump
        MotionEvents ev4 = new MotionEvents(c);
        ev4.fix(new Fix(ms0, 52.6, 1.3, 20, null, null, 9, 0.9, 0));
        tt = 0;
        for (int i = 0; i < 300; i++) { tt += 0.01; double[] v = {0, 0, 0.05, 0, 0, 0}; ev4.sample(tt, ms0, v, v); }
        for (int i = 0; i < 50; i++) { tt += 0.01; double[] v = {0, 0, 1, 0, 0, 0}; ev4.sample(tt, ms0, v, v); }
        check(ev4.take() == null, "3 s weightless is not a jump");
        // samples stop mid-brake (phone paused) and start again much later: nothing half-seen carries over
        MotionEvents ev5 = new MotionEvents(c);
        ev5.fix(new Fix(ms0, 52.6, 1.3, 20, null, null, 9, 0.9, 0));
        for (int i = 0; i < 20; i++) { double[] v = {0, 0, 0.05, 0, 0, 0}; ev5.sample(i * 0.01, ms0, v, v); }
        ev5.fix(new Fix(ms0 + 1500000, 52.6, 1.3, 20, null, null, 9, 0.9, 1500));
        for (int i = 0; i < 50; i++) { double[] v = {0, 0, 1, 0, 0, 0}; ev5.sample(1500 + i * 0.01, ms0, v, v); }
        check(ev5.take() == null, "a 25-minute gap is not 25 minutes in the air");
    }

    /** The phone picked up while stopped: events pause, and come back once it's settled again. */
    static void motionHandled() throws Exception {
        double[][] carToDev = rot(Math.toRadians(30), Math.toRadians(-60));
        File dir = java.nio.file.Files.createTempDirectory("hand").toFile();
        Config c = new Config();
        final double[] spd = {0};
        final Motion[] mm = new Motion[1];
        mm[0] = new Motion(c, dir, () -> "20261214-130000", () -> spd[0], cal -> { c.apply(Json.obj("motion_cal", cal), true); mm[0].reconfigure(c); });
        Motion m = mm[0];
        // calibrate by hand quickly: set the calibration straight from the mounting
        List<Double> cal = new ArrayList<>();
        for (int r = 0; r < 3; r++) for (int k = 0; k < 3; k++) cal.add(carToDev[k][r]);
        cal.add(0.0); cal.add(0.0); cal.add(0.0);
        c.apply(Json.obj("motion_cal", cal), true);
        m.reconfigure(c);
        double G = Motion.G;
        double[] t = {0};
        java.util.function.BiConsumer<double[], double[]> run = (acc, w) -> {
            double[] fd = dev(carToDev, new double[]{acc[0] * G, acc[1] * G, acc[2] * G}), wd = dev(carToDev, w);
            m.gyro(wd[0], wd[1], wd[2]);
            t[0] += 0.01;
            m.accel(1.8e12 + t[0] * 1000, t[0], fd[0], fd[1], fd[2]);
        };
        for (int i = 0; i < 300; i++) run.accept(new double[]{0, 0, 1}, new double[]{0, 0, 0});
        check(Boolean.TRUE.equals(m.status().get("mounted")), "mounted when still");
        for (int i = 0; i < 100; i++) run.accept(new double[]{0.3, 0.2, 1}, new double[]{2.0, 1.0, 0.5});
        check(Boolean.FALSE.equals(m.status().get("mounted")) && String.valueOf(m.status().get("message")).contains("handled"),
                "picked up while stopped: paused: " + m.status().get("message"));
        m.takePeaks();
        for (int i = 0; i < 100; i++) run.accept(new double[]{0, 0, 1}, new double[]{0, 0, 0});
        check(m.takePeaks() == null && m.now() == null, "no g summary or live g while paused");
        for (int i = 0; i < 1400; i++) run.accept(new double[]{0, 0, 1}, new double[]{0, 0, 0});
        check(Boolean.TRUE.equals(m.status().get("mounted")), "settled again after 10 s + 3 s still");
        // hard braking in a moving car is not "moved in the holder"
        spd[0] = 20;
        for (int i = 0; i < 400; i++) run.accept(new double[]{-0.9, 0, 1}, new double[]{0, 0, 0});
        check(Boolean.TRUE.equals(m.status().get("mounted")), "4 s of 0.9 g braking at speed: still mounted");
        // the log says which readings to leave out: in place, then handled, then in place again
        m.close();
        StringBuilder flags = new StringBuilder();
        for (String l : java.nio.file.Files.readAllLines(new File(dir, "motion-20261214-130000.csv").toPath())) {
            String v = l.substring(l.lastIndexOf(',') + 1);
            if (flags.length() == 0 || !flags.toString().endsWith(v)) flags.append(v);
        }
        check(flags.toString().equals("mounted101"), "the motion log marks the readings while handled: " + flags);
    }

    /** Uncalibrated, mounted at an odd angle: levels itself when stopped, learns forward from the GPS, then copes with being moved. */
    @SuppressWarnings("unchecked")
    static void autoCal() throws Exception {
        double a = Math.toRadians(-70), b = Math.toRadians(25);
        double[][] carToDev = rot(a, b);
        File dir = java.nio.file.Files.createTempDirectory("auto").toFile();
        final List<Double>[] saved = new List[1];
        final double[] spd = {0};
        Config c = new Config();
        final Motion[] mm = new Motion[1];
        mm[0] = new Motion(c, dir, () -> null, () -> spd[0], cal -> {
            saved[0] = cal;
            c.apply(Json.obj("motion_cal", cal), true);
            mm[0].reconfigure(c);
        });
        Motion m = mm[0];
        double G = Motion.G;
        Random rnd = new Random(5);
        double[] bias = {0.004, -0.006, 0.002};
        double[] tt = {0};
        long ms0 = 1797400000000L;
        // 4 s stopped, then 20 s: speeding up and slowing down on a straight, a fix every second
        java.util.function.BiConsumer<double[], double[][]> run = (accel, mount) -> {
            double[] fd = dev(mount, new double[]{accel[0] * G, accel[1] * G, G}), wd = dev(mount, new double[]{0, 0, 0});
            m.gyro(wd[0] + bias[0], wd[1] + bias[1], wd[2] + bias[2]);
            m.accel(ms0 + tt[0] * 1000, tt[0], fd[0] + rnd.nextGaussian() * 0.05, fd[1] + rnd.nextGaussian() * 0.05, fd[2] + rnd.nextGaussian() * 0.05);
        };
        for (int i = 0; i < 400; i++) { tt[0] += 0.01; run.accept(new double[]{0, 0}, carToDev); }
        check(saved[0] == null && String.valueOf(m.status().get("auto")).startsWith("Levelled"), "levelled when stopped: " + m.status().get("auto"));
        double v = 0;
        m.gpsFix(new Fix(ms0, 52.6, 1.3, 0, null, null, 9, 0.9, tt[0]));
        for (int sec = 0; sec < 20 && saved[0] == null; sec++) {
            double acc = sec % 6 < 3 ? 2.5 : -2.0;                 // m/s²
            if (v < 5 && acc < 0) acc = 2.5;
            for (int i = 0; i < 100; i++) {
                tt[0] += 0.01;
                v += acc * 0.01;
                spd[0] = v;
                run.accept(new double[]{acc / G, 0}, carToDev);
            }
            m.gpsFix(new Fix(ms0 + (long) (tt[0] * 1000), 52.6, 1.3, v, null, null, 9, 0.9, tt[0]));
        }
        check(saved[0] != null, "calibrated itself from the GPS: " + m.status().get("auto"));
        // braking now comes out negative, a left bend positive
        m.takePeaks();
        for (int i = 0; i < 60; i++) { tt[0] += 0.01; run.accept(new double[]{-0.6, 0}, carToDev); }
        Map<String, String> pk = m.takePeaks();
        check(pk != null && Math.abs(Double.parseDouble(pk.get("g_lon")) + 0.6) < 0.06, "braking after auto calibration: " + pk);
        for (int i = 0; i < 60; i++) { tt[0] += 0.01; run.accept(new double[]{0, 0.5}, carToDev); }
        pk = m.takePeaks();
        check(pk != null && Math.abs(Double.parseDouble(pk.get("g_lat")) - 0.5) < 0.06, "left bend after auto calibration: " + pk);
        // the phone tilts 20 degrees further back in its holder: the next stop levels it again
        double[][] moved = rot(a, b + Math.toRadians(20));
        spd[0] = 0;
        List<Double> before = saved[0];
        for (int i = 0; i < 400; i++) { tt[0] += 0.01; run.accept(new double[]{0, 0}, moved); }
        check(saved[0] != before && String.valueOf(m.status().get("auto")).startsWith("Levelled again"), "levelled again: " + m.status().get("auto"));
        spd[0] = 10;
        m.takePeaks();
        for (int i = 0; i < 60; i++) { tt[0] += 0.01; run.accept(new double[]{-0.6, 0}, moved); }
        pk = m.takePeaks();
        check(pk != null && Math.abs(Double.parseDouble(pk.get("g_lon")) + 0.6) < 0.06 && Math.abs(Double.parseDouble(pk.get("g_vmax")) - 1) < 0.06,
                "braking after the phone moved: " + pk);
    }

    /** 2.27.3: put back in its holder a quarter turn round, on an ordinary road with a late, rough GPS: right within a minute, and stays right. */
    static void motionLearns() throws Exception {
        double[][] is = rot(Math.toRadians(40), Math.toRadians(35)), was = rot(Math.toRadians(130), Math.toRadians(35));
        Config c = new Config();
        final double[] v = {10};
        final int[] saves = {0};
        final Motion[] mm = new Motion[1];
        mm[0] = new Motion(c, java.nio.file.Files.createTempDirectory("learn").toFile(), () -> null, () -> v[0], cal -> {
            saves[0]++;
            c.apply(Json.obj("motion_cal", cal), true);
            mm[0].reconfigure(c);
        });
        Motion m = mm[0];
        // up as it is now, forward as it was: what levelling leaves when only the direction has changed
        double[] up = {is[0][2], is[1][2], is[2][2]}, f = {was[0][0], was[1][0], was[2][0]};
        double k = f[0] * up[0] + f[1] * up[1] + f[2] * up[2], len = 0;
        for (int i = 0; i < 3; i++) { f[i] -= k * up[i]; len += f[i] * f[i]; }
        for (int i = 0; i < 3; i++) f[i] /= Math.sqrt(len);
        double[] left = {up[1] * f[2] - up[2] * f[1], up[2] * f[0] - up[0] * f[2], up[0] * f[1] - up[1] * f[0]};
        List<Double> cal = new ArrayList<>();
        for (double[] row : new double[][]{f, left, up}) for (double x : row) cal.add(x);
        for (int i = 0; i < 3; i++) cal.add(0.0);
        c.apply(Json.obj("motion_cal", cal), true);
        m.reconfigure(c);
        double[] fwd = {is[0][0], is[1][0], is[2][0]};
        java.util.function.Supplier<Double> out = () -> {
            double d = 0;
            for (int i = 0; i < 3; i++) d += c.motionCal.get(i) * fwd[i];
            return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, d))));
        };
        check(out.get() > 60, "learning forward: starts well out: " + out.get());
        Random rnd = new Random(9);
        double[] past = new double[60];
        double at60 = 0, worst = 0;
        for (int i = 0; i < 60000; i++) {               // 10 minutes
            double t = i / 100.0, acc = 1.2 * Math.sin(t / 5), turn = 0.12 * Math.sin(t / 3.7) + 0.05 * Math.sin(t / 11), g = Motion.G;
            v[0] = 12 - 6 * Math.cos(t / 5);
            if (i % 10 == 0) { System.arraycopy(past, 1, past, 0, 59); past[59] = v[0]; }
            double[] fd = dev(is, new double[]{acc + rnd.nextGaussian(), turn * v[0] + rnd.nextGaussian(), g + rnd.nextGaussian()}), wd = dev(is, new double[]{0, 0, turn});
            m.gyro(wd[0], wd[1], wd[2]);
            m.accel(1.8e12 + t * 1000, t, fd[0], fd[1], fd[2]);
            if (i % 100 == 99) m.gpsFix(new Fix(1797400000000L + i * 10L, 52.6, 1.3, past[53] + rnd.nextGaussian() * 0.15, null, null, 9, 0.9, t));
            if (i == 6000) at60 = out.get();
            if (i > 6000) worst = Math.max(worst, out.get());
        }
        check(at60 < 8, "learning forward: right within a minute: " + at60);
        check(worst < 8 && saves[0] < 20, "learning forward: stays right: " + worst + ", saved " + saves[0] + " times");
    }

    static double[][] rot(double a, double b) {
        double[][] rz = {{Math.cos(a), -Math.sin(a), 0}, {Math.sin(a), Math.cos(a), 0}, {0, 0, 1}};
        double[][] rx = {{1, 0, 0}, {0, Math.cos(b), -Math.sin(b)}, {0, Math.sin(b), Math.cos(b)}};
        double[][] out = new double[3][3];
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) for (int k = 0; k < 3; k++) out[i][j] += rx[i][k] * rz[k][j];
        return out;
    }

    /** Layouts: saved on the device, applied to settings, and the shared library in (stand-in) S3. */
    @SuppressWarnings("unchecked")
    /** The car's apps from the apps' bucket (only those it has), and its address told to the account. */
    static void apps(File pki, int credPort, int s3Port) throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("apps").toFile();
        Map<String, String> s = Certs.parseSecrets(read(new File(pki, "Secrets.h")));
        File certs = new File(dir, "certs");
        Certs.write(certs, s.get("ca"), s.get("cert"), s.get("key"));
        Config c = new Config();
        c.apply(Json.obj("s3_bucket", "rallydash-logs-123", "cred_host", "localhost:" + credPort, "thing_name", "rally_tracker",
                "s3_endpoint", "http://127.0.0.1:" + s3Port), true);
        Uploader u = new Uploader(c, new File(dir, "logs"), certs, new File(dir, "upload.json"), () -> null);
        Services sv = new Services(new File(dir, "services.json"));
        AppStore st = new AppStore(c, new File(dir, "apps"), u, sv, () -> Json.obj("ip", "192.168.8.101", "dash_port", 8080,
                "trip_port", 8090, "key", "AB12 CD34", "version", "2.7.0"));
        check(st.bucket().equals("rallydash-apks-123"), "apps' bucket next to the log bucket: " + st.bucket());
        st.carDoc(Json.obj("apk_bucket", "rallydash-apks-123"));
        st.refresh();
        check(st.list().stream().noneMatch(x -> Boolean.TRUE.equals(x.get("ready"))) && "No apps put up yet".equals(st.status().get("message")),
                "nothing put up yet: nothing fetched");
        byte[] dash = new byte[300000], ctl = "controller apk".getBytes(StandardCharsets.UTF_8);
        new java.util.Random(1).nextBytes(dash);
        check(u.s3("rallydash-apks-123", "PUT", "apks/dash/2.7.0/RallyDash-Dashboard-2.7.0.apk", "", dash, "application/vnd.android.package-archive", null).code == 200
                && u.s3("rallydash-apks-123", "PUT", "apks/controller/2.7.1/RallyDash-Controller-2.7.1.apk", "", ctl, null, null).code == 200
                && u.s3("rallydash-apks-123", "PUT", "apks/trip/2.7.0/RallyDash-Tripmeter-2.7.0.apk", "", ctl, null, null).code == 200, "apps put up");
        String idx = Json.write(Json.obj("apps", Json.obj(
                "dash", Json.obj("version", "2.7.0", "key", "apks/dash/2.7.0/RallyDash-Dashboard-2.7.0.apk", "size", dash.length),
                "trip", Json.obj("version", "2.7.0", "key", "apks/trip/2.7.0/RallyDash-Tripmeter-2.7.0.apk", "size", ctl.length),
                "controller", Json.obj("version", "2.7.1", "key", "apks/controller/2.7.1/RallyDash-Controller-2.7.1.apk", "size", ctl.length))));
        u.s3("rallydash-apks-123", "PUT", "apks/index.json", "", idx.getBytes(StandardCharsets.UTF_8), "application/json", null);
        // a car set up before accounts has everything on: all three
        st.refresh();
        check("2.7.0".equals(st.version("dash")) && "2.7.1".equals(st.version("controller")) && "2.7.0".equals(st.version("trip")),
                "fetched the listed apps: " + st.list());
        check(java.util.Arrays.equals(java.nio.file.Files.readAllBytes(st.file("dash").toPath()), dash), "the dash app arrived whole (300 kB, streamed)");
        check(st.fileName("dash").equals("RallyDash-Dash-2.7.0.apk"), "its download name: " + st.fileName("dash"));
        check(AppStore.compare("2.7.1", "2.7.0") > 0 && AppStore.compare("2.10.0", "2.9.9") > 0 && AppStore.compare("2.7.0", "2.7.0") == 0
                && AppStore.compare("2.7", "2.7.0") == 0, "versions compared as numbers");
        // a managed car with only the Dashboard: the trip app isn't handed out, the controller still is
        long far = System.currentTimeMillis() + 30L * 86400000;
        sv.update(Json.obj("managed", true, "services", Json.obj("dashboard", Json.obj("until_ms", far, "renews", true)), "grace_days", 7),
                System.currentTimeMillis());
        check(st.file("trip") == null && st.file("dash") != null && st.file("controller") != null, "only the apps the car has are handed out");
        check(st.list().stream().map(x -> (String) x.get("app")).collect(java.util.stream.Collectors.toList()).equals(Arrays.asList("controller", "dash")),
                "the Apps page lists the controller and the dash: " + st.list());
        st.refresh();
        check("Up to date".equals(st.status().get("message")), "nothing newer: nothing fetched again");
        // its address, for the account site
        st.report(true);
        Uploader.S3Reply r = u.s3("GET", "cars/rally_tracker/controller.json", "", null, null);
        Map<String, Object> m = Json.parseObject(r.text());
        check(r.code == 200 && "192.168.8.101".equals(m.get("ip")) && "AB12 CD34".equals(m.get("key")) && m.get("updated_ms") != null,
                "told the account where it is: " + m);
    }

    static void layouts(File pki, int credPort, int s3Port) throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("lay").toFile();
        Config c = new Config();
        Map<String, Object> cur = Layouts.fromConfig(c);
        check("stock".equals(cur.get("tiles")) && cur.get("shift_rpm") != null, "the car's layout: " + cur);
        Map<String, Object> mine = Json.obj("tiles", Arrays.asList(Json.obj("f", "clt", "warn", 95), Json.obj("f", "g_lat"),
                Json.obj("f", "gps_speed"), Json.obj("f", "oil_press")), "show_gear", true, "shift_rpm", 6800);
        Map<String, Object> clean = Layouts.clean(c, mine);
        check(((List<Object>) clean.get("tiles")).size() == 4 && Boolean.TRUE.equals(clean.get("show_gear"))
                && ((Number) clean.get("shift_rpm")).intValue() == 6800 && clean.get("speed_unit") != null, "a layout made whole: " + clean);
        boolean bad = false;
        try { Layouts.clean(c, Json.obj("tiles", Arrays.asList(Json.obj("f", "clt")))); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "a 1-gauge layout refused");
        bad = false;
        try { Layouts.checkName("../etc"); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "a bad name refused");
        Layouts ls = new Layouts(new File(dir, "layouts.json"));
        ls.save("Micra gravel", clean);
        ls.save("Test day", Layouts.stock(c));
        List<Map<String, Object>> l = ls.list();
        l.removeIf(x -> Boolean.TRUE.equals(x.get("builtin")));          // the two stock dashboards come first
        check(l.size() == 2 && l.get(0).get("name").equals("Micra gravel") && ((Number) l.get(0).get("gauges")).intValue() == 4
                && l.get(1).get("gauges").equals("stock"), "saved layouts: " + l);
        Map<String, Object> back = ls.get("Micra gravel");
        check(Layouts.toSettings(back).toString().equals(Layouts.toSettings(Json.parseObject(Json.write(clean))).toString()), "loaded as saved: " + back + " / " + clean);
        c.apply(Layouts.toSettings(back), true);
        check(c.dashTiles.size() == 4 && c.showGear && c.shiftRpm == 6800, "applied to the settings");
        c.apply(Layouts.toSettings(ls.get("Test day")), true);
        check(c.dashTiles.isEmpty(), "stock applied");
        ls.delete("Test day");
        check(ls.list().size() == 1 + 2, "deleted (the two stock dashboards stay)");
        // the shared library
        Map<String, String> s = Certs.parseSecrets(read(new File(pki, "Secrets.h")));
        File certs = new File(dir, "certs");
        Certs.write(certs, s.get("ca"), s.get("cert"), s.get("key"));
        c.apply(Json.obj("s3_bucket", "rally-logs", "cred_host", "localhost:" + credPort, "thing_name", "rally_tracker",
                "s3_endpoint", "http://127.0.0.1:" + s3Port), true);
        Uploader u = new Uploader(c, new File(dir, "logs"), certs, new File(dir, "upload.json"), () -> null);
        Layouts.cloudPut(u, "Micra gravel", back);
        Config obd = c.copy();
        obd.apply(Json.obj("link", "obd"), true);
        Layouts.cloudPut(u, "Night stage (12)", Layouts.clean(obd, Json.obj("tiles", "stock")));
        List<Map<String, Object>> lib = Layouts.cloudList(u);
        check(lib.size() == 2 && lib.get(0).get("name").equals("Micra gravel") && lib.get(0).get("source").equals("speeduino")
                && lib.get(1).get("name").equals("Night stage (12)") && lib.get(1).get("source").equals("obd"), "library listed, by kind of car: " + lib);
        check(Json.write(Layouts.cloudGet(u, "Micra gravel", "speeduino")).equals(Json.write(back)), "downloaded as uploaded");
        Layouts.cloudDelete(u, "Micra gravel", "speeduino");
        check(Layouts.cloudList(u).size() == 1, "removed from the library");
        String why = "";
        try { Layouts.cloudGet(u, "Nope", "obd"); } catch (IOException e) { why = e.getMessage(); }
        check(why.contains("404"), "missing layout: " + why);
        // the car's setup backup: nothing before the phone is set up; then latest and today's; restore
        Layouts dev = new Layouts(new File(dir, "layouts2.json"));
        dev.save("Micra gravel", back);
        Config car = c.copy();
        car.apply(Json.obj("setup_done", false, "dash_tiles", back.get("tiles"), "link", "bluetooth", "bt_device", "00:11:22:33:44:55",
                "coolant_alarm", 108, "admin_pin", "1234"), true);
        Backup bk = new Backup(new Backup.Source() {
            public Config cfg() { return car; }
            public Layouts layouts() { return dev; }
        }, u);
        String refused = "";
        try { bk.save(car); } catch (IOException e) { refused = e.getMessage(); }
        check(refused.startsWith("Not until this phone is set up"), "no backup before setup: " + refused);
        car.setupDone = true;
        bk.save(car);
        List<Map<String, Object>> items = bk.list(car);
        check(items.size() == 2 && items.get(0).get("name").equals("latest") && ((String) items.get(1).get("name")).matches("\\d{8}"),
                "backups listed: " + items);
        Map<String, Object> b = bk.get(car, "latest");
        Map<String, Object> st = Backup.settingsOf(b);
        check(st.get("bt_device").equals("00:11:22:33:44:55") && ((Number) st.get("coolant_alarm")).intValue() == 108
                && !st.containsKey("admin_pin") && !st.containsKey("thing_name") && !st.containsKey("motion_cal")
                && ((Map<String, Object>) b.get("layouts")).containsKey("Micra gravel"), "backup holds the setup, not the PIN or identity: " + st.keySet());
        Config fresh = new Config();
        fresh.apply(st, true);
        check(fresh.dashTiles.size() == 4 && fresh.coolantAlarm == 108 && fresh.btDevice.equals("00:11:22:33:44:55"), "restored onto a fresh phone");
        Layouts dev2 = new Layouts(new File(dir, "layouts3.json"));
        check(dev2.putAll((Map<String, Object>) b.get("layouts")) == 1 && dev2.get("Micra gravel") != null, "layouts restored");
        // the event library: an event's stage list saved once, loaded on another car
        List<Map<String, Object>> ss = Trip.cleanStages(Arrays.asList(Json.obj("name", "SS1 Chipping", "len_m", 7420, "bogey_s", 525),
                Json.obj("name", "SS2", "len_m", 12300, "bogey_s", 850)));
        StageLists.put(u, "Riponian 2026", ss);
        List<Map<String, Object>> evs = StageLists.list(u);
        check(evs.size() == 1 && evs.get(0).get("name").equals("Riponian 2026"), "event library listed: " + evs);
        List<Map<String, Object>> back2 = StageLists.get(u, "Riponian 2026");
        check(Json.write(back2).equals(Json.write(ss)), "event loaded as saved");
        StageLists.delete(u, "Riponian 2026");
        check(StageLists.list(u).isEmpty(), "event removed");
        // the backup carries the stage list too
        Backup bk2 = new Backup(new Backup.Source() {
            public Config cfg() { return car; }
            public Layouts layouts() { return dev; }
            public List<Map<String, Object>> stages() { return ss; }
        }, u);
        bk2.save(car);
        check(Json.write(bk2.get(car, "latest").get("stages")).equals(Json.write(ss)), "the stage list is in the backup");
        // the car's name follows the account site: none there keeps the car's own; a rename is passed on once
        final List<String> named = new ArrayList<>();
        Config nc = car.copy();
        nc.apply(Json.obj("vehicle_name", "Micra K11"), true);
        CarName cn = new CarName(nc, u, named::add);
        check(cn.check() == null && named.isEmpty() && !cn.fromAccount(), "no name on the account site: the car keeps its own");
        u.s3("PUT", CarName.key(nc), "", Json.write(Json.obj("name", "Mini R56", "updated_ms", 1)).getBytes(java.nio.charset.StandardCharsets.UTF_8), "application/json");
        check("Mini R56".equals(cn.check()) && named.equals(Arrays.asList("Mini R56")) && cn.fromAccount(), "renamed on the account site: passed on " + named);
        nc.apply(Json.obj("vehicle_name", "Mini R56"), true);
        cn.check();
        check(named.size() == 1, "the same name again: nothing to do");
        // ... and the same file says what the car has paid for
        File svf = new File(dir, "services-test.json");
        svf.delete();
        Services sv = new Services(svf);
        CarName cn2 = new CarName(nc, u, n2 -> {}, sv);
        check(cn2.check() != null && !sv.managed() && sv.paid("dashboard", System.currentTimeMillis()),
                "a car file without services (made before accounts): not managed, everything on");
        long t0 = System.currentTimeMillis();
        u.s3("PUT", CarName.key(nc), "", Json.write(Json.obj("name", "Mini R56", "managed", true, "grace_days", 7,
                "services", Json.obj("dashboard", Json.obj("until_ms", t0 + 86400000L * 30, "renews", true),
                        "tracking", Json.obj("until_ms", t0 - 86400000L * 2, "renews", true)))).getBytes(java.nio.charset.StandardCharsets.UTF_8), "application/json");
        cn2.check();
        sv.tick(t0, 0.0);
        check(sv.managed() && sv.on("dashboard") && sv.on("tracking") && !sv.on("trip") && !sv.on("camera"),
                "managed: the dashboard (paid), tracking (2 days overdue: grace) on; trip and camera off");
        check("grace".equals(((Map<String, Object>) ((Map<String, Object>) sv.status(t0).get("services")).get("tracking")).get("state")),
                "tracking shows as overdue");
        long late = t0 + 86400000L * 6;                  // tracking's grace is over (2 + 6 > 7 days)
        sv.tick(late, 25.0);                             // driving at 25 m/s
        check(sv.on("tracking"), "grace over, but the car is moving: tracking stays on");
        sv.tick(late + 30000, 0.0);
        check(sv.on("tracking"), "stopped for 30 s: still on");
        sv.tick(late + 30000 + 61000, 0.0);
        check(!sv.on("tracking") && sv.on("dashboard"), "stopped for a minute: tracking off, the dashboard still on");
        Services again = new Services(svf);
        again.tick(late + 100000, 30.0);
        check(again.managed() && again.on("dashboard") && !again.on("tracking") && !again.on("trip"),
                "kept on the phone: after a restart (no signal), the same, applied at once even while moving");
        u.s3("PUT", CarName.key(nc), "", Json.write(Json.obj("name", "Mini R56", "managed", true, "grace_days", 7,
                "services", Json.obj("dashboard", Json.obj("until_ms", t0 + 86400000L * 30), "tracking", Json.obj("until_ms", late + 86400000L * 30),
                        "trip", Json.obj("until_ms", late + 86400000L * 30)))).getBytes(java.nio.charset.StandardCharsets.UTF_8), "application/json");
        cn2.check();
        sv.tick(late + 120000, 30.0);
        check(sv.on("tracking") && sv.on("trip"), "paid again: on straight away, even while moving");
        Services newCar = new Services(new File(dir, "services-new.json"));
        newCar.markManaged();
        newCar.tick(t0, null);
        check(!newCar.on("dashboard") && !newCar.on("logging"), "just registered with a code, not checked yet: nothing on");
        // the two stock dashboards: listed, loadable, valid on a car, and read only
        Layouts lts = new Layouts(new File(dir, "layouts-stock.json"));
        List<Map<String, Object>> ll = lts.list();
        check(ll.size() >= 2 && Layouts.STOCK_SPEEDUINO.equals(ll.get(0).get("name")) && Layouts.STOCK_OBD2.equals(ll.get(1).get("name"))
                && Boolean.TRUE.equals(ll.get(0).get("builtin")), "the stock Speeduino and OBD2 dashboards are listed first");
        for (String sn : new String[]{Layouts.STOCK_SPEEDUINO, Layouts.STOCK_OBD2}) {
            Map<String, Object> sl = lts.get(sn);
            Config cc = car.copy();
            cc.apply(Layouts.toSettings(sl), true);
            check(cc.dashTiles.size() == 8 && cc.dashTiles.get(0).get("f").equals("clt") && Double.valueOf(108).equals(cc.dashTiles.get(0).get("alarm")),
                    sn + ": 8 gauges with limits, accepted by the car's settings");
            boolean stockRefused = false;
            try { lts.save(sn, sl); } catch (IllegalArgumentException e) { stockRefused = true; }
            check(stockRefused, sn + ": can't be overwritten");
        }
        Config sp = car.copy();
        sp.apply(Layouts.toSettings(lts.get(Layouts.STOCK_SPEEDUINO)), true);
        check(sp.dashLamps.size() == 12, "Stock Speeduino: 12 status lights");
        check("dashboard".equals(Engine.serviceFor(dev("dash"), "dash"))
                && "trip".equals(Engine.serviceFor(dev("display"), "trip"))
                && "camera".equals(Engine.serviceFor(dev("camera"), "dash"))
                && Engine.serviceFor(dev("browser"), "dash") == null
                && Engine.serviceFor(Pairing.LOCAL, "dash") == null,
                "which app needs which service (laptops and the controller itself need none)");
        java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + s3Port + "/").openConnection();
        Map<String, Object> got = Json.parseObject(Uploader.readAll(h.getInputStream()));
        check(((List<Object>) got.get("problems")).isEmpty(), "library and backup signatures (botocore), list query included: " + got.get("problems"));
    }

    /** The Speeduino status bits for the status lights, and the lights' setting. */
    @SuppressWarnings("unchecked")
    static void statusLamps() {
        Map<String, Object> v = Json.obj("rpm", 3000, "engine", Json.obj("running", true, "warmup", true, "tps_ae", true),
                "status1", Json.obj("dfco", true), "status2", Json.obj("sync", true), "status3", Json.obj("half_sync", true),
                "protect", Json.obj("oil", true), "status4", Json.obj("fan", true),
                "outputs", Arrays.asList(false, false, true, false, false, false, false, false),
                "launch", Json.obj("clutch", true, "armed", false, "fault", false));
        Map<String, Object> d = Speeduino.decode(Speeduino.encode(v, 123, 74), 1, 74);
        Map<String, Object> eng = (Map<String, Object>) d.get("engine");
        check(Boolean.TRUE.equals(eng.get("warmup")) && Boolean.TRUE.equals(eng.get("tps_ae")) && Boolean.FALSE.equals(eng.get("map_de"))
                && Boolean.TRUE.equals(((Map<String, Object>) d.get("status1")).get("dfco"))
                && Boolean.TRUE.equals(((Map<String, Object>) d.get("status3")).get("half_sync"))
                && Boolean.TRUE.equals(((Map<String, Object>) d.get("protect")).get("oil"))
                && Boolean.TRUE.equals(((Map<String, Object>) d.get("status4")).get("fan"))
                && ((List<Object>) d.get("outputs")).get(2).equals(true) && ((List<Object>) d.get("outputs")).get(0).equals(false)
                && Boolean.TRUE.equals(((Map<String, Object>) d.get("launch")).get("clutch")), "status bits decoded: " + d);
        Map<String, Object> shortReply = Speeduino.decode(Speeduino.encode(v, 41, -1), 1, -1);
        check(!shortReply.containsKey("status3") && !shortReply.containsKey("outputs") && shortReply.containsKey("status1"),
                "a 40-byte reply has no status3/4 or outputs");
        Config c = new Config();
        c.apply(Json.obj("dash_lamps", "[{\"f\":\"sync\"},{\"f\":\"out3\",\"label\":\"LAMBDA PWR\"},{\"f\":\"fan\",\"label\":\"\"}]"), true);
        check(c.dashLamps.size() == 3 && "LAMBDA PWR".equals(c.dashLamps.get(1).get("label")) && !c.dashLamps.get(2).containsKey("label"),
                "status lights set: " + c.dashLamps);
        boolean bad = false;
        try { c.apply(Json.obj("dash_lamps", "[{\"f\":\"fan\",\"label\":\"<script>\"}]"), true); } catch (IllegalArgumentException e) { bad = true; }
        check(bad && c.dashLamps.size() == 3, "a bad light name refused");
        Map<String, Object> lay = Layouts.fromConfig(c);
        Config x = new Config();
        x.apply(Layouts.toSettings(lay), true);
        check(x.dashLamps.equals(c.dashLamps), "lights kept in a layout");
    }

    /** First-run setup: a new phone needs it, settings from before it existed don't; the kind of car from the link. */
    static void setupAndSource() throws IOException {
        File dir = java.nio.file.Files.createTempDirectory("setup").toFile();
        File f = new File(dir, "settings.json");
        check(!Config.load(f).setupDone, "a new phone is not set up");
        java.nio.file.Files.write(f.toPath(), "{\"link\":\"bluetooth\",\"theme\":\"day\"}".getBytes(StandardCharsets.UTF_8));
        check(Config.load(f).setupDone, "settings from before 1.8 count as set up");
        Config c = new Config();
        c.apply(Json.obj("setup_done", false), true);
        c.save(f);
        check(!Config.load(f).setupDone, "not set up stays not set up");
        c.apply(Json.obj("link", "obd"), true);
        check(c.source().equals("obd") && c.dashPublic("x").get("source").equals("obd"), "OBD-II car");
        c.apply(Json.obj("link", "off"), true);
        check(c.source().equals("none"), "no engine data");
        c.apply(Json.obj("link", "usb"), true);
        check(c.source().equals("speeduino"), "Speeduino car");
        Map<String, String> sec = Certs.parseSecrets("const char RALLYDASH_S3_BUCKET[] = \"rallydash-logs-781962120734\";\n"
                + "const char RALLYDASH_CRED_HOST[] = \"c28iwu6guq65uz.credentials.iot.eu-west-1.amazonaws.com\";\n"
                + "const char AWS_IOT_ENDPOINT[] = \"a3gmzb7jorpee-ats.iot.eu-west-1.amazonaws.com\";\n"
                + "const char RALLYDASH_ROLE_ALIAS[] = \"rallydash-logs\";\nconst char RALLYDASH_REGION[] = \"eu-west-1\";\n");
        check("rallydash-logs-781962120734".equals(sec.get("s3_bucket")) && sec.get("cred_host").startsWith("c28iwu6guq65uz.credentials")
                && sec.get("host").startsWith("a3gmzb7jorpee-ats") && "rallydash-logs".equals(sec.get("role_alias")) && "eu-west-1".equals(sec.get("region")),
                "the car's file gives the bucket and credentials endpoint, not mixed up with the IoT host: " + sec);
    }

    /** Dashboard gauges: stock (empty), or 4, 8 or 12 with optional limits. */
    static void dashTiles() {
        Config c = new Config();
        check(c.dashTiles.isEmpty(), "stock by default");
        c.apply(Json.obj("dash_tiles", "[{\"f\":\"clt\",\"warn\":95,\"alarm\":\"\"},{\"f\":\"g_lat\",\"alarm\":1.2},{\"f\":\"gps_speed\"},{\"f\":\"oil_press\",\"warn\":\"20\"}]"), true);
        check(c.dashTiles.size() == 4 && ((Number) c.dashTiles.get(0).get("warn")).doubleValue() == 95 && c.dashTiles.get(0).get("alarm") == null
                && ((Number) c.dashTiles.get(3).get("warn")).doubleValue() == 20, "4 custom gauges: " + c.dashTiles);
        Config d = c.copy();
        check(d.dashTiles.equals(c.dashTiles) && c.dashPublic("x").get("dash_tiles").equals(c.dashTiles), "kept and sent to the dashboard");
        boolean refused = false;
        try { c.apply(Json.obj("dash_tiles", "[{\"f\":\"clt\"}]"), true); } catch (IllegalArgumentException e) { refused = true; }
        check(refused && c.dashTiles.size() == 4, "1 gauge refused");
        c.apply(Json.obj("dash_tiles", new ArrayList<Object>()), true);
        check(c.dashTiles.isEmpty(), "back to stock");
    }

    /** Poor fixes (few satellites, high HDOP, impossible jumps) are not used. */
    static void fixFilter() {
        Config c = new Config();
        Fix p = new Fix(1797400000000L, 52.3423, 1.6742, 0, null, null, 9, 0.9);
        check(Engine.goodFix(c, p, new Fix(1797400001000L, 52.3423, 1.6742, 0.5, null, null, 9, 0.9)), "good fix used");
        check(!Engine.goodFix(c, p, new Fix(1797400001000L, 52.3423, 1.6742, 30, null, null, 4, 10.7)), "HDOP 10.7 rejected");
        check(!Engine.goodFix(c, p, new Fix(1797400001000L, 52.3423, 1.6742, 0, null, null, 3, 1.7)), "3 satellites rejected");
        check(!Engine.goodFix(c, p, new Fix(1797400001000L, 52.3523, 1.6742, 30, null, null, 9, 0.9)), "a 1.1 km jump in 1 s rejected");
    }

    /** Drives a made-up car: from a to b km/h over s seconds in a gear (0: clutch down, idling), readings at 10 Hz, fixes at hz. */
    static final double[] BOX = {130, 74, 50, 37, 30};         // rpm per km/h, 1st to 5th
    static double gT;
    static Fix gFix;
    static Map<String, Object> drive(Gears g, int gear, double a, double b, double s, boolean vss, double hz) {
        Map<String, Object> e = null;
        int n = (int) Math.round(s * 10);
        for (int i = 0; i < n; i++) {
            gT += 0.1;
            double kmh = a + (b - a) * i / n;
            // a fix now and then, of the speed 0.3 s ago, as a phone's are
            double was = Math.max(Math.min(a, b), Math.min(Math.max(a, b), a + (b - a) * (i - 3) / n));
            if (hz > 0 && (gFix == null || gT - gFix.mono >= 1 / hz - 0.01)) gFix = new Fix(0, 52, 1, was / 3.6, null, null, 10, 1.0, gT);
            e = new LinkedHashMap<>(Json.obj("rpm", (int) (gear == 0 ? 900 : kmh * BOX[gear - 1]), "gear", 0, "vss", vss ? (int) (kmh / 1.609344) : 0));
            g.add(e, gT);
        }
        return e;
    }

    /** 2.26.0: the gear, from rpm and speed: learning each gear, then telling which it is. */
    static void gears() {
        for (boolean vss : new boolean[]{false, true}) {
            String w = "gears (" + (vss ? "ECU speed" : "GPS at 1 Hz") + "): ";
            Config[] c = {new Config()};
            Gears[] g = new Gears[1];
            g[0] = new Gears(c[0], () -> gFix, m -> { Config n = c[0].copy(); n.apply(m, true); c[0] = n; g[0].reconfigure(n); });
            gT = Mono.now();
            gFix = null;
            check(Integer.valueOf(0).equals(drive(g[0], 2, 40, 40, 2, vss, 1).get("gear")), w + "not calibrated: the ECU's own is left alone");
            g[0].command(Json.obj("cmd", "start", "gears", 5));
            drive(g[0], 3, 60, 60, 5, vss, 1);
            check("stop".equals(g[0].status().get("step")), w + "waits for the car to stop, so 1st is 1st");
            drive(g[0], 0, 0, 0, 3, vss, 1);
            check("learn".equals(g[0].status().get("step")), w + "stopped: ready for 1st");
            double[] at = {25, 40, 55, 75, 95};
            double v = 0;
            for (int i = 0; i < 5; i++) {
                drive(g[0], i + 1, v, at[i], 3, vss, 1);
                drive(g[0], i + 1, at[i], at[i], 5, vss, 1);
                if (i == 1) {
                    check(((List<?>) g[0].status().get("got")).size() == 2, w + "held on in 2nd: learnt once only " + g[0].status());
                    g[0].command(Json.obj("cmd", "undo"));
                    check(((List<?>) g[0].status().get("got")).size() == 1, w + "undo");
                    drive(g[0], 2, at[i], at[i], 5, vss, 1);
                    drive(g[0], 0, at[i], at[i] - 2, 3, vss, 1);           // clutch down, idling: not a gear
                    check(((List<?>) g[0].status().get("got")).size() == 2, w + "coasting isn't learnt");
                }
                v = at[i];
            }
            check("done".equals(g[0].status().get("step")) && c[0].gearRatios.size() == 5 && c[0].showGear && c[0].gearSpeed.equals(vss ? "ecu" : "gps"),
                    w + "done and saved: " + g[0].status() + " " + c[0].gearSpeed);
            for (int i = 0; i < c[0].gearRatios.size(); i++)
                check(Math.abs(c[0].gearRatios.get(i) / BOX[i] - 1) < 0.05, w + "gear " + (i + 1) + ": " + c[0].gearRatios.get(i));
            // a hard run up the box, then down, with a dip of the clutch at each change
            double[][] run = {{1, 10, 50}, {2, 50, 85}, {3, 85, 115}, {4, 115, 140}, {5, 140, 150}, {4, 130, 110}, {3, 100, 80}, {2, 70, 45}};
            for (double[] r : run) {
                double was = gFix.speedMs * 3.6;
                drive(g[0], 0, was, r[1], 0.4, vss, 1);
                Map<String, Object> e = drive(g[0], (int) r[0], r[1], r[2], Math.abs(r[2] - r[1]) / 9, vss, 1);
                check(Integer.valueOf((int) r[0]).equals(e.get("gear")), w + "in gear " + (int) r[0] + " from " + r[1] + " to " + r[2] + ": " + e);
            }
            check(!drive(g[0], 0, 45, 40, 2, vss, 1).containsKey("gear"), w + "clutch down: no gear, not a guess");
            check(!drive(g[0], 0, 0, 0, 2, vss, 1).containsKey("gear"), w + "stopped: no gear");
            g[0].command(Json.obj("cmd", "start", "gears", 5));
            g[0].command(Json.obj("cmd", "cancel"));
            check(c[0].gearRatios.size() == 5, w + "cancelled: the old calibration stays");
            check(Backup.snapshot(c[0], new Layouts(null), "t").toString().contains("gear_ratios"), w + "in the car's backup");
            g[0].command(Json.obj("cmd", "clear"));
            check(c[0].gearRatios.isEmpty() && Integer.valueOf(0).equals(drive(g[0], 2, 40, 40, 1, vss, 1).get("gear")), w + "forgotten: the ECU's own again");
        }
        // no speed sensor (the ECU always says 0) and no GPS fix yet: that isn't a stopped car
        Gears w = new Gears(new Config(), () -> gFix, m -> { });
        gT = Mono.now();
        gFix = null;
        w.command(Json.obj("cmd", "start", "gears", 5));
        drive(w, 3, 60, 60, 3, false, 0);
        check("stop".equals(w.status().get("step")) && w.status().get("message").toString().contains("no fix"), "gears: no sensor and no fix: waits " + w.status());
        drive(w, 3, 60, 60, 5, false, 1);
        check("stop".equals(w.status().get("step")), "gears: the fix comes while moving: still waits for a stop");
        drive(w, 0, 0, 0, 3, false, 1);
        check("learn".equals(w.status().get("step")), "gears: then stopped: ready for 1st");
        check(Gears.match(Arrays.asList(130.0, 74.0, 50.0), 61) == null, "gears: half way between two is neither");
        for (Object bad : new Object[]{Arrays.asList(50, 74), Arrays.asList(50), Arrays.asList(130, 5), Arrays.asList(130, "x"), "x"}) {
            boolean no = false;
            try { new Config().apply(Json.obj("gear_ratios", bad), true); } catch (IllegalArgumentException e) { no = true; }
            check(no, "gears: refused " + bad);
        }
    }

    /** The gear on the dashboard and in the camera's data, through the real engine with the made-up Speeduino. */
    @SuppressWarnings("unchecked")
    static void gearsEndToEnd() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("gears").toFile();
        // the simulator's 1st to 5th: 5.6 to 16.4 mph per 1,000 rpm
        java.nio.file.Files.write(new File(dir, "settings.json").toPath(), ("{\"dash_port\": 48084, \"trip_port\": 48094, \"link\": \"sim\", \"show_gear\": true,"
                + " \"gear_speed\": \"ecu\", \"gear_ratios\": [111, 74, 56, 44.7, 37.9]}").getBytes(StandardCharsets.UTF_8));
        Engine e = controller(dir);
        try {
            Set<Object> seen = new HashSet<>();
            boolean idle = false;
            long end = System.currentTimeMillis() + 16000;
            while (System.currentTimeMillis() < end && seen.size() < 2) {
                Map<String, Object> ecu = (Map<String, Object>) e.dashSnapshot().get("ecu");
                if (ecu != null && ((Number) ecu.get("rpm")).intValue() < 1200) idle |= !ecu.containsKey("gear");
                Object cam = e.cameraFeed(null, null).get("gear");
                if (ecu != null && ecu.get("gear") != null && cam != null) seen.add(cam);
                Thread.sleep(50);
            }
            check(idle, "gears: idling, the simulator's own 0 isn't shown once calibrated");
            check(seen.size() >= 2, "gears: on the dashboard and camera as it changes up: " + seen);
            check(((Map<String, Object>) e.status().get("gears")).get("from").equals("ecu"), "gears: in the status");
        } finally {
            e.stop();
        }
    }

    /** OBD-II: reply parsing, decoding, and the link against the simulated ELM327 car. */
    @SuppressWarnings("unchecked")
    static void obd() throws Exception {
        check(Arrays.equals(Obd.parse("SEARCHING...\r41 0C 1A F8", 0x0C), new int[]{0x1A, 0xF8}), "parse with spaces and SEARCHING");
        check(Arrays.equals(Obd.parse("410D3C", 0x0D), new int[]{0x3C}), "parse without spaces");
        check(Obd.parse("NO DATA", 0x0D) == null && Obd.parse("7E8 03 41 0D 3C", 0x0D) == null, "NO DATA, headers on: nothing");
        check(Arrays.equals(Obd.parse("04 41 0C 1A F8", 0x0C), new int[]{0x1A, 0xF8}), "parse a CAN line with a byte count");
        check(((Number) Obd.decode(0x0C, new int[]{0x1A, 0xF8})[1]).intValue() == 1726, "rpm (0x1AF8 / 4)");
        check(((Number) Obd.decode(0x05, new int[]{0x7B})[1]).intValue() == 83, "coolant 0x7B - 40");
        check(((Number) Obd.decode(0x11, new int[]{0xFF})[1]).doubleValue() == 100.0, "throttle 100%");
        check(Math.abs(((Number) Obd.decode(0x24, new int[]{0x80, 0x00})[1]).doubleValue() - 14.7) < 0.05, "lambda 1.0 = AFR 14.7");
        check(Obd.supported(new long[]{0xBE3FA811L}, 0x0C) && !Obd.supported(new long[]{0xBE3FA811L}, 0x0A), "supported PIDs bitmap");

        DashState st = new DashState();
        Config c = new Config();
        c.apply(Json.obj("link", "obd_sim"), true);
        List<Map<String, Object>> got = Collections.synchronizedList(new ArrayList<Map<String, Object>>());
        ObdLink l = new ObdLink(c, st, x -> new SimObdTransport(), (e, raw, now) -> got.add(e));
        l.start();
        long end = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < end && got.size() < 20) Thread.sleep(100);
        l.shutdown();
        check(got.size() >= 20, "OBD readings from the simulated car: " + got.size() + " " + st.link);
        Map<String, Object> info = l.info();
        check("ELM327 v1.5".equals(info.get("adapter")) && String.valueOf(info.get("protocol")).contains("15765") && ((Number) info.get("pids")).intValue() >= 12,
                "adapter, protocol and values found: " + info);
        if (got.size() > 0) {
            Map<String, Object> e = got.get(got.size() - 1);
            check(e.get("rpm") instanceof Integer && e.get("clt_c") != null && e.get("tps_pct") != null && "obd".equals(e.get("source"))
                    && ((Map<String, Object>) e.get("status2")).get("sync").equals(true), "OBD reading as a Speeduino's: " + e);
            check(Speeduino.alarms(e, c) != null, "alarms work on an OBD reading");
            Map<String, String> aws = Obd.forAws(e);
            String m = Tracker.message(new Fix(1797000000000L, 52.6, 1.3, 10, null, null, null, null), "", Arrays.asList("gps_ms"), null, aws);
            check(m.contains("\"rpm\":\"") && m.contains("\"clt_c\":\"") && m.contains("\"ecu\":\"\""), "OBD fields in the AWS message: " + m);
        }
    }

    static Map<String, String> pkMap(String lon, String lat, String vmax, String vmin, String yaw) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("g_lon", lon); m.put("g_lat", lat); m.put("g_vmax", vmax); m.put("g_vmin", vmin); m.put("yaw", yaw);
        return m;
    }

    /** One message as an adapter sends it, read with an ECU's ready-made list. */
    static Map<String, Object> can(CanMap m, String... lines) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String l : lines) {
            Object[] f = CanLink.frame(l);
            m.read((Long) f[0], (byte[]) f[1], out);
        }
        return out;
    }

    static String canRefused(String json) {
        try { new Config().apply(Json.obj("can_map", json), true); return null; }
        catch (IllegalArgumentException e) { return e.getMessage(); }
    }

    /** 2.23.0: the ready-made CAN lists, against messages worked out by hand from the ECU makers' own tables. */
    static void canLists() {
        Config c = new Config();
        c.apply(Json.obj("link", "can", "can_ecu", "maxxecu"), true);
        check(c.source().equals("can") && CanMap.kbit(c) == 500, "a CAN car, at the MaxxECU's 500 kbit/s");
        Map<String, Object> e = can(CanMap.of(c), "t5208B80BC801F503E803", "t53086405E803CEFF7403");
        check(e.get("rpm").equals(3000) && e.get("tps_pct").equals(45.6) && e.get("map_kpa").equals(101) && e.get("afr").equals(14.7), "MaxxECU 0x520: " + e);
        check(e.get("battery_v").equals(13.8) && e.get("baro_kpa").equals(100) && e.get("iat_c").equals(-5) && e.get("clt_c").equals(88), "MaxxECU 0x530, below freezing: " + e);
        c.apply(Json.obj("can_ecu", "haltech"), true);
        check(CanMap.kbit(c) == 1000, "Haltech: 1000 kbit/s");
        e = can(CanMap.of(c), "t36080BB803F501C80000", "t36180FAD139500000000", "t3E080E1F0BA500000E74");
        check(e.get("rpm").equals(3000) && e.get("tps_pct").equals(45.6) && e.get("map_kpa").equals(101), "Haltech 0x360: " + e);
        check(e.get("fuel_pressure").equals(44) && e.get("oil_pressure").equals(58), "Haltech pressures, absolute kPa to psi: " + e);
        check(e.get("clt_c").equals(88) && e.get("iat_c").equals(25) && e.get("oil_c").equals(97) && e.get("fuel_temp_c") == null, "Haltech kelvin, and a sensor not fitted: " + e);
        c.apply(Json.obj("can_ecu", "megasquirt"), true);
        e = can(CanMap.of(c), "t5E8803F50BB8077001C8", "t5EA89382000000000000", "t5EC800FA000000000000");
        check(e.get("rpm").equals(3000) && e.get("clt_c").equals(88) && e.get("map_kpa").equals(101) && e.get("tps_pct").equals(45.6), "MegaSquirt 1512, Fahrenheit: " + e);
        check(e.get("afr_target").equals(14.7) && e.get("afr").equals(13.0) && e.get("obd_kmh").equals(90), "MegaSquirt 1514 and 1516, metres a second: " + e);
        for (Map.Entry<String, CanMap.Preset> p : CanMap.PRESETS.entrySet())
            check(CanMap.parse(p.getValue().rows).size() == p.getValue().rows.size(), "the " + p.getKey() + " list passes its own checks, so it can be copied");

        check(CanLink.frame("t36080BB8") == null && CanLink.frame("r3608") == null && CanLink.frame("z") == null && CanLink.frame("t9998" + "0011223344556677") == null
                && CanLink.frame("tXYZ10B") == null, "cut short, requests, acknowledgements and nonsense are passed over");
        Object[] f = CanLink.frame("T18FF50E52AA55" + "1F3C");
        check(((Long) f[0]) == (0x18FF50E5L | CanMap.EXT) && Arrays.equals((byte[]) f[1], new byte[]{(byte) 0xAA, 0x55}), "a long ID, with the adapter's clock after it");

        c.apply(Json.obj("can_ecu", "custom", "can_map", "[{\"f\":\"rpm\",\"id\":\"0x3e8\",\"at\":2,\"type\":\"u16be\",\"when\":0,\"is\":0},"
                + "{\"f\":\"clt_c\",\"id\":\"3E8\",\"at\":6,\"type\":\"u16be\",\"add\":\"-50\",\"when\":0,\"is\":2}]"), true);
        e = can(CanMap.of(c.copy()), "t3E8800000BB800000000", "t3E880200000000000087");
        check(e.get("rpm").equals(3000) && e.get("clt_c").equals(85) && e.size() == 2, "your own list, with two pages under one ID, kept in the settings: " + e);
        check(CanMap.kbit(c) == 500, "your own list: 500 kbit/s unless set");
        c.apply(Json.obj("can_kbit", "250"), true);
        check(CanMap.kbit(c.copy()) == 250, "the bus speed set");
        String rpm = "{\"f\":\"rpm\",\"id\":\"360\",\"at\":0,\"type\":\"u16be\"}";
        check(canRefused("[" + rpm + "]") == null, "a short list is fine");
        check(canRefused("[" + rpm + "," + rpm + "]").contains("twice"), "refused: a value twice");
        check(canRefused("[" + rpm.replace("rpm", "clt_c") + "]").contains("engine rpm"), "refused: no engine rpm");
        check(canRefused("[" + rpm.replace("360", "") + "]").contains("hex") && canRefused("[" + rpm.replace("360", "9FF") + "]").contains("too big"), "refused: a bad message ID");
        check(canRefused("[" + rpm.replace("\"at\":0", "\"at\":7") + "]").startsWith("can_map: Engine rpm: ") && canRefused("[" + rpm.replace("\"at\":0", "\"at\":7") + "]").contains("runs off the end"), "refused, naming the value: past the end of the message");
        check(canRefused("[" + rpm.replace("u16be", "float") + "]").contains("number type"), "refused: a number type it doesn't know");
    }

    /** Runs a CAN link on an adapter until there are n readings, or for s seconds. */
    static List<Map<String, Object>> canRun(Config c, DashState st, Transport t, int n, double s, Map<String, Object> info) throws Exception {
        List<Map<String, Object>> got = Collections.synchronizedList(new ArrayList<Map<String, Object>>());
        CanLink l = new CanLink(c, st, x -> t, (e, raw, now) -> got.add(e));
        l.start();
        long end = System.currentTimeMillis() + (long) (s * 1000);
        while (System.currentTimeMillis() < end && got.size() < n) Thread.sleep(20);
        info.putAll(l.info());
        l.shutdown();
        l.join(2000);
        return got;
    }

    /** 2.23.0: the CAN link, with both families of adapter, and with things that aren't one. */
    @SuppressWarnings("unchecked")
    static void canLink() throws Exception {
        for (String ecu : CanMap.PRESETS.keySet()) {
            Config c = new Config();
            c.apply(Json.obj("link", "can_sim", "can_ecu", ecu), true);
            boolean answers = ecu.equals("haltech");
            DashState st = new DashState();
            SimCanTransport t = new SimCanTransport(c, answers);
            Map<String, Object> info = new LinkedHashMap<>();
            List<Map<String, Object>> got = canRun(c, st, t, 15, 10, info);
            check(got.size() >= 15 && "ok".equals(st.link.get("state")), ecu + " readings from the simulator: " + got.size() + " " + st.link);
            check(t.got.toString().startsWith(answers ? "C V S8 L " : "C V S6 M1 O "), "opened listening only: " + t.got);
            check(!t.got.toString().matches("(?s).*\\b[tTrRdDbB][0-9A-F].*"), "nothing was sent to the car");
            Map<String, Object> e = got.get(got.size() - 1);
            check(e.get("rpm") instanceof Integer && ((Number) e.get("clt_c")).intValue() >= 29 && ((Number) e.get("clt_c")).intValue() < 60
                    && ((Number) e.get("battery_v")).doubleValue() > 12 && "can".equals(e.get("source")) && Speeduino.alarms(e, c) != null, ecu + " as the dash wants it: " + e);
            check(Obd.forAws(e).containsKey("rpm") && Obd.forAws(e).containsKey("clt_c"), "the tracker's readable fields");
            List<Object> ids = (List<Object>) info.get("messages");
            check(ids.size() == CanMap.of(c).all().size() && Boolean.TRUE.equals(((Map<String, Object>) ids.get(0)).get("used")), "the messages seen: " + ids.size());
        }
        // the ECU in the car isn't the one chosen
        Config maxx = new Config(), halt = new Config();
        maxx.apply(Json.obj("link", "can_sim"), true);
        halt.apply(Json.obj("link", "can_sim", "can_ecu", "haltech"), true);
        DashState st = new DashState();
        Map<String, Object> info = new LinkedHashMap<>();
        List<Map<String, Object>> got = canRun(halt, st, new SimCanTransport(maxx, false), 1, 4.5, info);
        check(got.isEmpty() && "no_match".equals(st.link.get("state")) && !((List<Object>) info.get("messages")).isEmpty(), "the wrong ECU says so, and shows what it sees: " + st.link);
        // an adapter that can't just listen, a GPS, and something that doesn't answer
        for (String what : new String[]{"no L", "gps", "dumb"}) {
            StringBuilder sent = new StringBuilder(), reply = new StringBuilder();
            Transport t = new Transport() {
                @Override public void open() {}
                @Override public int read(byte[] b, int ms) {
                    try { Thread.sleep(5); } catch (InterruptedException ignored) {}
                    int n = reply.length();
                    for (int i = 0; i < n; i++) b[i] = (byte) reply.charAt(i);
                    reply.setLength(0);
                    return n;
                }
                @Override public void write(byte[] d) {
                    String s = new String(d, StandardCharsets.US_ASCII).trim();
                    sent.append(s).append(' ');
                    if (what.equals("gps")) reply.append("$GPRMC,,V\r\n");
                    if (what.equals("no L")) reply.append(s.equals("V") ? "V1010\r" : s.equals("L") ? "\u0007" : "\r");
                }
                @Override public void drain() { reply.setLength(0); }
                @Override public void close() {}
                @Override public String name() { return what; }
            };
            st = new DashState();
            canRun(maxx, st, t, 1, 1.5, info);
            check(sent.toString().trim().equals(what.equals("no L") ? "C V S6 L" : "C V") && !"ok".equals(st.link.get("state")), what + ": not opened, and sent no more: " + sent + st.link);
        }
        // the engine log has the values a Speeduino doesn't, at the end, as an OBD-II car's has
        File dir = java.nio.file.Files.createTempDirectory("canlog").toFile();
        DataLogger lg = new DataLogger(maxx, dir);
        lg.add(Obd.asEcu(Json.obj("rpm", 3000, "obd_kmh", 88, "oil_c", 97)), null, 100, 30.0);
        String run = lg.currentStamp();
        lg.close();
        List<String> el = java.nio.file.Files.readAllLines(new File(dir, "pidash-" + run + ".csv").toPath());
        check(el.get(0).endsWith(",obd_kmh,load_pct,maf_gs,stft_pct,ltft_pct,oil_c,fuel_pct") && el.get(1).endsWith(",88,,,,,97,"), "the CAN car's log: " + el.get(1));
        check(Engine.linkKind(maxx).equals("can") && Engine.linkKind(new Config()).equals("speeduino"), "which kind of link");
    }

    static void outbox() throws IOException {
        File d = java.nio.file.Files.createTempDirectory("ob").toFile();
        Outbox o = new Outbox(d, 1000);
        for (int i = 0; i < 25; i++) o.put("{\"n\":" + i + "}");
        o.flush();
        List<Object[]> p = o.peek(10);
        check(p.size() == 10 && p.get(0)[0].equals("{\"n\":0}"), "outbox peek");
        o.ack((Long) p.get(9)[1], 10);
        o.close();
        // a power cut part way through writing a line
        try (FileOutputStream f = new FileOutputStream(new File(d, "queue.log"), true)) {
            f.write("{\"n\":9".getBytes(StandardCharsets.UTF_8));
        }
        Outbox o2 = new Outbox(d, 1000);
        check(o2.size() == 15, "outbox after restart: " + o2.size());
        List<Object[]> p2 = o2.peek(100);
        check(p2.get(0)[0].equals("{\"n\":10}") && p2.get(14)[0].equals("{\"n\":24}"), "outbox order after restart");
        o2.put("{\"n\":25}");
        o2.flush();
        check(o2.peek(100).size() == 16, "outbox adds after a cut line");
        o2.close();
        Outbox o3 = new Outbox(new File(d, "small"), 5);
        for (int i = 0; i < 9; i++) o3.put("{\"n\":" + i + "}");
        o3.flush();
        List<Object[]> p3 = o3.peek(100);
        check(p3.size() <= 5 && p3.get(p3.size() - 1)[0].equals("{\"n\":8}") && o3.dropped() >= 4, "outbox keeps the newest when full");
        o3.close();
    }

    static void framer() {
        byte[] data = new byte[123];
        data[0] = 5;
        byte[] reply = Speeduino.frame(data, 0x6E);
        Speeduino.Framer fr = new Speeduino.Framer(0x6E, 123, 0);
        byte[] junk = {1, 2, 3, 0x6E, 9};
        List<byte[]> got = new ArrayList<>();
        double t = 100;
        got.addAll(fr.feed(junk, junk.length, t));
        // split across reads
        got.addAll(fr.feed(Arrays.copyOfRange(reply, 0, 50), 50, t + 0.5));
        got.addAll(fr.feed(Arrays.copyOfRange(reply, 50, reply.length), reply.length - 50, t + 0.51));
        got.addAll(fr.feed(new byte[0], 0, t + 0.7));
        check(got.size() == 1 && got.get(0).length == 123 && got.get(0)[0] == 5, "framer finds the reply after junk: " + got.size());
    }

    static void config() throws IOException {
        Config c = new Config();
        try {
            c.copy().apply(Json.obj("poll_hz", "fast"), true);
            check(false, "config refuses a bad number");
        } catch (IllegalArgumentException e) {
            check(true, "");
        }
        try {
            c.copy().apply(Json.obj("nonsense", 1), true);
            check(false, "config refuses an unknown setting");
        } catch (IllegalArgumentException e) {
            check(true, "");
        }
        File f = File.createTempFile("cfg", ".json");
        Config d = c.copy();
        d.apply(Json.obj("link", "usb", "baud", "57600", "tracker", true, "extra_fields", "gps_ms, alt", "admin_pin", "4321"), true);
        d.save(f);
        Config e = Config.load(f);
        check(e.link.equals("usb") && e.baud == 57600 && e.tracker && e.extraFields.equals(Arrays.asList("gps_ms", "alt")),
                "config saved and loaded");
        check(!e.toMap(false).containsKey("admin_pin") && Boolean.TRUE.equals(e.toMap(false).get("admin_pin_set")),
                "the PIN is not shown");
        f.delete();
    }

    /** The tracker through a TLS broker that wants a client certificate, with the broker going away for a while. */
    static void aws(File pki, int port) throws Exception {
        Map<String, String> s = Certs.parseSecrets(read(new File(pki, "Secrets.h")));
        check(s.get("ca") != null && s.get("cert") != null && s.get("key") != null && "rally_tracker".equals(s.get("thing")),
                "Secrets.h parsed");
        File dir = java.nio.file.Files.createTempDirectory("aws").toFile();
        File certs = new File(dir, "certs");
        Certs.write(certs, s.get("ca"), s.get("cert"), s.get("key"));
        boolean bad = false;
        for (String[] x : Certs.check(certs)) if (x[0].equals("fail")) bad = true;
        check(!bad, "certificates check");
        Config c = new Config();
        c.apply(Json.obj("tracker", true, "aws_host", "localhost", "aws_port", port, "thing_name", "rally_tracker", "aws_hz", 10), true);
        Tracker t = new Tracker(c, new File(dir, "queue"), certs, n -> "AA,BB");
        // managing from the account site (2.8.0): requests on RALLY/CMD/<thing>, replies on RALLY/REPLY/<thing>
        Manage mg = new Manage(new Manage.Pages() {
            @Override public void dash(Http.Request q, Http.Response r) throws IOException {
                r.json(200, Json.obj("path", q.path, "local", q.local(), "body", q.text()));
            }
            @Override public void trip(Http.Request q, Http.Response r) throws IOException { r.json(200, Json.obj("trip", true)); }
        }, t::reply);
        t.onRequests(mg::request);
        t.start();
        long t0 = System.currentTimeMillis();
        for (int i = 0; i < 30; i++) {
            t.onFix(new Fix(t0 + i * 1000L, 52.6, 1.3 + i * 1e-4, 20, null, 40.0, 9, 0.9));
            Thread.sleep(110);
        }
        long end = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < end && ((Number) t.status().get("sent")).intValue() < 30) Thread.sleep(100);
        Map<String, Object> st = t.status();
        check("sending".equals(t.positionStatus(true).get("state")) && ((Number) t.positionStatus(true).get("sent_s")).intValue() < 10,
                "the controller's screen: sending, once acknowledged: " + t.positionStatus(true));
        check("no_gps".equals(t.positionStatus(false).get("state")), "the controller's screen: no GPS");
        check("connected".equals(st.get("state")) && ((Number) st.get("sent")).intValue() == 30 && ((Number) st.get("queue")).intValue() == 0,
                "all sent to the broker: " + st);
        check(t.managed(), "listening for the account site");
        // the account site's side: publishes a request, listens for the reply
        Mqtt site = new Mqtt("localhost", port, "tester-site", 30, Certs.socketFactory(certs));
        java.util.List<String> got = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        site.onMessage((topic, payload) -> got.add(topic + " " + new String(payload, StandardCharsets.UTF_8)));
        site.connect(5000);
        site.subscribe(Tracker.replyTopic("rally_tracker"));
        Thread.sleep(300);
        site.publish(Tracker.cmdTopic("rally_tracker"), Json.write(Json.obj("id", "r1", "ts", System.currentTimeMillis() / 1000.0,
                "method", "POST", "path", "/api/settings", "body", Json.obj("units", "km"))).getBytes(StandardCharsets.UTF_8));
        end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end && got.isEmpty()) Thread.sleep(50);
        @SuppressWarnings("unchecked")
        Map<String, Object> rep = got.isEmpty() ? null : (Map<String, Object>) Json.parse(got.get(0).substring(got.get(0).indexOf(' ') + 1));
        check(rep != null && got.get(0).startsWith("RALLY/REPLY/rally_tracker ") && "r1".equals(rep.get("id")) && ((Number) rep.get("status")).intValue() == 200
                && String.valueOf(rep.get("data")).contains("\"local\":true") && String.valueOf(rep.get("data")).contains("units"),
                "a request from the account site runs as the controller's own screen, and the answer comes back: " + got);
        check(mg.count() == 1, "counted");
        site.close();
        t.stop();
        check(!t.managed(), "stopped: not listening");
    }

    @SuppressWarnings("unchecked")
    static void manage() {
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 25000; i++) big.append("0123456789");
        String bigS = big.toString();
        Manage m = new Manage(new Manage.Pages() {
            @Override public void dash(Http.Request q, Http.Response r) throws IOException {
                if (q.path.equals("/big")) r.text(200, "text/html; charset=utf-8", bigS);
                else if (q.path.equals("/bin")) r.send(200, "image/png", new byte[]{1, 2, 3, (byte) 0xFF}, null);
                else if (q.path.equals("/boom")) throw new IOException("boom");
                else if (q.path.equals("/none")) { /* sends nothing */ }
                else r.json(200, Json.obj("ok", true, "q", q.query));
            }
            @Override public void trip(Http.Request q, Http.Response r) throws IOException { r.json(201, Json.obj("trip", q.path)); }
        }, p -> true);
        long now = System.currentTimeMillis();
        java.util.function.Function<List<byte[]>, Map<String, Object>> first = l -> (Map<String, Object>) Json.parse(new String(l.get(0), StandardCharsets.UTF_8));
        Map<String, Object> r = first.apply(m.run(Json.obj("id", "a", "path", "/api/home", "query", "x=1"), now));
        check(((Number) r.get("status")).intValue() == 200 && String.valueOf(r.get("data")).contains("x=1") && Boolean.FALSE.equals(r.get("b64"))
                && ((Number) r.get("parts")).intValue() == 1, "manage: a GET relayed, JSON back as text");
        check(((Number) first.apply(m.run(Json.obj("id", "b", "port", "trip", "path", "/api/state"), now)).get("status")).intValue() == 201, "manage: the trip port");
        List<byte[]> parts = m.run(Json.obj("id", "c", "path", "/big"), now);
        StringBuilder back = new StringBuilder();
        for (byte[] p : parts) back.append(((Map<String, Object>) Json.parse(new String(p, StandardCharsets.UTF_8))).get("data"));
        check(parts.size() == 3 && back.toString().equals(bigS), "manage: a big page in parts of " + Manage.PART + ": " + parts.size());
        r = first.apply(m.run(Json.obj("id", "d", "path", "/bin"), now));
        check(Boolean.TRUE.equals(r.get("b64")) && "AQID/w==".equals(r.get("data")), "manage: binary as base64");
        check(((Number) first.apply(m.run(Json.obj("id", "e", "path", "/api/stream"), now)).get("status")).intValue() == 501, "manage: no live streams");
        check(((Number) first.apply(m.run(Json.obj("id", "f", "path", "/../x"), now)).get("status")).intValue() == 400, "manage: no ..");
        check(((Number) first.apply(m.run(Json.obj("id", "g", "method", "DELETE", "path", "/x"), now)).get("status")).intValue() == 405, "manage: GET or POST only");
        check(((Number) first.apply(m.run(Json.obj("id", "h", "ts", now / 1000.0 - 600, "path", "/x"), now)).get("status")).intValue() == 408, "manage: too old");
        check(((Number) first.apply(m.run(Json.obj("id", "i", "path", "/boom"), now)).get("status")).intValue() == 500, "manage: an error is an answer");
        check(((Number) first.apply(m.run(Json.obj("id", "j", "path", "/none"), now)).get("status")).intValue() == 404, "manage: nothing sent: 404");
        check(m.run(Json.obj("path", "/x"), now).isEmpty(), "manage: no id, no answer");
    }

    static void sendLocation() throws Exception {
        File d = java.nio.file.Files.createTempDirectory("rdloc").toFile();
        check(!new Config().sendLocation, "send location: off when installed");
        File f = new File(d, "settings.json");
        java.nio.file.Files.write(f.toPath(), "{\"tracker\": true, \"thing_name\": \"veh-x\"}".getBytes(StandardCharsets.UTF_8));
        check(Config.load(f).sendLocation, "send location: a car that was already sending (before 2.8.1) carries on");
        java.nio.file.Files.write(f.toPath(), "{\"tracker\": true, \"send_location\": false}".getBytes(StandardCharsets.UTF_8));
        check(!Config.load(f).sendLocation, "send location: off stays off");
        Config c = new Config();
        c.tracker = true;            // as registering does: the connection, not the location
        c.save(f);
        check(!Config.load(f).sendLocation, "send location: registering doesn't turn it on");
        Map<String, Object> on = new java.util.HashMap<>();
        on.put("send_location", true);
        c.apply(on, true);
        check(c.sendLocation && Boolean.TRUE.equals(c.toMap(true).get("send_location")), "send location: turned on, and saved");
    }

    /** 2.29.0: finding and pairing a Bluetooth adapter from the pages. */
    static void btPairing() throws Exception {
        DesktopPlatform.FakeRadio r = new DesktopPlatform.FakeRadio();
        r.waitMs = 5;
        BtPairing b = new BtPairing(r);
        b.command(Json.obj("action", "search"));
        check(BtPairing.busy, "bluetooth pairing: links wait while it searches");
        Map<String, Object> s = btDone(b);
        String all = Json.write(s);
        check("idle".equals(s.get("state")) && ((java.util.List<?>) s.get("devices")).size() == 7 && !BtPairing.busy, "bluetooth pairing: a search finds the named devices, then ends");
        check(all.contains("\"OBDII\",\"le\":false,\"paired\":false,\"fits\":[\"obd\"]") && all.contains("\"HC-05\",\"le\":false,\"paired\":false,\"fits\":[\"ecu\"]")
                && all.contains("\"IOS-Vlink\",\"le\":true") && all.contains("\"Mike's phone\",\"le\":false,\"paired\":false,\"fits\":[]"), "bluetooth pairing: what each could be, from its name");
        check(all.contains("\"ELM327 both\",\"le\":false"), "bluetooth pairing: one that's both kinds is used as the classic kind");
        b.command(Json.obj("action", "pair", "address", "AA:00:00:00:00:04"));
        s = btDone(b);
        check("paired".equals(s.get("state")) && r.tried.toString().equals("[04:1234, 04:0000]") && Json.write(s).contains("\"HC-05\",\"le\":false,\"paired\":true"),
                "bluetooth pairing: tries 1234, then 0000");
        r.tried.clear();
        b.command(Json.obj("action", "pair", "address", "AA:00:00:00:00:05"));
        s = btDone(b);
        check("failed".equals(s.get("state")) && Boolean.TRUE.equals(s.get("ask_pin")) && r.tried.size() == 2, "bluetooth pairing: neither usual PIN: asks for it");
        b.command(Json.obj("action", "pair", "address", "AA:00:00:00:00:05", "pin_code", "8888"));
        s = btDone(b);
        check("paired".equals(s.get("state")) && Boolean.FALSE.equals(s.get("ask_pin")), "bluetooth pairing: and pairs with the one typed");
        b.command(Json.obj("action", "pair", "address", "AA:00:00:00:00:08"));
        s = btDone(b);
        check("failed".equals(s.get("state")) && Boolean.FALSE.equals(s.get("ask_pin")), "bluetooth pairing: a device that doesn't answer isn't about the PIN");
        for (Map<String, Object> bad : Arrays.asList(Json.obj("action", "pair", "address", "AA:00:00:00:00:03"), Json.obj("action", "pair", "address", "BB:00:00:00:00:01"),
                Json.obj("action", "pair", "address", "AA:00:00:00:00:02", "pin_code", "12345678901234567"), Json.obj("action", "forget"))) {
            boolean no = false;
            try { b.command(bad); } catch (IllegalArgumentException e) { no = true; }
            check(no, "bluetooth pairing: refused: " + bad);
        }
        // tapping one before the search ends: the search gives way, and says nothing more
        r.waitMs = 60;
        r.tried.clear();
        b.command(Json.obj("action", "search"));
        for (int i = 0; i < 100 && !Json.write(b.status()).contains("OBDII"); i++) Thread.sleep(10);
        b.command(Json.obj("action", "pair", "address", "AA:00:00:00:00:02"));
        s = btDone(b);
        check("paired".equals(s.get("state")) && ((java.util.List<?>) s.get("devices")).size() < 7 && r.tried.size() == 1, "bluetooth pairing: pairs while still searching");
        b.command(Json.obj("action", "search"));
        b.command(Json.obj("action", "stop"));
        check("idle".equals(b.status().get("state")) && !BtPairing.busy, "bluetooth pairing: a search can be stopped");
        r.no = "Bluetooth is off";
        b.command(Json.obj("action", "search"));
        s = btDone(b);
        check("failed".equals(s.get("state")) && "Bluetooth is off".equals(s.get("message")) && !BtPairing.busy, "bluetooth pairing: says why it can't");
    }

    static Map<String, Object> btDone(BtPairing b) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            Object st = b.status().get("state");
            if (!"searching".equals(st) && !"pairing".equals(st)) break;
            Thread.sleep(10);
        }
        return b.status();
    }

    static void openApps() {
        check(Engine.openApps("/apps") && Engine.openApps("/api/apps") && Engine.openApps("/apps/dash.apk") && Engine.openApps("/apps/trip.apk")
                && Engine.openApps("/apps/camera.apk"), "apps page: open to the car's network");
        check(!Engine.openApps("/apps/controller.apk") && !Engine.openApps("/settings") && !Engine.openApps("/api/apps/check")
                && !Engine.openApps("/apps/../settings"), "apps page: nothing else is (not the controller's app, settings or checking)");
    }

    /** 2.8.6: with "Send the car's location" off, no positions go, but crew messages (sendNow) still do. */
    static void locationOffMessagesGo() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("locoff").toFile();
        Config c = new Config();
        c.apply(Json.obj("tracker", true, "aws_hz", 1), true);
        Tracker t = new Tracker(c, new File(dir, "queue"), new File(dir, "certs"), n -> "");
        t.setGate(() -> true);                 // Tracking paid
        t.setPositionGate(() -> false);        // the location switch off
        long t0 = 1797400000000L;
        for (int i = 0; i < 3; i++) t.onFix(new Fix(t0 + i * 1100, 52.6, 1.3, 20, null, null, 9, 0.9));
        check(((Number) t.status().get("made")).intValue() == 0, "location off: no positions sent");
        t.sendNow(null);                       // a crew message going out
        check(((Number) t.status().get("made")).intValue() == 1, "location off: a crew message still goes");
        check(String.valueOf(t.status().get("message")).contains("Crew messages still go") && Boolean.FALSE.equals(t.status().get("positions")),
                "location off: the status says so: " + t.status().get("message"));
        check("off".equals(t.positionStatus(true).get("state")), "the controller's screen: tracking off");
        t.setPositionGate(() -> true);
        check("offline".equals(t.positionStatus(true).get("state")) && ((Number) t.positionStatus(true).get("queue")).intValue() == 1
                && t.positionStatus(true).get("sent_s") == null, "the controller's screen: switched on isn't sending: " + t.positionStatus(true));
        t.setPositionGate(() -> false);
        t.setGate(() -> false);                // no Tracking
        t.sendNow(null);
        check(((Number) t.status().get("made")).intValue() == 1, "no Tracking: nothing goes");
        t.setPositionGate(() -> true);
        check("unpaid".equals(t.positionStatus(true).get("state")), "the controller's screen: no Tracking service");
        t.stop();
    }

    /** 2.9.0: the camera streams to the controller's address (RallyDash's for the car, or one set on it) unless it has
     *  its own; the controller takes RallyDash's from the car file, or the one set in its Settings. */
    static void videoFromController() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("camv").toFile();
        FakeCam fc = new FakeCam(dir);
        CamEngine ce = new CamEngine(fc);
        ce.tick(100);
        check(!fc.calls.stream().anyMatch(x -> x.startsWith("stream ")) && String.valueOf(ce.status().get("message")).contains("No live video address"),
                "video: no address anywhere: records only (" + ce.status().get("message") + ")");
        String auto = "rtsp://veh-1:pw123@rally-tracker.co.uk:8554/car/veh-1";
        ce.setFeed(Json.obj("queue", 0, "video_url", auto), 100.5, "http://x");
        ce.tick(101);
        check(fc.has("stream " + auto), "video: the controller's address is used: " + fc.calls);
        ce.connected();
        String other = "srt://rally-tracker.co.uk:8890?streamid=publish:car/veh-1:veh-1:pw456";
        fc.calls.clear();
        ce.setFeed(Json.obj("queue", 0, "video_url", other), 102, "http://x");
        ce.tick(102.5);
        check(fc.calls.contains("stopstream") && fc.has("stream " + other), "video: a new address from the controller: restarted: " + fc.calls);
        String mine = "rtsp://me:x@my.server:8554/cam";
        fc.calls.clear();
        ce.change(Json.obj("url", mine));
        ce.tick(103);
        check(fc.has("stream " + mine), "video: the phone's own address wins: " + fc.calls);
        ce.setFeed(Json.obj("queue", 0, "video_url", "not a url"), 104, "http://x");
        ce.change(Json.obj("url", ""));
        fc.calls.clear();
        ce.tick(105);
        check(!fc.calls.stream().anyMatch(x -> x.startsWith("stream ")), "video: a bad address from the controller isn't used: " + fc.calls);
        // the controller's setting
        Config c = new Config();
        c.apply(Json.obj("video_url", "rtsp://a:b@c:8554/d"), true);
        check(c.videoUrl.equals("rtsp://a:b@c:8554/d") && String.valueOf(c.toMap(false).get("video_url")).contains("\u2022")
                && c.toMap(true).get("video_url").equals("rtsp://a:b@c:8554/d"), "video: set on the controller; its password hidden on the page");
        c.apply(Json.obj("video_url", "rtsp://a:\u2022\u2022\u2022\u2022@c:8554/d"), true);
        check(c.videoUrl.equals("rtsp://a:b@c:8554/d"), "video: the page sending it back hidden changes nothing");
        boolean bad = false;
        try { c.apply(Json.obj("video_url", "http://x"), true); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "video: only rtsp, srt or rtmp addresses");
        c.apply(Json.obj("video_url", ""), true);
        check(c.videoUrl.isEmpty(), "video: emptied: RallyDash's again");
    }

    /** 2.9.2: stream, record or both: as the controller says (streams by default), or the camera's own choice. */
    static void cameraDoes() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("camd").toFile();
        FakeCam fc = new FakeCam(dir);
        CamEngine ce = new CamEngine(fc);
        String auto = "rtsp://veh-1:pw@rally-tracker.co.uk:8554/car/veh-1";
        ce.setFeed(Json.obj("queue", 0, "video_url", auto), 100, "http://x");
        ce.tick(100.5);
        check(fc.has("stream " + auto) && !fc.calls.stream().anyMatch(x -> x.startsWith("record cam-")), "does: streams, doesn't record, by default: " + fc.calls);
        fc.calls.clear();
        ce.setFeed(Json.obj("queue", 0, "video_url", auto, "camera_does", "record"), 101, "http://x");
        ce.tick(101.5);
        check(fc.calls.contains("stopstream") && fc.calls.stream().anyMatch(x -> x.startsWith("record cam-"))
                && "recording".equals(ce.status().get("state")), "does: the controller says record only: " + fc.calls);
        fc.calls.clear();
        ce.setFeed(Json.obj("queue", 0, "video_url", auto, "camera_does", "both"), 102, "http://x");
        ce.tick(102.5);
        check(fc.has("stream " + auto) && !fc.calls.contains("stoprecord"), "does: both: " + fc.calls);
        fc.calls.clear();
        ce.change(Json.obj("does", "stream"));
        ce.tick(103);
        check(fc.calls.contains("stoprecord") && "stream".equals(ce.status().get("doing")), "does: the camera's own choice wins: " + fc.calls);
        // an install from before 2.9.2 (recording on): now does what the controller says
        java.nio.file.Files.write(new File(dir, "camera.json").toPath(), "{\"record\":true,\"url\":\"\"}".getBytes());
        CamEngine old = new CamEngine(new FakeCam(dir));
        check("controller".equals(((Map<?, ?>) old.status().get("settings")).get("does")), "does: an older install follows the controller");
        Config c = new Config();
        c.apply(Json.obj("camera_does", "both"), true);
        check(c.cameraDoes.equals("both") && "both".equals(c.toMap(false).get("camera_does")), "does: set on the controller");
        boolean bad = false;
        try { c.apply(Json.obj("camera_does", "film"), true); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "does: only stream, record or both");
        c.apply(Json.obj("camera_does", "off"), true);
        check(c.cameraDoes.equals("off"), "does: off (the screens' buttons, both off)");
        File d2 = java.nio.file.Files.createTempDirectory("camoff").toFile();
        FakeCam f2 = new FakeCam(d2);
        CamEngine e2 = new CamEngine(f2);
        e2.setFeed(Json.obj("queue", 0, "video_url", "rtsp://a:b@h:8554/car/x", "camera_does", "off"), 200, "http://x");
        e2.tick(200.5);
        check(!f2.calls.stream().anyMatch(x -> x.startsWith("stream ") || x.startsWith("record cam-")) && "off".equals(e2.status().get("state")),
                "does: off: neither streams nor records: " + f2.calls + " " + e2.status().get("state"));
    }

    /** 2.10.0: two cameras per car: each camera phone says which it is; the controller keeps camera 2's settings. */
    static void twoCameras() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("cam2").toFile();
        CamEngine ce = new CamEngine(new FakeCam(dir));
        check(Integer.valueOf(1).equals(ce.brief().get("slot")), "two cameras: camera 1 unless set");
        ce.change(Json.obj("slot", "2"));
        check(Integer.valueOf(2).equals(ce.brief().get("slot")) && Integer.valueOf(2).equals(new CamEngine(new FakeCam(dir)).brief().get("slot")),
                "two cameras: set to camera 2 (kept)");
        boolean bad = false;
        try { ce.change(Json.obj("slot", 3)); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "two cameras: no camera 3");
        Config c = new Config();
        c.apply(Json.obj("video_url_2", "srt://h:8890?streamid=publish:x:u:secret", "camera_does_2", "record"), true);
        check(c.videoUrl2.startsWith("srt://") && c.cameraDoes2.equals("record") && c.videoUrl.isEmpty() && c.cameraDoes.equals("stream")
                && !String.valueOf(c.toMap(false).get("video_url_2")).contains("secret"), "two cameras: camera 2's own settings on the controller");
    }

    /** A controller, running, with its settings (and all it keeps) in dir. */
    static Engine controller(File dir) throws IOException {
        File f = new File(dir, "settings.json");
        if (!f.exists()) java.nio.file.Files.write(f.toPath(), "{\"dash_port\": 48080, \"trip_port\": 48090, \"link\": \"off\"}".getBytes(StandardCharsets.UTF_8));
        Engine e = new Engine(new DesktopPlatform(dir, dir));
        e.start();
        return e;
    }

    /** 2.19.0: a connection that has died without a word (the mobile network forgot it) is noticed, not believed in. */
    static void deadConnection() throws Exception {
        double was = Mqtt.PING_WAIT_S;
        Mqtt.PING_WAIT_S = 0.6;
        try (java.net.ServerSocket ss = new java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())) {
            final boolean[] answers = {true};
            final java.util.concurrent.atomic.AtomicInteger pings = new java.util.concurrent.atomic.AtomicInteger();
            Thread b = new Thread(() -> {
                try (java.net.Socket s = ss.accept()) {
                    java.io.InputStream in = s.getInputStream();
                    in.read();
                    int n = in.read();
                    for (int i = 0; i < n; i++) in.read();
                    s.getOutputStream().write(new byte[]{0x20, 2, 0, 0});
                    for (int c; (c = in.read()) >= 0; ) {
                        if (c != 0xC0) continue;
                        in.read();
                        pings.incrementAndGet();
                        if (answers[0]) s.getOutputStream().write(new byte[]{(byte) 0xD0, 0});
                    }
                } catch (IOException ignored) { }
            });
            b.setDaemon(true);
            b.start();
            Mqtt m = new Mqtt("127.0.0.1", ss.getLocalPort(), "t", 1, null);
            m.connect(3000);
            for (int i = 0; i < 20; i++) { m.keepAlive(); Thread.sleep(100); }
            check(m.connected() && pings.get() >= 2, "dead connection: a quiet one that answers is kept (" + pings.get() + " pings)");
            answers[0] = false;
            String why = null;
            for (int i = 0; i < 30 && why == null; i++) {
                try { m.keepAlive(); } catch (IOException e) { why = e.getMessage(); }
                Thread.sleep(100);
            }
            check("no answer to a ping".equals(why) && !m.connected(), "dead connection: one that doesn't is dropped: " + why);
        } finally {
            Mqtt.PING_WAIT_S = was;
        }
    }

    /** 2.18.1: a tablet paired again takes its old place, and the list says who is connected now. */
    @SuppressWarnings("unchecked")
    static void whoIsHere() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("here").toFile(), f = new File(dir, "pairing.json");
        String tag = Pairing.deviceTag("a1b2"), other = Pairing.deviceTag("c3d4");
        check(tag.matches("[0-9a-f]{16}") && !tag.equals(other) && Pairing.deviceTag("") == null, "here: a tablet's tag");
        Pairing p = new Pairing(f);
        String k1 = p.addAuto("Dash tablet", "dash", "10.0.0.2", tag), k2 = p.add("Dash tablet", "dash", "10.0.0.3", other),
                k3 = p.add("Trip tablet", "trip", "10.0.0.2", tag), k4 = p.add("Browser", "browser", "10.0.0.4"), k5 = p.add("Browser", "browser", "10.0.0.4");
        p = new Pairing(f);
        String k6 = p.add("Dash tablet", "dash", "10.0.0.9", tag);
        check(p.check(k1, null) == null && p.check(k6, null) != null, "here: reinstalled: the new key instead of the old");
        check(p.check(k2, null) != null && p.check(k3, null) != null && p.check(k4, null) != null && p.check(k5, null) != null && p.devices().size() == 5,
                "here: another tablet, another app and browsers are left alone");
        String id = (String) p.request("Dash tablet", "dash", "10.0.0.9", tag).get("id");
        check(p.check(k6, null) != null, "here: asking to pair changes nothing");
        p.approve(id);
        check(p.check(k6, null) == null && p.devices().size() == 5 && p.here() == 5, "here: until it's allowed");
        check(!Json.write(p.devices()).contains(tag), "here: the tag isn't shown to anyone");
        // four of them last here 4 days ago
        long old = System.currentTimeMillis() - 4 * 86400000L;
        Map<String, Object> m = Json.parseObject(new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        for (Object o : (List<Object>) m.get("devices")) if (!"trip".equals(((Map<String, Object>) o).get("type"))) ((Map<String, Object>) o).put("seen", old);
        java.nio.file.Files.write(f.toPath(), Json.write(m).getBytes(StandardCharsets.UTF_8));
        // in a controller: a live screen is one long request, and counts as here for as long as it's open
        final Engine e = controller(dir);
        try {
            final Http.Request q = new Http.Request();
            q.method = "GET"; q.path = "/api/stream"; q.remote = java.net.InetAddress.getByName("10.0.0.2");
            q.headers.put(Pairing.HEADER, k3);
            java.lang.reflect.Method guard = Engine.class.getDeclaredMethod("guard", Http.Request.class, Http.Response.class, Http.Handler.class, String.class);
            final java.lang.reflect.Method page = Engine.class.getDeclaredMethod("dashPage", Http.Request.class, Http.Response.class);
            guard.setAccessible(true); page.setAccessible(true);
            Http.Handler h = (a, b) -> { try { page.invoke(e, a, b); } catch (ReflectiveOperationException x) { throw new IOException(x); } };
            Thread t = new Thread(() -> { try { guard.invoke(e, q, response(new ByteArrayOutputStream()), h, "dash"); } catch (ReflectiveOperationException ignored) { } });
            t.setDaemon(true);
            t.start();
            Thread.sleep(400);
            long s1 = tripSeen(ask(e, "/api/pairing/list", false));
            Thread.sleep(700);
            Map<String, Object> l = Json.parseObject(ask(e, "/api/pairing/list", false));
            check(t.isAlive() && tripSeen(Json.write(l)) > s1, "here: a live screen keeps itself here");
            long here = ((List<Object>) l.get("devices")).stream().filter(x -> Boolean.TRUE.equals(((Map<String, Object>) x).get("here"))).count();
            Map<String, Object> home = Json.parseObject(ask(e, "/api/home", false));
            check(here == 1 && ((Number) home.get("paired_here")).intValue() == 1 && ((Number) home.get("paired")).intValue() == 5, "here: 1 of 5 connected now");
            q.path = "/api/pairing/remove_away"; q.method = "POST";
            Http.Response no = response(new ByteArrayOutputStream());
            guard.invoke(e, q, no, h, "dash");
            check(((List<Object>) Json.parseObject(ask(e, "/api/pairing/list", false)).get("devices")).size() == 5, "here: a tablet can't clear the list without the PIN");
            check(post(e, "/api/pairing/remove_away").contains("4 removed") && ((List<Object>) Json.parseObject(ask(e, "/api/pairing/list", false)).get("devices")).size() == 1,
                    "here: the ones not connected, removed together");
        } finally {
            e.stop();
        }
    }

    /** 2.21.0: the devices' batteries, in what the dashboard and trip meter are sent. */
    @SuppressWarnings("unchecked")
    static void batteries() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("bat").toFile(), f = new File(dir, "pairing.json");
        String tag = Pairing.deviceTag("a1b2");
        Pairing p = new Pairing(f);
        String dash = p.add("Dash tablet", "dash", "10.0.0.2", tag), trip = p.add("Trip tablet", "trip", "10.0.0.3", Pairing.deviceTag("c3d4"));
        p.battery(p.check(trip, null), "18");
        p.battery(p.check(dash, null), "83+");
        List<Map<String, Object>> l = p.batteries();
        check(l.size() == 2 && l.get(0).equals(Json.obj("type", "dash", "pct", 83, "charging", true))
                && l.get(1).equals(Json.obj("type", "trip", "pct", 18, "charging", false)), "battery: each tablet's, the driver's first: " + l);
        for (String bad : new String[]{null, "", "101", "-5", "83%", "<b>", "9999"}) p.battery(p.check(dash, null), bad);
        check(p.batteries().equals(l), "battery: nonsense is ignored");
        // by name: the figure itself can turn up by chance in a time or an ID
        String kept = (Json.write(p.devices()) + new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)).toLowerCase(Locale.ROOT);
        check(kept.contains("dash tablet") && !kept.contains("batt") && !kept.contains("pct") && !kept.contains("charging"), "battery: not kept with the pairing: " + kept);
        String both = p.add("Trip tablet", "trip", "10.0.0.2", tag);
        Thread.sleep(20);
        p.battery(p.check(both, null), "82");
        l = p.batteries();
        check(l.size() == 2 && l.stream().noneMatch(b -> "dash".equals(b.get("type"))), "battery: one tablet with both apps is counted once: " + l);

        final Engine e = controller(dir);
        try {
            check(e.dashSnapshot().get("batteries").equals(Collections.emptyList()), "battery: none known yet");
            Http.Request q = new Http.Request();
            q.method = "GET"; q.path = "/api/remote"; q.remote = java.net.InetAddress.getByName("10.0.0.3");
            q.headers.put(Pairing.HEADER, trip);
            q.headers.put(Pairing.BATTERY_HEADER, "47+");
            java.lang.reflect.Method guard = Engine.class.getDeclaredMethod("guard", Http.Request.class, Http.Response.class, Http.Handler.class, String.class);
            java.lang.reflect.Method snap = Engine.class.getDeclaredMethod("tripSnapshot");
            guard.setAccessible(true); snap.setAccessible(true);
            Http.Handler nothing = (a, b) -> { };
            guard.invoke(e, q, response(new ByteArrayOutputStream()), nothing, "trip");
            q.headers.put(Pairing.HEADER, "not-a-paired-device-key");
            q.headers.put(Pairing.BATTERY_HEADER, "5");
            guard.invoke(e, q, response(new ByteArrayOutputStream()), nothing, "trip");
            e.cameraFeed(Json.obj("slot", 1, "battery", 91, "charging", false), "x");
            Object got = e.dashSnapshot().get("batteries");
            check(got.equals(Arrays.asList(Json.obj("name", "Trip", "pct", 47, "charging", true), Json.obj("name", "Cam", "pct", 91, "charging", false))),
                    "battery: a paired tablet's and the camera's: " + got);
            check(((Map<String, Object>) snap.invoke(e)).get("batteries").equals(got), "battery: the same on the trip meter");
            check(Engine.VERSION.equals(((Map<String, Object>) snap.invoke(e)).get("version")), "version: the trip meter is told the controller's");
            e.cameraFeed(Json.obj("slot", 2, "battery", 30, "charging", true), "y");
            check(Json.write(e.dashSnapshot().get("batteries")).contains("Cam 1") && Json.write(e.dashSnapshot().get("batteries")).contains("Cam 2"), "battery: two cameras are numbered");
            e.cameraFeed(Json.obj("slot", 1), "x");
            check(((List<Object>) e.dashSnapshot().get("batteries")).size() == 2, "battery: an older camera app, which doesn't say, is left out");
        } finally {
            e.stop();
        }
        DesktopPlatform own = new DesktopPlatform(java.nio.file.Files.createTempDirectory("bat2").toFile(), dir);
        own.battery = Json.obj("pct", 76, "charging", true);
        Engine e2 = new Engine(own);
        check(e2.dashSnapshot().get("batteries").equals(Arrays.asList(Json.obj("name", "Phone", "pct", 76, "charging", true))), "battery: the controller's own");
        FakeCam fc = new FakeCam(java.nio.file.Files.createTempDirectory("bat3").toFile());
        fc.device = Json.obj("battery", 40, "charging", true);
        Map<String, Object> brief = new CamEngine(fc).brief();
        check(Integer.valueOf(40).equals(brief.get("battery")) && Boolean.TRUE.equals(brief.get("charging")), "battery: the camera sends its own");
    }

    @SuppressWarnings("unchecked")
    static long tripSeen(String list) {
        for (Object o : (List<Object>) Json.parseObject(list).get("devices"))
            if ("trip".equals(((Map<String, Object>) o).get("type"))) return ((Number) ((Map<String, Object>) o).get("seen")).longValue();
        return 0;
    }

    static Http.Response response(java.io.OutputStream o) {
        try {
            java.lang.reflect.Constructor<Http.Response> c = Http.Response.class.getDeclaredConstructor(java.io.OutputStream.class);
            c.setAccessible(true);
            return c.newInstance(o);
        } catch (ReflectiveOperationException x) { throw new IllegalStateException(x); }
    }

    /** A question from the account site, as an owner or as RallyDash's admin: the answer. */
    static String ask(Engine e, String path, boolean admin) throws Exception { return relay(e, Json.obj("id", "x", "path", path), admin); }

    static String post(Engine e, String path) throws Exception { return relay(e, Json.obj("id", "x", "path", path, "method", "POST", "body", "{}"), false); }

    static String relay(Engine e, Map<String, Object> m, boolean admin) throws Exception {
        java.lang.reflect.Field f = Engine.class.getDeclaredField("manage");
        f.setAccessible(true);
        if (admin) m.put("admin", true);
        StringBuilder sb = new StringBuilder();
        for (byte[] b : ((Manage) f.get(e)).run(m, System.currentTimeMillis())) sb.append(Json.parseObject(new String(b, StandardCharsets.UTF_8)).get("data"));
        return sb.toString();
    }

    /** 2.18.1: RallyDash's server addresses go only to its admin; the owner's own video server stays the owner's. */
    static void adminOnly() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("adm").toFile();
        Engine e = controller(dir);
        try {
            e.changeSettings(Json.obj("aws_host", "abc-ats.iot.example.com", "cred_host", "abc.credentials.example.com", "s3_bucket", "the-log-bucket",
                    "thing_name", "veh-1234", "video_url_2", "rtsp://me:pw@my.own.server/cam", "vehicle_name", "Micra"));
            e.carVideo(Json.obj("video", Json.obj("url", "rtsp://veh-1234:pw@video.example.com:8554/car/veh-1234")));
            Log.w("cannot reach the credentials endpoint abc.credentials.example.com: no route");
            String owner = ask(e, "/api/status", false), admin = ask(e, "/api/status", true), log = ask(e, "/api/log", false);
            for (String x : new String[]{"abc-ats.iot", "abc.credentials", "the-log-bucket", "veh-1234", "video.example.com"}) {
                check(!owner.contains(x) && !log.contains(x), "admin only: an owner isn't sent " + x);
                check(admin.contains(x), "admin only: the admin is sent " + x);
            }
            check(log.contains("cannot reach the credentials endpoint RallyDash") && ask(e, "/api/log", true).contains("abc.credentials"), "admin only: the log, too");
            check(owner.contains("my.own.server") && owner.contains("Micra") && owner.contains("\"storage_set\":true") && owner.contains("\"diagnostics\":false"),
                    "admin only: the owner's own things are still there");
            check(!admin.contains(":pw@"), "admin only: no passwords, even so");
            // a tablet in the car saying it's the admin isn't
            Http.Request q = new Http.Request();
            q.method = "GET"; q.path = "/api/status"; q.query = "admin=true"; q.remote = java.net.InetAddress.getLoopbackAddress();
            q.headers.put("admin", "true");
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            java.lang.reflect.Method page = Engine.class.getDeclaredMethod("dashPage", Http.Request.class, Http.Response.class);
            page.setAccessible(true);
            page.invoke(e, q, response(o));
            check(o.toString("UTF-8").contains("\"diagnostics\":false") && !o.toString("UTF-8").contains("abc-ats"), "admin only: not by asking for it");
        } finally {
            e.stop();
        }
    }

    /** 2.18.0: recording left on doesn't start by itself at the next outing, but carries on after a short break. */
    static void recSwitch() throws Exception {
        long min = 60000, now = System.currentTimeMillis();
        for (boolean longAgo : new boolean[]{false, true}) {
            // the controller's switch (the REC button on the Dash and Trip)
            File dir = java.nio.file.Files.createTempDirectory("rec").toFile();
            Engine e = controller(dir);
            check("stream".equals(e.cameraFeed(Json.obj("slot", 1), "x").get("camera_does")), "rec: off to begin with");
            e.changeSettings(Json.obj("camera_does", "both", "camera_does_2", "record"));
            check("both".equals(e.cameraFeed(Json.obj("slot", 1), "x").get("camera_does")), "rec: switched on");
            e.stop();
            java.nio.file.Files.write(new File(dir, "rec-on.json").toPath(), ("{\"ms\":" + (now - (longAgo ? 31 : 20) * min) + "}").getBytes());
            Engine e2 = controller(dir);
            String one = String.valueOf(e2.cameraFeed(Json.obj("slot", 1), "x").get("camera_does")), two = String.valueOf(e2.cameraFeed(Json.obj("slot", 2), "x").get("camera_does"));
            check(longAgo ? one.equals("stream") && two.equals("off") : one.equals("both") && two.equals("record"),
                    "rec: the controller back after " + (longAgo ? 31 : 20) + " min: " + one + ", " + two);
            // pressed before the camera phone is there: it waits for it, however long
            e2.changeSettings(Json.obj("camera_does", "stream", "camera_does_2", "stream"));
            e2.changeSettings(Json.obj("camera_does", "both"));
            check("both".equals(e2.cameraFeed(Json.obj("slot", 1), "x").get("camera_does")), "rec: on again when pressed");
            e2.stop();
            // the camera phone's own choice
            File d2 = java.nio.file.Files.createTempDirectory("reccam").toFile();
            new CamEngine(new FakeCam(d2)).change(Json.obj("does", "both"));
            java.nio.file.Files.write(new File(d2, "rec-on.json").toPath(), ("{\"ms\":" + (now - (longAgo ? 31 : 20) * min) + "}").getBytes());
            check(new CamEngine(new FakeCam(d2)).settings().does.equals(longAgo ? "stream" : "both"), "rec: the camera's own choice, the same");
        }
        // from before 2.18.0 (no note of when): off
        File d3 = java.nio.file.Files.createTempDirectory("recold").toFile();
        java.nio.file.Files.write(new File(d3, "camera.json").toPath(), "{\"does\":\"record\"}".getBytes());
        check(new CamEngine(new FakeCam(d3)).settings().does.equals("off"), "rec: left on from an older version: off");
    }

    /** An MP4 as far as its boxes go. */
    static byte[] mp4(boolean finished, int fill) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] body = new byte[300000];
        Arrays.fill(body, (byte) fill);
        for (Object[] b : new Object[][]{{"ftyp", new byte[16]}, {"mdat", body}, {"moov", new byte[40]}}) {
            if (b[0].equals("moov") && !finished) break;
            int n = ((byte[]) b[1]).length + 8;
            o.write(n >> 24); o.write(n >> 16); o.write(n >> 8); o.write(n);
            o.write(((String) b[0]).getBytes(StandardCharsets.ISO_8859_1), 0, 4);
            o.write((byte[]) b[1], 0, n - 8);
        }
        return o.toByteArray();
    }

    /** 2.18.0: recordings sent to S3: on the chosen Wi-Fi only, to the right car's account, whole files only. */
    @SuppressWarnings("unchecked")
    static void camUpload() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("camup").toFile();
        final Map<String, byte[]> s3 = new LinkedHashMap<>();
        final List<Map<String, Object>> asked = new ArrayList<>();
        final int[] askCode = {200}, putCode = {200};
        com.sun.net.httpserver.HttpServer hs = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + hs.getAddress().getPort();
        hs.createContext("/api/video/upload", x -> {
            Map<String, Object> b = Json.parseObject(new String(uk.co.rallytracker.dash.core.Files.readAll(x.getRequestBody()), StandardCharsets.UTF_8));
            asked.add(b);
            String at = "/video/" + b.get("car") + "/cam" + ((Number) b.get("camera")).intValue() + "-" + ((Number) b.get("start_ms")).longValue();
            Map<String, Object> r = askCode[0] != 200 ? Json.obj("message", "no thanks") : s3.containsKey(at) ? Json.obj("have", true)
                    : Json.obj("url", base + at, "headers", Json.obj("Content-Type", "video/mp4", "Content-MD5", b.get("md5")));
            byte[] o = Json.write(r).getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(askCode[0], o.length);
            x.getResponseBody().write(o);
            x.close();
        });
        hs.createContext("/video/", x -> {
            byte[] b = uk.co.rallytracker.dash.core.Files.readAll(x.getRequestBody());
            boolean right;
            try {
                right = Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("MD5").digest(b)).equals(x.getRequestHeaders().getFirst("Content-MD5"))
                        && x.getRequestMethod().equals("PUT") && "video/mp4".equals(x.getRequestHeaders().getFirst("Content-Type"));
            } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
            int code = right ? putCode[0] : 400;
            if (code == 200) s3.put(x.getRequestURI().getPath(), b);
            x.sendResponseHeaders(code, -1);
            x.close();
        });
        hs.start();
        try {
            FakeCam fc = new FakeCam(dir);
            File rd = fc.recordDir();
            rd.mkdirs();
            final long[] t = {1797400000000L};
            final File[] cur = {null};
            CamEngine.Settings set = new CamEngine.Settings();
            java.util.function.Supplier<CamUploader> make = () -> {
                CamUploader u = new CamUploader(fc, () -> set, () -> cur[0], m -> {});
                u.clock = () -> t[0];
                return u;
            };
            Map<String, Object> carA = Json.obj("car", "veh-a", "upload", Json.obj("url", base + "/api/video/upload", "key", "ka"), "car_wifi", "Car 51"),
                    carB = Json.obj("car", "veh-b", "upload", Json.obj("url", base + "/api/video/upload", "key", "kb"));
            // a recording made, start to finish: name, contents, whether the controller was there
            class Rec {
                void make(CamUploader u, String name, boolean finished, Map<String, Object> heard) throws IOException {
                    if (heard != null) u.heard(heard);
                    else t[0] += 20000;              // out of reach for a while
                    File f = new File(rd, name);
                    cur[0] = f;
                    u.started(f, 1);
                    java.nio.file.Files.write(f.toPath(), mp4(finished, name.hashCode()));
                    cur[0] = null;
                    t[0] += 60000;
                    f.setLastModified(t[0] - 20000);
                }
            }
            Rec rec = new Rec();
            CamUploader u = make.get();
            rec.make(u, "cam-1.mp4", true, carA);
            fc.wifi = Json.obj("on", true, "name", "Home", "metered", false);
            fc.device = Json.obj("battery", 40, "charging", true);
            check(!u.round() && asked.isEmpty() && "off".equals(u.status().get("state")), "upload: nothing goes until a Wi-Fi is chosen: " + u.status());
            set.uploadWifi = "Home";
            Object[][] no = {{Json.obj("on", false), "Waiting for the Wi-Fi Home"}, {Json.obj("on", true, "name", "Service park", "metered", false), "this is Service park"},
                    {Json.obj("on", true, "name", null, "metered", false), "isn't saying"}, {Json.obj("on", true, "name", "home", "metered", false), "this is home"},
                    {Json.obj("on", true, "name", "Home", "metered", true), "metered"}, {Json.obj(), "Waiting for the Wi-Fi Home"}};
            for (Object[] w : no) {
                fc.wifi = (Map<String, Object>) w[0];
                check(!u.round() && asked.isEmpty() && String.valueOf(u.status().get("message")).contains((String) w[1]), "upload: not on " + w[0] + ": " + u.status());
                check(u.now().contains((String) w[1]) && !u.round() && asked.isEmpty(), "upload: nor with Upload now");
            }
            set.uploadWifi = "Car 51";
            fc.wifi = Json.obj("on", true, "name", "Car 51", "metered", false);
            check(!u.round() && asked.isEmpty() && String.valueOf(u.status().get("message")).contains("car's Wi-Fi"), "upload: never on the car's Wi-Fi, even chosen: " + u.status());
            set.uploadWifi = "Home";
            fc.wifi = Json.obj("on", true, "name", "Home", "metered", false);
            carA.put("hotspot", true);
            u.heard(carA);
            check(!u.round() && asked.isEmpty(), "upload: nor on the controller's own hotspot, whatever it's called");
            carA.put("hotspot", false);
            u.heard(carA);
            fc.device = Json.obj("battery", 50, "charging", false);
            check(!u.round() && asked.isEmpty() && String.valueOf(u.status().get("message")).contains("charged"), "upload: waits on a low battery");
            // S3 out of reach: tried again later, and Upload now doesn't wait, nor mind the battery
            fc.device = Json.obj("battery", 51, "charging", false);
            putCode[0] = 503;
            check(!u.round() && asked.size() == 1 && "retrying".equals(u.status().get("state")) && !u.sent("cam-1.mp4"), "upload: S3 in trouble: " + u.status());
            putCode[0] = 200;
            check(!u.round() && asked.size() == 1, "upload: waits before trying again");
            fc.device = Json.obj("battery", 20, "charging", false);
            check("Uploading".equals(u.now()) && u.round() && u.sent("cam-1.mp4") && s3.size() == 1, "upload: Upload now: " + u.status());
            byte[] got = s3.values().iterator().next();
            check(Arrays.equals(got, mp4(true, "cam-1.mp4".hashCode())) && s3.keySet().iterator().next().equals("/video/veh-a/cam1-1797400000000")
                    && "ka".equals(asked.get(1).get("key")), "upload: the whole file, to its car, by its start time: " + s3.keySet());
            check(new File(rd, "cam-1.mp4").isFile() && "uploaded".equals(u.about("cam-1.mp4")), "upload: and it stays on the phone");
            fc.device = Json.obj("battery", 90, "charging", false);
            check(!u.round() && asked.size() == 2, "upload: not sent twice");
            // a restart: what has gone is remembered; an answer lost on the way back isn't sent again
            rec.make(u, "cam-2.mp4", true, carA);
            s3.put("/video/veh-a/cam1-" + (t[0] - 60000), new byte[0]);
            u = make.get();
            check(u.sent("cam-1.mp4") && u.round() && u.sent("cam-2.mp4") && s3.get("/video/veh-a/cam1-" + (t[0] - 60000)).length == 0
                    && !u.round() && asked.size() == 3, "upload: carries on after a restart");
            // cut off by the power; still being recorded; only just finished
            rec.make(u, "cam-3.mp4", false, carA);
            check(u.round() && u.about("cam-3.mp4").startsWith("damaged") && asked.size() == 3 && new File(rd, "cam-3.mp4").isFile(), "upload: a damaged file isn't sent, or lost");
            rec.make(u, "cam-4.mp4", true, carA);
            cur[0] = new File(rd, "cam-4.mp4");
            check(!u.round() && asked.size() == 3, "upload: not while it's being recorded");
            cur[0] = null;
            new File(rd, "cam-4.mp4").setLastModified(t[0] - 1000);
            check(!u.round() && asked.size() == 3, "upload: nor in the moment it's finished");
            // refused: left for a day, and the next one goes
            new File(rd, "cam-4.mp4").setLastModified(t[0] - 20000);
            rec.make(u, "cam-5.mp4", true, carA);
            askCode[0] = 400;
            check(u.round() && u.about("cam-4.mp4").contains("no thanks"), "upload: one refused: " + u.about("cam-4.mp4"));
            askCode[0] = 200;
            check(u.round() && u.sent("cam-5.mp4") && !u.sent("cam-4.mp4") && !u.round(), "upload: the others still go");
            t[0] += 25 * 3600000L;
            check(u.round() && u.sent("cam-4.mp4"), "upload: and it's tried again the next day");
            // no Camera service: waits, nothing marked as sent or refused
            rec.make(u, "cam-6.mp4", true, carA);
            askCode[0] = 402;
            check(!u.round() && "waiting to upload".equals(u.about("cam-6.mp4")) && String.valueOf(u.status().get("message")).contains("no thanks"), "upload: no service: waits: " + u.status());
            askCode[0] = 200;
            u.now();
            check(u.round() && u.sent("cam-6.mp4"), "upload: then goes");
            // whose recording: the controller out of reach, then back: the same car's
            rec.make(u, "cam-7.mp4", true, null);
            check(!u.round() && !u.sent("cam-7.mp4"), "upload: not until it's known whose it is");
            u.heard(carA);
            check(u.round() && u.sent("cam-7.mp4"), "upload: the same car either side: it's that car's");
            // the phone moved to another car, with recordings made in between: never sent to either
            rec.make(u, "cam-8.mp4", true, null);
            u.heard(carB);
            check(!u.round() && u.about("cam-8.mp4").contains("isn't known"), "upload: another car after it: never sent: " + u.about("cam-8.mp4"));
            rec.make(u, "cam-9.mp4", true, null);
            u.unpaired();
            u.heard(carB);
            check(!u.round() && u.about("cam-9.mp4").contains("isn't known"), "upload: nor one from before pairing again");
            // recorded in one car, sent while in another: to the car it was filmed in, with that car's key
            rec.make(u, "cam-10.mp4", true, carA);
            u.heard(carB);
            check(u.round() && "veh-a".equals(asked.get(asked.size() - 1).get("car")) && "ka".equals(asked.get(asked.size() - 1).get("key")), "upload: to the car it was filmed in");
            java.nio.file.Files.write(new File(rd, "cam-old.mp4").toPath(), mp4(true, 1));
            check(!u.round() && u.about("cam-old.mp4").contains("before uploads"), "upload: recordings from before stay");
            // never in the clear
            u.heard(Json.obj("car", "veh-c", "upload", Json.obj("url", "http://example.com/x", "key", "k")));
            rec.make(u, "cam-11.mp4", true, Json.obj("car", "veh-c"));
            check(!u.round() && String.valueOf(u.status().get("message")).contains("https"), "upload: only over https: " + u.status());

            // in the engine: started and named with the car; uploaded files are the first deleted for space
            File d2 = java.nio.file.Files.createTempDirectory("camup2").toFile();
            FakeCam f2 = new FakeCam(d2);
            f2.wifi = Json.obj("on", true, "name", "Home", "metered", false);
            CamEngine ce = new CamEngine(f2);
            check(ce.command("upload_here").contains("Home") && ce.settings().uploadWifi.equals("Home") && new CamEngine(f2).settings().uploadWifi.equals("Home"), "upload: the Wi-Fi chosen on the page, and kept");
            Map<String, Object> feed = new LinkedHashMap<>(carA);
            feed.put("camera_does", "record");
            ce.setFeed(feed, 100, "x");
            ce.tick(100);
            File first = f2.recordDir().listFiles()[0];
            ce.command("stop");
            ce.tick(101);
            java.nio.file.Files.write(first.toPath(), mp4(true, 9));
            first.setLastModified(System.currentTimeMillis() - 20000);
            check(ce.uploads().round() && ce.uploads().sent(first.getName()), "upload: the engine's own recording: " + ce.uploads().status());
            for (String n : new String[]{"cam-20200101-000000.mp4", "cam-20990101-000000.mp4", "cam-20990102-000000.mp4"}) new File(f2.recordDir(), n).createNewFile();
            // one deletion at a time isn't possible with a real disk's free space: the order is in what it says
            ce.change(Json.obj("keep_free_mb", 100000));
            ce.keepFree(f2.recordDir());
            List<Object> ev = (List<Object>) ce.status().get("events");
            List<String> del = new ArrayList<>();
            for (Object o : ev) if (String.valueOf(o).contains("deleted")) del.add(String.valueOf(o));
            check(del.isEmpty() || del.size() == 2 && del.get(0).contains(first.getName()) && del.get(1).contains("cam-20200101"), "upload: uploaded first, then the oldest: " + del);
            ce.command("upload_off");
            check(ce.settings().uploadWifi.isEmpty(), "upload: switched off");
            f2.wifi = Json.obj("on", true);
            check(ce.command("upload_here").contains("camera phone") && ce.settings().uploadWifi.isEmpty(), "upload: no name from Android: asks, chooses nothing");
            // the controller passes on what's in its car file
            File d4 = java.nio.file.Files.createTempDirectory("camup4").toFile();
            Engine e = controller(d4);
            e.changeSettings(Json.obj("thing_name", "veh-a", "wifi_ssid", "Car 51"));
            Map<String, Object> r = e.cameraFeed(Json.obj("slot", 1), "x");
            check("veh-a".equals(r.get("car")) && r.get("upload") == null && "Car 51".equals(r.get("car_wifi")), "upload: no service, no key");
            e.carVideo(Json.obj("video", Json.obj("url", "rtsp://a:b@c/d", "upload", Json.obj("url", "https://h/x", "key", "k1"))));
            r = e.cameraFeed(Json.obj("slot", 1), "x");
            check("k1".equals(((Map<String, Object>) r.get("upload")).get("key")), "upload: the car's key, passed to its camera");
            e.stop();
        } finally {
            hs.stop(0);
        }
    }

    /** 2.12.0: the camera phone asks the controller for a newer RallyDash Camera, and fetches it from there. */
    static void cameraUpdate() throws Exception {
        final String[] ver = {"9.9.9"};
        final boolean[] ready = {true};
        final byte[] apk = new byte[300000];
        for (int i = 0; i < apk.length; i++) apk[i] = (byte) i;
        com.sun.net.httpserver.HttpServer hs = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        hs.createContext("/api/apps", x -> {
            byte[] b = Json.write(Json.obj("apps", java.util.Arrays.asList(
                    Json.obj("app", "dash", "version", "99.0.0", "ready", true),
                    Json.obj("app", "camera", "name", "RallyDash Camera", "version", ver[0], "ready", ready[0])))).getBytes("UTF-8");
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        hs.createContext("/apps/camera.apk", x -> { x.sendResponseHeaders(200, apk.length); x.getResponseBody().write(apk); x.close(); });
        hs.start();
        try {
            String base = "http://127.0.0.1:" + hs.getAddress().getPort();
            File dir = java.nio.file.Files.createTempDirectory("camu").toFile();
            FakeCam fc = new FakeCam(dir);
            fc.base = base;
            CamEngine ce = new CamEngine(fc);
            ce.checkUpdate(base);
            check(ce.update() != null && "9.9.9".equals(ce.update().get("version")) && fc.offers == 1 && fc.offered != null
                    && ce.status().get("update") != null, "update: a newer camera app on the controller is offered");
            ce.checkUpdate(base);
            check(fc.offers == 1, "update: offered once, not every check");
            File f = ce.downloadUpdate(new File(dir, "apks"));
            check(f.length() == apk.length && java.util.Arrays.equals(java.nio.file.Files.readAllBytes(f.toPath()), apk), "update: fetched whole from the controller");
            ver[0] = CamEngine.VERSION;
            ce.checkUpdate(base);
            check(ce.update() == null && fc.offers == 2 && fc.offered == null, "update: the same version: nothing offered (the notice goes)");
            ver[0] = "9.9.9"; ready[0] = false;
            ce.checkUpdate(base);
            check(ce.update() == null, "update: not until the controller has the file");
            ce.checkUpdate("http://127.0.0.1:1");
            check(ce.update() == null, "update: controller not answering: nothing changes");
        } finally {
            hs.stop(0);
        }
    }

    /** 2.13.0: the Terratrip-style tools: max speed, stopwatch, countdown, regularity, performance timers, two calibrations. */
    @SuppressWarnings("unchecked")
    static void tripTools() throws IOException {
        final double[] w = {1797399960.0};
        Trip.Clock clock = new Trip.Clock("Europe/London", () -> w[0]);
        File tmp = File.createTempFile("tools", ".json");
        tmp.delete();
        Trip trip = new Trip(new Config(), tmp, clock);
        java.util.function.Function<String, Map<String, Object>> tool = k -> (Map<String, Object>) ((Map<String, Object>) trip.snapshot().get("tools")).get(k);
        java.util.function.Supplier<Object> maxKmh = () -> ((Map<String, Object>) trip.snapshot().get("tools")).get("max_kmh");
        double[] lat = {52.6};
        // drive: speeds (m/s) one a second, moving north at that speed
        java.util.function.Consumer<double[]> drive = sp -> {
            for (double v : sp) {
                w[0] += 1;
                lat[0] += v / 111195.0;
                trip.feed(new Fix((long) (w[0] * 1000), lat[0], 1.3, v, null, null, 9, 0.9));
            }
        };
        // --- stopwatch: stop freezes the time of day
        trip.command(Json.obj("cmd", "sw_start"));
        w[0] += 12.3;
        trip.command(Json.obj("cmd", "sw"));
        Map<String, Object> sw = tool.apply("sw");
        check("stopped".equals(sw.get("state")) && Math.abs(((Number) sw.get("s")).doubleValue() - 12.3) < 0.01
                && String.valueOf(sw.get("stopped_local")).matches("\\d\\d:\\d\\d:\\d\\d\\.\\d"), "stopwatch: stops with the time of day frozen: " + sw);
        w[0] += 5;
        trip.command(Json.obj("cmd", "sw"));
        w[0] += 2;
        check(Math.abs(((Number) tool.apply("sw").get("s")).doubleValue() - 14.3) < 0.01, "stopwatch: carries on from where it stopped");
        trip.command(Json.obj("cmd", "sw_reset"));
        // --- countdown
        trip.command(Json.obj("cmd", "cd_set", "s", 90));
        trip.command(Json.obj("cmd", "cd_start"));
        w[0] += 30;
        trip.command(Json.obj("cmd", "cd"));            // pause
        w[0] += 100;
        check(Math.abs(((Number) tool.apply("cd").get("left_s")).doubleValue() - 60) < 0.01, "countdown: paused at 60 s left");
        trip.command(Json.obj("cmd", "cd"));
        w[0] += 61;
        Map<String, Object> cd = tool.apply("cd");
        check(((Number) cd.get("left_s")).doubleValue() == 0 && Boolean.TRUE.equals(cd.get("done")), "countdown: reaches zero: " + cd);
        // --- two calibrations: the second from here on, what's done stays
        drive.accept(new double[]{0, 10, 10, 10, 10, 10, 10, 10, 10, 10, 10});
        double before = trip.total();
        trip.command(Json.obj("cmd", "cal_select", "n", 2));
        trip.command(Json.obj("cmd", "set_cal", "factor", 1.1));
        check(Math.abs(trip.total() - before) < 0.01, "calibration 2: the distance so far unchanged");
        drive.accept(new double[]{10, 10, 10, 10, 10});
        check(Math.abs(trip.total() - before - 55) < 1, "calibration 2: 10 % more from here: " + (trip.total() - before));
        trip.command(Json.obj("cmd", "cal_select", "n", 1));
        check(((Number) trip.snapshot().get("cal")).doubleValue() == 1.0 && ((Number) trip.snapshot().get("cal_n")).intValue() == 1
                && ((List<Object>) trip.snapshot().get("cals")).get(1).equals(1.1), "calibration 1 back; 2 kept");
        // --- max speed since the zero
        check(Math.abs(((Number) maxKmh.get()).doubleValue() - 36) < 0.1, "max speed");
        trip.command(Json.obj("cmd", "zero"));
        check(maxKmh.get() == null, "max speed: from the zero");
        // --- regularity: 36 km/h target (10 m/s); driving at 9 m/s gets later, 1 s per 10 s
        trip.command(Json.obj("cmd", "reg_speed", "kmh", 36));
        trip.command(Json.obj("cmd", "reg_start"));
        drive.accept(new double[]{9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9});
        Map<String, Object> reg = tool.apply("reg");
        double err = ((Number) reg.get("err_s")).doubleValue();
        check(err > 1.5 && err < 2.5 && ((Number) reg.get("light")).intValue() == 1, "regularity: 2 s late, first yellow (slow side): " + reg);
        // change of speed on the way: 30 km/h from here, driven at 30: the lateness stays
        trip.command(Json.obj("cmd", "reg_speed", "kmh", 30));
        drive.accept(new double[]{25 / 3.0, 25 / 3.0, 25 / 3.0, 25 / 3.0, 25 / 3.0, 25 / 3.0, 25 / 3.0, 25 / 3.0, 25 / 3.0, 25 / 3.0});
        double err2 = ((Number) tool.apply("reg").get("err_s")).doubleValue();
        check(Math.abs(err2 - err) < 0.6, "regularity: a new speed on the fly: " + err + " then " + err2);
        drive.accept(new double[]{20, 20, 20, 20, 20});   // much too fast: early, red on the fast side
        check(((Number) tool.apply("reg").get("light")).intValue() < 0, "regularity: early shows on the fast side: " + tool.apply("reg"));
        trip.command(Json.obj("cmd", "reg_stop"));
        check("stopped".equals(tool.apply("reg").get("state")) && tool.apply("reg").get("err_s") != null, "regularity: stopped, last error kept");
        // regularity with the stage timer
        trip.command(Json.obj("cmd", "reg_reset"));
        trip.command(Json.obj("cmd", "reg_with_stage", "on", true));
        trip.command(Json.obj("cmd", "stage_start"));
        check("running".equals(tool.apply("reg").get("state")), "regularity: starts with the stage timer");
        trip.command(Json.obj("cmd", "stage_stop"));
        // --- performance timers (km/h): stop, then 0-60 in about 5 s, 0-100 in about 10 s, brake to a stop
        trip.command(Json.obj("cmd", "units", "units", "km"));
        trip.command(Json.obj("cmd", "perf_on", "on", true));
        trip.command(Json.obj("cmd", "perf_custom", "speed", 30));
        drive.accept(new double[]{0, 0, 0});
        double[] run = new double[18];
        for (int i = 0; i < 11; i++) run[i] = i * 100 / 3.6 / 10;      // 10 km/h a second: 100 km/h at 10 s
        for (int i = 0; i < 7; i++) run[11 + i] = Math.max(0, (100 - (i + 1) * 20) / 3.6);   // 20 km/h a second down: 0 at 5 s
        drive.accept(run);
        drive.accept(new double[]{0, 0});
        Map<String, Object> perf = tool.apply("perf");
        List<Object> runs = (List<Object>) perf.get("runs");
        Map<String, Object> r = runs.isEmpty() ? Json.obj() : (Map<String, Object>) runs.get(runs.size() - 1);
        check(runs.size() == 1 && Math.abs(((Number) r.get("t0")).doubleValue() - 6) < 0.2 && Math.abs(((Number) r.get("t1")).doubleValue() - 10) < 0.2
                && Math.abs(((Number) r.get("t2")).doubleValue() - 3) < 0.2, "performance: 0-60 6 s, 0-100 10 s, 0-30 3 s: " + r);
        check(r.get("decel") != null && Math.abs(((Number) r.get("decel")).doubleValue() - 5) < 0.3 && "100".equals(r.get("decel_from")),
                "performance: braking 100-0 in 5 s: " + r);
        // a false start (back to a stop before 30) records nothing
        drive.accept(new double[]{2, 4, 0, 0});
        check(((List<Object>) tool.apply("perf").get("runs")).size() == 1, "performance: a false start not recorded");
        for (int k = 0; k < 9; k++) drive.accept(new double[]{0, 5, 10, 15, 20, 10, 0});
        check(((List<Object>) tool.apply("perf").get("runs")).size() == 8, "performance: the last 8 kept");
        // --- all kept
        trip.save();
        Trip again = new Trip(new Config(), tmp, clock);
        Map<String, Object> t2 = (Map<String, Object>) again.snapshot().get("tools");
        check(((List<Object>) ((Map<String, Object>) t2.get("perf")).get("runs")).size() == 8 && ((Number) ((Map<String, Object>) t2.get("reg")).get("kmh")).intValue() == 30
                && ((List<Object>) again.snapshot().get("cals")).get(1).equals(1.1), "tools kept between runs");
        boolean bad = false;
        try { trip.command(Json.obj("cmd", "reg_speed", "kmh", 0)); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "regularity: a target of 0 refused");
    }

    /** A made-up road: pieces of (length m, radius m: + left, − right, 0 straight), driven at v m/s, sampled at 10 Hz. */
    static List<double[]> road(double[][] pieces, double v, double crestAt, double crestG, boolean yaw) {
        List<double[]> out = new ArrayList<>();
        double d = 0, course = 0;
        for (double[] pc : pieces) {
            double len = pc[0], r = pc[1];
            double step = v / 10;
            for (double x = 0; x < len; x += step) {
                double yawDps = r == 0 ? 0 : Math.toDegrees(v / r);
                course -= r == 0 ? 0 : Math.toDegrees(step / r);          // course grows turning right
                course = ((course % 360) + 360) % 360;
                double vmin = Math.abs(d - crestAt) < step ? crestG : 0.95;
                out.add(new double[]{d, yaw ? yawDps : Double.NaN, v, course, vmin, 52, 1});
                d += step;
            }
        }
        return out;
    }

    /** 2.14.0: pacenotes from the recce. */
    @SuppressWarnings("unchecked")
    static void pacenotes() throws IOException {
        File tmp = File.createTempFile("pacenotes", ".json");
        tmp.delete();
        Recce rc = new Recce(tmp);
        double[][] pieces = {
                {200, 0},
                {Math.PI / 2 * 40, 40},            // left, 90°, 40 m radius: a 3
                {60, 0},
                {Math.PI * 12, -12},               // right hairpin
                {6, 0},                            // into
                {50, -90}, {50, -45},              // right, tightening from 90 m to 45 m: 4 tightens
                {150, 0},
                {Math.toRadians(25) * 150, 150},   // a gentle left: 25°, 150 m: a 6
                {300, 0}};
        for (boolean useYaw : new boolean[]{true, false}) {
            List<Map<String, Object>> notes = rc.detect(road(pieces, 12, 900, 0.4, useYaw));
            String b = Recce.book(notes);
            String how = useYaw ? "yaw" : "GPS course";
            List<Map<String, Object>> corners = new ArrayList<>();
            for (Map<String, Object> n : notes) if ("corner".equals(n.get("type"))) corners.add(n);
            check(corners.size() == 4, "pacenotes (" + how + "): four corners: " + b);
            if (corners.size() < 4) continue;
            check("L".equals(corners.get(0).get("dir")) && "3".equals(corners.get(0).get("grade")), "pacenotes (" + how + "): left 3: " + Recce.call(corners.get(0)));
            check("R".equals(corners.get(1).get("dir")) && "hairpin".equals(corners.get(1).get("grade")), "pacenotes (" + how + "): right hairpin: " + Recce.call(corners.get(1)));
            check("into".equals(Recce.link(corners.get(1), corners.get(2))), "pacenotes (" + how + "): hairpin into the next: " + b);
            check("R".equals(corners.get(2).get("dir")) && ((List<Object>) corners.get(2).get("mods")).contains("tightens"), "pacenotes (" + how + "): right tightens: " + Recce.call(corners.get(2)));
            check("L".equals(corners.get(3).get("dir")) && "6".equals(corners.get(3).get("grade")), "pacenotes (" + how + "): gentle left 6: " + Recce.call(corners.get(3)));
            String gap = Recce.link(corners.get(0), corners.get(1));
            check(gap.equals("50") || gap.equals("60") || gap.equals("70"), "pacenotes (" + how + "): about 60 m between: " + gap);
            check(((Map<String, Object>) corners.get(0).get("raw")).get("min_r") != null, "pacenotes: the measurements kept");
            if (useYaw) check(notes.stream().anyMatch(n -> "jump".equals(n.get("type")) || "crest".equals(n.get("type"))), "pacenotes: the crest where it went light: " + b);
        }
        // the commands: record (not with the stage timer), stop drafts, edit, re-grade, kept
        boolean bad = false;
        try { rc.command(Json.obj("cmd", "record", "stage", "SS1"), 0, true); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "pacenotes: no recording with the stage timer running (recce only)");
        rc.command(Json.obj("cmd", "record", "stage", "SS1"), 5000, false);
        for (double[] sm : road(pieces, 12, -1, 1, true)) rc.sample(5000 + sm[0], sm[1], sm[2], sm[3], sm[4], sm[5], sm[6]);
        String msg = rc.command(Json.obj("cmd", "stop"), 0, false);
        Map<String, Object> st = (Map<String, Object>) ((List<Object>) rc.all().get("stages")).get(0);
        List<Map<String, Object>> notes = (List<Map<String, Object>>) st.get("notes");
        check("SS1".equals(st.get("name")) && notes.size() >= 4 && msg.contains("notes drafted"), "pacenotes: a recce run drafts the stage's notes: " + msg);
        Map<String, Object> first = new java.util.LinkedHashMap<>(notes.get(0));
        first.put("grade", "2");
        first.put("mods", Arrays.asList("don't cut", "nonsense"));
        List<Object> edited = new ArrayList<>(notes);
        edited.set(0, first);
        edited.add(Json.obj("type", "note", "at_m", 120, "text", "Over bridge"));
        rc.command(Json.obj("cmd", "save", "stage", "SS1", "notes", edited), 0, false);
        Recce again = new Recce(tmp);
        Map<String, Object> st2 = (Map<String, Object>) ((List<Object>) again.all().get("stages")).get(0);
        List<Map<String, Object>> n2 = (List<Map<String, Object>>) st2.get("notes");
        check(Boolean.TRUE.equals(st2.get("edited")) && n2.stream().anyMatch(n -> "Over bridge".equals(n.get("text")))
                && n2.stream().anyMatch(n -> "2".equals(n.get("grade")) && ((List<Object>) n.get("mods")).equals(Arrays.asList("don't cut"))),
                "pacenotes: edits kept (unknown words dropped)");
        bad = false;
        try { again.command(Json.obj("cmd", "record", "stage", "SS1"), 0, false); } catch (IllegalArgumentException e) { bad = e.getMessage().contains("edited"); }
        check(bad, "pacenotes: recording over edited notes asks first");
        again.command(Json.obj("cmd", "radii", "radii", Arrays.asList(10, 20, 30, 45, 70, 120)), 0, false);
        again.command(Json.obj("cmd", "regrade", "stage", "SS1"), 0, false);
        List<Map<String, Object>> n3 = (List<Map<String, Object>>) ((Map<String, Object>) ((List<Object>) again.all().get("stages")).get(0)).get("notes");
        check(n3.stream().anyMatch(n -> "L".equals(n.get("dir")) && "4".equals(n.get("grade"))), "pacenotes: re-graded on a new scale (40 m: a 4 now): " + Recce.book(n3));
        // check pass: the distance follows from where it starts
        again.command(Json.obj("cmd", "check", "stage", "SS1"), 10000, false);
        again.sample(10250, 0.0, 10, 0.0, 1.0, 52, 1);
        check(((Number) again.brief().get("d_m")).doubleValue() == 250 && "check".equals(again.brief().get("state")), "pacenotes: the check pass follows the distance");
        bad = false;
        try { again.command(Json.obj("cmd", "save", "stage", "SS1", "notes", Arrays.asList(Json.obj("type", "corner", "dir", "X"))), 0, false); } catch (IllegalArgumentException e) { bad = true; }
        check(bad, "pacenotes: a bad note refused");
    }
}
