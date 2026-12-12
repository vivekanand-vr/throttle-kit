package dev.throttlekit.limiter.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.throttlekit.limiter.algorithm.Decision;
import dev.throttlekit.limiter.algorithm.RateLimitAlgorithm;
import dev.throttlekit.limiter.algorithm.RateLimitAlgorithms;
import dev.throttlekit.limiter.config.ThrottleKitProperties;
import dev.throttlekit.limiter.events.DecisionEventPublisher;
import dev.throttlekit.limiter.resilience.LocalFallbackLimiter;
import dev.throttlekit.limiter.resilience.RedisGuard;
import dev.throttlekit.limiter.rules.RuleCache;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** Issue 017: the start-up warm-up runs the real decision path and leaves nothing behind. */
@DisplayName("DecisionService.warmUp")
class DecisionWarmUpTest {

    private final RateLimitAlgorithms algorithms = mock(RateLimitAlgorithms.class);
    private final RateLimitAlgorithm algorithm = mock(RateLimitAlgorithm.class);
    private final DecisionEventPublisher events = mock(DecisionEventPublisher.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final DecisionService service;

    DecisionWarmUpTest() {
        ThrottleKitProperties properties = new ThrottleKitProperties(
                new ThrottleKitProperties.Redis(Duration.ofMillis(50)),
                new ThrottleKitProperties.Rules(Duration.ofSeconds(60), Duration.ofHours(1)),
                new ThrottleKitProperties.Auth(Duration.ofSeconds(60)),
                new ThrottleKitProperties.Fallback(1),
                new ThrottleKitProperties.Events(10, 10, "decisions", 10, "test-node"),
                null);
        service = new DecisionService(mock(RuleCache.class), algorithms,
                new RedisGuard(CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(), meters),
                new LocalFallbackLimiter(properties), new DecisionMetrics(meters), events);
        when(algorithms.get(any())).thenReturn(algorithm);
        when(algorithm.check(any(), anyString(), anyInt())).thenReturn(new Decision(true, 1_000_000, 999_999, 0, 0, 1, false));
    }

    @Test
    @DisplayName("runs every algorithm's decision path, publishes no event, and leaves no meter behind")
    void warmsUpWithoutSideEffects() {
        service.warmUp(10);

        verify(algorithm, times(40)).check(any(), anyString(), anyInt()); // 4 algorithms x 10
        verify(events, never()).publish(any());
        assertThat(meters.getMeters()).noneMatch(meter -> {
            String rule = meter.getId().getTag("rule");
            return rule != null && rule.startsWith("warm-up-");
        });
    }
}
