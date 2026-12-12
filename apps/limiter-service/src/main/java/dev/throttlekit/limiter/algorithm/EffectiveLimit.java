package dev.throttlekit.limiter.algorithm;

/**
 * A rule's numbers after override resolution (identity > tier > default).
 * Algorithm-specific parameters are derived from these; see docs/PRODUCT.md §9.1.
 *
 * <p>{@code keyScope} is the namespace of this rule's counters in Redis ({@code rl:{<keyScope>:<identity>}:<algo>}).
 * In production it is the rule's immutable UUID, not its name: a rule that is deleted and created again with
 * the same name gets a new UUID, so it starts with fresh counters instead of inheriting throttled identities
 * from the old one (issue 005).
 */
public record EffectiveLimit(
        String ruleId,
        String keyScope,
        long ruleVersion,
        Algorithm algorithm,
        int limitCount,
        int windowSeconds,
        Integer burst) {

    /** For tests and the simulator, which have no rule UUID: the counters live under the rule's name. */
    public EffectiveLimit(String ruleId, long ruleVersion, Algorithm algorithm, int limitCount, int windowSeconds,
            Integer burst) {
        this(ruleId, ruleId, ruleVersion, algorithm, limitCount, windowSeconds, burst);
    }

    /** Capacity for token/leaky bucket: burst if set, otherwise the limit. */
    public int capacity() {
        return burst != null ? burst : limitCount;
    }

    /** Refill (token bucket) or leak (leaky bucket) rate in units per second. */
    public double ratePerSecond() {
        return (double) limitCount / windowSeconds;
    }

    /**
     * The largest {@code cost} that can ever be admitted: the limit for the window algorithms, the capacity
     * for the buckets. A bigger request is blocked forever, so it is rejected up front (issue 003).
     */
    public int maxCost() {
        return switch (algorithm) {
            case TOKEN_BUCKET, LEAKY_BUCKET -> capacity();
            case FIXED_WINDOW, SLIDING_WINDOW -> limitCount;
        };
    }

    public long windowMillis() {
        return windowSeconds * 1000L;
    }
}
