package dev.throttlekit.limiter.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

import dev.throttlekit.limiter.LimiterApplication;
import dev.throttlekit.limiter.support.SharedContainers;
import dev.throttlekit.limiter.support.TestApi;
import dev.throttlekit.limiter.support.TestApi.Response;

/**
 * Phase 3 "done when" (docs/PRODUCT.md §20): changing a rule via the API changes behaviour on
 * <b>two running instances within 1 second</b>.
 *
 * <p>Node A is this test's application context. Node B is a second, independent app started here,
 * sharing the same Postgres and Redis, exactly like two limiter nodes in production. Changes are made
 * on A and observed on B, so they can only arrive through Redis pub/sub.
 */
@DisplayName("Phase 3: rule changes reach every node within 1 s")
class RulePropagationTest extends ApiTestBase {

    private static final Logger log = LoggerFactory.getLogger(RulePropagationTest.class);
    private static final Duration WITHIN = Duration.ofSeconds(1);

    private static ConfigurableApplicationContext nodeB;
    private static TestApi apiB;

    @BeforeAll
    static void startSecondNode() {
        // Command-line args, not .properties(): those are defaults and application.yml would override them.
        nodeB = new SpringApplicationBuilder(LimiterApplication.class).run(
                "--server.port=0",
                "--management.server.port=0",
                "--spring.datasource.url=" + SharedContainers.POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + SharedContainers.POSTGRES.getUsername(),
                "--spring.datasource.password=" + SharedContainers.POSTGRES.getPassword(),
                "--spring.data.redis.url=" + SharedContainers.redisUrl(),
                "--throttlekit.bootstrap-admin-key=" + ADMIN_KEY);
        apiB = new TestApi(((WebServerApplicationContext) nodeB).getWebServer().getPort());
    }

    @AfterAll
    static void stopSecondNode() {
        if (nodeB != null) {
            nodeB.close();
        }
    }

    @Test
    @DisplayName("update on node A → node B applies the new limit within 1 s")
    void updatePropagates() {
        String rule = uniqueName("prop");
        api.post("/v1/rules", ADMIN_KEY, rule(rule, "TOKEN_BUCKET", 2, 3600));
        assertThat(limitOnB(rule)).as("node B has cached version 1").isEqualTo(2);

        long start = System.nanoTime();
        api.put("/v1/rules/" + rule, ADMIN_KEY, rule(rule, "TOKEN_BUCKET", 50, 3600), Map.of());

        await().atMost(WITHIN).pollInterval(Duration.ofMillis(10))
                .untilAsserted(() -> assertThat(limitOnB(rule)).isEqualTo(50));
        log.info("Rule update visible on node B after {} ms", (System.nanoTime() - start) / 1_000_000);
    }

    @Test
    @DisplayName("disable and delete on node A take effect on node B within 1 s")
    void disableAndDeletePropagate() {
        String rule = uniqueName("prop");
        api.post("/v1/rules", ADMIN_KEY, rule(rule, "SLIDING_WINDOW", 10, 3600));
        assertThat(checkOnB(rule).status()).isEqualTo(200);

        api.patch("/v1/rules/" + rule + "/enabled", ADMIN_KEY, Map.of("enabled", false));
        await().atMost(WITHIN).pollInterval(Duration.ofMillis(10))
                .untilAsserted(() -> assertThat(checkOnB(rule).error()).isEqualTo("rule_disabled"));

        api.delete("/v1/rules/" + rule, ADMIN_KEY);
        await().atMost(WITHIN).pollInterval(Duration.ofMillis(10))
                .untilAsserted(() -> assertThat(checkOnB(rule).error()).isEqualTo("rule_not_found"));
    }

    @Test
    @DisplayName("a rule created on node A is usable on node B even if B looked it up (and missed) before")
    void createReplacesCachedMiss() {
        String rule = uniqueName("prop");
        assertThat(checkOnB(rule).error()).as("B caches the miss").isEqualTo("rule_not_found");

        api.post("/v1/rules", ADMIN_KEY, rule(rule, "FIXED_WINDOW", 7, 3600));

        AtomicReference<Response> last = new AtomicReference<>();
        await().atMost(WITHIN).pollInterval(Duration.ofMillis(10)).untilAsserted(() -> {
            last.set(checkOnB(rule));
            assertThat(last.get().status()).isEqualTo(200);
        });
        assertThat(last.get().body().path("limit").asInt()).isEqualTo(7);
    }

    @Test
    @DisplayName("a key revoked on node A is rejected by node B within 1 s")
    void revocationPropagates() {
        Response created = api.post("/v1/keys", ADMIN_KEY, Map.of("name", uniqueName("svc"), "scope", "CHECK"));
        String secret = created.body().path("key").asString();
        assertThat(apiB.post("/v1/check", secret, check(uniqueName("x"), "a")).status())
                .as("node B has cached the key as valid").isEqualTo(404);

        api.post("/v1/keys/" + created.body().path("id").asString() + "/revoke", ADMIN_KEY, null);

        await().atMost(WITHIN).pollInterval(Duration.ofMillis(10))
                .untilAsserted(() -> assertThat(apiB.post("/v1/check", secret, check(uniqueName("x"), "a")).status())
                        .isEqualTo(401));
    }

    private static Response checkOnB(String rule) {
        return apiB.post("/v1/check", ADMIN_KEY, check(rule, uniqueIdentity()));
    }

    private static int limitOnB(String rule) {
        Response r = checkOnB(rule);
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return r.body().path("limit").asInt();
    }
}
