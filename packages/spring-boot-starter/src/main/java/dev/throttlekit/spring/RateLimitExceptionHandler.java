package dev.throttlekit.spring;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps {@link RateLimitExceededException} to a 429 with standard headers. */
@RestControllerAdvice
public class RateLimitExceptionHandler {

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<Map<String, Object>> handle(RateLimitExceededException ex) {
        CheckResult r = ex.result();
        long retryAfterSeconds = (long) Math.ceil(r.retryAfterMs() / 1000.0);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("X-RateLimit-Limit", String.valueOf(r.limit()))
                .header("X-RateLimit-Remaining", String.valueOf(r.remaining()))
                .header("X-RateLimit-Reset", String.valueOf(r.resetAt()))
                .header("Retry-After", String.valueOf(retryAfterSeconds))
                .body(Map.of(
                        "error", "rate_limited",
                        "message", ex.getMessage(),
                        "retryAfterSeconds", retryAfterSeconds));
    }
}
