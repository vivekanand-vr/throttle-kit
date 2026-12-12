package dev.throttlekit.limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import dev.throttlekit.limiter.algorithm.lua.LuaScriptExecutor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Label;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.Tuple;
import net.jqwik.api.constraints.IntRange;

/**
 * Property-based tests (docs/PRODUCT.md §19.2): for <em>any</em> generated timeline of requests,
 * the admitted traffic never exceeds the algorithm's theoretical bound.
 *
 * <p>jqwik doesn't run Spring's JUnit extension, so this wires Redis and the algorithms by hand.
 */
@Label("Algorithm bounds (property-based)")
class AlgorithmBoundsPropertiesTest {

    private static final long T0 = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli();
    private static final AtomicLong IDS = new AtomicLong();

    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
    private static final Map<Algorithm, RateLimitAlgorithm> ALGORITHMS;

    static {
        REDIS.start();
        LettuceConnectionFactory factory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        factory.afterPropertiesSet();
        factory.start();
        LuaScriptExecutor executor = new LuaScriptExecutor(new StringRedisTemplate(factory), new SimpleMeterRegistry());
        ALGORITHMS = Map.of(
                Algorithm.FIXED_WINDOW, new FixedWindowAlgorithm(executor),
                Algorithm.SLIDING_WINDOW, new SlidingWindowAlgorithm(executor),
                Algorithm.TOKEN_BUCKET, new TokenBucketAlgorithm(executor),
                Algorithm.LEAKY_BUCKET, new LeakyBucketAlgorithm(executor));
    }

    /**
     * One request: {@code gapMs} after the previous one, then {@code cost} units. A negative gap is the
     * clock stepping back (failover to a replica with a slower clock, an NTP correction).
     */
    record Step(int gapMs, int cost) {}

    /**
     * What happened to one request. {@code at} is the time the caller sent; {@code effectiveAt} is the
     * latest time seen so far, which is what a key's counters are allowed to believe (issue 001).
     */
    record Outcome(long at, long effectiveAt, int cost, Decision decision) {}

    /**
     * Gaps cluster around 0 (bursts), short pauses and long pauses, so window edges get hit often. About
     * 1 in 15 steps moves the clock backwards by up to 5 s.
     */
    @Provide
    Arbitrary<List<Step>> timeline() {
        Arbitrary<Integer> gap = Arbitraries.frequencyOf(
                Tuple.of(4, Arbitraries.just(0)),
                Tuple.of(4, Arbitraries.integers().between(1, 250)),
                Tuple.of(2, Arbitraries.integers().between(250, 6_000)),
                Tuple.of(1, Arbitraries.integers().between(-5_000, -1)));
        Arbitrary<Integer> cost = Arbitraries.frequencyOf(
                Tuple.of(6, Arbitraries.just(1)),
                Tuple.of(1, Arbitraries.integers().between(2, 4)));
        return Combinators.combine(gap, cost).as(Step::new).list().ofMinSize(1).ofMaxSize(120);
    }

    // ---------------------------------------------------------------- fixed window

    @Property(tries = 250)
    @Label("fixed window: each window admits at most the limit")
    void fixedWindowRespectsLimitPerWindow(@ForAll("timeline") List<Step> steps,
                                          @ForAll @IntRange(min = 1, max = 20) int limitCount,
                                          @ForAll @IntRange(min = 1, max = 10) int windowSeconds) {
        EffectiveLimit limit = limit(Algorithm.FIXED_WINDOW, limitCount, windowSeconds, null);
        String id = newIdentity();
        List<Outcome> outcomes = run(limit, id, steps);

        assertCommonInvariants(outcomes);
        perFixedWindow(outcomes, limit.windowMillis())
                .forEach((window, admitted) -> assertThat(admitted).as("window %d", window).isLessThanOrEqualTo(limitCount));
        assertBlockedCallerSucceedsAfterRetry(limit, id, outcomes, limitCount);
    }

    // ---------------------------------------------------------------- sliding window

    @Property(tries = 250)
    @Label("sliding window: ≤ limit per fixed window, ≤ 2 × limit in any window-length span")
    void slidingWindowBounds(@ForAll("timeline") List<Step> steps,
                             @ForAll @IntRange(min = 1, max = 20) int limitCount,
                             @ForAll @IntRange(min = 1, max = 10) int windowSeconds) {
        EffectiveLimit limit = limit(Algorithm.SLIDING_WINDOW, limitCount, windowSeconds, null);
        String id = newIdentity();
        List<Outcome> outcomes = run(limit, id, steps);
        long w = limit.windowMillis();

        assertCommonInvariants(outcomes);
        // The estimate always includes the current window's own count, so that count alone stays ≤ limit.
        perFixedWindow(outcomes, w)
                .forEach((window, admitted) -> assertThat(admitted).as("window %d", window).isLessThanOrEqualTo(limitCount));
        // The estimate assumes the previous window was spread evenly. When it was all bunched at its end,
        // a span of one window length can hold up to 2 × limit. Anything more would be a bug.
        List<Outcome> admitted = admitted(outcomes);
        for (Outcome start : admitted) {
            long inSpan = admitted.stream()
                    .filter(o -> o.effectiveAt() >= start.effectiveAt() && o.effectiveAt() < start.effectiveAt() + w)
                    .mapToLong(Outcome::cost).sum();
            assertThat(inSpan).isLessThanOrEqualTo(2L * limitCount);
        }
        // Issue 007: a blocked caller who waits exactly retryAfterMs is admitted, not blocked again.
        assertBlockedCallerSucceedsAfterRetry(limit, id, outcomes, limitCount);
    }

    // ---------------------------------------------------------------- buckets

    @Property(tries = 250)
    @Label("token bucket: admitted ≤ capacity + rate × elapsed, over every interval")
    void tokenBucketBound(@ForAll("timeline") List<Step> steps,
                          @ForAll @IntRange(min = 1, max = 20) int limitCount,
                          @ForAll @IntRange(min = 1, max = 10) int windowSeconds,
                          @ForAll @IntRange(min = 0, max = 20) int burst) {
        EffectiveLimit limit = limit(Algorithm.TOKEN_BUCKET, limitCount, windowSeconds, burst == 0 ? null : burst);
        String id = newIdentity();
        List<Outcome> outcomes = run(limit, id, steps);

        assertCommonInvariants(outcomes);
        assertBucketBound(outcomes, limit);
        assertBlockedCallerSucceedsAfterRetry(limit, id, outcomes, limit.capacity());
    }

    @Property(tries = 250)
    @Label("leaky bucket: admitted ≤ capacity + rate × elapsed, over every interval")
    void leakyBucketBound(@ForAll("timeline") List<Step> steps,
                          @ForAll @IntRange(min = 1, max = 20) int limitCount,
                          @ForAll @IntRange(min = 1, max = 10) int windowSeconds,
                          @ForAll @IntRange(min = 0, max = 20) int burst) {
        EffectiveLimit limit = limit(Algorithm.LEAKY_BUCKET, limitCount, windowSeconds, burst == 0 ? null : burst);
        String id = newIdentity();
        List<Outcome> outcomes = run(limit, id, steps);

        assertCommonInvariants(outcomes);
        assertBucketBound(outcomes, limit);
        assertBlockedCallerSucceedsAfterRetry(limit, id, outcomes, limit.capacity());
    }

    // ---------------------------------------------------------------- helpers

    private static String newIdentity() {
        return "prop_" + IDS.incrementAndGet();
    }

    private static List<Outcome> run(EffectiveLimit limit, String identity, List<Step> steps) {
        RateLimitAlgorithm algorithm = ALGORITHMS.get(limit.algorithm());
        long now = T0 + 1;
        long latest = Long.MIN_VALUE; // the latest time the key has seen: nothing, until the first request
        List<Outcome> outcomes = new ArrayList<>(steps.size());
        for (Step step : steps) {
            now += step.gapMs();
            latest = Math.max(latest, now);
            outcomes.add(new Outcome(now, latest, step.cost(),
                    algorithm.checkAt(limit, identity, step.cost(), now)));
        }
        return outcomes;
    }

    /** Holds for every algorithm and every decision. */
    private static void assertCommonInvariants(List<Outcome> outcomes) {
        for (Outcome o : outcomes) {
            Decision d = o.decision();
            assertThat(d.remaining()).isNotNegative();
            if (d.allowed()) {
                assertThat(d.retryAfterMs()).as("allowed ⇒ no retry").isZero();
            } else {
                assertThat(d.retryAfterMs()).as("blocked ⇒ positive retryAfter").isPositive();
            }
            assertThat(d.resetAtEpochSeconds() * 1000).as("reset is never in the past").isGreaterThanOrEqualTo(o.at());
        }
    }

    /** Σ admitted cost in [t_i, t_j] ≤ capacity + rate × (t_j − t_i), for every pair of admitted requests. */
    private static void assertBucketBound(List<Outcome> outcomes, EffectiveLimit limit) {
        List<Outcome> admitted = admitted(outcomes);
        double capacity = limit.capacity();
        double ratePerMs = limit.ratePerSecond() / 1000.0;
        for (int i = 0; i < admitted.size(); i++) {
            long sum = 0;
            for (int j = i; j < admitted.size(); j++) {
                sum += admitted.get(j).cost();
                double bound = capacity + ratePerMs * (admitted.get(j).effectiveAt() - admitted.get(i).effectiveAt());
                assertThat((double) sum).as("requests %d..%d", i, j).isLessThanOrEqualTo(bound + 1e-5);
            }
        }
    }

    /**
     * If the last request was blocked, retrying after exactly {@code retryAfterMs} must succeed. (Only
     * when the cost can ever fit, and with nothing else sent in between.)
     */
    private static void assertBlockedCallerSucceedsAfterRetry(
            EffectiveLimit limit, String identity, List<Outcome> outcomes, int maxCost) {
        Outcome last = outcomes.get(outcomes.size() - 1);
        if (last.decision().allowed() || last.cost() > maxCost) {
            return;
        }
        Decision retry = ALGORITHMS.get(limit.algorithm())
                .checkAt(limit, identity, last.cost(), last.effectiveAt() + last.decision().retryAfterMs());
        assertThat(retry.allowed()).as("retry after %d ms", last.decision().retryAfterMs()).isTrue();
    }

    private static Map<Long, Long> perFixedWindow(List<Outcome> outcomes, long windowMillis) {
        Map<Long, Long> counts = new TreeMap<>();
        for (Outcome o : admitted(outcomes)) {
            counts.merge(Math.floorDiv(o.effectiveAt(), windowMillis), (long) o.cost(), Long::sum);
        }
        return counts;
    }

    private static List<Outcome> admitted(List<Outcome> outcomes) {
        return outcomes.stream().filter(o -> o.decision().allowed()).toList();
    }

    private static EffectiveLimit limit(Algorithm algorithm, int limitCount, int windowSeconds, Integer burst) {
        return new EffectiveLimit("prop-rule", 1, algorithm, limitCount, windowSeconds, burst);
    }
}
