package uk.co.rallytracker.dash.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/**
 * The AWS IoT certificates: imported from the ESP32's Secrets.h (as pitrack --import-secrets), kept as three PEM
 * files in the app's private storage, checked, and turned into a TLS socket factory.
 */
public final class Certs {
    private Certs() {}

    public static final String CA = "AmazonRootCA1.pem", CERT = "device.pem.crt", KEY = "private.pem.key";

    // ------------------------------------------------------------------ reading Secrets.h
    /** Removes // and /* *\/ comments, leaving string literals (normal and R"(...)" raw) untouched. */
    public static String stripCComments(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int i = 0, n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (text.startsWith("//", i)) {
                int j = text.indexOf('\n', i);
                i = j < 0 ? n : j;
            } else if (text.startsWith("/*", i)) {
                int j = text.indexOf("*/", i + 2);
                i = j < 0 ? n : j + 2;
                out.append(' ');
            } else if (text.startsWith("R\"", i) && (i == 0 || !(Character.isLetterOrDigit(text.charAt(i - 1)) || text.charAt(i - 1) == '_'))) {
                int k = text.indexOf('(', i);
                String delim = k >= 0 ? text.substring(i + 2, k) : "";
                int end = k >= 0 ? text.indexOf(")" + delim + "\"", k) : -1;
                int j = end < 0 ? n : end + delim.length() + 2;
                out.append(text, i, j);
                i = j;
            } else if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < n && text.charAt(j) != c && text.charAt(j) != '\n') j += text.charAt(j) == '\\' ? 2 : 1;
                int e = Math.min(n, j + 1);
                out.append(text, i, e);
                i = e;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static final Pattern ASSIGN = Pattern.compile(
            "#define\\s+(\\w+)\\s|\\b(\\w+)\\s*(?:\\[[^\\]]*\\])?\\s*(?:PROGMEM\\s*)?=");
    private static final Pattern ASSIGN_STR = Pattern.compile(
            "#define\\s+(\\w+)\\s+(?=[R\"])|\\b(\\w+)\\s*(?:\\[[^\\]]*\\])?\\s*(?:PROGMEM\\s*)?=\\s*(?=[R\"])");
    private static final Pattern PEM = Pattern.compile("-----BEGIN ([A-Z0-9 ]+)-----(.*?)-----END \\1-----", Pattern.DOTALL);
    private static final Pattern HOST = Pattern.compile("[\\w.-]+\\.iot\\.[\\w-]+\\.amazonaws\\.com(\\.cn)?");

    /** The string values in a C header: NAME = "..." "..."; NAME[] PROGMEM = R"EOF(...)EOF"; #define NAME "...". */
    public static Map<String, String> cStrings(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        text = stripCComments(text.replace("\ufeff", ""));
        Matcher m = ASSIGN_STR.matcher(text);
        while (m.find()) {
            String name = m.group(1) != null ? m.group(1) : m.group(2);
            String v = readLiterals(text, m.end());
            if (v != null) out.put(name, v);
        }
        return out;
    }

    private static String readLiterals(String text, int i) {
        StringBuilder parts = new StringBuilder();
        boolean any = false;
        int n = text.length();
        while (i < n) {
            while (i < n && (" \t\r\n".indexOf(text.charAt(i)) >= 0
                    || (text.charAt(i) == '\\' && i + 1 < n && "\r\n".indexOf(text.charAt(i + 1)) >= 0))) i++;
            if (text.startsWith("R\"", i)) {
                int k = text.indexOf('(', i);
                if (k < 0) return null;
                String delim = text.substring(i + 2, k);
                int end = text.indexOf(")" + delim + "\"", k);
                if (end < 0) return null;
                parts.append(text, k + 1, end);
                any = true;
                i = end + delim.length() + 2;
            } else if (i < n && text.charAt(i) == '"') {
                int j = i + 1;
                while (j < n && text.charAt(j) != '"') {
                    if (text.charAt(j) == '\\' && j + 1 < n) {
                        char e = text.charAt(j + 1);
                        switch (e) {
                            case 'n': parts.append('\n'); break;
                            case 't': parts.append('\t'); break;
                            case 'r': parts.append('\r'); break;
                            case '0': break;
                            default: parts.append(e);
                        }
                        j += 2;
                    } else {
                        parts.append(text.charAt(j));
                        j++;
                    }
                }
                any = true;
                i = j + 1;
            } else {
                break;
            }
        }
        return any ? parts.toString() : null;
    }

    /** [variable name, kind, clean PEM] for every BEGIN...END block in a C header, whatever the C around it. */
    public static List<String[]> pemBlocks(String text) {
        text = stripCComments(text.replace("\ufeff", ""));
        List<int[]> pos = new ArrayList<>();
        List<String> names = new ArrayList<>();
        Matcher a = ASSIGN.matcher(text);
        while (a.find()) {
            pos.add(new int[]{a.start()});
            names.add(a.group(1) != null ? a.group(1) : a.group(2));
        }
        List<String[]> out = new ArrayList<>();
        Matcher m = PEM.matcher(text);
        while (m.find()) {
            String b64 = m.group(2).replaceAll("\\\\[nrt]", "").replaceAll("[^A-Za-z0-9+/=]", "");
            String name = "?";
            for (int k = pos.size() - 1; k >= 0; k--) {
                if (pos.get(k)[0] < m.start()) { name = names.get(k); break; }
            }
            StringBuilder pem = new StringBuilder("-----BEGIN " + m.group(1) + "-----\n");
            for (int k = 0; k < b64.length(); k += 64) pem.append(b64, k, Math.min(b64.length(), k + 64)).append('\n');
            pem.append("-----END ").append(m.group(1)).append("-----\n");
            out.add(new String[]{name, m.group(1), pem.toString()});
        }
        return out;
    }

    /** Finds the CA, device certificate, private key, AWS IoT host and thing name in the ESP32's Secrets.h. */
    public static Map<String, String> parseSecrets(String text) {
        Map<String, String> found = new LinkedHashMap<>();
        List<String[]> certs = new ArrayList<>();
        for (String[] b : pemBlocks(text)) {
            if (b[1].contains("PRIVATE KEY")) {
                found.put("key", b[2]);
                found.put("key_name", b[0]);
            } else if (b[1].equals("CERTIFICATE")) {
                certs.add(b);
            }
        }
        for (Map.Entry<String, String> e : cStrings(text).entrySet()) {
            String v = e.getValue().trim();
            if (v.contains("-----BEGIN")) continue;
            String up = e.getKey().toUpperCase(java.util.Locale.ROOT);
            // RallyDash's own lines from aws/new-vehicle.ps1: what the car needs for log upload and backups
            if (up.equals("RALLYDASH_S3_BUCKET") || up.equals("S3_BUCKET")) { found.put("s3_bucket", v); continue; }
            if (up.equals("RALLYDASH_CRED_HOST") || up.equals("AWS_IOT_CREDENTIALS_ENDPOINT") || up.equals("CRED_HOST")) { found.put("cred_host", v); continue; }
            if (up.equals("RALLYDASH_ROLE_ALIAS") || up.equals("ROLE_ALIAS")) { found.put("role_alias", v); continue; }
            if (up.equals("RALLYDASH_REGION") || up.equals("AWS_REGION")) { found.put("region", v); continue; }
            if (HOST.matcher(v).matches()) {
                found.put("host", v);
            } else if (up.equals("THINGNAME") || up.equals("THING_NAME") || up.equals("AWS_IOT_THING_NAME") || up.equals("DEVICE_NAME")) {
                found.put("thing", v);
            } else if (up.equals("CLIENT_ID") || up.equals("MQTT_CLIENT_ID") || up.equals("AWS_IOT_CLIENT_ID")) {
                found.put("client_id", v);
            } else if (up.contains("TOPIC") && !up.contains("SUB") && v.matches("[A-Za-z0-9_/.+-]{1,200}")) {
                found.put("topic", v);
            } else if (up.equals("VEHICLE_NAME")) {
                found.put("vehicle_name", v);
            }
        }
        for (String[] c : certs) {
            Boolean ss = selfSigned(c[2]);
            boolean isCa = ss != null ? ss : c[0].matches("(?i).*((^|_)ca(_|cert|$)|root).*");
            found.put(isCa ? "ca" : "cert", c[2]);
            found.put(isCa ? "ca_name" : "cert_name", c[0]);
        }
        return found;
    }

    static Boolean selfSigned(String pem) {
        try {
            X509Certificate c = cert(pem);
            return c.getSubjectX500Principal().equals(c.getIssuerX500Principal());
        } catch (GeneralSecurityException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ PEM to keys
    public static X509Certificate cert(String pem) throws GeneralSecurityException {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(pem.trim().getBytes(StandardCharsets.US_ASCII)));
    }

    static byte[] pemBody(String pem, String[] kindOut) throws GeneralSecurityException {
        Matcher m = PEM.matcher(pem);
        if (!m.find()) throw new GeneralSecurityException("no -----BEGIN ... ----- block");
        kindOut[0] = m.group(1);
        try {
            return Base64.getDecoder().decode(m.group(2).replaceAll("[^A-Za-z0-9+/=]", ""));
        } catch (IllegalArgumentException e) {
            throw new GeneralSecurityException("the base64 inside is damaged");
        }
    }

    /** A private key from PEM: PKCS#8 ("PRIVATE KEY"), PKCS#1 ("RSA PRIVATE KEY", what AWS gives) or SEC1 ("EC PRIVATE KEY"). */
    public static PrivateKey key(String pem) throws GeneralSecurityException {
        String[] kind = new String[1];
        byte[] der = pemBody(pem, kind);
        if (kind[0].equals("RSA PRIVATE KEY")) {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs1to8(der)));
        }
        if (kind[0].equals("EC PRIVATE KEY")) {
            return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(sec1to8(der)));
        }
        if (kind[0].equals("PRIVATE KEY")) {
            for (String alg : new String[]{"RSA", "EC"}) {
                try { return KeyFactory.getInstance(alg).generatePrivate(new PKCS8EncodedKeySpec(der)); }
                catch (GeneralSecurityException ignored) {}
            }
            throw new GeneralSecurityException("not an RSA or EC key");
        }
        if (kind[0].contains("ENCRYPTED")) throw new GeneralSecurityException("the key is password-protected");
        throw new GeneralSecurityException("not a private key (" + kind[0] + ")");
    }

    // ASN.1 DER, just enough to wrap the two key formats into PKCS#8
    private static byte[] der(int tag, byte[] body) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int n = body.length;
        if (n < 128) o.write(n);
        else if (n < 256) { o.write(0x81); o.write(n); }
        else if (n < 65536) { o.write(0x82); o.write(n >> 8); o.write(n & 0xFF); }
        else { o.write(0x83); o.write(n >> 16); o.write((n >> 8) & 0xFF); o.write(n & 0xFF); }
        o.write(body, 0, n);
        return o.toByteArray();
    }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    private static final byte[] RSA_OID = {0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x01};
    private static final byte[] EC_OID = {0x06, 0x07, 0x2A, (byte) 0x86, 0x48, (byte) 0xCE, 0x3D, 0x02, 0x01};

    static byte[] pkcs1to8(byte[] pkcs1) {
        byte[] alg = der(0x30, cat(RSA_OID, new byte[]{0x05, 0x00}));
        return der(0x30, cat(new byte[]{0x02, 0x01, 0x00}, alg, der(0x04, pkcs1)));
    }

    /** SEC1 ECPrivateKey: SEQUENCE { version, privateKey OCTET STRING, [0] parameters (the curve OID), [1] publicKey }. */
    static byte[] sec1to8(byte[] sec1) throws GeneralSecurityException {
        byte[] curve = null;
        int[] p = {0};
        int[] hdr = readHeader(sec1, p);                        // the outer SEQUENCE
        if (hdr[0] != 0x30) throw new GeneralSecurityException("the EC key is damaged");
        int end = p[0] + hdr[1];
        while (p[0] < end) {
            int start = p[0];
            int[] h = readHeader(sec1, p);
            if (h[0] == 0xA0) {                                   // [0] the curve
                curve = new byte[h[1]];
                System.arraycopy(sec1, p[0], curve, 0, h[1]);
            }
            p[0] += h[1];
            if (p[0] <= start) break;
        }
        if (curve == null) throw new GeneralSecurityException("the EC key does not name its curve");
        byte[] alg = der(0x30, cat(EC_OID, curve));
        return der(0x30, cat(new byte[]{0x02, 0x01, 0x00}, alg, der(0x04, sec1)));
    }

    private static int[] readHeader(byte[] b, int[] p) throws GeneralSecurityException {
        if (p[0] + 2 > b.length) throw new GeneralSecurityException("the key is damaged");
        int tag = b[p[0]++] & 0xFF;
        int len = b[p[0]++] & 0xFF;
        if (len >= 0x80) {
            int k = len & 0x7F;
            len = 0;
            for (int i = 0; i < k; i++) len = (len << 8) | (b[p[0]++] & 0xFF);
        }
        return new int[]{tag, len};
    }

    // ------------------------------------------------------------------ files, checks and the TLS factory
    public static boolean present(File dir) {
        return new File(dir, CA).isFile() && new File(dir, CERT).isFile() && new File(dir, KEY).isFile();
    }

    public static void write(File dir, String ca, String cert, String key) throws IOException {
        Files.writeAtomic(new File(dir, CA), ca);
        Files.writeAtomic(new File(dir, CERT), cert);
        Files.writeAtomic(new File(dir, KEY), key);
    }

    /** [level, text] lines: ok, warn or fail, describing the three files without showing them. */
    public static List<String[]> check(File dir) {
        List<String[]> out = new ArrayList<>();
        X509Certificate ca = null, dev = null;
        PrivateKey key = null;
        try {
            ca = cert(Files.read(new File(dir, CA)));
            out.add(new String[]{"ok", "CA: " + ca.getSubjectX500Principal().getName()});
        } catch (IOException | GeneralSecurityException e) {
            out.add(new String[]{"fail", "CA certificate does not load: " + e.getMessage()});
        }
        try {
            dev = cert(Files.read(new File(dir, CERT)));
            out.add(new String[]{"ok", "Device certificate valid until " + dev.getNotAfter()});
            if (dev.getNotAfter().getTime() < System.currentTimeMillis()) {
                out.add(new String[]{"fail", "The device certificate has expired"});
            }
        } catch (IOException | GeneralSecurityException e) {
            out.add(new String[]{"fail", "Device certificate does not load: " + e.getMessage()});
        }
        try {
            key = key(Files.read(new File(dir, KEY)));
            out.add(new String[]{"ok", "Private key loads (" + key.getAlgorithm() + ")"});
        } catch (IOException | GeneralSecurityException e) {
            out.add(new String[]{"fail", "Private key does not load: " + e.getMessage()});
        }
        if (dev != null && key != null) {
            try {
                String alg = key.getAlgorithm().equals("EC") ? "SHA256withECDSA" : "SHA256withRSA";
                Signature s = Signature.getInstance(alg);
                s.initSign(key);
                s.update(new byte[]{1, 2, 3});
                byte[] sig = s.sign();
                Signature v = Signature.getInstance(alg);
                v.initVerify(dev.getPublicKey());
                v.update(new byte[]{1, 2, 3});
                out.add(v.verify(sig) ? new String[]{"ok", "The key belongs to the certificate"}
                        : new String[]{"fail", "The private key does not belong to the device certificate"});
            } catch (GeneralSecurityException e) {
                out.add(new String[]{"fail", "The private key does not belong to the device certificate (" + e.getMessage() + ")"});
            }
        }
        return out;
    }

    public static SSLSocketFactory socketFactory(File dir) throws IOException, GeneralSecurityException {
        X509Certificate ca = cert(Files.read(new File(dir, CA)));
        X509Certificate dev = cert(Files.read(new File(dir, CERT)));
        PrivateKey key = key(Files.read(new File(dir, KEY)));
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        char[] pw = "rallydash".toCharArray();
        ks.setKeyEntry("device", key, pw, new java.security.cert.Certificate[]{dev});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, pw);
        KeyStore ts = KeyStore.getInstance(KeyStore.getDefaultType());
        ts.load(null, null);
        ts.setCertificateEntry("ca", ca);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ts);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(alwaysPresent(kmf), tmf.getTrustManagers(), null);
        return ctx.getSocketFactory();
    }

    /**
     * For HTTPS with the device certificate (the AWS IoT credentials provider): the device's key, and trust in the
     * system's certificate authorities or in the CA from Secrets.h.
     */
    public static SSLSocketFactory clientFactory(File dir) throws IOException, GeneralSecurityException {
        X509Certificate ca = cert(Files.read(new File(dir, CA)));
        X509Certificate dev = cert(Files.read(new File(dir, CERT)));
        PrivateKey key = key(Files.read(new File(dir, KEY)));
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        char[] pw = "rallydash".toCharArray();
        ks.setKeyEntry("device", key, pw, new java.security.cert.Certificate[]{dev});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, pw);
        TrustManagerFactory sys = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        sys.init((KeyStore) null);
        KeyStore ts = KeyStore.getInstance(KeyStore.getDefaultType());
        ts.load(null, null);
        ts.setCertificateEntry("ca", ca);
        TrustManagerFactory own = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        own.init(ts);
        final javax.net.ssl.X509TrustManager a = first(sys), b = first(own);
        javax.net.ssl.X509TrustManager both = new javax.net.ssl.X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String auth) throws java.security.cert.CertificateException {
                a.checkClientTrusted(chain, auth);
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String auth) throws java.security.cert.CertificateException {
                try {
                    a.checkServerTrusted(chain, auth);
                } catch (java.security.cert.CertificateException e) {
                    b.checkServerTrusted(chain, auth);
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return a.getAcceptedIssuers();
            }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(alwaysPresent(kmf), new javax.net.ssl.TrustManager[]{both}, null);
        return ctx.getSocketFactory();
    }

    private static javax.net.ssl.X509TrustManager first(TrustManagerFactory f) {
        for (javax.net.ssl.TrustManager t : f.getTrustManagers()) {
            if (t instanceof javax.net.ssl.X509TrustManager) return (javax.net.ssl.X509TrustManager) t;
        }
        throw new IllegalStateException("no X509 trust manager");
    }

    /**
     * Always offers the device certificate when a server asks for one. Java normally offers a certificate only if
     * its issuer is in the server's list of accepted authorities; the AWS IoT credentials endpoint lists others,
     * so without this the certificate is never sent and the answer is 403.
     */
    static javax.net.ssl.KeyManager[] alwaysPresent(KeyManagerFactory kmf) {
        javax.net.ssl.X509KeyManager k = null;
        for (javax.net.ssl.KeyManager m : kmf.getKeyManagers()) {
            if (m instanceof javax.net.ssl.X509KeyManager) k = (javax.net.ssl.X509KeyManager) m;
        }
        final javax.net.ssl.X509KeyManager d = k;
        return new javax.net.ssl.KeyManager[]{new javax.net.ssl.X509ExtendedKeyManager() {
            @Override public String[] getClientAliases(String type, java.security.Principal[] issuers) { return new String[]{"device"}; }
            @Override public String chooseClientAlias(String[] types, java.security.Principal[] issuers, java.net.Socket s) { return "device"; }
            @Override public String chooseEngineClientAlias(String[] types, java.security.Principal[] issuers, javax.net.ssl.SSLEngine e) { return "device"; }
            @Override public String[] getServerAliases(String type, java.security.Principal[] issuers) { return null; }
            @Override public String chooseServerAlias(String type, java.security.Principal[] issuers, java.net.Socket s) { return null; }
            @Override public X509Certificate[] getCertificateChain(String alias) { return d.getCertificateChain(alias); }
            @Override public PrivateKey getPrivateKey(String alias) { return d.getPrivateKey(alias); }
        }};
    }
}
