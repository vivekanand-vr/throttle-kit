package dev.throttlekit.limiter.decision;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import dev.throttlekit.limiter.algorithm.Algorithm;
import dev.throttlekit.limiter.algorithm.Decision;
import dev.throttlekit.limiter.algorithm.EffectiveLimit;
import dev.throttlekit.limiter.algorithm.RateLimitAlgorithms;
import dev.throttlekit.limiter.error.ApiException;
import dev.throttlekit.limiter.events.DecisionEvent;
import dev.throttlekit.limiter.events.DecisionEventPublisher;
import dev.throttlekit.limiter.resilience.LocalFallbackLimiter;
import dev.throttlekit.limiter.resilience.RedisGuard;
import dev.throttlekit.limiter.resilience.RedisUnavailableException;
import dev.throttlekit.limiter.rules.FailureMode;
import dev.throttlekit.limiter.rules.OverrideResolver;
import dev.throttlekit.limiter.rules.Rule;
import dev.throttlekit.limiter.rules.RuleCache;
import io.micrometer.core.instrument.Timer;

/**
 * The data-plane hot path (docs/PRODUCT.md §6.4): cached rule → override → one guarded Lua call.
 *
 * <p>If Redis is unavailable (timeout, error, open circuit, full bulkhead), the rule's failure policy
 * answers instead (docs/PRODUCT.md §14.1), and the decision is marked {@code degraded}:
 * <ul>
 *   <li>{@code FAIL_OPEN}: the per-node {@link LocalFallbackLimiter} decides.</li>
 *   <li>{@code FAIL_CLOSED}: blocked, retry after 1 s.</li>
 * </ul>
 */
@Service
public class DecisionService {

    static final long FAIL_CLOSED_RETRY_MS = 1_000;

    /** Rule-name prefix of the throwaway rules used by {@link #warmUp(int)}. */
    static final String WARM_UP_PREFIX = "warm-up-";

    private static final Logger log = LoggerFactory.getLogger(DecisionService.class);

    private final RuleCache rules;
    private final RateLimitAlgorithms algorithms;
    private final RedisGuard redis;
    private final LocalFallbackLimiter fallback;
    private final DecisionMetrics metrics;
    private final DecisionEventPublisher events;

    public DecisionService(RuleCache rules, RateLimitAlgorithms algorithms, RedisGuard redis,
                           LocalFallbackLimiter fallback, DecisionMetrics metrics, DecisionEventPublisher events) {
        this.rules = rules;
        this.algorithms = algorithms;
        this.redis = redis;
        this.fallback = fallback;
        this.metrics = metrics;
        this.events = events;
        redis.onRecovered(() -> {
            log.info("Redis circuit closed again; dropping fallback buckets");
            fallback.clear();
        });
    }

    public Decision decide(String ruleId, String identity, int cost, String tier) {
        Rule rule = rules.get(ruleId).orElseThrow(() -> ApiException.ruleNotFound(ruleId));
        if (!rule.enabled()) {
            throw ApiException.conflict("rule_disabled", "Rule '" + ruleId + "' is disabled");
        }
        return decide(rule, identity, cost, tier, true);
    }

    /**
     * Runs the whole decision path (override resolution, the guarded Redis script, metrics) on throwaway
     * in-memory rules, so the first real check after start-up isn't the first time any of it runs (issue 017).
     * Nothing is stored or published: no decision events, and the throwaway meters are removed again. The
     * four Redis keys it touches expire with their window.
     */
    public void warmUp(int roundsPerAlgorithm) {
        Instant now = Instant.now();
        for (Algorithm algorithm : Algorithm.values()) {
            Rule rule = new Rule(UUID.randomUUID(), WARM_UP_PREFIX + algorithm.name().toLowerCase().replace('_', '-'),
                    null, algorithm, 1_000_000, 60, null, FailureMode.FAIL_OPEN, true, 1, now, now, Map.of());
            for (int i = 0; i < roundsPerAlgorithm; i++) {
                decide(rule, "warm-up", 1, null, false);
            }
        }
        metrics.forget(WARM_UP_PREFIX);
    }

    private Decision decide(Rule rule, String identity, int cost, String tier, boolean publishEvent) {
        String ruleId = rule.name();
        EffectiveLimit limit = OverrideResolver.resolve(rule, identity, tier);
        if (cost > limit.maxCost()) {
            // Never admittable, and a finite retryAfterMs would send the caller into a retry loop (issue 003).
            throw new ApiException(HttpStatus.BAD_REQUEST, "cost_exceeds_limit",
                    "cost " + cost + " is more than rule '" + ruleId + "' can ever admit for this identity (maximum "
                            + limit.maxCost() + ")");
        }

        long startNanos = System.nanoTime();
        Timer.Sample sample = Timer.start();
        Decision decision;
        try {
            decision = redis.call(() -> algorithms.get(rule.algorithm()).check(limit, identity, cost));
        } catch (RedisUnavailableException e) {
            decision = applyFailurePolicy(rule, limit, identity, cost, e);
        }
        sample.stop(metrics.decisionTimer(rule.name(), rule.algorithm()));
        metrics.decided(rule.name(), decision.allowed(), decision.degraded());
        if (publishEvent) {
            events.publish(new DecisionEvent(rule.name(), identity, decision.allowed(), decision.remaining(), cost,
                    (System.nanoTime() - startNanos) / 1_000, decision.degraded(), System.currentTimeMillis()));
        }
        return decision;
    }

    private Decision applyFailurePolicy(Rule rule, EffectiveLimit limit, String identity, int cost,
                                        RedisUnavailableException cause) {
        metrics.fellBack(rule.name(), rule.failureMode());
        log.debug("Rule {}: {} → {}", rule.name(), cause.getMessage(), rule.failureMode());
        return switch (rule.failureMode()) {
            case FAIL_OPEN -> fallback.check(limit, identity, cost);
            case FAIL_CLOSED -> new Decision(false, limit.limitCount(), 0, FAIL_CLOSED_RETRY_MS,
                    Math.floorDiv(System.currentTimeMillis() + FAIL_CLOSED_RETRY_MS + 999, 1000),
                    limit.ruleVersion(), true);
        };
    }
}
