package dev.throttlekit.limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Fixed window (Lua)")
class FixedWindowAlgorithmTest extends AlgorithmTestBase {

    private static final EffectiveLimit FIVE_PER_MINUTE = limit(Algorithm.FIXED_WINDOW, 5, 60);

    private RateLimitAlgorithm algo() {
        return algorithms.get(Algorithm.FIXED_WINDOW);
    }

    @Test
    @DisplayName("admits up to the limit, then blocks until the window ends")
    void admitsUpToLimitThenBlocks() {
        String id = freshIdentity();
        long now = T0 + 10;

        for (int i = 0; i < 5; i++) {
            Decision d = algo().checkAt(FIVE_PER_MINUTE, id, 1, now);
            assertThat(d.allowed()).isTrue();
            assertThat(d.remaining()).isEqualTo(4 - i);
            assertThat(d.retryAfterMs()).isZero();
            assertThat(d.limit()).isEqualTo(5);
        }

        Decision blocked = algo().checkAt(FIVE_PER_MINUTE, id, 1, now);
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.remaining()).isZero();
        assertThat(blocked.retryAfterMs()).isEqualTo(59_990);
        assertThat(blocked.resetAtEpochSeconds()).isEqualTo((T0 + 60_000) / 1000);
        assertThat(blocked.ruleVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("a new window starts from zero")
    void resetsInTheNextWindow() {
        String id = freshIdentity();
        for (int i = 0; i < 5; i++) {
            algo().checkAt(FIVE_PER_MINUTE, id, 1, T0 + 1_000);
        }
        assertThat(algo().checkAt(FIVE_PER_MINUTE, id, 1, T0 + 59_999).allowed()).isFalse();
        assertThat(algo().checkAt(FIVE_PER_MINUTE, id, 1, T0 + 60_000).allowed()).isTrue();
    }

    @Test
    @DisplayName("cost uses several units at once")
    void costConsumesSeveralUnits() {
        String id = freshIdentity();
        Decision first = algo().checkAt(FIVE_PER_MINUTE, id, 3, T0);
        Decision second = algo().checkAt(FIVE_PER_MINUTE, id, 3, T0);

        assertThat(first.allowed()).isTrue();
        assertThat(first.remaining()).isEqualTo(2);
        assertThat(second.allowed()).as("3 + 3 > 5").isFalse();
        assertThat(second.remaining()).isEqualTo(2);
    }

    @Test
    @DisplayName("known flaw: 2× the limit gets through across a window boundary (docs §9.3)")
    void boundaryBurstAdmitsDoubleTheLimit() {
        String id = freshIdentity();
        int admitted = 0;
        for (int i = 0; i < 5; i++) {
            admitted += algo().checkAt(FIVE_PER_MINUTE, id, 1, T0 + 59_950).allowed() ? 1 : 0;
        }
        for (int i = 0; i < 5; i++) {
            admitted += algo().checkAt(FIVE_PER_MINUTE, id, 1, T0 + 60_050).allowed() ? 1 : 0;
        }
        assertThat(admitted).as("10 requests within 100 ms, limit 5").isEqualTo(10);
    }
}
