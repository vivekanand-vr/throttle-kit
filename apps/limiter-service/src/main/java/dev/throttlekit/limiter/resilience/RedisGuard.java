package dev.throttlekit.limiter.resilience;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Supplier;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Component;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Wraps hot-path Redis calls in a circuit breaker and a bulkhead (docs/PRODUCT.md §14.2), both configured
 * as the {@code redis} instance in {@code application.yml}. The per-call timeout is Lettuce's command
 * timeout ({@code spring.data.redis.timeout}).
 *
 * <p>Every Redis failure comes out as {@link RedisUnavailableException} with a {@link RedisFailure}
 * reason, counted in {@code throttlekit_redis_errors_total{reason}}. Anything else (a programming error)
 * passes through unchanged and is not counted against Redis.
 */
@Component
public class RedisGuard {

    public static final String INSTANCE = "redis";

    private final CircuitBreaker circuitBreaker;
    private final Bulkhead bulkhead;
    private final Map<RedisFailure, Counter> errors = new EnumMap<>(RedisFailure.class);

    public RedisGuard(CircuitBreakerRegistry circuitBreakers, BulkheadRegistry bulkheads, MeterRegistry meters) {
        this.circuitBreaker = circuitBreakers.circuitBreaker(INSTANCE);
        this.bulkhead = bulkheads.bulkhead(INSTANCE);
        for (RedisFailure reason : RedisFailure.values()) {
            errors.put(reason, Counter.builder("throttlekit.redis.errors")
                    .description("Hot-path Redis calls that failed, by reason")
                    .tag("reason", reason.tag())
                    .register(meters));
        }
    }

    public <T> T call(Supplier<T> redisCall) {
        // Bulkhead inside the breaker: a full bulkhead means Redis is slow, which should count as a failure.
        Supplier<T> guarded = CircuitBreaker.decorateSupplier(circuitBreaker,
                Bulkhead.decorateSupplier(bulkhead, redisCall));
        try {
            return guarded.get();
        } catch (CallNotPermittedException e) {
            throw fail(RedisFailure.CIRCUIT_OPEN, e);
        } catch (BulkheadFullException e) {
            throw fail(RedisFailure.BULKHEAD_FULL, e);
        } catch (QueryTimeoutException e) {
            throw fail(RedisFailure.TIMEOUT, e);
        } catch (DataAccessException e) {
            throw fail(RedisFailure.ERROR, e);
        }
    }

    public CircuitBreaker.State circuitState() {
        return circuitBreaker.getState();
    }

    /** Runs {@code action} every time the circuit closes again, i.e. when Redis has recovered. */
    public void onRecovered(Runnable action) {
        circuitBreaker.getEventPublisher().onStateTransition(event -> {
            if (event.getStateTransition().getToState() == CircuitBreaker.State.CLOSED) {
                action.run();
            }
        });
    }

    private RedisUnavailableException fail(RedisFailure reason, Exception cause) {
        errors.get(reason).increment();
        return new RedisUnavailableException(reason, cause);
    }
}
