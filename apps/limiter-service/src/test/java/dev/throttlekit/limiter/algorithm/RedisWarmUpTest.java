package dev.throttlekit.limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

@DisplayName("Redis warm-up before traffic")
class RedisWarmUpTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    private static LuaRateLimitAlgorithm algorithm(Algorithm type) {
        LuaRateLimitAlgorithm algorithm = mock(LuaRateLimitAlgorithm.class);
        when(algorithm.type()).thenReturn(type);
        return algorithm;
    }

    @Test
    @DisplayName("runs exactly the configured number of script calls, spread over the algorithms, then cleans up")
    void runsTheCalls() {
        LuaRateLimitAlgorithm a = algorithm(Algorithm.TOKEN_BUCKET);
        LuaRateLimitAlgorithm b = algorithm(Algorithm.FIXED_WINDOW);

        new RedisWarmUp(List.of(a, b), redis, 200).start();

        verify(a, times(100)).checkAtKey(anyString(), any(), anyInt(), anyLong());
        verify(b, times(100)).checkAtKey(anyString(), any(), anyInt(), anyLong());
        verify(redis).delete(any(java.util.Collection.class));
    }

    @Test
    @DisplayName("Redis down: stops at the first failure and lets the service start")
    void redisDown() {
        LuaRateLimitAlgorithm a = algorithm(Algorithm.TOKEN_BUCKET);
        when(a.checkAtKey(anyString(), any(), anyInt(), anyLong()))
                .thenThrow(new RedisConnectionFailureException("refused"));

        assertThatCode(() -> new RedisWarmUp(List.of(a), redis, 2_000).start()).doesNotThrowAnyException();

        // Each of the 16 workers stops at its first failure (or sees another worker's), never 2,000 calls.
        verify(a, atMost(16)).checkAtKey(anyString(), any(), anyInt(), anyLong());
        verify(redis, never()).delete(any(java.util.Collection.class));
    }

    @Test
    @DisplayName("0 calls turns it off")
    void disabled() {
        LuaRateLimitAlgorithm a = algorithm(Algorithm.TOKEN_BUCKET);

        new RedisWarmUp(List.of(a), redis, 0).start();

        verify(a, never()).checkAtKey(anyString(), any(), anyInt(), anyLong());
    }
}
