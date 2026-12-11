package dev.throttlekit.limiter.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;

import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("Redis guard (circuit breaker + bulkhead)")
class RedisGuardTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final CircuitBreakerRegistry breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
            .slidingWindowSize(4)
            .minimumNumberOfCalls(4)
            .failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofHours(1))
            .ignoreExceptions(IllegalArgumentException.class)
            .build());
    private final RedisGuard guard = new RedisGuard(breakers,
            BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).maxWaitDuration(Duration.ZERO).build()),
            meters);

    private double errors(RedisFailure reason) {
        return meters.get("throttlekit.redis.errors").tag("reason", reason.tag()).counter().count();
    }

    @Test
    @DisplayName("a success passes through untouched")
    void success() {
        assertThat(guard.call(() -> "ok")).isEqualTo("ok");
        assertThat(guard.circuitState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("timeouts and connection errors become RedisUnavailableException with a reason, and are counted")
    void classifiesFailures() {
        assertThatThrownBy(() -> guard.call(() -> { throw new QueryTimeoutException("slow"); }))
                .isInstanceOfSatisfying(RedisUnavailableException.class,
                        e -> assertThat(e.reason()).isEqualTo(RedisFailure.TIMEOUT));
        assertThatThrownBy(() -> guard.call(() -> { throw new RedisConnectionFailureException("refused"); }))
                .isInstanceOfSatisfying(RedisUnavailableException.class,
                        e -> assertThat(e.reason()).isEqualTo(RedisFailure.ERROR));

        assertThat(errors(RedisFailure.TIMEOUT)).isEqualTo(1);
        assertThat(errors(RedisFailure.ERROR)).isEqualTo(1);
    }

    @Test
    @DisplayName("after enough failures the circuit opens and Redis isn't called at all")
    void opensTheCircuit() {
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> guard.call(() -> { throw new RedisConnectionFailureException("down"); }));
        }
        assertThat(guard.circuitState()).isEqualTo(CircuitBreaker.State.OPEN);

        AtomicBoolean called = new AtomicBoolean();
        assertThatThrownBy(() -> guard.call(() -> { called.set(true); return "x"; }))
                .isInstanceOfSatisfying(RedisUnavailableException.class,
                        e -> assertThat(e.reason()).isEqualTo(RedisFailure.CIRCUIT_OPEN));
        assertThat(called).isFalse();
        assertThat(errors(RedisFailure.CIRCUIT_OPEN)).isEqualTo(1);
    }

    @Test
    @DisplayName("programming errors pass through unchanged and don't count against Redis")
    void programmingErrorsPassThrough() {
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> guard.call(() -> { throw new IllegalArgumentException("bad key"); }))
                    .isExactlyInstanceOf(IllegalArgumentException.class);
        }
        assertThat(guard.circuitState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("a full bulkhead rejects at once instead of piling up")
    void bulkheadFull() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = Thread.startVirtualThread(() -> guard.call(() -> {
            inside.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "held";
        }));
        assertThat(inside.await(5, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> guard.call(() -> "second"))
                .isInstanceOfSatisfying(RedisUnavailableException.class,
                        e -> assertThat(e.reason()).isEqualTo(RedisFailure.BULKHEAD_FULL));

        release.countDown();
        holder.join(5_000);
    }

    @Test
    @DisplayName("a full bulkhead is local overload, not a Redis failure: it never opens the circuit")
    void bulkheadFullDoesNotOpenTheCircuit() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = Thread.startVirtualThread(() -> guard.call(() -> {
            inside.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "held";
        }));
        assertThat(inside.await(5, TimeUnit.SECONDS)).isTrue();

        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> guard.call(() -> "rejected"))
                    .isInstanceOfSatisfying(RedisUnavailableException.class,
                            e -> assertThat(e.reason()).isEqualTo(RedisFailure.BULKHEAD_FULL));
        }
        assertThat(guard.circuitState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(breakers.circuitBreaker(RedisGuard.INSTANCE).getMetrics().getNumberOfFailedCalls()).isZero();

        release.countDown();
        holder.join(5_000);
    }

    @Test
    @DisplayName("onRecovered runs when the circuit closes again")
    void recoveryHook() {
        AtomicInteger recovered = new AtomicInteger();
        guard.onRecovered(recovered::incrementAndGet);
        CircuitBreaker breaker = breakers.circuitBreaker(RedisGuard.INSTANCE);

        breaker.transitionToOpenState();
        breaker.transitionToHalfOpenState();
        assertThat(recovered).hasValue(0);
        breaker.transitionToClosedState();

        assertThat(recovered).hasValue(1);
    }
}
