package dev.throttlekit.limiter.events;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions;
import org.springframework.data.redis.connection.stream.ByteRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import dev.throttlekit.limiter.config.ThrottleKitProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Sends every decision to the {@code decisions} Redis Stream for the aggregator (docs/PRODUCT.md §6.4 step 8),
 * <b>without ever slowing a decision down</b>:
 *
 * <ul>
 *   <li>{@link #publish} only offers to a bounded in-memory queue; if it's full, the event is dropped and
 *       counted ({@code throttlekit_decision_events_dropped_total}).</li>
 *   <li>One background thread drains up to {@code batch-size} events at a time and writes them as one
 *       pipelined round of {@code XADD ... MAXLEN ~ stream-maxlen}.</li>
 *   <li>If Redis is down, the batch is dropped and counted; analytics are best-effort by design (D11).</li>
 * </ul>
 */
@Component
public class DecisionEventPublisher implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(DecisionEventPublisher.class);
    private static final long WARN_INTERVAL_MS = 10_000;

    private final StringRedisTemplate redis;
    private final byte[] streamKey;
    private final XAddOptions trim;
    private final int batchSize;
    private final String node;
    private final BlockingQueue<DecisionEvent> queue;
    private final Counter dropped;
    private final Counter failed;
    private final Counter written;

    private volatile Thread drainer;
    private volatile boolean running;
    private long lastWarned;

    public DecisionEventPublisher(StringRedisTemplate redis, ThrottleKitProperties properties, MeterRegistry meters) {
        ThrottleKitProperties.Events events = properties.events();
        this.redis = redis;
        this.streamKey = events.streamKey().getBytes(StandardCharsets.UTF_8);
        // approximateTrimming(true) is "MAXLEN ~": Redis trims whole stream nodes, much cheaper than exact trimming. Spring
        // Data Redis 4.0 deprecates the method without offering a replacement yet, so it is kept on purpose.
        @SuppressWarnings("deprecation")
        XAddOptions approximate = XAddOptions.maxlen(events.streamMaxlen()).approximateTrimming(true);
        this.trim = approximate;
        this.batchSize = events.batchSize();
        this.node = events.nodeId();
        this.queue = new ArrayBlockingQueue<>(events.queueSize());
        this.dropped = Counter.builder("throttlekit.decision.events.dropped")
                .description("Decision events not sent to the stream (queue full or Redis unavailable)")
                .register(meters);
        this.failed = Counter.builder("throttlekit.decision.events.failed")
                .description("Decision events lost because writing the batch to Redis failed")
                .register(meters);
        this.written = Counter.builder("throttlekit.decision.events.written")
                .description("Decision events written to the stream")
                .register(meters);
        Gauge.builder("throttlekit.decision.events.queued", queue, BlockingQueue::size)
                .description("Decision events waiting to be written")
                .register(meters);
    }

    /** Never blocks: if the queue is full the event is dropped. */
    public void publish(DecisionEvent event) {
        if (!queue.offer(event)) {
            dropped.increment();
        }
    }

    @Override
    public void start() {
        running = true;
        drainer = Thread.ofPlatform().daemon().name("decision-events").start(this::drainLoop);
    }

    @Override
    public void stop() {
        running = false;
        Thread t = drainer;
        if (t != null) {
            t.interrupt();
            try {
                t.join(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void drainLoop() {
        List<DecisionEvent> batch = new ArrayList<>(batchSize);
        while (running) {
            try {
                DecisionEvent first = queue.poll(200, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                batch.add(first);
                queue.drainTo(batch, batchSize - 1);
                write(batch);
            } catch (InterruptedException e) {
                break;
            } finally {
                batch.clear();
            }
        }
        // shutting down: one last attempt for whatever is queued
        queue.drainTo(batch);
        if (!batch.isEmpty()) {
            write(batch);
        }
    }

    /** Package-private for tests: writes one batch synchronously. */
    void write(List<DecisionEvent> batch) {
        try {
            redis.executePipelined((RedisCallback<Object>) connection -> {
                for (DecisionEvent e : batch) {
                    connection.streamCommands().xAdd(toRecord(e), trim);
                }
                return null;
            });
            written.increment(batch.size());
        } catch (RuntimeException e) {
            failed.increment(batch.size());
            dropped.increment(batch.size());
            long now = System.currentTimeMillis();
            if (now - lastWarned > WARN_INTERVAL_MS) {
                lastWarned = now;
                log.warn("Could not write {} decision events to Redis ({}); dropping them", batch.size(), e.getMessage());
            }
        }
    }

    private ByteRecord toRecord(DecisionEvent e) {
        Map<byte[], byte[]> fields = new LinkedHashMap<>(16);
        put(fields, "rule", e.rule());
        put(fields, "id", e.identity());
        put(fields, "ok", e.allowed() ? "1" : "0");
        put(fields, "rem", Long.toString(e.remaining()));
        put(fields, "cost", Integer.toString(e.cost()));
        put(fields, "lat_us", Long.toString(e.latencyMicros()));
        put(fields, "deg", e.degraded() ? "1" : "0");
        put(fields, "node", node);
        put(fields, "ts", Long.toString(e.timestampMillis()));
        return StreamRecords.rawBytes(fields).withStreamKey(streamKey);
    }

    private static void put(Map<byte[], byte[]> fields, String key, String value) {
        fields.put(key.getBytes(StandardCharsets.UTF_8), value.getBytes(StandardCharsets.UTF_8));
    }

    int queued() {
        return queue.size();
    }
}
