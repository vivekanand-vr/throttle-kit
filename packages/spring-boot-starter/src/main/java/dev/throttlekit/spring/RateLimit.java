package dev.throttlekit.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Protects a controller method with a ThrottleKit rule.
 *
 * <pre>{@code
 * @RateLimit(rule = "payments-strict", key = "#request.getHeader('X-Api-Key')")
 * }</pre>
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RateLimit {

    /** Rule name (the public ruleId). */
    String rule();

    /** SpEL expression evaluated against the method arguments to produce the identity. */
    String key();

    /** Units this call consumes. */
    int cost() default 1;
}
