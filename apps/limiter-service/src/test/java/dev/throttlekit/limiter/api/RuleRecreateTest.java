package dev.throttlekit.limiter.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.throttlekit.limiter.support.TestApi.Response;

/** Issue 005: a rule deleted and created again under the same name must not inherit the old counters. */
@DisplayName("Deleting and re-creating a rule")
class RuleRecreateTest extends ApiTestBase {

    private Response check(String key, String rule, String identity) {
        return api.post("/v1/check", key, check(rule, identity));
    }

    @Test
    @DisplayName("starts with fresh counters: an identity that was blocked is allowed again")
    void freshCountersAfterRecreate() {
        String name = uniqueName("recreate");
        String key = newCheckKey();
        String id = uniqueIdentity();
        Map<String, Object> body = rule(name, "FIXED_WINDOW", 2, 3600); // a long window: the old counters would outlive the delete

        assertThat(api.post("/v1/rules", ADMIN_KEY, body).status()).isEqualTo(201);
        assertThat(check(key, name, id).body().path("allowed").asBoolean()).isTrue();
        assertThat(check(key, name, id).body().path("allowed").asBoolean()).isTrue();
        assertThat(check(key, name, id).body().path("allowed").asBoolean()).as("limit of 2 reached").isFalse();

        assertThat(api.delete("/v1/rules/" + name, ADMIN_KEY).status()).isEqualTo(204);
        assertThat(api.post("/v1/rules", ADMIN_KEY, body).status()).isEqualTo(201);

        // The node refreshes its rule cache in the background after a change, so allow it a moment. Before the
        // fix this never became true: the old rule's counters were still there under the same name.
        await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
            Response r = check(key, name, id);
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body().path("allowed").asBoolean()).as("fresh counters").isTrue();
        });
    }
}
