package dev.throttlekit.limiter.events;

/**
 * One decision, as written to the {@code decisions} Redis Stream (docs/PRODUCT.md §10.3) and read by the
 * aggregator. Field names on the stream are short to keep each entry small.
 */
public record DecisionEvent(
        String rule,
        String identity,
        boolean allowed,
        long remaining,
        int cost,
        long latencyMicros,
        boolean degraded,
        long timestampMillis) {}
