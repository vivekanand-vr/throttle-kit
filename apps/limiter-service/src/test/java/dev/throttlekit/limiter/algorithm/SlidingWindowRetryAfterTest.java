package dev.throttlekit.limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Issue 007: when the current window alone is full, {@code retryAfterMs} used to be the time until the
 * next window starts. At that moment the full window becomes "previous" with weight ~1, so the caller was
 * usually blocked a second time. It must be the time until the request really fits.
 */
@DisplayName("Sliding window: retryAfter when the current window is full")
class SlidingWindowRetryAfterTest extends AlgorithmTestBase {

    private static final EffectiveLimit HUNDRED_PER_MINUTE = limit(Algorithm.SLIDING_WINDOW, 100, 60);

    private RateLimitAlgorithm algo() {
        return algorithms.get(Algorithm.SLIDING_WINDOW);
    }

    private void fillWindow(String id, int requests, long now) {
        for (int i = 0; i < requests; i++) {
            assertThat(algo().checkAt(HUNDRED_PER_MINUTE, id, 1, now).allowed()).isTrue();
        }
    }

    @Test
    @DisplayName("a full window: wait until it has faded enough in the next window, then the request fits")
    void fullCurrentWindow() {
        String id = freshIdentity();
        long now = T0 + 10_000;                      // 10 s into the window; 50 s left
        fillWindow(id, 100, now);

        Decision blocked = algo().checkAt(HUNDRED_PER_MINUTE, id, 1, now);

        assertThat(blocked.allowed()).isFalse();
        // Next window: 100 × (1 - t/60 s) + 1 <= 100 → t >= 600 ms, on top of the 50 s until it starts.
        assertThat(blocked.retryAfterMs()).isBetween(50_600L, 50_601L);
        assertThat(algo().checkAt(HUNDRED_PER_MINUTE, id, 1, now + blocked.retryAfterMs()).allowed())
                .as("waiting exactly retryAfterMs is enough").isTrue();
    }

    @Test
    @DisplayName("the old answer (just the next window's start) would have been blocked again")
    void oldAnswerWasTooShort() {
        String id = freshIdentity();
        long now = T0 + 10_000;
        fillWindow(id, 100, now);

        Decision atNextWindowStart = algo().checkAt(HUNDRED_PER_MINUTE, id, 1, T0 + 60_000);

        assertThat(atNextWindowStart.allowed()).as("100 in the previous window, weight 1").isFalse();
    }

    @Test
    @DisplayName("a larger cost waits longer, and fits after exactly retryAfterMs")
    void costLargerThanOne() {
        String id = freshIdentity();
        long now = T0 + 10_000;
        fillWindow(id, 100, now);

        Decision blocked = algo().checkAt(HUNDRED_PER_MINUTE, id, 10, now);

        // 100 × (1 - t/60 s) + 10 <= 100 → t >= 6 s, on top of the 50 s until the next window.
        assertThat(blocked.retryAfterMs()).isBetween(56_000L, 56_001L);
        assertThat(algo().checkAt(HUNDRED_PER_MINUTE, id, 10, now + blocked.retryAfterMs()).allowed()).isTrue();
    }

    @Test
    @DisplayName("a request that can never fit (cost > limit) still gets a finite, positive answer")
    void costLargerThanTheLimit() {
        Decision blocked = algo().checkAt(HUNDRED_PER_MINUTE, freshIdentity(), 150, T0 + 10_000);

        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.retryAfterMs()).isPositive();
    }
}
