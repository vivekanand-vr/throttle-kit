package dev.throttlekit.limiter.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

import dev.throttlekit.limiter.support.TestApi.Response;

@DisplayName("/v1/rules")
class RuleApiTest extends ApiTestBase {

    @Test
    @DisplayName("create, get and list a rule")
    void createGetList() {
        String name = uniqueName("orders");
        Map<String, Object> body = rule(name, "TOKEN_BUCKET", 100, 60);
        body.put("burst", 20);
        body.put("overrides", List.of(Map.of("match", "tier:enterprise", "limitCount", 500, "windowSeconds", 60)));

        Response created = api.post("/v1/rules", ADMIN_KEY, body);

        assertThat(created.status()).isEqualTo(201);
        assertThat(created.header("Location")).isEqualTo("/v1/rules/" + name);
        assertThat(created.header("ETag")).isEqualTo("\"1\"");
        JsonNode rule = created.body();
        assertThat(rule.path("name").asString()).isEqualTo(name);
        assertThat(rule.path("algorithm").asString()).isEqualTo("TOKEN_BUCKET");
        assertThat(rule.path("burst").asInt()).isEqualTo(20);
        assertThat(rule.path("enabled").asBoolean()).as("enabled defaults to true").isTrue();
        assertThat(rule.path("version").asLong()).isEqualTo(1);
        assertThat(rule.path("overrides").get(0).path("match").asString()).isEqualTo("tier:enterprise");
        assertThat(rule.path("id").asString()).isNotBlank();
        assertThat(rule.path("createdAt").asString()).isNotBlank();

        Response fetched = api.get("/v1/rules/" + name, ADMIN_KEY);
        assertThat(fetched.status()).isEqualTo(200);
        assertThat(fetched.body().path("limitCount").asInt()).isEqualTo(100);

        Response all = api.get("/v1/rules", ADMIN_KEY);
        assertThat(all.body().findValuesAsString("name")).contains(name);
    }

    @Test
    @DisplayName("names are unique")
    void duplicateNameConflicts() {
        String name = uniqueName("dup");
        api.post("/v1/rules", ADMIN_KEY, rule(name, "FIXED_WINDOW", 10, 60));

        Response again = api.post("/v1/rules", ADMIN_KEY, rule(name, "FIXED_WINDOW", 10, 60));

        assertThat(again.status()).isEqualTo(409);
        assertThat(again.error()).isEqualTo("rule_exists");
    }

    @Test
    @DisplayName("invalid rules are rejected with a clear message")
    void validation() {
        Map<String, Object> missing = rule(uniqueName("v"), "FIXED_WINDOW", 10, 60);
        missing.remove("limitCount");
        assertInvalid(api.post("/v1/rules", ADMIN_KEY, missing), "limitCount");

        Map<String, Object> burstOnWindow = rule(uniqueName("v"), "SLIDING_WINDOW", 10, 60);
        burstOnWindow.put("burst", 5);
        assertInvalid(api.post("/v1/rules", ADMIN_KEY, burstOnWindow), "burst only applies");

        Map<String, Object> badOverride = rule(uniqueName("v"), "FIXED_WINDOW", 10, 60);
        badOverride.put("overrides", List.of(Map.of("match", "plan:gold", "limitCount", 5, "windowSeconds", 60)));
        assertInvalid(api.post("/v1/rules", ADMIN_KEY, badOverride), "override match");

        Map<String, Object> dupOverride = rule(uniqueName("v"), "FIXED_WINDOW", 10, 60);
        dupOverride.put("overrides", List.of(
                Map.of("match", "tier:gold", "limitCount", 5, "windowSeconds", 60),
                Map.of("match", "tier:gold", "limitCount", 6, "windowSeconds", 60)));
        assertInvalid(api.post("/v1/rules", ADMIN_KEY, dupOverride), "duplicate override");

        assertInvalid(api.post("/v1/rules", ADMIN_KEY, rule("Bad_Name", "FIXED_WINDOW", 10, 60)), "lowercase slug");

        Map<String, Object> unknownField = rule(uniqueName("v"), "FIXED_WINDOW", 10, 60);
        unknownField.put("limt", 5);
        assertInvalid(api.post("/v1/rules", ADMIN_KEY, unknownField), "Unknown field 'limt'");

        assertInvalid(api.post("/v1/rules", ADMIN_KEY, "{not json"), "isn't valid JSON");
    }

    @Test
    @DisplayName("PUT bumps the version; a stale If-Match gets 412 instead of overwriting")
    void optimisticConcurrency() {
        String name = uniqueName("payments");
        api.post("/v1/rules", ADMIN_KEY, rule(name, "SLIDING_WINDOW", 100, 60));

        Response first = api.put("/v1/rules/" + name, ADMIN_KEY, rule(name, "SLIDING_WINDOW", 200, 60),
                Map.of("If-Match", "\"1\""));
        assertThat(first.status()).isEqualTo(200);
        assertThat(first.header("ETag")).isEqualTo("\"2\"");
        assertThat(first.body().path("limitCount").asInt()).isEqualTo(200);

        Response stale = api.put("/v1/rules/" + name, ADMIN_KEY, rule(name, "SLIDING_WINDOW", 300, 60),
                Map.of("If-Match", "\"1\""));
        assertThat(stale.status()).isEqualTo(412);
        assertThat(stale.error()).isEqualTo("version_mismatch");
        assertThat(api.get("/v1/rules/" + name, ADMIN_KEY).body().path("limitCount").asInt())
                .as("the stale write changed nothing").isEqualTo(200);

        Response unconditional = api.put("/v1/rules/" + name, ADMIN_KEY, rule(name, "SLIDING_WINDOW", 300, 60), Map.of());
        assertThat(unconditional.body().path("version").asLong()).isEqualTo(3);

        Response rename = api.put("/v1/rules/" + name, ADMIN_KEY, rule(name + "-x", "SLIDING_WINDOW", 300, 60), Map.of());
        assertThat(rename.status()).isEqualTo(400);
        assertThat(rename.body().path("message").asString()).contains("can't be changed");

        assertThat(api.put("/v1/rules/" + uniqueName("missing"), ADMIN_KEY, rule("x", "FIXED_WINDOW", 1, 1), Map.of())
                .status()).isEqualTo(400); // name mismatch is checked first
    }

    @Test
    @DisplayName("enable/disable and delete, all recorded in the audit log")
    void lifecycleIsAudited() {
        String name = uniqueName("login");
        api.post("/v1/rules", ADMIN_KEY, rule(name, "TOKEN_BUCKET", 10, 60));
        api.put("/v1/rules/" + name, ADMIN_KEY, rule(name, "TOKEN_BUCKET", 20, 60), Map.of());

        Response disabled = api.patch("/v1/rules/" + name + "/enabled", ADMIN_KEY, Map.of("enabled", false));
        assertThat(disabled.status()).isEqualTo(200);
        assertThat(disabled.body().path("enabled").asBoolean()).isFalse();
        assertThat(disabled.body().path("version").asLong()).isEqualTo(3);

        assertThat(api.delete("/v1/rules/" + name, ADMIN_KEY).status()).isEqualTo(204);
        Response gone = api.get("/v1/rules/" + name, ADMIN_KEY);
        assertThat(gone.status()).isEqualTo(404);
        assertThat(gone.error()).isEqualTo("rule_not_found");

        JsonNode audit = api.get("/v1/audit?ruleId=" + name, ADMIN_KEY).body();
        assertThat(audit.findValuesAsString("action")).containsExactly("DELETED", "DISABLED", "UPDATED", "CREATED");
        assertThat(audit.findValuesAsString("actor")).containsOnly("bootstrap-admin");
        JsonNode updated = audit.get(2).path("diff");
        assertThat(updated.path("limitCount").get(0).asInt()).isEqualTo(10);
        assertThat(updated.path("limitCount").get(1).asInt()).isEqualTo(20);
        assertThat(audit.get(0).path("diff").path("before").path("limitCount").asInt()).isEqualTo(20);
    }

    @Test
    @DisplayName("errors carry the request id that is echoed in X-Request-Id")
    void errorsCarryRequestId() {
        Response missing = api.send("GET", "/v1/rules/" + uniqueName("nope"), ADMIN_KEY, null,
                Map.of("X-Request-Id", "trace-abc-123"));

        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.header("X-Request-Id")).isEqualTo("trace-abc-123");
        assertThat(missing.body().path("requestId").asString()).isEqualTo("trace-abc-123");
    }

    private static void assertInvalid(Response response, String messageFragment) {
        assertThat(response.status()).as(response.toString()).isEqualTo(400);
        assertThat(response.error()).isEqualTo("invalid_request");
        assertThat(response.body().path("message").asString()).contains(messageFragment);
    }
}
