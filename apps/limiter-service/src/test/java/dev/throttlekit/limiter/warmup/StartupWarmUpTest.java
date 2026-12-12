package dev.throttlekit.limiter.warmup;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;

import dev.throttlekit.limiter.support.SharedContainers;
import io.micrometer.core.instrument.MeterRegistry;

/** Issue 017: the node warms its HTTP, key and rule paths before it reports ready, and leaves nothing behind. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "spring.data.redis.timeout=2s",
        "throttlekit.warm-up.http-requests=60"})
@ImportTestcontainers(SharedContainers.class)
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Start-up warm-up")
class StartupWarmUpTest {

    @LocalServerPort
    int port;

    @Autowired
    ApplicationAvailability availability;

    @Autowired
    MeterRegistry meters;

    @Test
    @DisplayName("sends its own HTTP requests, which all get a 404 from the real controller, before readiness")
    void warmsUpThroughTheRealHttpStack(CapturedOutput output) {
        assertThat(output.getAll()).contains("Start-up warm-up:").contains("60 of 60 HTTP requests answered");
        assertThat(availability.getReadinessState()).isEqualTo(ReadinessState.ACCEPTING_TRAFFIC);
    }

    @Test
    @DisplayName("leaves nothing behind: the throwaway key is gone, and no decision was counted")
    void leavesNothingBehind() throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/check"))
                        .header("Authorization", "Bearer tk_warmup_not-the-real-one")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"ruleId\":\"warm-up-rule\",\"identity\":\"x\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(meters.find("throttlekit.decisions").tag("rule", "warm-up-rule").counter())
                .as("the 404s happen before a decision is made").isNull();
        assertThat(meters.getMeters()).as("the throwaway rules of DecisionService.warmUp leave no meters")
                .noneMatch(meter -> {
                    String rule = meter.getId().getTag("rule");
                    return rule != null && rule.startsWith("warm-up");
                });
    }
}
