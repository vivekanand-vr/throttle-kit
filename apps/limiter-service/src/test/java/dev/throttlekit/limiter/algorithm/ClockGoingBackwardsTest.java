package dev.throttlekit.limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Issue 001: Redis' clock can move backwards (failover to a replica with a slower clock, an NTP step).
 * Each key must then behave as if time had stood still, never as if the interval were new.
 */
@DisplayName("Clock going backwards (all algorithms)")
class ClockGoingBackwardsTest extends AlgorithmTestBase {

    private int send(Algorithm algorithm, EffectiveLimit limit, String id, int requests, long now) {
        int admitted = 0;
        for (int i = 0; i < requests; i++) {
            admitted += algorithms.get(algorithm).checkAt(limit, id, 1, now).allowed() ? 1 : 0;
        }
        return admitted;
    }

    @Test
    @DisplayName("token bucket: a step back doesn't refill tokens it already handed out (issue 001 reproduction)")
    void tokenBucket() {
        EffectiveLimit tenPerTenSeconds = limit(Algorithm.TOKEN_BUCKET, 10, 10); // capacity 10, 1 token/s
        String id = freshIdentity();
        assertThat(send(Algorithm.TOKEN_BUCKET, tenPerTenSeconds, id, 10, T0 + 10_000)).isEqualTo(10);

        Decision stepBack = algorithms.get(Algorithm.TOKEN_BUCKET).checkAt(tenPerTenSeconds, id, 1, T0);
        assertThat(stepBack.allowed()).isFalse();

        // Before the fix this admitted 10 more at the same instant: ts had been stored as T0.
        assertThat(send(Algorithm.TOKEN_BUCKET, tenPerTenSeconds, id, 10, T0 + 10_000)).isZero();
        assertThat(send(Algorithm.TOKEN_BUCKET, tenPerTenSeconds, id, 10, T0 + 13_000))
                .as("refill resumes once the clock is past the last time seen").isEqualTo(3);
    }

    @Test
    @DisplayName("fixed window: W+1, then W, then W+1 again admits the limit once, not three times")
    void fixedWindow() {
        EffectiveLimit fivePerSecond = limit(Algorithm.FIXED_WINDOW, 5, 1);
        String id = freshIdentity();
        int admitted = send(Algorithm.FIXED_WINDOW, fivePerSecond, id, 5, T0 + 1_100)   // window 1
                + send(Algorithm.FIXED_WINDOW, fivePerSecond, id, 5, T0 + 900)           // clock stepped back: window 0
                + send(Algorithm.FIXED_WINDOW, fivePerSecond, id, 5, T0 + 1_200);        // window 1 again

        assertThat(admitted).as("limit 5; 15 got through before the fix").isEqualTo(5);
    }

    @Test
    @DisplayName("fixed window: the answer after a step back still points at the end of the stored window")
    void fixedWindowRetryAfter() {
        EffectiveLimit fivePerSecond = limit(Algorithm.FIXED_WINDOW, 5, 1);
        String id = freshIdentity();
        send(Algorithm.FIXED_WINDOW, fivePerSecond, id, 5, T0 + 1_100);

        Decision stepBack = algorithms.get(Algorithm.FIXED_WINDOW).checkAt(fivePerSecond, id, 1, T0 + 900);

        assertThat(stepBack.allowed()).isFalse();
        assertThat(stepBack.retryAfterMs()).as("never longer than one window").isBetween(1L, 1_000L);
        assertThat(algorithms.get(Algorithm.FIXED_WINDOW)
                .checkAt(fivePerSecond, id, 1, T0 + 1_100 + stepBack.retryAfterMs()).allowed()).isTrue();
    }

    @Test
    @DisplayName("sliding window: a step back into the previous window doesn't reset what the current one counted")
    void slidingWindow() {
        EffectiveLimit fivePerSecond = limit(Algorithm.SLIDING_WINDOW, 5, 1);
        String id = freshIdentity();
        int admitted = send(Algorithm.SLIDING_WINDOW, fivePerSecond, id, 5, T0 + 1_100)  // window 1
                + send(Algorithm.SLIDING_WINDOW, fivePerSecond, id, 5, T0 + 900)          // clock stepped back: window 0
                + send(Algorithm.SLIDING_WINDOW, fivePerSecond, id, 5, T0 + 1_200);       // window 1 again

        // Before the fix the stored window index went back to 0, so the step forward "rolled over" the
        // count into prev and admitted one more.
        assertThat(admitted).isEqualTo(5);
    }

    @Test
    @DisplayName("leaky bucket: a step back gives no capacity back, and draining resumes afterwards")
    void leakyBucket() {
        EffectiveLimit fivePerFiveSeconds = limit(Algorithm.LEAKY_BUCKET, 5, 5); // capacity 5, drains 1/s
        String id = freshIdentity();
        assertThat(send(Algorithm.LEAKY_BUCKET, fivePerFiveSeconds, id, 5, T0 + 10_000)).isEqualTo(5);

        assertThat(send(Algorithm.LEAKY_BUCKET, fivePerFiveSeconds, id, 3, T0)).as("clock stepped back").isZero();
        assertThat(send(Algorithm.LEAKY_BUCKET, fivePerFiveSeconds, id, 5, T0 + 10_000)).isZero();
        assertThat(send(Algorithm.LEAKY_BUCKET, fivePerFiveSeconds, id, 5, T0 + 12_000)).isEqualTo(2);
    }
}
