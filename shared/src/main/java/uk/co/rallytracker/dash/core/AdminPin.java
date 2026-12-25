package uk.co.rallytracker.dash.core;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * The controller's admin PIN (6 to 12 digits) and its recovery code, kept only as salted PBKDF2 hashes:
 * "pbkdf2:<rounds>:<salt>:<hash>". A PIN kept as plain text by an older version still works, and is hashed when saved.
 *
 * The recovery code (XXXX-XXXX-XXXX, letters and digits that can't be mistaken for each other) is shown once, when
 * the PIN is set on the controller's screen, to be written down: it sets a new PIN if this one is forgotten.
 */
public final class AdminPin {
    static final int ROUNDS = 20000;
    static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RND = new SecureRandom();

    private AdminPin() {}

    /** 6 to 12 digits. */
    public static boolean valid(String pin) {
        return pin != null && pin.matches("\\d{6,12}");
    }

    public static boolean isHash(String s) {
        return s != null && s.startsWith("pbkdf2:");
    }

    public static String hash(String secret) {
        byte[] salt = new byte[16];
        RND.nextBytes(salt);
        return "pbkdf2:" + ROUNDS + ":" + Base64.getEncoder().encodeToString(salt) + ":"
                + Base64.getEncoder().encodeToString(derive(secret, salt, ROUNDS));
    }

    /** Does given match what is kept (a hash, or an older version's plain PIN)? */
    public static boolean verify(String stored, String given) {
        if (stored == null || stored.isEmpty() || given == null || given.isEmpty()) return false;
        if (!isHash(stored)) {
            return MessageDigest.isEqual(stored.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
        }
        String[] p = stored.split(":");
        if (p.length != 4) return false;
        try {
            byte[] salt = Base64.getDecoder().decode(p[2]);
            byte[] want = Base64.getDecoder().decode(p[3]);
            return MessageDigest.isEqual(want, derive(given, salt, Integer.parseInt(p[1])));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] derive(String secret, byte[] salt, int rounds) {
        try {
            PBEKeySpec spec = new PBEKeySpec(secret.toCharArray(), salt, rounds, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A new recovery code, XXXX-XXXX-XXXX. */
    public static String newRecovery() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            if (i > 0 && i % 4 == 0) sb.append('-');
            sb.append(ALPHABET.charAt(RND.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    /** As typed (any case, with or without dashes or spaces): the form that is hashed. */
    public static String normRecovery(String s) {
        return s == null ? "" : s.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }
}
