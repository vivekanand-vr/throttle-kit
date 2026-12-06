package dev.throttlekit.spring;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code throttlekit.*} properties for client applications. See docs/PRODUCT.md §12.3. */
@ConfigurationProperties(prefix = "throttlekit")
public record ThrottleKitProperties(
        @DefaultValue("http://localhost:8080") String baseUrl,
        String apiKey,
        @DefaultValue("FAIL_OPEN") OnError onError,
        @DefaultValue("50ms") Duration timeout) {

    /** What to do when ThrottleKit itself cannot be reached. */
    public enum OnError {
        FAIL_OPEN,
        FAIL_CLOSED
    }
}
