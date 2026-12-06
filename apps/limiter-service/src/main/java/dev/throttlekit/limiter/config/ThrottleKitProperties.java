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
        Redis redis,
        Rules rules,
        Fallback fallback,
        Events events,
        String bootstrapAdminKey) {

    public record Redis(@DefaultValue("50ms") Duration timeout) {}

    public record Rules(@DefaultValue("60s") Duration cacheTtl) {}

    public record Fallback(@DefaultValue("1") int nodeCount) {}

    public record Events(
            @DefaultValue("10000") int queueSize,
            @DefaultValue("1000000") long streamMaxlen,
            @DefaultValue("decisions") String streamKey) {}
}
