package dev.throttlekit.limiter.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.throttlekit.limiter.support.TestApi.Response;

@DisplayName("POST /v1/check")
class CheckApiTest extends ApiTestBase {

    /** Token bucket with a 1-hour window: no window boundary can land mid-test. */
    private String createRule(int limit, List<Map<String, Object>> overrides) {
        String name = uniqueName("chk");
        Map<String, Object> body = rule(name, "TOKEN_BUCKET", limit, 3600);
        body.put("overrides", overrides);
        assertThat(api.post("/v1/rules", ADMIN_KEY, body).status()).isEqualTo(201);
        return name;
    }

    @Test
    @DisplayName("admits up to the limit, then answers 200 with allowed=false")
    void allowsThenBlocks() {
        String rule = createRule(3, List.of());
        String key = newCheckKey();
        String id = uniqueIdentity();
        long before = Instant.now().getEpochSecond();

        for (int i = 0; i < 3; i++) {
            Response r = api.post("/v1/check", key, check(rule, id));
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body().path("allowed").asBoolean()).isTrue();
            assertThat(r.body().path("remaining").asInt()).isEqualTo(2 - i);
        }
        Response blocked = api.post("/v1/check", key, check(rule, id));

        assertThat(blocked.status()).as("a block is still a successful decision").isEqualTo(200);
        assertThat(blocked.body().path("allowed").asBoolean()).isFalse();
        assertThat(blocked.body().path("limit").asInt()).isEqualTo(3);
        assertThat(blocked.body().path("retryAfterMs").asLong()).isPositive();
        assertThat(blocked.body().path("resetAt").asLong()).isGreaterThan(before);
        assertThat(blocked.body().path("ruleVersion").asLong()).isEqualTo(1);
        assertThat(blocked.body().path("degraded").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("cost uses several units at once")
    void cost() {
        String rule = createRule(5, List.of());
        Response r = api.post("/v1/check", newCheckKey(), Map.of("ruleId", rule, "identity", uniqueIdentity(), "cost", 4));
        assertThat(r.body().path("remaining").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("override order: identity, then tier, then rule default")
    void overrideResolution() {
        String rule = createRule(1, List.of(
                Map.of("match", "tier:enterprise", "limitCount", 5, "windowSeconds", 3600),
                Map.of("match", "key:vip_customer", "limitCount", 10, "windowSeconds", 3600)));
        String key = newCheckKey();

        Response vip = api.post("/v1/check", key, Map.of("ruleId", rule, "identity", "vip_customer",
                "attributes", Map.of("tier", "enterprise")));
        Response enterprise = api.post("/v1/check", key, Map.of("ruleId", rule, "identity", uniqueIdentity(),
                "attributes", Map.of("tier", "enterprise")));
        Response free = api.post("/v1/check", key, check(rule, uniqueIdentity()));

        assertThat(vip.body().path("limit").asInt()).as("identity override wins").isEqualTo(10);
        assertThat(enterprise.body().path("limit").asInt()).as("tier override").isEqualTo(5);
        assertThat(free.body().path("limit").asInt()).as("rule default").isEqualTo(1);
    }

    @Test
    @DisplayName("unknown and disabled rules, and bad input, are errors (not decisions)")
    void errors() {
        String key = newCheckKey();

        Response unknown = api.post("/v1/check", key, check(uniqueName("ghost"), uniqueIdentity()));
        assertThat(unknown.status()).isEqualTo(404);
        assertThat(unknown.error()).isEqualTo("rule_not_found");

        String rule = createRule(3, List.of());
        api.patch("/v1/rules/" + rule + "/enabled", ADMIN_KEY, Map.of("enabled", false));
        Response disabled = api.post("/v1/check", key, check(rule, uniqueIdentity()));
        assertThat(disabled.status()).isEqualTo(409);
        assertThat(disabled.error()).isEqualTo("rule_disabled");

        Response badIdentity = api.post("/v1/check", key, check(rule, "has space"));
        assertThat(badIdentity.status()).isEqualTo(400);
        assertThat(badIdentity.body().path("message").asString()).contains("identity");

        Response hashTagInjection = api.post("/v1/check", key, check(rule, "x}{y"));
        assertThat(hashTagInjection.status()).isEqualTo(400);

        Response zeroCost = api.post("/v1/check", key, Map.of("ruleId", rule, "identity", "a", "cost", 0));
        assertThat(zeroCost.status()).isEqualTo(400);
        assertThat(zeroCost.body().path("message").asString()).contains("cost");

        assertThat(api.post("/v1/check", key, Map.of("identity", "a")).status()).isEqualTo(400);
    }

    @Test
    @DisplayName("needs a service key; CHECK keys can't manage rules")
    void scopes() {
        String rule = createRule(100, List.of());
        String checkKey = newCheckKey();

        Response none = api.post("/v1/check", null, check(rule, "a"));
        assertThat(none.status()).isEqualTo(401);
        assertThat(none.error()).isEqualTo("unauthorized");

        assertThat(api.post("/v1/check", "tk_live_not_a_real_key", check(rule, "a")).status()).isEqualTo(401);
        assertThat(api.post("/v1/check", checkKey, check(rule, "a")).status()).isEqualTo(200);
        assertThat(api.post("/v1/check", ADMIN_KEY, check(rule, "a")).status()).as("ADMIN may check too").isEqualTo(200);

        Response forbidden = api.get("/v1/rules", checkKey);
        assertThat(forbidden.status()).isEqualTo(403);
        assertThat(forbidden.error()).isEqualTo("forbidden");
    }
}
