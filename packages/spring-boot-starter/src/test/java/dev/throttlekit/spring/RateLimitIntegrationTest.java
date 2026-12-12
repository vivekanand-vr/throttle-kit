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

import tools.jackson.databind.JsonNode;

import dev.throttlekit.spring.MockThrottleKit.Reply;
import dev.throttlekit.spring.StarterTestSupport.Response;

@SpringBootTest(classes = TestApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "throttlekit.api-key=tk_live_test")
@DisplayName("@RateLimit in a Spring MVC app (on-error: fail-open, the default)")
class RateLimitIntegrationTest {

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

    private JsonNode lastCheck() {
        return THROTTLEKIT.requests.get(THROTTLEKIT.requests.size() - 1).body();
    }

    @Test
    @DisplayName("allowed: proceeds, sets X-RateLimit headers, exposes the decision to the handler")
    void allowed() {
        THROTTLEKIT.respond = r -> new Reply(200, MockThrottleKit.decision(true, 63, 0), 0);

        Response res = get(port, "/orders", Map.of("X-Api-Key", "key_8f2a91", "X-Tier", "enterprise"));

        assertThat(res.status()).isEqualTo(200);
        assertThat(res.header("X-RateLimit-Limit")).isEqualTo("100");
        assertThat(res.header("X-RateLimit-Remaining")).isEqualTo("63");
        assertThat(res.header("X-RateLimit-Reset")).isEqualTo("1764932460");
        assertThat(res.body().path("remaining").asInt()).isEqualTo(63);

        MockThrottleKit.Recorded check = THROTTLEKIT.requests.get(0);
        assertThat(check.path()).isEqualTo("/v1/check");
        assertThat(check.authorization()).isEqualTo("Bearer tk_live_test");
        assertThat(check.body().path("ruleId").asString()).isEqualTo("orders");
        assertThat(check.body().path("identity").asString()).isEqualTo("key_8f2a91");
        assertThat(check.body().path("cost").asInt()).isEqualTo(1);
        assertThat(check.body().path("attributes").path("tier").asString()).isEqualTo("enterprise");
    }

    @Test
    @DisplayName("blocked: 429 with Retry-After, even though the app has a catch-all exception handler")
    void blocked() {
        THROTTLEKIT.respond = r -> new Reply(200, MockThrottleKit.decision(false, 0, 11_200), 0);

        Response res = get(port, "/orders", Map.of("X-Api-Key", "alice"));

        assertThat(res.status()).isEqualTo(429);
        assertThat(res.header("Retry-After")).isEqualTo("12");
        assertThat(res.header("X-RateLimit-Remaining")).isEqualTo("0");
        assertThat(res.body().path("error").asString()).isEqualTo("rate_limited");
        assertThat(res.body().path("message").asString()).isEqualTo("Rate limit of 100 exceeded");
        assertThat(res.body().path("retryAfterSeconds").asInt()).isEqualTo(12);
    }

    @Test
    @DisplayName("key from a path variable, and cost from the annotation")
    void keyFromMethodArgument() {
        get(port, "/customers/cust_42", Map.of());
        assertThat(lastCheck().path("ruleId").asString()).isEqualTo("by-customer");
        assertThat(lastCheck().path("identity").asString()).isEqualTo("cust_42");
        assertThat(lastCheck().path("cost").asInt()).isEqualTo(3);
        assertThat(lastCheck().has("attributes")).as("no tier given").isFalse();
    }

    @Test
    @DisplayName("no key: the client's IP; missing header: the shared 'unknown' bucket")
    void defaultKeys() {
        get(port, "/ip", Map.of());
        assertThat(lastCheck().path("identity").asString()).isIn("127.0.0.1", "0:0:0:0:0:0:0:1");

        get(port, "/orders", Map.of());
        assertThat(lastCheck().path("identity").asString()).isEqualTo("unknown");
    }

    @Test
    @DisplayName("identities ThrottleKit would reject are hashed, the same way as the Node SDK")
    void hashesUnusualIdentities() {
        get(port, "/orders", Map.of("X-Api-Key", "Jane Doe <jane@example.com>"));
        String sent = lastCheck().path("identity").asString();
        assertThat(sent).matches("h:[0-9a-f]{64}").isEqualTo(Identities.normalize("Jane Doe <jane@example.com>"));
    }

    @Test
    @DisplayName("a class-level @RateLimit covers every handler; a method-level one wins")
    void classLevel() {
        get(port, "/reports", Map.of());
        assertThat(lastCheck().path("ruleId").asString()).isEqualTo("reports");

        get(port, "/reports/special", Map.of());
        assertThat(lastCheck().path("ruleId").asString()).isEqualTo("special-report");

        int before = THROTTLEKIT.requests.size();
        assertThat(get(port, "/unlimited", Map.of()).status()).isEqualTo(200);
        assertThat(THROTTLEKIT.requests).as("unannotated handlers aren't checked").hasSize(before);
    }

    @Test
    @DisplayName("ThrottleKit too slow: fail-open lets the request through, without headers, and reports it")
    void timeoutFailsOpen() {
        THROTTLEKIT.respond = r -> new Reply(200, MockThrottleKit.decision(true, 1, 0), 400);
        long start = System.nanoTime();

        Response res = get(port, "/orders", Map.of("X-Api-Key", "alice"));

        assertThat(res.status()).isEqualTo(200);
        assertThat(res.header("X-RateLimit-Limit")).isNull();
        assertThat((System.nanoTime() - start) / 1_000_000).as("50 ms timeout, not 400 ms").isLessThan(300);
        assertThat(TestApp.ERRORS).singleElement()
                .satisfies(e -> assertThat(e.kind()).isEqualTo(ThrottleKitException.Kind.TIMEOUT));
    }

    @Test
    @DisplayName("a body that arrives after the timeout is a TIMEOUT, not a malformed response")
    void slowBodyIsATimeout() {
        THROTTLEKIT.respond = r -> new Reply(200, MockThrottleKit.decision(true, 1, 0), 0, 400);

        assertThat(get(port, "/orders", Map.of()).status()).isEqualTo(200);
        assertThat(TestApp.ERRORS).singleElement()
                .satisfies(e -> assertThat(e.kind()).isEqualTo(ThrottleKitException.Kind.TIMEOUT));
    }

    @Test
    @DisplayName("on startup, one throwaway request warms the client up (ThrottleKit answers 400 to it)")
    void warmsUpOnStartup() {
        assertThat(THROTTLEKIT.allRequests).anySatisfy(r -> {
            assertThat(r.path()).isEqualTo("/v1/check");
            assertThat(r.body().isEmpty()).as("body {} : no rule, nothing counted").isTrue();
        });
    }

    @Test
    @DisplayName("misconfiguration (unknown rule): fail-open, reported with ThrottleKit's error code")
    void unknownRule() {
        THROTTLEKIT.respond = r -> new Reply(404, MockThrottleKit.error("rule_not_found"), 0);

        assertThat(get(port, "/orders", Map.of()).status()).isEqualTo(200);
        assertThat(TestApp.ERRORS).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(ThrottleKitException.Kind.HTTP);
            assertThat(e.status()).isEqualTo(404);
            assertThat(e.code()).isEqualTo("rule_not_found");
            assertThat(e.requestId()).isEqualTo("req-mock");
        });
    }

    @Test
    @DisplayName("a rule disabled in ThrottleKit lets requests through without reporting an error")
    void ruleDisabled() {
        THROTTLEKIT.respond = r -> new Reply(409, MockThrottleKit.error("rule_disabled"), 0);
        assertThat(get(port, "/orders", Map.of()).status()).isEqualTo(200);
        assertThat(TestApp.ERRORS).isEmpty();
    }

    @Test
    @DisplayName("a broken key expression is an application bug: it fails the request and never reaches ThrottleKit")
    void brokenExpression() {
        Response res = get(port, "/broken", Map.of());

        assertThat(res.status()).isEqualTo(500);
        assertThat(res.body().path("appError").asString()).contains("@RateLimit expression '#doesNotExist.length()'");
        assertThat(THROTTLEKIT.requests).isEmpty();
    }
}
