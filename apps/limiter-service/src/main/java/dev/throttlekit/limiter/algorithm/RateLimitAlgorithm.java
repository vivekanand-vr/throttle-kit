package dev.throttlekit.limiter.algorithm;

/**
 * One implementation per {@link Algorithm}. Each runs its Lua script atomically in Redis.
 * Implemented in Phase 2 (docs/PRODUCT.md §20).
 */
public interface RateLimitAlgorithm {

    Algorithm type();

    Decision check(EffectiveLimit limit, String identity, int cost);
}
