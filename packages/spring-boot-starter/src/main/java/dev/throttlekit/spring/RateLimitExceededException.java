package dev.throttlekit.spring;

/** Thrown when ThrottleKit blocks a call; mapped to HTTP 429 by {@link RateLimitExceptionHandler}. */
public class RateLimitExceededException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient CheckResult result;

    public RateLimitExceededException(String ruleId, CheckResult result) {
        super("Rate limit exceeded for rule " + ruleId);
        this.result = result;
    }

    public CheckResult result() {
        return result;
    }
}
