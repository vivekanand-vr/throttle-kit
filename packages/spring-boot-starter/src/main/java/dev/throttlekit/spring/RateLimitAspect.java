package dev.throttlekit.spring;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionException;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Applies {@link RateLimit} (docs/PRODUCT.md §12.3), with the same behaviour as the Node SDK:
 *
 * <ul>
 *   <li>Allowed: sets {@code X-RateLimit-*} headers and proceeds. The decision is on the request as
 *       attribute {@link #DECISION_ATTRIBUTE}.</li>
 *   <li>Blocked: throws {@link RateLimitExceededException} (→ 429 with {@code Retry-After}).</li>
 *   <li>Rule disabled in ThrottleKit: proceeds.</li>
 *   <li>ThrottleKit can't decide (unreachable, too slow, error status): the {@link ThrottleKitErrorListener}
 *       is told, then {@code on-error} applies: fail-open proceeds; fail-closed throws
 *       {@link ThrottleKitUnavailableException} (→ 503).</li>
 * </ul>
 * A broken SpEL expression is an application bug and is rethrown, never swallowed by {@code on-error}.
 */
@Aspect
public class RateLimitAspect {

    /** Request attribute holding the {@link Decision} for the current call. */
    public static final String DECISION_ATTRIBUTE = "throttlekit.decision";

    private static final SpelExpressionParser PARSER = new SpelExpressionParser();

    private final ThrottleKitClient client;
    private final ThrottleKitProperties properties;
    private final ThrottleKitErrorListener errors;
    private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();
    private final Map<String, Expression> expressions = new ConcurrentHashMap<>();

    public RateLimitAspect(ThrottleKitClient client, ThrottleKitProperties properties, ThrottleKitErrorListener errors) {
        this.client = client;
        this.properties = properties;
        this.errors = errors;
    }

    @Around("@annotation(dev.throttlekit.spring.RateLimit) || @within(dev.throttlekit.spring.RateLimit)")
    public Object around(ProceedingJoinPoint pjp) throws Throwable {
        Method method = ((MethodSignature) pjp.getSignature()).getMethod();
        RateLimit rateLimit = annotationFor(method, pjp.getTarget().getClass());
        if (rateLimit == null) {
            return pjp.proceed();
        }
        if (rateLimit.cost() < 1 || rateLimit.cost() > 1000) {
            throw new IllegalStateException("@RateLimit(cost) must be 1-1000 on " + method);
        }

        ServletRequestAttributes web = currentRequest();
        HttpServletRequest request = web == null ? null : web.getRequest();
        MethodBasedEvaluationContext context =
                new MethodBasedEvaluationContext(pjp.getTarget(), method, pjp.getArgs(), parameterNames);
        context.setVariable("request", request);

        String identity = rateLimit.key().isEmpty()
                ? (request == null ? null : request.getRemoteAddr())
                : evaluate(rateLimit.key(), context, method);
        String tier = rateLimit.tier().isEmpty() ? null : evaluate(rateLimit.tier(), context, method);

        Decision decision;
        try {
            decision = client.check(new CheckRequest(rateLimit.rule(), Identities.normalize(identity),
                    rateLimit.cost(), tier == null || tier.isEmpty() ? null : tier));
        } catch (ThrottleKitException e) {
            if ("rule_disabled".equals(e.code())) {
                return pjp.proceed(); // switched off on purpose in ThrottleKit
            }
            errors.onError(e, rateLimit.rule());
            if (properties.onError() == ThrottleKitProperties.OnError.FAIL_CLOSED) {
                throw new ThrottleKitUnavailableException(e);
            }
            return pjp.proceed();
        }

        if (request != null) {
            request.setAttribute(DECISION_ATTRIBUTE, decision);
        }
        HttpServletResponse response = web == null ? null : web.getResponse();
        if (response != null && properties.headers()) {
            response.setHeader("X-RateLimit-Limit", String.valueOf(decision.limit()));
            response.setHeader("X-RateLimit-Remaining", String.valueOf(decision.remaining()));
            response.setHeader("X-RateLimit-Reset", String.valueOf(decision.resetAt()));
        }
        if (!decision.allowed()) {
            throw new RateLimitExceededException(rateLimit.rule(), decision);
        }
        return pjp.proceed();
    }

    private static RateLimit annotationFor(Method method, Class<?> targetClass) {
        RateLimit onMethod = AnnotatedElementUtils.findMergedAnnotation(method, RateLimit.class);
        return onMethod != null ? onMethod : AnnotatedElementUtils.findMergedAnnotation(targetClass, RateLimit.class);
    }

    private String evaluate(String expression, MethodBasedEvaluationContext context, Method method) {
        try {
            Object value = expressions.computeIfAbsent(expression, PARSER::parseExpression).getValue(context);
            return value == null ? null : value.toString();
        } catch (ExpressionException e) {
            throw new IllegalStateException("@RateLimit expression '" + expression + "' failed on " + method, e);
        }
    }

    private static ServletRequestAttributes currentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        return attributes instanceof ServletRequestAttributes servlet ? servlet : null;
    }
}
