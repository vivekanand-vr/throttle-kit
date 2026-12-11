package dev.throttlekit.limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Redis key builder")
class RedisKeysTest {

    @Test
    @DisplayName("rule and identity share one hash tag; the algorithm is a suffix")
    void buildsHashTaggedKey() {
        assertThat(RedisKeys.rateLimitKey("public-api-default", "key_8f2a91", Algorithm.TOKEN_BUCKET))
                .isEqualTo("rl:{public-api-default:key_8f2a91}:tb");
    }

    @Test
    @DisplayName("a rule UUID works as the rule part: that is what production keys use (issue 005)")
    void acceptsRuleUuids() {
        String uuid = java.util.UUID.randomUUID().toString();

        assertThat(RedisKeys.rateLimitKey(uuid, "key_8f2a91", Algorithm.SLIDING_WINDOW))
                .isEqualTo("rl:{" + uuid + ":key_8f2a91}:sw");
    }

    @Test
    @DisplayName("IPv4, IPv6 and e-mail-like identities are accepted")
    void acceptsCommonIdentities() {
        assertThat(RedisKeys.rateLimitKey("r", "203.0.113.9", Algorithm.FIXED_WINDOW)).endsWith(":fw");
        assertThat(RedisKeys.rateLimitKey("r", "2001:db8::1", Algorithm.FIXED_WINDOW)).endsWith(":fw");
        assertThat(RedisKeys.rateLimitKey("r", "user@example.com", Algorithm.FIXED_WINDOW)).endsWith(":fw");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a}b", "{x}", "has space", "new\nline", "ünïcode"})
    @DisplayName("identities that could break the hash tag or the key are rejected")
    void rejectsUnsafeIdentities(String identity) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> RedisKeys.rateLimitKey("rule", identity, Algorithm.SLIDING_WINDOW));
    }

    @Test
    @DisplayName("identities longer than 128 characters are rejected")
    void rejectsLongIdentities() {
        assertThat(RedisKeys.rateLimitKey("rule", "a".repeat(128), Algorithm.SLIDING_WINDOW)).isNotNull();
        assertThatIllegalArgumentException()
                .isThrownBy(() -> RedisKeys.rateLimitKey("rule", "a".repeat(129), Algorithm.SLIDING_WINDOW));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Upper", "-leading-dash", "under_score", "with:colon"})
    @DisplayName("rule ids must be lowercase slugs")
    void rejectsBadRuleIds(String ruleId) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> RedisKeys.rateLimitKey(ruleId, "id", Algorithm.SLIDING_WINDOW));
    }
}
