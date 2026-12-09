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

    public record Redis(@DefaultValue("50ms") Duration timeout) {}

    /**
     * @param cacheTtl     how long a cached rule is served before it's refreshed in the background
     * @param idleEviction rules not used for this long are dropped from the cache
     */
    public record Rules(@DefaultValue("60s") Duration cacheTtl, @DefaultValue("1h") Duration idleEviction) {}

    /** @param cacheTtl how long a validated service key is trusted before it's checked against Postgres again */
    public record Auth(@DefaultValue("60s") Duration cacheTtl) {}

    public record Fallback(@DefaultValue("1") int nodeCount) {}

    public record Events(
            @DefaultValue("10000") int queueSize,
            @DefaultValue("1000000") long streamMaxlen,
            @DefaultValue("decisions") String streamKey) {}
}
