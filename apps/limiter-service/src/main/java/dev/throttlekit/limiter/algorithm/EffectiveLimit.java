package dev.throttlekit.limiter.algorithm;

/**
 * A rule's numbers after override resolution (identity > tier > default).
 * Algorithm-specific parameters are derived from these; see docs/PRODUCT.md §9.1.
 */
public record EffectiveLimit(
        String ruleId,
        long ruleVersion,
        Algorithm algorithm,
        int limitCount,
        int windowSeconds,
        Integer burst) {

    /** Capacity for token/leaky bucket: burst if set, otherwise the limit. */
    public int capacity() {
        return burst != null ? burst : limitCount;
    }

    /** Refill (token bucket) or leak (leaky bucket) rate in units per second. */
    public double ratePerSecond() {
        return (double) limitCount / windowSeconds;
    }

    public long windowMillis() {
        return windowSeconds * 1000L;
    }
}
