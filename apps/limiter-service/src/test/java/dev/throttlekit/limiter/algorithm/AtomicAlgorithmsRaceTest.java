package dev.throttlekit.limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.throttlekit.limiter.support.ConcurrentBurst;

/**
 * Phase 2 "done when": the burst that made the naive limiter admit ~500 of 1,000
 * ({@code NaiveLimiterRaceTest}) now admits exactly the limit, for every algorithm.
 *
 * <p>Time is pinned with {@code checkAt}, so buckets can't refill and windows can't roll over during
 * the burst. The only thing being tested is atomicity.
 */
@DisplayName("Phase 2: atomic Lua algorithms under a 1,000-request burst")
class AtomicAlgorithmsRaceTest extends AlgorithmTestBase {

    private static final Logger log = LoggerFactory.getLogger(AtomicAlgorithmsRaceTest.class);

    private static final int LIMIT = 100;
    private static final int BURST = 1_000;

    @ParameterizedTest(name = "{0}")
    @EnumSource(Algorithm.class)
    @DisplayName("1,000 concurrent requests at limit 100 → exactly 100 admitted")
    void admitsExactlyTheLimit(Algorithm type) throws Exception {
        RateLimitAlgorithm algo = algorithms.get(type);
        EffectiveLimit limit = limit(type, LIMIT, 60);
        String id = freshIdentity();
        long now = T0 + 1_000;

        ConcurrentBurst.Result result = ConcurrentBurst.fire(BURST, i -> algo.checkAt(limit, id, 1, now).allowed());
        log.info("{}: limit {}, {}", type, LIMIT, result);

        assertThat(result.admitted()).isEqualTo(LIMIT);
        Decision after = algo.checkAt(limit, id, 1, now);
        assertThat(after.allowed()).isFalse();
        assertThat(after.remaining()).isZero();
    }
}
