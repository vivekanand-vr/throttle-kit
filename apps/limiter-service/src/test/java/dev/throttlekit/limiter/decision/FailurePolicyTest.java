package dev.throttlekit.limiter.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;

import dev.throttlekit.limiter.algorithm.Algorithm;
import dev.throttlekit.limiter.algorithm.Decision;
import dev.throttlekit.limiter.algorithm.RateLimitAlgorithm;
import dev.throttlekit.limiter.algorithm.RateLimitAlgorithms;
import dev.throttlekit.limiter.config.ThrottleKitProperties;
import dev.throttlekit.limiter.events.DecisionEventPublisher;
import dev.throttlekit.limiter.resilience.LocalFallbackLimiter;
import dev.throttlekit.limiter.resilience.RedisGuard;
import dev.throttlekit.limiter.rules.FailureMode;
import dev.throttlekit.limiter.rules.Rule;
import dev.throttlekit.limiter.rules.RuleCache;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("Failure policy when Redis is unavailable")
class FailurePolicyTest {

    private final RuleCache rules = mock(RuleCache.class);
    private final RateLimitAlgorithms algorithms = mock(RateLimitAlgorithms.class);
    private final RateLimitAlgorithm redisAlgorithm = mock(RateLimitAlgorithm.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final DecisionService service;

    FailurePolicyTest() {
        ThrottleKitProperties properties = new ThrottleKitProperties(
                new ThrottleKitProperties.Redis(Duration.ofMillis(50)),
                new ThrottleKitProperties.Rules(Duration.ofSeconds(60), Duration.ofHours(1)),
                new ThrottleKitProperties.Auth(Duration.ofSeconds(60)),
                new ThrottleKitProperties.Fallback(1),
                new ThrottleKitProperties.Events(10, 10, "decisions", 10, "test-node"),
                null);
        service = new DecisionService(rules, algorithms,
                new RedisGuard(CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(), meters),
                new LocalFallbackLimiter(properties), new DecisionMetrics(meters), mock(DecisionEventPublisher.class));
        when(algorithms.get(any())).thenReturn(redisAlgorithm);
        when(redisAlgorithm.check(any(), anyString(), anyInt()))
                .thenThrow(new RedisConnectionFailureException("Redis is down"));
    }

    private void givenRule(String name, FailureMode mode) {
        when(rules.get(name)).thenReturn(Optional.of(new Rule(UUID.randomUUID(), name, null, Algorithm.TOKEN_BUCKET,
                3, 3600, null, mode, true, 4, Instant.now(), Instant.now(), Map.of())));
    }

    @Test
    @DisplayName("FAIL_OPEN: the local fallback limiter decides, and the decision is degraded")
    void failOpen() {
        givenRule("reads", FailureMode.FAIL_OPEN);

        Decision first = service.decide("reads", "alice", 1, null);
        service.decide("reads", "alice", 1, null);
        service.decide("reads", "alice", 1, null);
        Decision fourth = service.decide("reads", "alice", 1, null);

        assertThat(first.allowed()).isTrue();
        assertThat(first.degraded()).isTrue();
        assertThat(fourth.allowed()).as("still limited, just locally").isFalse();
        assertThat(fourth.degraded()).isTrue();
        assertThat(meters.get("throttlekit.fallback.decisions").tag("mode", "FAIL_OPEN").counter().count()).isEqualTo(4);
        assertThat(meters.get("throttlekit.decisions").tag("degraded", "true").tag("outcome", "blocked").counter().count())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("FAIL_CLOSED: blocked, retry after 1 s, degraded")
    void failClosed() {
        givenRule("payments", FailureMode.FAIL_CLOSED);

        Decision d = service.decide("payments", "alice", 1, null);

        assertThat(d.allowed()).isFalse();
        assertThat(d.degraded()).isTrue();
        assertThat(d.retryAfterMs()).isEqualTo(DecisionService.FAIL_CLOSED_RETRY_MS);
        assertThat(d.remaining()).isZero();
        assertThat(d.limit()).isEqualTo(3);
        assertThat(d.ruleVersion()).isEqualTo(4);
        assertThat(d.resetAtEpochSeconds()).isGreaterThanOrEqualTo(Instant.now().getEpochSecond());
        assertThat(meters.get("throttlekit.redis.errors").tag("reason", "error").counter().count()).isEqualTo(1);
    }

    @Test
    @DisplayName("when Redis answers, nothing is degraded")
    void healthy() {
        givenRule("ok", FailureMode.FAIL_CLOSED);
        doReturn(new Decision(true, 3, 2, 0, 0, 4, false)).when(redisAlgorithm).check(any(), anyString(), anyInt());

        Decision d = service.decide("ok", "alice", 1, null);

        assertThat(d.allowed()).isTrue();
        assertThat(d.degraded()).isFalse();
        assertThat(meters.find("throttlekit.fallback.decisions").counter()).isNull();
    }
}
