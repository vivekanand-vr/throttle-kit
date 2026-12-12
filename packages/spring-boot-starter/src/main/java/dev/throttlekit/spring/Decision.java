package dev.throttlekit.spring;

/**
 * One decision from ThrottleKit. {@code resetAt} is Unix seconds. A blocked request is a decision
 * ({@code allowed == false}), not an error.
 */
public record Decision(boolean allowed, long limit, long remaining, long resetAt, long retryAfterMs,
                       long ruleVersion, boolean degraded) {

    /** {@code Retry-After} value: whole seconds, rounded up, at least 1. */
    public long retryAfterSeconds() {
        return Math.max(1, (retryAfterMs + 999) / 1000);
    }
}
