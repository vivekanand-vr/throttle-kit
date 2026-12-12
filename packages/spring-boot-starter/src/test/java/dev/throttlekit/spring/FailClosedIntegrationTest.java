package dev.throttlekit.spring;

import static dev.throttlekit.spring.StarterTestSupport.get;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import dev.throttlekit.spring.MockThrottleKit.Reply;
import dev.throttlekit.spring.StarterTestSupport.Response;

@SpringBootTest(classes = TestApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"throttlekit.api-key=tk_live_test", "throttlekit.on-error=fail-closed"})
@DisplayName("@RateLimit with on-error: fail-closed")
class FailClosedIntegrationTest {

    static final MockThrottleKit THROTTLEKIT = new MockThrottleKit();

    @DynamicPropertySource
    static void throttleKitUrl(DynamicPropertyRegistry registry) {
        registry.add("throttlekit.base-url", THROTTLEKIT::url);
    }

    @LocalServerPort
    int port;

    @BeforeEach
    void reset() {
        THROTTLEKIT.reset();
        TestApp.ERRORS.clear();
    }

    @Test
    @DisplayName("ThrottleKit too slow: 503 with Retry-After: 1")
    void timeoutFailsClosed() {
        THROTTLEKIT.respond = r -> new Reply(200, MockThrottleKit.decision(true, 1, 0), 400);

        Response res = get(port, "/orders", Map.of("X-Api-Key", "alice"));

        assertThat(res.status()).isEqualTo(503);
        assertThat(res.header("Retry-After")).isEqualTo("1");
        assertThat(res.body().path("error").asString()).isEqualTo("limiter_unavailable");
        assertThat(TestApp.ERRORS).hasSize(1);
    }

    @Test
    @DisplayName("ThrottleKit answering with an error: 503 as well")
    void errorFailsClosed() {
        THROTTLEKIT.respond = r -> new Reply(401, MockThrottleKit.error("unauthorized"), 0);
        assertThat(get(port, "/orders", Map.of()).status()).isEqualTo(503);
    }

    @Test
    @DisplayName("a disabled rule still lets requests through")
    void ruleDisabledStillAllows() {
        THROTTLEKIT.respond = r -> new Reply(409, MockThrottleKit.error("rule_disabled"), 0);
        assertThat(get(port, "/orders", Map.of()).status()).isEqualTo(200);
    }
}
