package dev.throttlekit.limiter.algorithm;

import java.util.regex.Pattern;

/**
 * Builds data-plane Redis keys: {@code rl:{<rule>:<identity>}:<algo>} (docs/PRODUCT.md §10.3), where
 * {@code <rule>} is the rule's immutable UUID (issue 005).
 *
 * <p>The part in braces is a Redis Cluster hash tag, so every key for one (rule, identity) lands on
 * the same shard. The algorithm suffix stops a rule that changes algorithm from reading old state in
 * the wrong shape. Inputs are validated here so a crafted identity can't inject {@code {}} into the
 * hash tag or blow up key sizes.
 */
public final class RedisKeys {

    /** 1–128 chars. Matches the identity pattern in packages/contracts/openapi.yaml. */
    public static final Pattern IDENTITY = Pattern.compile("[A-Za-z0-9._:@/-]{1,128}");

    /** Lowercase slug, max 120 chars. Matches the rule name pattern in openapi.yaml. */
    public static final Pattern RULE_ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,119}");

    private RedisKeys() {}

    public static String rateLimitKey(String ruleId, String identity, Algorithm algorithm) {
        if (ruleId == null || !RULE_ID.matcher(ruleId).matches()) {
            throw new IllegalArgumentException("invalid rule key scope: " + ruleId);
        }
        if (identity == null || !IDENTITY.matcher(identity).matches()) {
            throw new IllegalArgumentException("invalid identity");
        }
        return "rl:{" + ruleId + ":" + identity + "}:" + algorithm.keySuffix();
    }
}
