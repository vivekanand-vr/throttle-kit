package dev.throttlekit.limiter.resilience;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import dev.throttlekit.limiter.algorithm.Decision;
import dev.throttlekit.limiter.algorithm.EffectiveLimit;
import dev.throttlekit.limiter.config.ThrottleKitProperties;

/**
 * In-memory token bucket used by FAIL_OPEN rules while Redis is unavailable (docs/PRODUCT.md §14.1).
 *
 * <p>Each node allows {@code limit ÷ node-count} (capacity and refill rate), so a fleet of N nodes still
 * roughly respects the limit. Fail-open therefore means "limited less precisely", not "not limited at all".
 * Every algorithm falls back to a token bucket: it's the simplest one that bounds both bursts and rate.
 *
 * <p>Time comes from a monotonic clock ({@link System#nanoTime()}), so wall-clock jumps can't refill a bucket.
 */
@Component
public class LocalFallbackLimiter {

    private static final int MAX_BUCKETS = 100_000;
    private static final Duration IDLE_EXPIRY = Duration.ofMinutes(10);

    private final int nodeCount;
    private final LongSupplier nanoTime;
    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
            .maximumSize(MAX_BUCKETS)
            .expireAfterAccess(IDLE_EXPIRY)
            .build();

    @Autowired
    public LocalFallbackLimiter(ThrottleKitProperties properties) {
        this(properties.fallback().nodeCount(), System::nanoTime);
    }

    LocalFallbackLimiter(int nodeCount, LongSupplier nanoTime) {
        if (nodeCount < 1) {
            throw new IllegalArgumentException("throttlekit.fallback.node-count must be >= 1");
        }
        this.nodeCount = nodeCount;
        this.nanoTime = nanoTime;
    }

    public Decision check(EffectiveLimit limit, String identity, int cost) {
        double capacity = Math.max(1, Math.floor(limit.capacity() / (double) nodeCount));
        double ratePerSecond = limit.ratePerSecond() / nodeCount;
        long now = nanoTime.getAsLong();
        Bucket bucket = buckets.get(limit.ruleId() + '\u0000' + identity, k -> new Bucket(capacity, now));

        boolean allowed;
        double tokens;
        long retryAfterMs = 0;
        synchronized (bucket) { // short, no I/O: fine on virtual threads
            bucket.refill(capacity, ratePerSecond, now);
            allowed = bucket.tokens >= cost;
            if (allowed) {
                bucket.tokens -= cost;
            } else {
                retryAfterMs = (long) Math.ceil((cost - bucket.tokens) / ratePerSecond * 1000);
            }
            tokens = bucket.tokens;
        }
        long resetAfterMs = (long) Math.ceil((capacity - tokens) / ratePerSecond * 1000);
        long resetAt = Math.floorDiv(System.currentTimeMillis() + resetAfterMs + 999, 1000);
        return new Decision(allowed, (long) capacity, (long) Math.floor(tokens), retryAfterMs, resetAt,
                limit.ruleVersion(), true);
    }

    /** Dropped when Redis recovers, so a later outage starts from full buckets. */
    public void clear() {
        buckets.invalidateAll();
    }

    long size() {
        buckets.cleanUp();
        return buckets.estimatedSize();
    }

    private static final class Bucket {
        double tokens;
        long lastNanos;

        Bucket(double capacity, long now) {
            this.tokens = capacity;
            this.lastNanos = now;
        }

        void refill(double capacity, double ratePerSecond, long now) {
            long elapsed = Math.max(0, now - lastNanos);
            tokens = Math.min(capacity, tokens + ratePerSecond * elapsed / (double) TimeUnit.SECONDS.toNanos(1));
            lastNanos = Math.max(lastNanos, now);
        }
    }
}
