package dev.throttlekit.limiter.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.throttlekit.limiter.support.TestApi.Response;

/** Issue 003: a cost larger than the limit can never be admitted, so it is a 400, not an endless 429 loop. */
@DisplayName("POST /v1/check: cost larger than the limit")
class CostExceedsLimitTest extends ApiTestBase {

    private String createRule(String algorithm, int limit, Integer burst, List<Map<String, Object>> overrides) {
        String name = uniqueName("cost");
        Map<String, Object> body = rule(name, algorithm, limit, 3600);
        if (burst != null) {
            body.put("burst", burst);
        }
        body.put("overrides", overrides);
        assertThat(api.post("/v1/rules", ADMIN_KEY, body).status()).isEqualTo(201);
        return name;
    }

    private Response check(String key, String rule, String identity, int cost) {
        return api.post("/v1/check", key, Map.of("ruleId", rule, "identity", identity, "cost", cost));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"TOKEN_BUCKET", "LEAKY_BUCKET", "FIXED_WINDOW", "SLIDING_WINDOW"})
    @DisplayName("cost above the limit: 400 cost_exceeds_limit naming the maximum; cost equal to it: allowed")
    void rejectsOnlyWhatCanNeverFit(String algorithm) {
        String rule = createRule(algorithm, 10, null, List.of());
        String key = newCheckKey();

        Response tooBig = check(key, rule, uniqueIdentity(), 11);
        assertThat(tooBig.status()).isEqualTo(400);
        assertThat(tooBig.error()).isEqualTo("cost_exceeds_limit");
        assertThat(tooBig.body().path("message").asString()).contains("maximum 10");

        Response exactlyTheLimit = check(key, rule, uniqueIdentity(), 10);
        assertThat(exactlyTheLimit.status()).isEqualTo(200);
        assertThat(exactlyTheLimit.body().path("allowed").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("a rejected request doesn't consume anything")
    void rejectedRequestSpendsNothing() {
        String rule = createRule("TOKEN_BUCKET", 10, null, List.of());
        String key = newCheckKey();
        String id = uniqueIdentity();

        assertThat(check(key, rule, id, 50).status()).isEqualTo(400);

        assertThat(check(key, rule, id, 10).body().path("allowed").asBoolean()).as("bucket still full").isTrue();
    }

    @Test
    @DisplayName("buckets use the burst as the capacity")
    void burstIsTheMaximumForBuckets() {
        String rule = createRule("TOKEN_BUCKET", 100, 3, List.of());
        String key = newCheckKey();

        assertThat(check(key, rule, uniqueIdentity(), 4).error()).isEqualTo("cost_exceeds_limit");
        assertThat(check(key, rule, uniqueIdentity(), 3).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("the maximum is the identity's override, not just the rule default")
    void overridesAreRespected() {
        String rule = createRule("FIXED_WINDOW", 10, null, List.of(
                Map.of("match", "key:small_customer", "limitCount", 2, "windowSeconds", 3600)));
        String key = newCheckKey();

        Response small = check(key, rule, "small_customer", 3);
        assertThat(small.status()).isEqualTo(400);
        assertThat(small.error()).isEqualTo("cost_exceeds_limit");
        assertThat(check(key, rule, uniqueIdentity(), 3).status()).as("others still have 10").isEqualTo(200);
    }
}
