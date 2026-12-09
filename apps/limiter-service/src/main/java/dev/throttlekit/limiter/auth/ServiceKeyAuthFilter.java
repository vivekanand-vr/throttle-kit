package dev.throttlekit.limiter.auth;

import java.io.IOException;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.fasterxml.jackson.databind.ObjectMapper;

import dev.throttlekit.limiter.error.ErrorResponses;

/**
 * Bearer-token authentication for {@code /v1/**} (docs/PRODUCT.md §11, §15).
 *
 * <ul>
 *   <li>{@code /v1/check} needs a {@link KeyScope#CHECK} key (ADMIN works too).</li>
 *   <li>Everything else under {@code /v1/} needs {@link KeyScope#ADMIN}.</li>
 * </ul>
 * The authenticated key is put on the request as {@link #CALLER}, for audit and logging.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ServiceKeyAuthFilter extends OncePerRequestFilter {

    public static final String CALLER = "throttlekit.caller";
    private static final String BEARER = "Bearer ";

    private final ServiceKeyAuthenticator authenticator;
    private final ObjectMapper json;

    public ServiceKeyAuthFilter(ServiceKeyAuthenticator authenticator, ObjectMapper json) {
        this.authenticator = authenticator;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !path(request).startsWith("/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER)) {
            ErrorResponses.write(request, response, json, HttpStatus.UNAUTHORIZED, "unauthorized",
                    "Send a service key as 'Authorization: Bearer <key>'");
            return;
        }
        Optional<ServiceKey> key = authenticator.authenticate(header.substring(BEARER.length()).trim());
        if (key.isEmpty()) {
            ErrorResponses.write(request, response, json, HttpStatus.UNAUTHORIZED, "unauthorized",
                    "Unknown or revoked service key");
            return;
        }
        KeyScope required = path(request).equals("/v1/check") ? KeyScope.CHECK : KeyScope.ADMIN;
        if (!key.get().scope().allows(required)) {
            ErrorResponses.write(request, response, json, HttpStatus.FORBIDDEN, "forbidden",
                    "This key has scope " + key.get().scope() + "; this endpoint needs " + required);
            return;
        }
        request.setAttribute(CALLER, key.get());
        chain.doFilter(request, response);
    }

    private static String path(HttpServletRequest request) {
        return request.getRequestURI().substring(request.getContextPath().length());
    }
}
