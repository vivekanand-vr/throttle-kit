package dev.throttlekit.spring;

/** Response of POST /v1/check. */
public record CheckResult(
        boolean allowed,
        long limit,
        long remaining,
        long resetAt,
        long retryAfterMs,
        long ruleVersion,
        boolean degraded) {}
