package dev.throttlekit.spring;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/** A fake ThrottleKit on the JDK's built-in HTTP server: records checks, answers with whatever {@link #respond} says. */
final class MockThrottleKit {

    record Reply(int status, Object body, long delayMs, long bodyDelayMs) {
        Reply(int status, Object body, long delayMs) {
            this(status, body, delayMs, 0);
        }
    }

    record Recorded(String path, String authorization, JsonNode body) {}

    private static final ObjectMapper JSON = new ObjectMapper();

    final List<Recorded> requests = new CopyOnWriteArrayList<>();
    /** Every request since start, never cleared (e.g. to see the startup warm-up). */
    final List<Recorded> allRequests = new CopyOnWriteArrayList<>();
    volatile Function<Recorded, Reply> respond = r -> new Reply(200, decision(true, 99, 0), 0);
    private final HttpServer server;

    MockThrottleKit() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            Recorded recorded = new Recorded(exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    JSON.readTree(exchange.getRequestBody().readAllBytes()));
            requests.add(recorded);
            allRequests.add(recorded);
            Reply reply = respond.apply(recorded);
            if (reply.delayMs() > 0) {
                try {
                    Thread.sleep(reply.delayMs());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] bytes = JSON.writeValueAsString(reply.body()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            try {
                exchange.sendResponseHeaders(reply.status(), bytes.length);
                exchange.getResponseBody().flush();
                if (reply.bodyDelayMs() > 0) {
                    Thread.sleep(reply.bodyDelayMs()); // headers already sent: only the body is late
                }
                exchange.getResponseBody().write(bytes);
            } catch (IOException clientGone) {
                // the client timed out and hung up: fine
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void reset() {
        requests.clear();
        respond = r -> new Reply(200, decision(true, 99, 0), 0);
    }

    static Map<String, Object> decision(boolean allowed, long remaining, long retryAfterMs) {
        return Map.of("allowed", allowed, "limit", 100, "remaining", remaining, "resetAt", 1_764_932_460L,
                "retryAfterMs", retryAfterMs, "ruleVersion", 7, "degraded", false);
    }

    static Map<String, Object> error(String code) {
        return Map.of("error", code, "message", code + " (mock)", "requestId", "req-mock");
    }
}
