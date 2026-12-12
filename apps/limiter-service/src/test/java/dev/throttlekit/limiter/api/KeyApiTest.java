package dev.throttlekit.limiter.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

import dev.throttlekit.limiter.support.TestApi.Response;

@DisplayName("/v1/keys")
class KeyApiTest extends ApiTestBase {

    @Test
    @DisplayName("the secret is shown once at creation, never in the list")
    void secretShownOnce() {
        String name = uniqueName("orders-svc");
        Response created = api.post("/v1/keys", ADMIN_KEY, Map.of("name", name, "scope", "CHECK"));

        assertThat(created.status()).isEqualTo(201);
        String secret = created.body().path("key").asString();
        assertThat(secret).startsWith("tk_live_").hasSize(51);
        assertThat(created.body().path("keyPrefix").asString()).isEqualTo(secret.substring(0, 12));
        assertThat(created.body().path("scope").asString()).isEqualTo("CHECK");

        JsonNode listed = findByName(name);
        assertThat(listed.has("key")).as("secret must not be listed").isFalse();
        assertThat(listed.path("keyPrefix").asString()).isEqualTo(secret.substring(0, 12));
    }

    @Test
    @DisplayName("a revoked key stops working at once")
    void revoke() {
        Response created = api.post("/v1/keys", ADMIN_KEY, Map.of("name", uniqueName("tmp"), "scope", "CHECK"));
        String secret = created.body().path("key").asString();
        String id = created.body().path("id").asString();
        String anyRule = uniqueName("none");

        assertThat(api.post("/v1/check", secret, check(anyRule, "a")).status())
                .as("authenticated (404 = rule missing, not 401)").isEqualTo(404);

        assertThat(api.post("/v1/keys/" + id + "/revoke", ADMIN_KEY, null).status()).isEqualTo(204);

        assertThat(api.post("/v1/check", secret, check(anyRule, "a")).status()).isEqualTo(401);
        assertThat(findByName(created.body().path("name").asString()).path("revokedAt").asString()).isNotBlank();

        Response again = api.post("/v1/keys/" + id + "/revoke", ADMIN_KEY, null);
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.error()).isEqualTo("key_already_revoked");
        assertThat(api.post("/v1/keys/00000000-0000-0000-0000-000000000000/revoke", ADMIN_KEY, null).status())
                .isEqualTo(404);
        assertThat(api.post("/v1/keys/not-a-uuid/revoke", ADMIN_KEY, null).status()).isEqualTo(400);
    }

    @Test
    @DisplayName("using a key records lastUsedAt (written asynchronously, at most once a minute)")
    void lastUsedAt() {
        String name = uniqueName("used");
        String secret = api.post("/v1/keys", ADMIN_KEY, Map.of("name", name, "scope", "CHECK")).body().path("key").asString();
        assertThat(findByName(name).hasNonNull("lastUsedAt")).as("never used yet").isFalse();

        api.post("/v1/check", secret, check(uniqueName("none"), "a"));

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(findByName(name).path("lastUsedAt").asString()).isNotBlank());
    }

    @Test
    @DisplayName("scope is required and must be CHECK or ADMIN")
    void validation() {
        assertThat(api.post("/v1/keys", ADMIN_KEY, Map.of("name", "x")).status()).isEqualTo(400);
        assertThat(api.post("/v1/keys", ADMIN_KEY, Map.of("name", "x", "scope", "ROOT")).status()).isEqualTo(400);
    }

    private JsonNode findByName(String name) {
        for (JsonNode key : api.get("/v1/keys", ADMIN_KEY).body()) {
            if (name.equals(key.path("name").asString())) {
                return key;
            }
        }
        throw new AssertionError("no key named " + name);
    }
}
