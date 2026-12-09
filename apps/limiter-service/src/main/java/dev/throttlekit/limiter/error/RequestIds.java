package dev.throttlekit.limiter.error;

import jakarta.servlet.http.HttpServletRequest;

/** Where the current request's id lives (set by {@code RequestIdFilter}). */
public final class RequestIds {

    public static final String HEADER = "X-Request-Id";
    public static final String ATTRIBUTE = RequestIds.class.getName();
    public static final String MDC_KEY = "requestId";

    private RequestIds() {}

    public static String of(HttpServletRequest request) {
        Object id = request.getAttribute(ATTRIBUTE);
        return id == null ? null : id.toString();
    }
}
