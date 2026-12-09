package dev.throttlekit.limiter.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Generates and hashes service keys: {@code tk_live_} + 43 base62 characters (~256 bits of randomness).
 *
 * <p>Keys are stored as SHA-256. A slow hash like bcrypt protects low-entropy passwords; for a random
 * 256-bit key it adds ~50 ms per check and no security (docs/PRODUCT.md §15).
 */
public final class ServiceKeys {

    public static final String PREFIX = "tk_live_";
    /** Characters kept in clear for display, e.g. {@code tk_live_9f2c}. */
    public static final int DISPLAY_PREFIX_LENGTH = 12;

    private static final char[] BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final int RANDOM_CHARS = 43;
    private static final SecureRandom RANDOM = new SecureRandom();

    private ServiceKeys() {}

    public static String generate() {
        StringBuilder key = new StringBuilder(PREFIX.length() + RANDOM_CHARS).append(PREFIX);
        for (int i = 0; i < RANDOM_CHARS; i++) {
            key.append(BASE62[RANDOM.nextInt(BASE62.length)]);
        }
        return key.toString();
    }

    public static String hash(String rawKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(rawKey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public static String displayPrefix(String rawKey) {
        return rawKey.substring(0, Math.min(DISPLAY_PREFIX_LENGTH, rawKey.length()));
    }
}
