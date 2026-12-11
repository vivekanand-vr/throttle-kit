package dev.throttlekit.limiter.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import dev.throttlekit.limiter.config.ThrottleKitProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("Decision event publisher")
class DecisionEventPublisherTest {

    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
    private static final StringRedisTemplate TEMPLATE;

    static {
        REDIS.start();
        TEMPLATE = template(REDIS.getHost(), REDIS.getMappedPort(6379));
    }

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private DecisionEventPublisher publisher;

    @AfterEach
    void stop() {
        if (publisher != null) {
            publisher.stop();
        }
    }

    private static StringRedisTemplate template(String host, int port) {
        LettuceConnectionFactory factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, port));
        factory.afterPropertiesSet();
        factory.start();
        return new StringRedisTemplate(factory);
    }

    private DecisionEventPublisher publisher(StringRedisTemplate redis, String stream, int queueSize, long maxlen) {
        ThrottleKitProperties properties = new ThrottleKitProperties(
                new ThrottleKitProperties.Redis(Duration.ofMillis(50)),
                new ThrottleKitProperties.Rules(Duration.ofSeconds(60), Duration.ofHours(1)),
                new ThrottleKitProperties.Auth(Duration.ofSeconds(60)),
                new ThrottleKitProperties.Fallback(1),
                new ThrottleKitProperties.Events(queueSize, maxlen, stream, 500, "node-a"),
                null);
        publisher = new DecisionEventPublisher(redis, properties, meters);
        return publisher;
    }

    private static DecisionEvent event(String identity, boolean allowed) {
        return new DecisionEvent("public-api", identity, allowed, 7, 2, 812, false, 1_764_932_448_123L);
    }

    private double counter(String name) {
        return meters.get(name).counter().count();
    }

    @Test
    @DisplayName("writes compact entries with every field the aggregator needs")
    void entryFormat() {
        String stream = "decisions-" + UUID.randomUUID();
        publisher(TEMPLATE, stream, 100, 1_000).write(List.of(event("key_8f2a", false)));

        List<MapRecord<String, Object, Object>> entries = TEMPLATE.opsForStream().range(stream, Range.unbounded());
        assertThat(entries).hasSize(1);
        Map<Object, Object> fields = entries.get(0).getValue();
        assertThat(fields).containsExactlyInAnyOrderEntriesOf(Map.of(
                "rule", "public-api", "id", "key_8f2a", "ok", "0", "rem", "7", "cost", "2",
                "lat_us", "812", "deg", "0", "node", "node-a", "ts", "1764932448123"));
    }

    @Test
    @DisplayName("the background thread writes everything that's published")
    void drainsInTheBackground() {
        String stream = "decisions-" + UUID.randomUUID();
        DecisionEventPublisher p = publisher(TEMPLATE, stream, 10_000, 1_000_000);
        p.start();

        for (int i = 0; i < 1_000; i++) {
            p.publish(event("id" + i, i % 3 != 0));
        }

        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(TEMPLATE.opsForStream().size(stream)).isEqualTo(1_000));
        assertThat(counter("throttlekit.decision.events.written")).isEqualTo(1_000);
        assertThat(counter("throttlekit.decision.events.dropped")).isZero();
    }

    @Test
    @DisplayName("publish never blocks: when the queue is full, events are dropped and counted")
    void dropsWhenFull() {
        DecisionEventPublisher p = publisher(TEMPLATE, "decisions-" + UUID.randomUUID(), 5, 1_000);
        // not started: nothing drains the queue

        for (int i = 0; i < 12; i++) {
            p.publish(event("id" + i, true));
        }

        assertThat(p.queued()).isEqualTo(5);
        assertThat(counter("throttlekit.decision.events.dropped")).isEqualTo(7);
    }

    @Test
    @DisplayName("the stream is trimmed to about stream-maxlen")
    void trimsTheStream() {
        String stream = "decisions-" + UUID.randomUUID();
        DecisionEventPublisher p = publisher(TEMPLATE, stream, 10_000, 100);
        for (int batch = 0; batch < 10; batch++) {
            p.write(java.util.stream.IntStream.range(0, 200).mapToObj(i -> event("id" + i, true)).toList());
        }
        // MAXLEN ~ trims in whole internal nodes, so it may keep somewhat more than 100, never 2,000.
        assertThat(TEMPLATE.opsForStream().size(stream)).isLessThan(400);
    }

    @Test
    @DisplayName("Redis unavailable: the batch is dropped and counted, nothing is thrown")
    void redisDown() {
        StringRedisTemplate unreachable = template("127.0.0.1", 1);
        DecisionEventPublisher p = publisher(unreachable, "decisions", 100, 1_000);

        p.write(List.of(event("a", true), event("b", true)));

        assertThat(counter("throttlekit.decision.events.failed")).isEqualTo(2);
        assertThat(counter("throttlekit.decision.events.dropped")).isEqualTo(2);
    }
}
