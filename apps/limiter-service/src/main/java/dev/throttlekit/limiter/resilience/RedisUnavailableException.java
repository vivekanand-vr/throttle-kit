package dev.throttlekit.limiter.resilience;

/** A guarded Redis call failed; the caller applies the rule's failure policy. */
public class RedisUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final RedisFailure reason;

    public RedisUnavailableException(RedisFailure reason, Throwable cause) {
        super("Redis unavailable (" + reason.tag() + "): " + (cause == null ? "" : cause.getMessage()), cause);
        this.reason = reason;
    }

    public RedisFailure reason() {
        return reason;
    }
}
