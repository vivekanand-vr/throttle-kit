package dev.throttlekit.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Rate-limits a controller method, or every handler method of a controller class, with a ThrottleKit rule.
 * A method-level annotation wins over the class-level one.
 *
 * <pre>{@code
 * @RateLimit(rule = "payments-strict", key = "#request.getHeader('X-Api-Key')")
 * @PostMapping("/payments")
 * public Payment pay(@RequestBody PaymentRequest body) { ... }
 * }</pre>
 *
 * <p>In {@link #key()} and {@link #tier()} expressions, method parameters are available by name
 * ({@code #customerId}), and {@code #request} is always the current {@code HttpServletRequest}.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface RateLimit {

    /** Rule name (the ruleId in ThrottleKit). */
    String rule();

    /**
     * SpEL expression for the identity being limited, e.g. {@code #request.getHeader('X-Api-Key')} or
     * {@code #customerId}. Empty: the client's IP address. A null or empty result shares the bucket
     * {@code "unknown"}.
     */
    String key() default "";

    /** Units this call uses, 1–1000. */
    int cost() default 1;

    /** Optional SpEL expression for the caller's tier, to match {@code tier:} overrides. */
    String tier() default "";
}
