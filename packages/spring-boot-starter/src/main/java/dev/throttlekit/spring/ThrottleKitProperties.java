package dev.throttlekit.spring;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code throttlekit.*} properties for applications using the starter (docs/PRODUCT.md §12.3).
 *
 * @param enabled        turn the starter off without removing the dependency
 * @param baseUrl        ThrottleKit URL; a path prefix is kept
 * @param apiKey         service key with CHECK scope (required when enabled)
 * @param onError        when ThrottleKit can't decide (unreachable, too slow, or answering with an error)
 * @param timeout        per-check timeout
 * @param connectTimeout TCP connect timeout for new connections to ThrottleKit
 * @param headers        set X-RateLimit-Limit / -Remaining / -Reset on responses
 * @param warmUp         when the app is ready, send one throwaway request so the first real check isn't slow
 */
@ConfigurationProperties(prefix = "throttlekit")
public record ThrottleKitProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("http://localhost:8080") String baseUrl,
        String apiKey,
        @DefaultValue("FAIL_OPEN") OnError onError,
        @DefaultValue("50ms") Duration timeout,
        @DefaultValue("1s") Duration connectTimeout,
        @DefaultValue("true") boolean headers,
        @DefaultValue("true") boolean warmUp) {

    /** What to do when ThrottleKit itself can't make a decision. Bind as {@code fail-open} / {@code fail-closed}. */
    public enum OnError {
        /** Let the request through. */
        FAIL_OPEN,
        /** Answer 503 with {@code Retry-After: 1}. */
        FAIL_CLOSED
    }
}
