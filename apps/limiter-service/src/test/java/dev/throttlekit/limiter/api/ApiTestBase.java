package dev.throttlekit.limiter.api;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;

import dev.throttlekit.limiter.support.SharedContainers;
import dev.throttlekit.limiter.support.TestKeys;
import dev.throttlekit.limiter.support.TestApi;

/** The real app on a random port, backed by {@link SharedContainers}, with a known bootstrap ADMIN key. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "throttlekit.bootstrap-admin-key=" + ApiTestBase.ADMIN_KEY,
        "spring.data.redis.timeout=2s"})
@ImportTestcontainers(SharedContainers.class)
abstract class ApiTestBase {

    static final String ADMIN_KEY = TestKeys.ADMIN;

    @LocalServerPort
    int port;

    TestApi api;

    @BeforeEach
    void client() {
        api = new TestApi(port);
    }

    static String uniqueName(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    static String uniqueIdentity() {
        return "id_" + UUID.randomUUID().toString().substring(0, 12);
    }

    /** A valid rule body; tests tweak fields as needed. */
    static Map<String, Object> rule(String name, String algorithm, int limitCount, int windowSeconds) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("description", "test rule");
        body.put("algorithm", algorithm);
        body.put("limitCount", limitCount);
        body.put("windowSeconds", windowSeconds);
        body.put("failureMode", "FAIL_OPEN");
        body.put("overrides", List.of());
        return body;
    }

    static Map<String, Object> check(String ruleId, String identity) {
        return Map.of("ruleId", ruleId, "identity", identity);
    }

    /** Creates a CHECK-scope key and returns its secret. */
    String newCheckKey() {
        return api.post("/v1/keys", ADMIN_KEY, Map.of("name", uniqueName("svc"), "scope", "CHECK"))
                .body().path("key").asString();
    }
}
