package dev.throttlekit.limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Token bucket (Lua)")
class TokenBucketAlgorithmTest extends AlgorithmTestBase {

    /** 10 per 10 s → capacity 10, refill 1 token/s. */
    private static final EffectiveLimit TEN_PER_TEN_SECONDS = limit(Algorithm.TOKEN_BUCKET, 10, 10);

    private RateLimitAlgorithm algo() {
        return algorithms.get(Algorithm.TOKEN_BUCKET);
    }

    private int send(EffectiveLimit limit, String id, int requests, long now) {
        int admitted = 0;
        for (int i = 0; i < requests; i++) {
            admitted += algo().checkAt(limit, id, 1, now).allowed() ? 1 : 0;
        }
        return admitted;
    }

    @Test
    @DisplayName("starts full: a burst up to capacity is allowed, then one token per second")
    void burstUpToCapacityThenBlocks() {
        String id = freshIdentity();
        assertThat(send(TEN_PER_TEN_SECONDS, id, 10, T0)).isEqualTo(10);

        Decision blocked = algo().checkAt(TEN_PER_TEN_SECONDS, id, 1, T0);
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.remaining()).isZero();
        assertThat(blocked.retryAfterMs()).isEqualTo(1_000);
        assertThat(blocked.resetAtEpochSeconds()).as("full again in 10 s").isEqualTo((T0 + 10_000) / 1000);
        assertThat(blocked.limit()).isEqualTo(10);
    }

    @Test
    @DisplayName("refills lazily: 3 s later, 3 more requests fit")
    void refillsOverTime() {
        String id = freshIdentity();
        send(TEN_PER_TEN_SECONDS, id, 10, T0);
        assertThat(send(TEN_PER_TEN_SECONDS, id, 5, T0 + 3_000)).isEqualTo(3);
    }

    @Test
    @DisplayName("never holds more than capacity, however long it was idle")
    void neverExceedsCapacity() {
        String id = freshIdentity();
        send(TEN_PER_TEN_SECONDS, id, 1, T0);
        assertThat(send(TEN_PER_TEN_SECONDS, id, 20, T0 + 3_600_000)).isEqualTo(10);
    }

    @Test
    @DisplayName("burst sets capacity independently of the refill rate")
    void burstOverridesCapacity() {
        EffectiveLimit burstThree = limit(Algorithm.TOKEN_BUCKET, 10, 10, 3);
        String id = freshIdentity();
        assertThat(send(burstThree, id, 10, T0)).isEqualTo(3);
        assertThat(algo().checkAt(burstThree, id, 1, T0).limit()).isEqualTo(3);
    }

    @Test
    @DisplayName("a request costing more than the tokens left is blocked without spending any")
    void costMustFitEntirely() {
        String id = freshIdentity();
        send(TEN_PER_TEN_SECONDS, id, 8, T0);
        Decision expensive = algo().checkAt(TEN_PER_TEN_SECONDS, id, 3, T0);
        assertThat(expensive.allowed()).isFalse();
        assertThat(expensive.remaining()).isEqualTo(2);
        assertThat(expensive.retryAfterMs()).isEqualTo(1_000);
        assertThat(algo().checkAt(TEN_PER_TEN_SECONDS, id, 2, T0).allowed()).isTrue();
    }
}
