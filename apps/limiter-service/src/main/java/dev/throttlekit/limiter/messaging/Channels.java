package dev.throttlekit.limiter.messaging;

/** Redis pub/sub channel names (docs/PRODUCT.md §10.3). */
public final class Channels {

    /** {@code {"ruleId":"payments-strict","version":8,"deleted":false}} */
    public static final String RULES_UPDATED = "rules.updated";

    /** {@code {"keyHash":"<sha-256 hex>"}} */
    public static final String KEYS_REVOKED = "keys.revoked";

    private Channels() {}
}
