package dev.throttlekit.limiter.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;

import dev.throttlekit.limiter.support.SharedContainers;

/** Issue 019: the management port can require a bearer token, except for health probes. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "spring.data.redis.timeout=2s",
        "throttlekit.management.token=test-management-token"})
@ImportTestcontainers(SharedContainers.class)
@DisplayName("Management port token")
class ManagementTokenTest {

    @LocalManagementPort
    int managementPort;

    @LocalServerPort
    int port;

    private int get(int onPort, String path, String bearer) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + onPort + path));
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    @DisplayName("actuator endpoints need the token; health probes don't")
    void protectsEverythingButHealth() throws Exception {
        assertThat(get(managementPort, "/actuator/circuitbreakers", null)).isEqualTo(401);
        assertThat(get(managementPort, "/actuator/circuitbreakers", "wrong")).isEqualTo(401);
        assertThat(get(managementPort, "/actuator/circuitbreakers", "test-management-token")).isEqualTo(200);
        assertThat(get(managementPort, "/actuator/health", null)).isEqualTo(200);
        assertThat(get(managementPort, "/actuator/health/readiness", null)).isEqualTo(200);
    }

    @Test
    @DisplayName("the decision API on the main port is not affected by it")
    void mainPortUnaffected() throws Exception {
        assertThat(get(port, "/v1/rules", null)).as("still its own 401 (service key), not the management filter").isEqualTo(401);
    }
}
