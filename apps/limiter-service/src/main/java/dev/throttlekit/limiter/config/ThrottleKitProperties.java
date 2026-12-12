package dev.throttlekit.limiter.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Typed view of the {@code throttlekit.*} properties in application.yml.
 * See docs/PRODUCT.md section 17.1.
 */
@ConfigurationProperties(prefix = "throttlekit")
public record ThrottleKitProperties(
        @DefaultValue Redis redis,
        @DefaultValue Rules rules,
        @DefaultValue Auth auth,
        @DefaultValue Fallback fallback,
        @DefaultValue Events events,
        String bootstrapAdminKey) {

    /** @param scriptTimeout per-call timeout for the rate-limit scripts (EVAL/EVALSHA) on the hot path */
    public record Redis(@DefaultValue("50ms") Duration scriptTimeout) {}

    /**
     * @param cacheTtl     how long a cached rule is served before it's refreshed in the background
     * @param idleEviction rules not used for this long are dropped from the cache
     */
    public record Rules(@DefaultValue("60s") Duration cacheTtl, @DefaultValue("1h") Duration idleEviction) {}

    /** @param cacheTtl how long a validated service key is trusted before it's checked against Postgres again */
    public record Auth(@DefaultValue("60s") Duration cacheTtl) {}

    /**
     * @param nodeCount how many limiter nodes share the traffic; each node's fallback limiter allows
     *                  limit ÷ nodeCount, so the fleet roughly respects the limit while Redis is away
     */
    public record Fallback(@DefaultValue("1") int nodeCount) {}

    /**
     * @param queueSize    decision events held in memory before new ones are dropped
     * @param streamMaxlen approximate maximum length of the decisions stream
     * @param streamKey    Redis Stream the aggregator reads
     * @param batchSize    events written per pipelined round trip
     * @param nodeId       this node's name in events (default: HOSTNAME, else a random id)
     */
    public record Events(
            @DefaultValue("10000") int queueSize,
            @DefaultValue("1000000") long streamMaxlen,
            @DefaultValue("decisions") String streamKey,
            @DefaultValue("500") int batchSize,
            @DefaultValue("") String nodeId) {

        /** The configured id, else HOSTNAME (containers), else COMPUTERNAME (Windows), else a random id. */
        public String nodeId() {
            if (nodeId != null && !nodeId.isBlank()) {
                return nodeId;
            }
            String host = System.getenv("HOSTNAME");
            if (host == null || host.isBlank()) {
                host = System.getenv("COMPUTERNAME");
            }
            return host != null && !host.isBlank() ? host : "node-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        }
    }
}
