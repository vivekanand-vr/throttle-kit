package dev.throttlekit.limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.data.redis.core.RedisCallback;

@DisplayName("Lua script execution")
class LuaScriptExecutorTest extends AlgorithmTestBase {

    @Test
    @DisplayName("NOSCRIPT after SCRIPT FLUSH: the script is reloaded and the call still succeeds")
    void reloadsAfterScriptFlush() {
        RateLimitAlgorithm algo = algorithms.get(Algorithm.TOKEN_BUCKET);
        EffectiveLimit limit = limit(Algorithm.TOKEN_BUCKET, 10, 10);
        algo.checkAt(limit, freshIdentity(), 1, T0); // script is cached now

        redis.execute((RedisCallback<Void>) connection -> {
            connection.scriptingCommands().scriptFlush();
            return null;
        });
        long reloadsBefore = executor.noScriptReloads();

        Decision d = algo.checkAt(limit, freshIdentity(), 1, T0);

        assertThat(d.allowed()).isTrue();
        assertThat(executor.noScriptReloads()).isEqualTo(reloadsBefore + 1);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Algorithm.class)
    @DisplayName("production path uses Redis TIME and sets a TTL on the key")
    void productionPathUsesRedisTime(Algorithm type) {
        RateLimitAlgorithm algo = algorithms.get(type);
        EffectiveLimit limit = limit(type, 10, 60);
        String id = freshIdentity();
        long before = Instant.now().getEpochSecond();

        Decision d = algo.check(limit, id, 1);

        assertThat(d.allowed()).isTrue();
        assertThat(d.resetAtEpochSeconds())
                .as("reset is computed from Redis' clock, which runs in sync with ours here")
                .isBetween(before, before + 61);
        Long ttl = redis.getExpire(RedisKeys.rateLimitKey("test-rule", id, type));
        assertThat(ttl).as("idle keys must expire").isPositive();
    }

    @Test
    @DisplayName("each algorithm keeps its own key, so switching algorithm never reads stale state")
    void algorithmsUseSeparateKeys() {
        String id = freshIdentity();
        for (int i = 0; i < 3; i++) {
            algorithms.get(Algorithm.FIXED_WINDOW).checkAt(limit(Algorithm.FIXED_WINDOW, 3, 60), id, 1, T0);
        }
        Decision afterSwitch =
                algorithms.get(Algorithm.SLIDING_WINDOW).checkAt(limit(Algorithm.SLIDING_WINDOW, 3, 60), id, 1, T0);
        assertThat(afterSwitch.allowed()).isTrue();
        assertThat(afterSwitch.remaining()).isEqualTo(2);
    }
}
