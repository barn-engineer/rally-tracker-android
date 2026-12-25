package uk.co.rallytracker.dash.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * HTTPS for the pages on the car's Wi-Fi, with a certificate each controller (and camera) makes for itself: an EC
 * P-256 key and a self-signed certificate, kept in tls.p12. No internet or certificate authority needed.
 *
 * Browsers warn the first time (the certificate isn't from an authority they know), then the traffic is encrypted.
 * The RallyDash apps instead remember the key's fingerprint (its "pin") when they pair, and accept nothing else.
 *
 * The certificate is renewed by itself (two years, renewed 60 days before it runs out) with the same key, so the
 * pin, and every pairing, stays the same.
 */
public final class Tls {
    static final char[] PASS = "rallydash".toCharArray();     // the file is in the app's private storage
    static final long DAY = 86_400_000L;
    static final long VALID = 730 * DAY, RENEW = 60 * DAY;

    private final SSLContext ctx;
    private final X509Certificate cert;
    private final String pin;

    private Tls(PrivateKey key, X509Certificate cert) throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry("rallydash", key, PASS, new Certificate[]{cert});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, PASS);
        ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        this.cert = cert;
        this.pin = pinOf(cert);
    }

    /** This device's certificate: loaded, made the first time, or renewed (same key) when it is near its end. */
    public static Tls load(File file, String name) throws IOException {
        return load(file, name, System.currentTimeMillis());
    }

    /** As load, as if it were this time (for checking the renewal). */
    public static Tls load(File file, String name, long now) throws IOException {
        try {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            PrivateKey key = null;
            X509Certificate cert = null;
            if (file.isFile()) {
                try (InputStream in = new FileInputStream(file)) {
                    ks.load(in, PASS);
                    key = (PrivateKey) ks.getKey("rallydash", PASS);
                    cert = (X509Certificate) ks.getCertificate("rallydash");
                } catch (IOException | GeneralSecurityException e) {
                    Log.w("tls: " + file.getName() + " unreadable (" + e.getMessage() + "): making a new key");
                }
            }
            if (key == null || cert == null) {
                KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                g.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
                KeyPair kp = g.generateKeyPair();
                key = kp.getPrivate();
                cert = selfSign(kp.getPublic().getEncoded(), key, name, now);
                save(file, key, cert);
                Log.i("tls: new key and certificate, pin " + pinOf(cert));
            } else if (cert.getNotAfter().getTime() - now < RENEW) {
                cert = selfSign(cert.getPublicKey().getEncoded(), key, name, now);
                save(file, key, cert);
                Log.i("tls: certificate renewed (same key) until " + cert.getNotAfter());
            }
            return new Tls(key, cert);
        } catch (GeneralSecurityException e) {
            throw new IOException("tls: " + e.getMessage(), e);
        }
    }

    private static void save(File file, PrivateKey key, X509Certificate cert) throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry("rallydash", key, PASS, new Certificate[]{cert});
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            ks.store(out, PASS);
        }
        if (!tmp.renameTo(file)) {
            file.delete();
            if (!tmp.renameTo(file)) throw new IOException("cannot save " + file);
        }
    }

    public SSLContext context() { return ctx; }

    public X509Certificate certificate() { return cert; }

    /** The key's fingerprint, as the apps remember it: base64 of SHA-256 over the public key (as in HTTP pinning). */
    public String pin() { return pin; }

    public static String pinOf(Certificate c) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(c.getPublicKey().getEncoded());
            return Base64.getEncoder().encodeToString(h);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A short form to read out or compare by eye: the first 8 bytes as hex pairs. */
    public static String shortPin(String pin) {
        if (pin == null) return "";
        byte[] b = Base64.getDecoder().decode(pin);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8 && i < b.length; i++) sb.append(i == 0 ? "" : ":").append(String.format(Locale.ROOT, "%02X", b[i]));
        return sb.toString();
    }

    // ------------------------------------------------------------------ the apps' side: pinned connections
    /** What a pinned connection saw: the server's pin (filled in whichever way it went). */
    public static final class Seen {
        public volatile String pin;
    }

    /**
     * For the apps talking to a controller or camera: accepts only the key with this pin. With pin null (not paired
     * yet: trust on first use) any key is accepted, and the one seen is reported, to be remembered at pairing.
     */
    public static SSLSocketFactory pinned(String pin, Seen seen) {
        try {
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String auth) throws java.security.cert.CertificateException {
                    throw new java.security.cert.CertificateException("not for clients");
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String auth) throws java.security.cert.CertificateException {
                    if (chain == null || chain.length == 0) throw new java.security.cert.CertificateException("no certificate");
                    String p = pinOf(chain[0]);
                    if (seen != null) seen.pin = p;
                    if (pin != null && !pin.equals(p)) {
                        throw new java.security.cert.CertificateException("not the paired device's key (" + shortPin(p) + ", expected " + shortPin(pin) + ")");
                    }
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, new SecureRandom());
            return c.getSocketFactory();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The address in the URL needn't match the certificate: the pin is what is checked. */
    public static final HostnameVerifier ANY_HOST = (h, s) -> true;

    // ------------------------------------------------------------------ a self-signed certificate, by hand (DER)
    static X509Certificate selfSign(byte[] spki, PrivateKey key, String name, long now) throws GeneralSecurityException {
        byte[] ecdsaSha256 = seq(oid(1, 2, 840, 10045, 4, 3, 2));
        byte[] serial = new byte[16];
        new SecureRandom().nextBytes(serial);
        serial[0] &= 0x7f;
        byte[] dn = seq(set(seq(oid(2, 5, 4, 3), tlv(0x0c, ("RallyDash " + name).trim().getBytes(StandardCharsets.UTF_8)))));
        byte[] validity = seq(utc(now - DAY), utc(now + VALID));
        byte[] san = seq(oid(2, 5, 29, 17), tlv(0x04, seq(tlv(0x82, "rallydash.local".getBytes(StandardCharsets.US_ASCII)))));
        byte[] basic = seq(oid(2, 5, 29, 19), tlv(0x04, seq()));
        byte[] tbs = seq(tlv(0xa0, tlv(0x02, new byte[]{2})), tlv(0x02, new BigInteger(serial).toByteArray()), ecdsaSha256, dn, validity, dn,
                spki, tlv(0xa3, seq(san, basic)));
        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(key);
        sig.update(tbs);
        byte[] s = sig.sign();
        byte[] bits = new byte[s.length + 1];
        System.arraycopy(s, 0, bits, 1, s.length);
        byte[] der = seq(tbs, ecdsaSha256, tlv(0x03, bits));
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
    }

    static byte[] tlv(int tag, byte[] v) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int n = v.length;
        if (n < 128) o.write(n);
        else if (n < 256) { o.write(0x81); o.write(n); }
        else if (n < 65536) { o.write(0x82); o.write(n >> 8); o.write(n & 0xff); }
        else { o.write(0x83); o.write(n >> 16); o.write((n >> 8) & 0xff); o.write(n & 0xff); }
        o.write(v, 0, n);
        return o.toByteArray();
    }

    static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    static byte[] seq(byte[]... parts) { return tlv(0x30, cat(parts)); }

    static byte[] set(byte[]... parts) { return tlv(0x31, cat(parts)); }

    static byte[] oid(int... arcs) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(arcs[0] * 40 + arcs[1]);
        for (int i = 2; i < arcs.length; i++) {
            int a = arcs[i];
            byte[] t = new byte[5];
            int k = 0;
            do { t[k++] = (byte) (a & 0x7f); a >>>= 7; } while (a != 0);
            for (int j = k - 1; j >= 0; j--) o.write(t[j] | (j > 0 ? 0x80 : 0));
        }
        return tlv(0x06, o.toByteArray());
    }

    static byte[] utc(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(0x17, f.format(new Date(ms)).getBytes(StandardCharsets.US_ASCII));
    }
}
