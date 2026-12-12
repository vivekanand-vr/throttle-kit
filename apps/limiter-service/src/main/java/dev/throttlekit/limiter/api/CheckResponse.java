package dev.throttlekit.limiter.api;

import dev.throttlekit.limiter.algorithm.Decision;

/** POST /v1/check response (docs/PRODUCT.md §11.1). {@code resetAt} is Unix seconds. */
public record CheckResponse(boolean allowed, long limit, long remaining, long resetAt, long retryAfterMs,
                            long ruleVersion, boolean degraded) {

    public static CheckResponse from(Decision d) {
        return new CheckResponse(d.allowed(), d.limit(), d.remaining(), d.resetAtEpochSeconds(), d.retryAfterMs(),
                d.ruleVersion(), d.degraded());
    }
}
