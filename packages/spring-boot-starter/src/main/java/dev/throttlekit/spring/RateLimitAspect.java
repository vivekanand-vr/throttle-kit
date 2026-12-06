package dev.throttlekit.spring;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Intercepts {@link RateLimit} methods.
 *
 * <p>Phase 6 work: evaluate the SpEL key, call {@link ThrottleKitClient}, write X-RateLimit-* headers,
 * throw {@link RateLimitExceededException} when blocked, and apply {@link ThrottleKitProperties#onError()}.
 * Until then it lets every call through.
 */
@Aspect
public class RateLimitAspect {

    private static final Logger log = LoggerFactory.getLogger(RateLimitAspect.class);

    private final ThrottleKitClient client;
    private final ThrottleKitProperties properties;

    public RateLimitAspect(ThrottleKitClient client, ThrottleKitProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    @Around("@annotation(rateLimit)")
    public Object around(ProceedingJoinPoint pjp, RateLimit rateLimit) throws Throwable {
        log.debug("RateLimit rule={} (not enforced yet, Phase 6)", rateLimit.rule());
        return pjp.proceed();
    }

    ThrottleKitClient client() {
        return client;
    }

    ThrottleKitProperties properties() {
        return properties;
    }
}
