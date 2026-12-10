package dev.throttlekit.spring;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** Same rule as the Node SDK's {@code normalizeIdentity} (docs/PRODUCT.md §10.3). */
public final class Identities {

    public static final String UNKNOWN = "unknown";
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._:@/-]{1,128}");

    private Identities() {}

    /**
     * The identity unchanged if ThrottleKit accepts it, otherwise {@code h:} + its SHA-256, so any header
     * value or id maps to a valid, stable bucket. Null or empty becomes {@value #UNKNOWN}.
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return UNKNOWN;
        }
        if (VALID.matcher(raw).matches()) {
            return raw;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return "h:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
