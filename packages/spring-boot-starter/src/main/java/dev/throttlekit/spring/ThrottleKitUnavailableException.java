package dev.throttlekit.spring;

/**
 * Thrown by the aspect when ThrottleKit couldn't decide and {@code throttlekit.on-error} is
 * {@code fail-closed}; {@link RateLimitExceptionHandler} turns it into a 503 with {@code Retry-After: 1}.
 */
public class ThrottleKitUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ThrottleKitUnavailableException(ThrottleKitException cause) {
        super("Rate limiting is temporarily unavailable", cause);
    }
}
