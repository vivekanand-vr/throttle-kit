package dev.throttlekit.limiter.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import dev.throttlekit.limiter.support.TestApi.Response;

@DisplayName("Simulator API and decision events")
class SimulateAndEventsApiTest extends ApiTestBase {

    @Autowired
    StringRedisTemplate redis;

    private String createRule(String algorithm, int limit, int window) {
        String name = uniqueName("sim");
        assertThat(api.post("/v1/rules", ADMIN_KEY, rule(name, algorithm, limit, window)).status()).isEqualTo(201);
        return name;
    }

    private Response simulate(String rule, Object body) {
        return api.post("/v1/rules/" + rule + "/simulate", ADMIN_KEY, body);
    }

    @Test
    @DisplayName("the docs' example: sliding window 20/min, 30 requests over 10 s → 20 allowed, first block at #21")
    void docsExample() {
        String rule = createRule("SLIDING_WINDOW", 20, 60);

        Response r = simulate(rule, Map.of("pattern", Map.of("requests", 30, "overSeconds", 10, "shape", "UNIFORM")));

        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        JsonNode body = r.body();
        assertThat(body.path("allowed").asInt()).isEqualTo(20);
        assertThat(body.path("blocked").asInt()).isEqualTo(10);
        assertThat(body.path("firstBlockAt").asInt()).isEqualTo(21);
        assertThat(body.path("timeline")).hasSize(30);
        assertThat(body.path("timeline").get(29).path("tMs").asLong()).isLessThan(10_000);
    }

    @Test
    @DisplayName("boundary attack: a fixed window lets 2× through, the same draft as a sliding window doesn't")
    void boundaryAttack() {
        String rule = createRule("FIXED_WINDOW", 10, 60);
        Map<String, Object> attack = Map.of("requests", 20, "overSeconds", 10, "shape", "BOUNDARY_ATTACK");

        int fixed = simulate(rule, Map.of("pattern", attack)).body().path("allowed").asInt();
        int sliding = simulate(rule, Map.of("pattern", attack, "draft", Map.of("algorithm", "SLIDING_WINDOW")))
                .body().path("allowed").asInt();

        assertThat(fixed).as("fixed window").isEqualTo(20);
        assertThat(sliding).as("sliding window").isEqualTo(10);
    }

    @Test
    @DisplayName("simulating never touches real counters, and leaves no sim: keys behind")
    void isolated() {
        String rule = createRule("TOKEN_BUCKET", 5, 3600);
        simulate(rule, Map.of("pattern", Map.of("requests", 50, "overSeconds", 1, "shape", "BURST_START")));

        Response real = api.post("/v1/check", ADMIN_KEY, check(rule, uniqueIdentity()));
        assertThat(real.body().path("remaining").asInt()).as("full bucket").isEqualTo(4);
        assertThat(redis.keys("sim:{" + rule + ":*")).isEmpty();
    }

    @Test
    @DisplayName("bad drafts and patterns are rejected")
    void validation() {
        String rule = createRule("SLIDING_WINDOW", 10, 60);
        Map<String, Object> ok = Map.of("requests", 5, "overSeconds", 1);

        assertThat(simulate(rule, Map.of("pattern", ok, "draft", Map.of("burst", 5))).status())
                .as("burst on a window algorithm").isEqualTo(400);
        assertThat(simulate(rule, Map.of("pattern", Map.of("requests", 10_001, "overSeconds", 1))).status()).isEqualTo(400);
        assertThat(simulate(rule, Map.of("pattern", Map.of("requests", 5, "overSeconds", 0))).status()).isEqualTo(400);
        assertThat(simulate(rule, Map.of()).status()).isEqualTo(400);
        assertThat(simulate(uniqueName("ghost"), Map.of("pattern", ok)).status()).isEqualTo(404);
    }

    @Test
    @DisplayName("every decision is published to the decisions stream")
    void decisionsReachTheStream() {
        String rule = createRule("TOKEN_BUCKET", 100, 3600);
        String id = uniqueIdentity();

        api.post("/v1/check", ADMIN_KEY, check(rule, id));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(
                redis.opsForStream().range("decisions", Range.unbounded()).stream()
                        .map(e -> e.getValue())
                        .filter(v -> id.equals(v.get("id")))
                        .findFirst())
                .hasValueSatisfying(v -> {
                    assertThat(v.get("rule")).isEqualTo(rule);
                    assertThat(v.get("ok")).isEqualTo("1");
                    assertThat(Long.parseLong((String) v.get("lat_us"))).isPositive();
                }));
    }
}
