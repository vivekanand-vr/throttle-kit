package dev.throttlekit.spring;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link ThrottleKitClient} on Spring's {@link RestClient} and the JDK {@link HttpClient}: HTTP/1.1 with
 * keep-alive (the JDK client pools connections), a hard per-check timeout, and no retries (a retry doubles
 * latency on the caller's hot path, and its answer would be stale anyway).
 */
public class RestThrottleKitClient implements ThrottleKitClient {

    private final RestClient rest;
    private final ObjectMapper json;
    private final String checkUri;
    private final long timeoutNanos;

    public RestThrottleKitClient(ThrottleKitProperties properties, ObjectMapper json) {
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(http);
        requestFactory.setReadTimeout(properties.timeout());
        this.rest = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader("Authorization", "Bearer " + properties.apiKey())
                .build();
        this.json = json;
        this.timeoutNanos = properties.timeout().toNanos();
        URI base = URI.create(properties.baseUrl());
        this.checkUri = base.toString().replaceAll("/+$", "") + "/v1/check";
    }

    @Override
    public Decision check(CheckRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ruleId", request.ruleId());
        body.put("identity", request.identity());
        body.put("cost", request.cost());
        if (request.tier() != null) {
            body.put("attributes", Map.of("tier", request.tier()));
        }

        byte[] payload;
        try {
            payload = json.writeValueAsBytes(body);
        } catch (JacksonException e) { // unchecked in Jackson 3
            throw new IllegalStateException("Could not serialise the check request", e);
        }

        long start = System.nanoTime();
        Response response;
        try {
            // Read the raw body inside exchange(): Spring's JDK client applies the read timeout to the body
            // too, and closes the stream when it fires. That I/O error must surface as a timeout, not be
            // mistaken for a malformed body.
            response = rest.post()
                    .uri(checkUri)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .exchange((req, res) -> new Response(res.getStatusCode().value(), res.getBody().readAllBytes()));
        } catch (ResourceAccessException e) {
            if (hasCause(e, HttpTimeoutException.class) || System.nanoTime() - start >= timeoutNanos) {
                throw new ThrottleKitException(ThrottleKitException.Kind.TIMEOUT, "ThrottleKit did not answer in time",
                        0, null, null, e);
            }
            throw new ThrottleKitException(ThrottleKitException.Kind.NETWORK,
                    "Could not reach ThrottleKit: " + e.getMostSpecificCause(), 0, null, null, e);
        }

        JsonNode node = parse(response.body());
        if (response.status() == 200) {
            if (node == null || !node.path("allowed").isBoolean() || !node.path("limit").isNumber()) {
                throw new ThrottleKitException(ThrottleKitException.Kind.INVALID_RESPONSE,
                        "ThrottleKit returned 200 without a decision", 200, null, null, null);
            }
            return new Decision(node.path("allowed").asBoolean(), node.path("limit").asLong(),
                    node.path("remaining").asLong(), node.path("resetAt").asLong(), node.path("retryAfterMs").asLong(),
                    node.path("ruleVersion").asLong(), node.path("degraded").asBoolean());
        }
        String code = node == null ? null : node.path("error").asString(null);
        String message = node == null ? null : node.path("message").asString(null);
        throw new ThrottleKitException(ThrottleKitException.Kind.HTTP,
                "ThrottleKit answered " + response.status() + (message != null ? ": " + message : ""),
                response.status(), code, node == null ? null : node.path("requestId").asString(null), null);
    }

    /**
     * Sends one deliberately invalid check ({@code {}}): ThrottleKit answers 400 without counting anything.
     * That opens the keep-alive connection and loads the HTTP and JSON code paths, so the first real check
     * on a freshly started JVM isn't the one that pays for it.
     */
    @Override
    public void warmUp() {
        try {
            rest.post().uri(checkUri).contentType(MediaType.APPLICATION_JSON).body("{}".getBytes())
                    .exchange((req, res) -> res.getBody().readAllBytes());
        } catch (RuntimeException ignored) {
            // best effort: ThrottleKit may not be up yet
        }
    }

    private record Response(int status, byte[] body) {}

    /** The body as JSON, or null if it's empty or not JSON (then: invalid response, or an error without a code). */
    private JsonNode parse(byte[] body) {
        if (body.length == 0) {
            return null;
        }
        try {
            return json.readTree(body);
        } catch (JacksonException e) { // unchecked in Jackson 3
            return null;
        }
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }
}
