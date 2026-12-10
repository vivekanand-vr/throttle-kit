package dev.throttlekit.spring;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Default responses: 429 for a blocked call (with {@code Retry-After}), 503 when ThrottleKit is unavailable
 * and fail-closed. Same JSON as the Node SDK. Runs before the application's own advice, so a catch-all
 * {@code @ExceptionHandler(Exception.class)} doesn't turn a 429 into a 500. To change the responses, define
 * your own bean of this type.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RateLimitExceptionHandler {

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<Map<String, Object>> rateLimited(RateLimitExceededException e) {
        long retryAfter = e.decision().retryAfterSeconds();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "rate_limited");
        body.put("message", e.getMessage());
        body.put("retryAfterSeconds", retryAfter);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(retryAfter))
                .body(body);
    }

    @ExceptionHandler(ThrottleKitUnavailableException.class)
    public ResponseEntity<Map<String, Object>> unavailable(ThrottleKitUnavailableException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "limiter_unavailable");
        body.put("message", "Rate limiting is temporarily unavailable. Try again shortly.");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "1").body(body);
    }
}
