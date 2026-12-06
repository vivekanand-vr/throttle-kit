package dev.throttlekit.limiter.algorithm;

/** The answer to one check. Mirrors the /v1/check response (docs/PRODUCT.md §11.1). */
public record Decision(
        boolean allowed,
        long limit,
        long remaining,
        long retryAfterMs,
        long resetAtEpochSeconds,
        long ruleVersion,
        boolean degraded) {}
