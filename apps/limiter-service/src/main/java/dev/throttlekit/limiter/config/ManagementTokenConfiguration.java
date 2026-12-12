package dev.throttlekit.limiter.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.autoconfigure.web.ManagementContextConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.ManagementContextType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Optional bearer token for the management port (issue 019). With {@code throttlekit.management.token} set,
 * {@code /actuator/prometheus}, {@code /metrics} and {@code /circuitbreakers} need
 * {@code Authorization: Bearer <token>} (Prometheus supports that in {@code authorization.credentials});
 * {@code /actuator/health/**} stays open, because orchestrators' liveness and readiness probes can't send one.
 * Without the property the port is open, as before: keep it on an internal network.
 *
 * <p>Registered for the <em>management</em> child context only (see the {@code .imports} file under
 * META-INF/spring), so it never touches the decision API on the main port.
 */
@ManagementContextConfiguration(value = ManagementContextType.CHILD, proxyBeanMethods = false)
// "Set and not empty": application.yml declares the property as ${TK_MANAGEMENT_TOKEN:}, which is empty by default.
@ConditionalOnExpression("!'${throttlekit.management.token:}'.isEmpty()")
public class ManagementTokenConfiguration {

    @Bean
    FilterRegistrationBean<ManagementTokenFilter> managementTokenFilter(
            @Value("${throttlekit.management.token}") String token) {
        FilterRegistrationBean<ManagementTokenFilter> registration = new FilterRegistrationBean<>(new ManagementTokenFilter(token));
        registration.addUrlPatterns("/*");
        registration.setOrder(Integer.MIN_VALUE + 10);
        return registration;
    }

    static final class ManagementTokenFilter extends OncePerRequestFilter {

        private static final String BEARER = "Bearer ";

        private final byte[] token;

        ManagementTokenFilter(String token) {
            this.token = token.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            String path = request.getRequestURI().substring(request.getContextPath().length());
            return path.startsWith("/actuator/health") || !path.startsWith("/actuator");
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            String header = request.getHeader("Authorization");
            if (header != null && header.startsWith(BEARER)
                    && MessageDigest.isEqual(header.substring(BEARER.length()).trim().getBytes(StandardCharsets.UTF_8), token)) {
                chain.doFilter(request, response);
                return;
            }
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setHeader("WWW-Authenticate", "Bearer");
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"unauthorized\",\"message\":\"Send the management token as 'Authorization: Bearer <token>'\"}");
        }
    }
}
