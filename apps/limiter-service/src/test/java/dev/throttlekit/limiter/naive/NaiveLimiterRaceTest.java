package dev.throttlekit.limiter.naive;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.data.redis.DataRedisTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import dev.throttlekit.limiter.support.ConcurrentBurst;
import dev.throttlekit.limiter.support.MutableClock;

/**
 * Phase 1: proves the naive check-then-act limiter over-admits under concurrency.
 *
 * <p>These tests pass when the bug is present. They document why ThrottleKit needs atomic Lua
 * scripts (Phase 2), where the same burst must admit <b>exactly</b> the limit.
 */
@DataRedisTest
@Testcontainers
@DisplayName("Phase 1: naive GET + INCR limiter")
class NaiveLimiterRaceTest {

    private static final Logger log = LoggerFactory.getLogger(NaiveLimiterRaceTest.class);

    private static final int LIMIT = 100;
    private static final int BURST = 1_000;
    private static final Duration WINDOW = Duration.ofSeconds(60);
    /** Aligned to a 60 s boundary, and never advanced mid-burst, so every request lands in one window. */
    private static final Instant WINDOW_START = Instant.parse("2026-01-01T00:00:00Z");

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

    @Autowired
    StringRedisTemplate redis;

    private final MutableClock clock = new MutableClock(WINDOW_START);

    @Test
    @DisplayName("one caller at a time: the logic itself is correct")
    void sequentialRequestsRespectTheLimit() {
        NaiveFixedWindowLimiter limiter = new NaiveFixedWindowLimiter(redis, LIMIT, WINDOW, clock);
        String identity = freshIdentity();

        int admitted = 0;
        for (int i = 0; i < 150; i++) {
            if (limiter.tryAcquire(identity)) {
                admitted++;
            }
        }

        assertThat(admitted).isEqualTo(LIMIT);
        assertThat(counter(limiter, identity)).isEqualTo(LIMIT);
        assertThat(redis.getExpire(limiter.keyFor(identity), TimeUnit.SECONDS))
                .as("first INCR sets a TTL")
                .isPositive();
    }

    @Test
    @DisplayName("a new window starts a fresh count")
    void newWindowStartsAFreshCount() {
        NaiveFixedWindowLimiter limiter = new NaiveFixedWindowLimiter(redis, 2, WINDOW, clock);
        String identity = freshIdentity();

        assertThat(limiter.tryAcquire(identity)).isTrue();
        assertThat(limiter.tryAcquire(identity)).isTrue();
        assertThat(limiter.tryAcquire(identity)).isFalse();

        clock.advance(WINDOW);

        assertThat(limiter.tryAcquire(identity)).isTrue();
    }

    @Test
    @DisplayName("forced interleaving: limit 1, both requests read 0, both are admitted")
    void forcedInterleavingAdmitsTwoRequestsWhenOnlyOneIsAllowed() throws Exception {
        // Both callers must finish their GET before either one does its INCR.
        CyclicBarrier bothHaveRead = new CyclicBarrier(2);
        NaiveFixedWindowLimiter limiter = new NaiveFixedWindowLimiter(redis, 1, WINDOW, clock) {
            @Override
            protected void onReadComplete(String identity, long observedCount) {
                try {
                    bothHaveRead.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                } catch (BrokenBarrierException | TimeoutException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        String identity = freshIdentity();

        List<Boolean> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> a = executor.submit(() -> limiter.tryAcquire(identity));
            Future<Boolean> b = executor.submit(() -> limiter.tryAcquire(identity));
            results.add(a.get(15, TimeUnit.SECONDS));
            results.add(b.get(15, TimeUnit.SECONDS));
        }

        assertThat(results).as("limit is 1, yet both requests were admitted").containsExactly(true, true);
        assertThat(counter(limiter, identity)).isEqualTo(2);
    }

    @Test
    @DisplayName("1,000 concurrent requests at limit 100: more than 100 get through")
    void concurrentBurstOverAdmits() throws Exception {
        NaiveFixedWindowLimiter limiter = new NaiveFixedWindowLimiter(redis, LIMIT, WINDOW, clock);

        // The race is timing-dependent, so allow a few rounds. In practice the first round over-admits.
        int rounds = 5;
        int worst = 0;
        for (int round = 1; round <= rounds; round++) {
            String identity = freshIdentity();
            ConcurrentBurst.Result result = ConcurrentBurst.fire(BURST, i -> limiter.tryAcquire(identity));
            log.info("naive limiter, round {}: limit {}, {}", round, LIMIT, result);

            // Every admitted request did exactly one INCR, so the stored counter shows the damage too.
            assertThat(counter(limiter, identity)).isEqualTo(result.admitted());

            worst = Math.max(worst, result.admitted());
            if (result.admitted() > LIMIT) {
                break;
            }
        }

        assertThat(worst)
                .as("check-then-act should over-admit under concurrency (limit %d)", LIMIT)
                .isGreaterThan(LIMIT);
    }

    private long counter(NaiveFixedWindowLimiter limiter, String identity) {
        String value = redis.opsForValue().get(limiter.keyFor(identity));
        return value == null ? 0 : Long.parseLong(value);
    }

    private static String freshIdentity() {
        return "key_" + UUID.randomUUID().toString().substring(0, 8);
    }
}
