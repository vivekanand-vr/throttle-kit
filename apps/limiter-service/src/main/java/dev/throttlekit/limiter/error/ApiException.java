package dev.throttlekit.limiter.error;

import org.springframework.http.HttpStatus;

/**
 * An error the API reports to callers as {@code { "error": code, "message": ..., "requestId": ... }}
 * (docs/PRODUCT.md §11.1). {@code code} is a stable, machine-readable string; {@code message} is for humans.
 */
public class ApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final HttpStatus status;
    private final String code;

    public ApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static ApiException badRequest(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "invalid_request", message);
    }

    public static ApiException ruleNotFound(String name) {
        return new ApiException(HttpStatus.NOT_FOUND, "rule_not_found", "No rule named '" + name + "'");
    }

    public static ApiException notFound(String code, String message) {
        return new ApiException(HttpStatus.NOT_FOUND, code, message);
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }
}
