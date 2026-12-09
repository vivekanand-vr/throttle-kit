package dev.throttlekit.limiter.algorithm;

/**
 * One implementation per {@link Algorithm}. Each runs its Lua script atomically in Redis.
 * See docs/PRODUCT.md §9.
 */
public interface RateLimitAlgorithm {

    Algorithm type();

    /** Production path: the script reads the time from Redis {@code TIME}, so every node shares one clock. */
    Decision check(EffectiveLimit limit, String identity, int cost);

    /**
     * Same decision at an explicit time. For the simulator and for tests only: production callers must
     * use {@link #check}, otherwise app-server clock skew comes back.
     *
     * @param nowMillis epoch milliseconds, must be &gt; 0
     */
    Decision checkAt(EffectiveLimit limit, String identity, int cost, long nowMillis);
}
