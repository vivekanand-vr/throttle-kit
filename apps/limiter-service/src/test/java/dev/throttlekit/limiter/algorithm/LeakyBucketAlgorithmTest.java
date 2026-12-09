package dev.throttlekit.limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Leaky bucket (Lua)")
class LeakyBucketAlgorithmTest extends AlgorithmTestBase {

    /** 5 per 5 s → capacity 5, drains 1 unit/s. */
    private static final EffectiveLimit FIVE_PER_FIVE_SECONDS = limit(Algorithm.LEAKY_BUCKET, 5, 5);

    private RateLimitAlgorithm algo() {
        return algorithms.get(Algorithm.LEAKY_BUCKET);
    }

    private int send(EffectiveLimit limit, String id, int requests, long now) {
        int admitted = 0;
        for (int i = 0; i < requests; i++) {
            admitted += algo().checkAt(limit, id, 1, now).allowed() ? 1 : 0;
        }
        return admitted;
    }

    @Test
    @DisplayName("fills to capacity, then blocks until it drains")
    void fillsToCapacityThenBlocks() {
        String id = freshIdentity();
        for (int i = 0; i < 5; i++) {
            Decision d = algo().checkAt(FIVE_PER_FIVE_SECONDS, id, 1, T0);
            assertThat(d.allowed()).isTrue();
            assertThat(d.remaining()).isEqualTo(4 - i);
        }
        Decision blocked = algo().checkAt(FIVE_PER_FIVE_SECONDS, id, 1, T0);
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.retryAfterMs()).isEqualTo(1_000);
        assertThat(blocked.resetAtEpochSeconds()).as("empty in 5 s").isEqualTo((T0 + 5_000) / 1000);
    }

    @Test
    @DisplayName("drains at a constant rate: 2 s later, 2 more fit")
    void drainsOverTime() {
        String id = freshIdentity();
        send(FIVE_PER_FIVE_SECONDS, id, 5, T0);
        assertThat(send(FIVE_PER_FIVE_SECONDS, id, 4, T0 + 2_000)).isEqualTo(2);
    }

    @Test
    @DisplayName("a small burst smooths traffic to roughly the leak rate (docs §9.6)")
    void smallBurstSmoothsTraffic() {
        EffectiveLimit smooth = limit(Algorithm.LEAKY_BUCKET, 10, 10, 1); // 1/s, no burst
        String id = freshIdentity();
        int admitted = 0;
        for (int ms = 0; ms < 5_000; ms += 100) {           // 50 requests over 5 s, every 100 ms
            admitted += algo().checkAt(smooth, id, 1, T0 + ms).allowed() ? 1 : 0;
        }
        assertThat(admitted).as("about one per second").isEqualTo(5);
    }
}
