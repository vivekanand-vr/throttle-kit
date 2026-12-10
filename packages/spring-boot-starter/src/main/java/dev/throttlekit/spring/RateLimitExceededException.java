package dev.throttlekit.spring;

/** Thrown by the aspect when ThrottleKit blocks a call; {@link RateLimitExceptionHandler} turns it into a 429. */
public class RateLimitExceededException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient Decision decision;
    private final String rule;

    public RateLimitExceededException(String rule, Decision decision) {
        super("Rate limit of " + decision.limit() + " exceeded");
        this.rule = rule;
        this.decision = decision;
    }

    public Decision decision() {
        return decision;
    }

    public String rule() {
        return rule;
    }
}
