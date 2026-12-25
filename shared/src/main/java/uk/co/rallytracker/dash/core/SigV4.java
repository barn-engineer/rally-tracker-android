package uk.co.rallytracker.dash.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** AWS Signature Version 4 for one S3 request (no query string), as the AWS SDKs sign it. */
public final class SigV4 {
    private SigV4() {
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }

    public static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] hmac(byte[] key, String msg) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            return m.doFinal(msg.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** S3's path encoding: everything but A-Z a-z 0-9 - _ . ~ and / is %XX. */
    public static String encodePath(String p) {
        StringBuilder sb = new StringBuilder();
        for (byte b : p.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_'
                    || c == '.' || c == '~' || c == '/') sb.append((char) c);
            else sb.append(String.format("%%%02X", c));
        }
        return sb.toString();
    }

    public static String amzDate(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    /**
     * Adds x-amz-date, x-amz-content-sha256, x-amz-security-token (when given) and Authorization to headers, which
     * must already hold host and any other headers to sign. path is already encoded.
     */
    public static void sign(String method, String path, Map<String, String> headers, byte[] body, String region,
                            String service, String accessKey, String secretKey, String token, long nowMs) {
        sign(method, path, "", headers, body, region, service, accessKey, secretKey, token, nowMs);
    }

    /** With a query string, already canonical: parameters sorted by name, names and values encoded, "a=1&b=2". */
    public static void sign(String method, String path, String query, Map<String, String> headers, byte[] body, String region,
                            String service, String accessKey, String secretKey, String token, long nowMs) {
        String date = amzDate(nowMs);
        String payloadHash = hex(sha256(body));
        headers.put("x-amz-date", date);
        headers.put("x-amz-content-sha256", payloadHash);
        if (token != null && !token.isEmpty()) headers.put("x-amz-security-token", token);
        TreeMap<String, String> canon = new TreeMap<>();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            canon.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue().trim().replaceAll(" +", " "));
        }
        StringBuilder ch = new StringBuilder(), sh = new StringBuilder();
        for (Map.Entry<String, String> e : canon.entrySet()) {
            ch.append(e.getKey()).append(':').append(e.getValue()).append('\n');
            if (sh.length() > 0) sh.append(';');
            sh.append(e.getKey());
        }
        String request = method + "\n" + path + "\n" + query + "\n" + ch + "\n" + sh + "\n" + payloadHash;
        String scope = date.substring(0, 8) + "/" + region + "/" + service + "/aws4_request";
        String toSign = "AWS4-HMAC-SHA256\n" + date + "\n" + scope + "\n" + hex(sha256(request.getBytes(StandardCharsets.UTF_8)));
        byte[] k = hmac(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), date.substring(0, 8));
        k = hmac(k, region);
        k = hmac(k, service);
        k = hmac(k, "aws4_request");
        String sig = hex(hmac(k, toSign));
        headers.put("Authorization", "AWS4-HMAC-SHA256 Credential=" + accessKey + "/" + scope + ", SignedHeaders=" + sh
                + ", Signature=" + sig);
    }
}
