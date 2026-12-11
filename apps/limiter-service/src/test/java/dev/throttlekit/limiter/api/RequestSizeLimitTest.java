package dev.throttlekit.limiter.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.throttlekit.limiter.support.TestApi.Response;

@DisplayName("Request body size limit")
class RequestSizeLimitTest extends ApiTestBase {

    private static String bigCheckBody(int identityLength) {
        return "{\"ruleId\":\"any\",\"identity\":\"" + "a".repeat(identityLength) + "\"}";
    }

    @Test
    @DisplayName("a declared body over 64 KB gets 413 before it is read")
    void declaredLength() {
        Response r = api.post("/v1/check", newCheckKey(), Map.of("ruleId", "any", "identity", "a".repeat(100_000)));

        assertThat(r.status()).isEqualTo(413);
        assertThat(r.error()).isEqualTo("payload_too_large");
    }

    @Test
    @DisplayName("a chunked body (no Content-Length) is cut off at the limit")
    void chunked() throws Exception {
        byte[] body = bigCheckBody(1_000_000).getBytes(StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/check"))
                .header("Authorization", "Bearer " + newCheckKey())
                .header("Content-Type", "application/json")
                // ofInputStream has no known length, so the client sends it chunked.
                .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body)))
                .build();

        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("invalid_request");
    }

    @Test
    @DisplayName("normal requests are unaffected")
    void normal() {
        Response r = api.post("/v1/check", newCheckKey(), check("does-not-exist", uniqueIdentity()));

        assertThat(r.status()).as("reaches the controller: unknown rule").isEqualTo(404);
    }
}
