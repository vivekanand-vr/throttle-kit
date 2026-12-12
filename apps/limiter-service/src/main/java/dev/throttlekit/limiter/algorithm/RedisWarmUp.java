package dev.throttlekit.limiter.algorithm;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Runs a burst of real rate-limit scripts before the web server accepts traffic.
 *
 * <p>On a cold JVM the first ~100 checks each took over 50 ms (JIT, Lettuce and Netty warming up). The
 * circuit breaker counts those as slow calls, so a fresh node opened its circuit and answered its first
 * ~5 s of traffic from the failure policy (docs/notes/benchmarks.md). These calls go straight to the scripts,
 * not through {@code RedisGuard}, so they're never recorded by the breaker.
 *
 * <p>Best effort: the first failure (e.g. Redis down at startup) stops it, and the service starts anyway.
 */
@Component
public class RedisWarmUp implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(RedisWarmUp.class);
    private static final int PARALLELISM = 16;
    private static final long MAX_MILLIS = 5_000;

    private final List<LuaRateLimitAlgorithm> algorithms;
    private final StringRedisTemplate redis;
    private final int calls;
    private volatile boolean running;

    public RedisWarmUp(List<LuaRateLimitAlgorithm> algorithms, StringRedisTemplate redis,
            @Value("${throttlekit.redis.warm-up-calls:2000}") int calls) {
        this.algorithms = List.copyOf(algorithms);
        this.redis = redis;
        this.calls = calls;
    }

    @Override
    public void start() {
        running = true;
        if (calls > 0) {
            warmUp();
        }
    }

    void warmUp() {
        String prefix = "warmup:{" + UUID.randomUUID() + "}:";
        AtomicInteger done = new AtomicInteger();
        AtomicBoolean failed = new AtomicBoolean();
        long deadline = System.currentTimeMillis() + MAX_MILLIS;
        long started = System.nanoTime();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> workers = new ArrayList<>();
            for (int w = 0; w < PARALLELISM; w++) {
                workers.add(pool.submit(() -> {
                    while (!failed.get() && System.currentTimeMillis() < deadline) {
                        int i = done.getAndIncrement();
                        if (i >= calls) {
                            return;
                        }
                        LuaRateLimitAlgorithm algorithm = algorithms.get(i % algorithms.size());
                        EffectiveLimit limit = new EffectiveLimit("warmup", 0, algorithm.type(), 100, 60, null);
                        try {
                            algorithm.checkAtKey(prefix + algorithm.type(), limit, 1, System.currentTimeMillis());
                        } catch (RuntimeException e) {
                            if (failed.compareAndSet(false, true)) {
                                log.warn("Redis warm-up stopped after {} calls ({}); the first checks may be slow",
                                        i, e.getMessage());
                            }
                            return;
                        }
                    }
                }));
            }
            for (Future<?> worker : workers) {
                worker.get(MAX_MILLIS + 1_000, TimeUnit.MILLISECONDS);
            }
        } catch (Exception e) {
            log.warn("Redis warm-up did not finish: {}", e.toString());
        }

        if (!failed.get()) {
            cleanUp(prefix);
            log.info("Redis warm-up: {} script calls in {} ms", Math.min(done.get(), calls),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        }
    }

    private void cleanUp(String prefix) {
        try {
            redis.delete(algorithms.stream().map(a -> prefix + a.type()).toList());
        } catch (RuntimeException e) {
            // Keys expire on their own (every script sets a TTL); nothing else to do.
        }
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Well before the embedded web server's phase, so warm-up completes before traffic can arrive. */
    @Override
    public int getPhase() {
        return 0;
    }
}
