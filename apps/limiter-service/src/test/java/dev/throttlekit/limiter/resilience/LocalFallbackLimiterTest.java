package dev.throttlekit.limiter.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.throttlekit.limiter.algorithm.Algorithm;
import dev.throttlekit.limiter.algorithm.Decision;
import dev.throttlekit.limiter.algorithm.EffectiveLimit;

@DisplayName("Local fallback limiter")
class LocalFallbackLimiterTest {

    private final AtomicLong nanos = new AtomicLong(1_000_000_000L);

    private void advanceSeconds(double seconds) {
        nanos.addAndGet((long) (seconds * TimeUnit.SECONDS.toNanos(1)));
    }

    /** 60 per minute → 1 per second; capacity 60 (no burst). */
    private static EffectiveLimit sixtyPerMinute(Algorithm algorithm) {
        return new EffectiveLimit("api", 3, algorithm, 60, 60, null);
    }

    private static int admitted(LocalFallbackLimiter limiter, EffectiveLimit limit, String id, int n) {
        int ok = 0;
        for (int i = 0; i < n; i++) {
            ok += limiter.check(limit, id, 1).allowed() ? 1 : 0;
        }
        return ok;
    }

    @Test
    @DisplayName("each node allows limit ÷ node-count, and every decision is marked degraded")
    void splitsTheLimitAcrossNodes() {
        LocalFallbackLimiter limiter = new LocalFallbackLimiter(3, nanos::get);
        EffectiveLimit limit = sixtyPerMinute(Algorithm.SLIDING_WINDOW);

        assertThat(admitted(limiter, limit, "a", 100)).isEqualTo(20);

        Decision blocked = limiter.check(limit, "a", 1);
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.degraded()).isTrue();
        assertThat(blocked.limit()).isEqualTo(20);
        assertThat(blocked.retryAfterMs()).as("1 token at 1/3 per second").isEqualTo(3_000);
        assertThat(blocked.ruleVersion()).isEqualTo(3);
    }

    @Test
    @DisplayName("refills at limit ÷ window ÷ node-count per second")
    void refills() {
        LocalFallbackLimiter limiter = new LocalFallbackLimiter(1, nanos::get);
        EffectiveLimit limit = sixtyPerMinute(Algorithm.TOKEN_BUCKET);
        admitted(limiter, limit, "a", 60);

        advanceSeconds(5);

        assertThat(admitted(limiter, limit, "a", 10)).isEqualTo(5);
    }

    @Test
    @DisplayName("identities and rules have separate buckets; a burst setting caps the bucket")
    void separateBuckets() {
        LocalFallbackLimiter limiter = new LocalFallbackLimiter(1, nanos::get);
        EffectiveLimit burstFive = new EffectiveLimit("login", 1, Algorithm.TOKEN_BUCKET, 60, 60, 5);

        assertThat(admitted(limiter, burstFive, "a", 10)).isEqualTo(5);
        assertThat(admitted(limiter, burstFive, "b", 10)).isEqualTo(5);
        assertThat(admitted(limiter, sixtyPerMinute(Algorithm.FIXED_WINDOW), "a", 10)).isEqualTo(10);
    }

    @Test
    @DisplayName("never allows less than 1, even when node-count exceeds the limit")
    void atLeastOne() {
        LocalFallbackLimiter limiter = new LocalFallbackLimiter(10, nanos::get);
        EffectiveLimit tiny = new EffectiveLimit("tiny", 1, Algorithm.FIXED_WINDOW, 3, 60, null);
        assertThat(admitted(limiter, tiny, "a", 5)).isEqualTo(1);
    }

    @Test
    @DisplayName("a clock that goes backwards can't refill a bucket")
    void monotonic() {
        LocalFallbackLimiter limiter = new LocalFallbackLimiter(1, nanos::get);
        EffectiveLimit limit = sixtyPerMinute(Algorithm.TOKEN_BUCKET);
        admitted(limiter, limit, "a", 60);

        advanceSeconds(-30);
        limiter.check(limit, "a", 1);
        advanceSeconds(30); // back where we were: nothing has really elapsed

        assertThat(admitted(limiter, limit, "a", 10)).isZero();
    }

    @Test
    @DisplayName("clear() starts the next outage from full buckets")
    void clear() {
        LocalFallbackLimiter limiter = new LocalFallbackLimiter(1, nanos::get);
        EffectiveLimit limit = sixtyPerMinute(Algorithm.TOKEN_BUCKET);
        admitted(limiter, limit, "a", 60);
        assertThat(limiter.size()).isEqualTo(1);

        limiter.clear();

        assertThat(limiter.size()).isZero();
        assertThat(admitted(limiter, limit, "a", 60)).isEqualTo(60);
    }
}
