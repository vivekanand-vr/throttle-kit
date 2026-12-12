package dev.throttlekit.limiter.warmup;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

import dev.throttlekit.limiter.algorithm.Decision;
import dev.throttlekit.limiter.api.CheckResponse;
import dev.throttlekit.limiter.auth.ServiceKeyAuthenticator;
import dev.throttlekit.limiter.decision.DecisionService;
import dev.throttlekit.limiter.rules.RuleCache;

/**
 * Warms the parts of a check that a fresh JVM runs slowly (issue 017): the first authenticated request used to
 * take 150-250 ms (Postgres key lookup, class loading, Jackson, the controller), against the SDK's 50 ms timeout,
 * so the first checks after every deploy failed open.
 *
 * <p>Runs after the web server has started and <b>before</b> Spring Boot reports readiness, so an orchestrator
 * that waits for {@code /actuator/health/readiness} sends no traffic to a cold node. It:
 * <ol>
 *   <li>preloads every rule into the cache;</li>
 *   <li>sends real HTTP requests to its own port with a throwaway key that exists only in this process's
 *       memory, for a rule name that doesn't exist, so the request travels through Tomcat, the filters, key
 *       lookup, JSON parsing, validation and the controller, and ends in a 404 without touching a counter, a
 *       decision metric or a decision event;</li>
 *   <li>serialises a sample response, which the 404 path doesn't;</li>
 *   <li>runs the real decision path (Redis script, metrics) on throwaway in-memory rules, with no event and no
 *       lasting meter (`DecisionService.warmUp`).</li>
 * </ol>
 * The Redis side is warmed earlier by {@code RedisWarmUp}. Best effort: any failure is logged and start-up goes on.
 */
@Component
public class StartupWarmUp implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupWarmUp.class);
    private static final int PARALLELISM = 8;
    private static final Duration MAX_TIME = Duration.ofSeconds(5);

    private final ApplicationContext context;
    private final RuleCache rules;
    private final ServiceKeyAuthenticator authenticator;
    private final DecisionService decisions;
    private final ObjectMapper json;
    private final int requests;

    public StartupWarmUp(ApplicationContext context, RuleCache rules, ServiceKeyAuthenticator authenticator,
            DecisionService decisions, ObjectMapper json, @Value("${throttlekit.warm-up.http-requests:300}") int requests) {
        this.context = context;
        this.rules = rules;
        this.authenticator = authenticator;
        this.decisions = decisions;
        this.json = json;
        this.requests = requests;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (requests <= 0 || !(context instanceof WebServerApplicationContext web) || web.getWebServer() == null) {
            return;
        }
        long started = System.nanoTime();
        int loaded = rules.preload();

        String secret = "tk_warmup_" + UUID.randomUUID();
        authenticator.admitForWarmUp(secret);
        int answered;
        try {
            answered = sendRequests(web.getWebServer().getPort(), secret);
            warmSerialisation();
            decisions.warmUp(100);
        } finally {
            authenticator.forget(secret);
        }
        log.info("Start-up warm-up: {} rules preloaded, {} of {} HTTP requests answered, {} ms", loaded, answered,
                requests, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
    }

    private int sendRequests(int port, String secret) {
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2)).build();
        URI uri = URI.create("http://127.0.0.1:" + port + "/v1/check");
        AtomicInteger answered = new AtomicInteger();
        AtomicInteger next = new AtomicInteger();
        long deadline = System.nanoTime() + MAX_TIME.toNanos();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> workers = new ArrayList<>();
            for (int w = 0; w < PARALLELISM; w++) {
                workers.add(pool.submit(() -> {
                    int i;
                    while (System.nanoTime() < deadline && (i = next.getAndIncrement()) < requests) {
                        try {
                            HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(2))
                                    .header("Authorization", "Bearer " + secret)
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(
                                            "{\"ruleId\":\"warm-up-rule\",\"identity\":\"warm-up-" + i + "\",\"cost\":1}"))
                                    .build();
                            HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
                            if (response.statusCode() == 404) {
                                answered.incrementAndGet();
                            }
                        } catch (java.io.IOException e) {
                            return;
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }));
            }
            for (Future<?> worker : workers) {
                worker.get(MAX_TIME.toSeconds() + 2, TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            log.warn("HTTP warm-up did not finish: {}", e.toString());
        }
        return answered.get();
    }

    /** What a successful check writes: the 404 path never serialises one. */
    private void warmSerialisation() {
        try {
            Decision sample = new Decision(true, 100, 99, 0, System.currentTimeMillis() / 1000, 1, false);
            for (int i = 0; i < 200; i++) {
                json.writeValueAsString(CheckResponse.from(sample));
            }
        } catch (Exception e) {
            log.debug("Serialisation warm-up skipped: {}", e.toString());
        }
    }
}
