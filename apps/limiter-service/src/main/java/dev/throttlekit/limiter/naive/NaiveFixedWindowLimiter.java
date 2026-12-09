package dev.throttlekit.limiter.naive;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * A fixed-window limiter that is <b>wrong on purpose</b> (Phase 1, docs/PRODUCT.md §20).
 *
 * <p>It does what most first attempts at a distributed limiter do:
 * <ol>
 *   <li>{@code GET} the counter for the current window,</li>
 *   <li>compare it with the limit in Java,</li>
 *   <li>{@code INCR} it (and {@code EXPIRE} it on first use).</li>
 * </ol>
 *
 * <p>Each step is atomic on its own, but the sequence is not. Between step 1 and step 3 another
 * request can read the same value, so two requests that both see {@code 99} both get admitted.
 * {@code NaiveLimiterRaceTest} proves this. Phase 2 replaces it with Lua scripts that run all
 * three steps inside Redis as one atomic operation.
 *
 * <p>Other flaws, also kept on purpose and fixed in Phase 2:
 * <ul>
 *   <li>The window comes from the <em>application's</em> clock, so nodes with skewed clocks disagree
 *       about which window they are in. The Lua scripts use Redis {@code TIME}.</li>
 *   <li>{@code INCR} and {@code EXPIRE} are two commands. A crash between them leaves a key with no TTL.</li>
 *   <li>It's a fixed window, so it also has the boundary-burst problem (docs/PRODUCT.md §9.3).</li>
 * </ul>
 *
 * <p>Not a Spring bean: it must never end up on a real request path.
 */
public class NaiveFixedWindowLimiter {

    static final String KEY_PREFIX = "naive:";

    private final StringRedisTemplate redis;
    private final int limit;
    private final Duration window;
    private final Clock clock;

    public NaiveFixedWindowLimiter(StringRedisTemplate redis, int limit, Duration window, Clock clock) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be > 0");
        }
        if (window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException("window must be > 0");
        }
        this.redis = Objects.requireNonNull(redis, "redis");
        this.limit = limit;
        this.window = window;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Check-then-act: {@code GET}, compare, {@code INCR}. Not atomic as a whole.
     *
     * @return {@code true} if the request was admitted
     */
    public boolean tryAcquire(String identity) {
        String key = keyFor(identity);

        // 1. Read
        String current = redis.opsForValue().get(key);
        long count = current == null ? 0 : Long.parseLong(current);

        onReadComplete(identity, count);

        // 2. Decide (in the application, on a value that may already be stale)
        if (count >= limit) {
            return false;
        }

        // 3. Write
        Long updated = redis.opsForValue().increment(key);
        if (updated != null && updated == 1L) {
            redis.expire(key, window.multipliedBy(2));
        }
        return true;
    }

    /** The Redis key for the identity's current window, e.g. {@code naive:{key_8f2a}:29415540}. */
    public String keyFor(String identity) {
        long windowIndex = clock.millis() / window.toMillis();
        return KEY_PREFIX + "{" + identity + "}:" + windowIndex;
    }

    public int limit() {
        return limit;
    }

    /**
     * Called after the read and before the write. A no-op in normal use. Tests override it to
     * pause here and force the exact interleaving that breaks this limiter.
     */
    protected void onReadComplete(String identity, long observedCount) {
        // no-op
    }
}
