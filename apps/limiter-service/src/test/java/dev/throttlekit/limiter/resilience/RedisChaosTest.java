package dev.throttlekit.limiter.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.ToxiproxyContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.throttlekit.limiter.support.SharedContainers;
import dev.throttlekit.limiter.support.TestApi;
import dev.throttlekit.limiter.support.TestApi.Response;
import dev.throttlekit.limiter.support.TestKeys;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;

/**
 * Phase 4 "done when" (docs/PRODUCT.md §20): killing Redis gives exactly the configured behaviour,
 * recovery is automatic, and the circuit state shows up in metrics.
 *
 * <p>The app talks to its own Redis through Toxiproxy ({@code app → toxiproxy:8666 → redis:6379}), so the
 * test can stop and restart the real Redis container, or inject latency, while the app's Redis address
 * stays the same. The command timeout is the production value (50 ms); only the circuit breaker is sped
 * up (1 s open-state wait, opens after 10 calls) to keep the test short.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "throttlekit.bootstrap-admin-key=" + TestKeys.ADMIN,
        "resilience4j.circuitbreaker.instances.redis.wait-duration-in-open-state=1s",
        "resilience4j.circuitbreaker.instances.redis.sliding-window-size=20",
        "resilience4j.circuitbreaker.instances.redis.minimum-number-of-calls=10"})
// Spring Boot disables metrics export in tests by default; this test asserts on /actuator/prometheus.
@AutoConfigureObservability(tracing = false)
@DisplayName("Phase 4: Redis outage and latency (chaos)")
class RedisChaosTest {

    private static final Logger log = LoggerFactory.getLogger(RedisChaosTest.class);

    private static final Network NETWORK = Network.newNetwork();

    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withNetwork(NETWORK)
            .withNetworkAliases("redis")
            .waitingFor(Wait.forLogMessage(".*Ready to accept connections.*", 1));

    private static final ToxiproxyContainer TOXIPROXY =
            new ToxiproxyContainer(DockerImageName.parse("ghcr.io/shopify/toxiproxy:2.12.0")).withNetwork(NETWORK);

    private static final Proxy PROXY;

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = SharedContainers.POSTGRES;

    static {
        REDIS.start();
        TOXIPROXY.start();
        try {
            PROXY = new ToxiproxyClient(TOXIPROXY.getHost(), TOXIPROXY.getControlPort())
                    .createProxy("redis", "0.0.0.0:8666", "redis:6379");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A real port, not 0: with server.port=0 and management.server.port=0 Spring Boot treats them as the
     * same port and serves no separate management server, so /actuator/prometheus wouldn't be reachable.
     */
    private static final int MANAGEMENT_PORT = freePort();

    @DynamicPropertySource
    static void redisThroughToxiproxy(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.url",
                () -> "redis://" + TOXIPROXY.getHost() + ":" + TOXIPROXY.getMappedPort(8666));
        registry.add("management.server.port", () -> MANAGEMENT_PORT);
    }

    private static int freePort() {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @LocalServerPort
    int port;

    @LocalManagementPort
    int managementPort;

    @Autowired
    RedisGuard guard;

    private TestApi api;
    private String failOpenRule;
    private String failClosedRule;

    @BeforeEach
    void setUp() {
        api = new TestApi(port);
        failOpenRule = createRule("FAIL_OPEN");
        failClosedRule = createRule("FAIL_CLOSED");
        awaitHealthy();
    }

    @Test
    @DisplayName("Redis killed: FAIL_OPEN limits locally, FAIL_CLOSED blocks, circuit opens; Redis back: recovers by itself")
    void redisOutageAndRecovery() {
        REDIS.stop();
        try {
            // FAIL_OPEN: still answered, still limited (limit 4 ÷ 1 node), and marked degraded.
            String id = identity();
            List<Response> open = List.of(check(failOpenRule, id), check(failOpenRule, id), check(failOpenRule, id),
                    check(failOpenRule, id), check(failOpenRule, id));
            assertThat(open).allSatisfy(r -> {
                assertThat(r.status()).as(r.toString()).isEqualTo(200);
                assertThat(r.body().path("degraded").asBoolean()).isTrue();
            });
            assertThat(open.stream().filter(r -> r.body().path("allowed").asBoolean()).count())
                    .as("local fallback limiter: capacity 4").isEqualTo(4);

            // FAIL_CLOSED: blocked, retry in 1 s, degraded.
            Response closed = check(failClosedRule, identity());
            assertThat(closed.status()).isEqualTo(200);
            assertThat(closed.body().path("allowed").asBoolean()).isFalse();
            assertThat(closed.body().path("degraded").asBoolean()).isTrue();
            assertThat(closed.body().path("retryAfterMs").asLong()).isEqualTo(1_000);

            // The circuit opens, and that's visible in metrics and health (without failing health).
            await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(20)).untilAsserted(() -> {
                check(failClosedRule, identity());
                assertThat(guard.circuitState()).isIn(CircuitBreaker.State.OPEN, CircuitBreaker.State.HALF_OPEN);
            });
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                check(failClosedRule, identity());
                assertThat(circuitStateMetric("open") + circuitStateMetric("half_open")).isEqualTo(1.0);
                assertThat(counter("throttlekit_redis_errors_total", "reason", "circuit_open")).isPositive();
            });
            assertThat(counter("throttlekit_fallback_decisions_total", "mode", "FAIL_OPEN")).isPositive();
            assertThat(counter("throttlekit_fallback_decisions_total", "mode", "FAIL_CLOSED")).isPositive();
            assertThat(circuitBreakerHealth()).as("degraded, not down").isNotEqualTo("DOWN");
        } finally {
            REDIS.start();
        }

        long restarted = System.nanoTime();
        awaitHealthy();
        log.info("Recovered {} ms after Redis restarted", (System.nanoTime() - restarted) / 1_000_000);
        assertThat(guard.circuitState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(circuitStateMetric("closed")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("Redis slow (300 ms): checks still answer fast via the failure policy, then recover")
    void redisLatency() throws IOException {
        PROXY.toxics().latency("slow-redis", ToxicDirection.DOWNSTREAM, 300);
        try {
            for (int i = 0; i < 15; i++) {
                long start = System.nanoTime();
                Response r = check(failClosedRule, identity());
                long tookMs = (System.nanoTime() - start) / 1_000_000;

                assertThat(r.status()).isEqualTo(200);
                assertThat(r.body().path("degraded").asBoolean()).isTrue();
                assertThat(tookMs).as("50 ms timeout, not 300 ms of Redis latency").isLessThan(250);
            }
            assertThat(counter("throttlekit_redis_errors_total", "reason", "timeout")).isPositive();
        } finally {
            PROXY.toxics().get("slow-redis").remove();
        }
        awaitHealthy();
    }

    // ---------------------------------------------------------------------------------------- helpers

    private String createRule(String failureMode) {
        String name = "chaos-" + failureMode.toLowerCase().replace('_', '-') + "-" + UUID.randomUUID().toString().substring(0, 6);
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("algorithm", "TOKEN_BUCKET");
        body.put("limitCount", 4);
        body.put("windowSeconds", 3600);
        body.put("failureMode", failureMode);
        Response created = api.post("/v1/rules", TestKeys.ADMIN, body);
        assertThat(created.status()).as(created.toString()).isEqualTo(201);
        return name;
    }

    /** Healthy = Redis answering again (not degraded) and the circuit closed. */
    private void awaitHealthy() {
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
            Response r = check(failClosedRule, identity());
            assertThat(r.body().path("degraded").asBoolean()).as(r.toString()).isFalse();
            assertThat(guard.circuitState()).isEqualTo(CircuitBreaker.State.CLOSED);
        });
    }

    private Response check(String rule, String identity) {
        return api.post("/v1/check", TestKeys.ADMIN, Map.of("ruleId", rule, "identity", identity));
    }

    private static String identity() {
        return "chaos_" + UUID.randomUUID().toString().substring(0, 10);
    }

    private double circuitStateMetric(String state) {
        return metric("resilience4j_circuitbreaker_state", Map.of("name", "redis", "state", state));
    }

    private double counter(String name, String tag, String value) {
        return metric(name, Map.of(tag, value));
    }

    /** Sums every series of {@code name} whose labels include all of {@code labels}. */
    private double metric(String name, Map<String, String> labels) {
        Pattern line = Pattern.compile("^" + Pattern.quote(name) + "\\{([^}]*)\\} (\\S+)$", Pattern.MULTILINE);
        Matcher m = line.matcher(scrape());
        double sum = 0;
        while (m.find()) {
            String found = m.group(1);
            if (labels.entrySet().stream().allMatch(e -> found.contains(e.getKey() + "=\"" + e.getValue() + "\""))) {
                sum += Double.parseDouble(m.group(2));
            }
        }
        return sum;
    }

    private String scrape() {
        return get("/actuator/prometheus");
    }

    private String circuitBreakerHealth() {
        String body = get("/actuator/health/circuitBreakers");
        Matcher m = Pattern.compile("\"status\"\\s*:\\s*\"([A-Z_]+)\"").matcher(body);
        return m.find() ? m.group(1) : body;
    }

    private String get(String path) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + path)).GET().build();
            return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).body();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
