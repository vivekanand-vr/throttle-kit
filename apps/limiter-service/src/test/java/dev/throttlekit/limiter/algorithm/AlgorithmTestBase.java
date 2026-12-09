package dev.throttlekit.limiter.algorithm;

import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.data.redis.DataRedisTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import dev.throttlekit.limiter.algorithm.lua.LuaScriptExecutor;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * Redis-only Spring slice with the algorithm beans and one Redis container for the whole JVM.
 *
 * <p>The container is started once (not per class with {@code @Container}), so Spring's cached test
 * context never points at a container that has already been stopped.
 */
// The burst tests queue 1,000 scripts on one connection; this suite checks correctness, not latency.
@DataRedisTest(properties = "spring.data.redis.timeout=5s")
@Import(AlgorithmTestBase.AlgorithmBeans.class)
abstract class AlgorithmTestBase {

    /** 2026-01-01T00:00:00Z: aligned to every whole-second window used in the tests. */
    static final long T0 = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli();

    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

    static {
        REDIS.start();
    }

    @TestConfiguration(proxyBeanMethods = false)
    @ComponentScan(basePackageClasses = RateLimitAlgorithm.class)
    static class AlgorithmBeans {

        /** The Redis slice has no metrics auto-configuration; the script executor records timings. */
        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Autowired
    RateLimitAlgorithms algorithms;

    @Autowired
    LuaScriptExecutor executor;

    @Autowired
    StringRedisTemplate redis;

    static EffectiveLimit limit(Algorithm algorithm, int limitCount, int windowSeconds) {
        return limit(algorithm, limitCount, windowSeconds, null);
    }

    static EffectiveLimit limit(Algorithm algorithm, int limitCount, int windowSeconds, Integer burst) {
        return new EffectiveLimit("test-rule", 1, algorithm, limitCount, windowSeconds, burst);
    }

    static String freshIdentity() {
        return "id_" + UUID.randomUUID().toString().substring(0, 12);
    }
}
