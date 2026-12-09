package dev.throttlekit.limiter.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.throttlekit.limiter.algorithm.Algorithm;
import dev.throttlekit.limiter.algorithm.EffectiveLimit;

@DisplayName("Override resolution")
class OverrideResolverTest {

    private final Rule rule = new Rule(UUID.randomUUID(), "api", null, Algorithm.TOKEN_BUCKET, 100, 60, 20,
            FailureMode.FAIL_OPEN, true, 7, Instant.now(), Instant.now(), Rule.byMatch(List.of(
                    new RuleOverride("tier:enterprise", 500, 60, 50),
                    new RuleOverride("key:vip", 1000, 60, null))));

    @Test
    @DisplayName("identity override beats tier override")
    void identityFirst() {
        EffectiveLimit limit = OverrideResolver.resolve(rule, "vip", "enterprise");
        assertThat(limit.limitCount()).isEqualTo(1000);
        assertThat(limit.burst()).as("override burst replaces the rule's").isNull();
    }

    @Test
    @DisplayName("tier override when there's no identity override")
    void tierSecond() {
        assertThat(OverrideResolver.resolve(rule, "someone", "enterprise").limitCount()).isEqualTo(500);
    }

    @Test
    @DisplayName("rule default otherwise; version and algorithm always come from the rule")
    void defaultLast() {
        EffectiveLimit limit = OverrideResolver.resolve(rule, "someone", null);
        assertThat(limit.limitCount()).isEqualTo(100);
        assertThat(limit.burst()).isEqualTo(20);
        assertThat(limit.ruleVersion()).isEqualTo(7);
        assertThat(limit.algorithm()).isEqualTo(Algorithm.TOKEN_BUCKET);
        assertThat(OverrideResolver.resolve(rule, "someone", "free").limitCount()).isEqualTo(100);
    }
}
