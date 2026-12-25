package uk.co.rallytracker.dash.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;

/**
 * Registering a car with a code from the Rally Tracker web app, instead of loading a Secrets.h file.
 *
 * The controller makes its own private key here (EC P-256), and sends the registration service only a certificate
 * request (PKCS#10) with the code. The service checks the code (single use, 7 days), makes the car's AWS IoT thing,
 * has AWS sign the certificate, and sends back the certificate and the car's settings. The private key never
 * leaves this phone.
 *
 * The service's answer (JSON): ok, message; vehicle_name, thing_name, client_id, topic, aws_host, certificate_pem,
 * ca_pem; and for log upload and backups s3_bucket, cred_host, role_alias, region.
 */
public final class Registration {
    /** Where controllers register: the RallyDash account site's API (aws/setup-accounts.ps1). */
    public static final String DEFAULT_URL = "https://account.rally-tracker.co.uk/api/car/register";

    /** A code as typed: upper case, without spaces or dashes. (Codes have no 0, O, 1, I or L, so none are mixed up.) */
    public static String normCode(String s) {
        return s == null ? "" : s.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    /** A code that could be right: 12 characters once dashes and spaces are taken out. */
    public static boolean plausible(String code) {
        return normCode(code).length() == 12;
    }

    /** The key and the certificate request to send. */
    public static final class Request {
        public final KeyPair keys;
        public final String csrPem;
        public final String keyPem;

        Request(KeyPair keys, String csrPem, String keyPem) {
            this.keys = keys;
            this.csrPem = csrPem;
            this.keyPem = keyPem;
        }
    }

    /** A new EC P-256 key and a certificate request for it (subject CN=RallyDash controller), signed with that key. */
    public static Request newRequest() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] name = seq(set(seq(cat(OID_CN, der(0x0C, "RallyDash controller".getBytes(StandardCharsets.UTF_8))))));
        byte[] info = seq(cat(der(0x02, new byte[]{0}), name, kp.getPublic().getEncoded(), new byte[]{(byte) 0xA0, 0}));
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(kp.getPrivate());
        s.update(info);
        byte[] sig = s.sign();
        byte[] csr = seq(cat(info, seq(OID_ECDSA_SHA256), der(0x03, cat(new byte[]{0}, sig))));
        return new Request(kp, pem("CERTIFICATE REQUEST", csr), pem("PRIVATE KEY", kp.getPrivate().getEncoded()));
    }

    /**
     * Sends the code and the request; returns the service's answer. Plain http only to this device (tests).
     * Throws IOException when the service can't be reached or doesn't answer sensibly.
     */
    public static Map<String, Object> send(String url, String code, Request r, String version) throws IOException {
        URL u = new URL(url);
        boolean local = u.getHost().equals("127.0.0.1") || u.getHost().equals("localhost");
        if (!u.getProtocol().equals("https") && !local) throw new IOException("the registration address must be https");
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", "application/json");
        byte[] body = Json.write(Json.obj("code", normCode(code), "csr", r.csrPem, "app", "RallyDash Controller", "version", version))
                .getBytes(StandardCharsets.UTF_8);
        try (OutputStream o = c.getOutputStream()) {
            o.write(body);
        }
        int rc = c.getResponseCode();
        InputStream in = rc < 400 ? c.getInputStream() : c.getErrorStream();
        String text = in == null ? "" : new String(Files.readAll(in), StandardCharsets.UTF_8);
        Map<String, Object> j;
        try {
            j = Json.parseObject(text);
        } catch (IllegalArgumentException e) {
            throw new IOException("the registration service answered " + rc + " without a usable reply");
        }
        if (rc >= 400 && !j.containsKey("ok")) j.put("ok", false);
        return j;
    }

    // ------------------------------------------------------------------ DER, just enough for a PKCS#10 request
    private static final byte[] OID_CN = {0x06, 0x03, 0x55, 0x04, 0x03};
    private static final byte[] OID_ECDSA_SHA256 = {0x06, 0x08, 0x2A, (byte) 0x86, 0x48, (byte) 0xCE, 0x3D, 0x04, 0x03, 0x02};

    static byte[] der(int tag, byte[] body) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int n = body.length;
        if (n < 0x80) {
            o.write(n);
        } else if (n < 0x100) {
            o.write(0x81);
            o.write(n);
        } else if (n < 0x10000) {
            o.write(0x82);
            o.write(n >> 8);
            o.write(n);
        } else {
            o.write(0x83);
            o.write(n >> 16);
            o.write(n >> 8);
            o.write(n);
        }
        o.write(body, 0, body.length);
        return o.toByteArray();
    }

    private static byte[] seq(byte[] b) { return der(0x30, b); }

    private static byte[] set(byte[] b) { return der(0x31, b); }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    static String pem(String kind, byte[] der) {
        String b = Base64.getEncoder().encodeToString(der);
        StringBuilder s = new StringBuilder("-----BEGIN " + kind + "-----\n");
        for (int i = 0; i < b.length(); i += 64) s.append(b, i, Math.min(b.length(), i + 64)).append('\n');
        return s.append("-----END ").append(kind).append("-----\n").toString();
    }
}
