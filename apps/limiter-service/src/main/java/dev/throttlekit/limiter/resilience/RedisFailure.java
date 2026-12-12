package dev.throttlekit.limiter.resilience;

/** Why a guarded Redis call didn't produce a result. The tag value of {@code throttlekit_redis_errors_total}. */
public enum RedisFailure {
    /** Redis didn't answer within {@code spring.data.redis.timeout}. */
    TIMEOUT("timeout"),
    /** Connection refused or lost, or Redis returned an error. */
    ERROR("error"),
    /** The circuit breaker is open: Redis wasn't even tried. */
    CIRCUIT_OPEN("circuit_open"),
    /** Too many Redis calls already in flight. */
    BULKHEAD_FULL("bulkhead_full");

    private final String tag;

    RedisFailure(String tag) {
        this.tag = tag;
    }

    public String tag() {
        return tag;
    }
}
