package dev.throttlekit.limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Sliding window counter (Lua)")
class SlidingWindowAlgorithmTest extends AlgorithmTestBase {

    private static final EffectiveLimit HUNDRED_PER_MINUTE = limit(Algorithm.SLIDING_WINDOW, 100, 60);

    private RateLimitAlgorithm algo() {
        return algorithms.get(Algorithm.SLIDING_WINDOW);
    }

    private int send(String id, int requests, long now) {
        int admitted = 0;
        for (int i = 0; i < requests; i++) {
            admitted += algo().checkAt(HUNDRED_PER_MINUTE, id, 1, now).allowed() ? 1 : 0;
        }
        return admitted;
    }

    @Test
    @DisplayName("worked example from docs §9.4: 30 + 80 × 0.75 = 90 → allowed, 9 left after this one")
    void weightsThePreviousWindowByItsOverlap() {
        String id = freshIdentity();
        long quarterIn = T0 + 60_000 + 15_000;                 // 25% into the current window
        assertThat(send(id, 80, T0 + 30_000)).isEqualTo(80);   // previous window
        assertThat(send(id, 30, quarterIn)).isEqualTo(30);     // current window, at the same moment

        Decision d = algo().checkAt(HUNDRED_PER_MINUTE, id, 1, quarterIn);

        assertThat(d.allowed()).isTrue();
        assertThat(d.remaining()).isEqualTo(9); // estimate 90 + this request = 91
        assertThat(d.resetAtEpochSeconds()).isEqualTo((T0 + 120_000) / 1000);
    }

    @Test
    @DisplayName("defeats the boundary burst that breaks the fixed window")
    void blocksTheBoundaryBurst() {
        String id = freshIdentity();
        assertThat(send(id, 100, T0 + 59_000)).isEqualTo(100);
        assertThat(send(id, 100, T0 + 60_500)).as("second burst, 1.5 s later").isZero();
    }

    @Test
    @DisplayName("retryAfter says when the previous window has faded enough to admit again")
    void retryAfterIsAccurate() {
        String id = freshIdentity();
        send(id, 100, T0 + 59_000);

        long now = T0 + 60_500;
        Decision blocked = algo().checkAt(HUNDRED_PER_MINUTE, id, 1, now);
        assertThat(blocked.allowed()).isFalse();
        // prev = 100, room = 99 → allowed once weight ≤ 0.99, i.e. 600 ms into the window → ~100 ms from now
        // (101 when float noise lands just above 600; either way, waiting retryAfter is enough).
        assertThat(blocked.retryAfterMs()).isBetween(100L, 101L);

        assertThat(algo().checkAt(HUNDRED_PER_MINUTE, id, 1, now + 50).allowed()).isFalse();
        assertThat(algo().checkAt(HUNDRED_PER_MINUTE, id, 1, now + blocked.retryAfterMs()).allowed()).isTrue();
    }

    @Test
    @DisplayName("after two idle windows the history is forgotten")
    void forgetsAfterTwoIdleWindows() {
        String id = freshIdentity();
        send(id, 100, T0 + 1_000);
        assertThat(send(id, 100, T0 + 180_000)).isEqualTo(100);
    }
}
