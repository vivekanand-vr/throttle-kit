package dev.throttlekit.limiter.decision;

import org.springframework.stereotype.Service;

import dev.throttlekit.limiter.algorithm.Decision;
import dev.throttlekit.limiter.algorithm.EffectiveLimit;
import dev.throttlekit.limiter.algorithm.RateLimitAlgorithms;
import dev.throttlekit.limiter.error.ApiException;
import dev.throttlekit.limiter.rules.OverrideResolver;
import dev.throttlekit.limiter.rules.Rule;
import dev.throttlekit.limiter.rules.RuleCache;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * The data-plane hot path (docs/PRODUCT.md §6.4): cached rule → override → one Lua call.
 *
 * <p>Redis failures propagate for now and become 503s. Phase 4 adds the per-rule failure policy.
 */
@Service
public class DecisionService {

    private final RuleCache rules;
    private final RateLimitAlgorithms algorithms;
    private final MeterRegistry meters;

    public DecisionService(RuleCache rules, RateLimitAlgorithms algorithms, MeterRegistry meters) {
        this.rules = rules;
        this.algorithms = algorithms;
        this.meters = meters;
    }

    public Decision decide(String ruleId, String identity, int cost, String tier) {
        Rule rule = rules.get(ruleId).orElseThrow(() -> ApiException.ruleNotFound(ruleId));
        if (!rule.enabled()) {
            throw ApiException.conflict("rule_disabled", "Rule '" + ruleId + "' is disabled");
        }
        EffectiveLimit limit = OverrideResolver.resolve(rule, identity, tier);

        Timer.Sample sample = Timer.start(meters);
        Decision decision = algorithms.get(rule.algorithm()).check(limit, identity, cost);
        // Tags hold rule names only, never identities: millions of identities would mean millions of series.
        sample.stop(Timer.builder("throttlekit.decision")
                .description("Time to make one decision, including the Redis round trip")
                .tag("rule", rule.name())
                .tag("algorithm", rule.algorithm().name())
                .register(meters));
        Counter.builder("throttlekit.decisions")
                .tag("rule", rule.name())
                .tag("outcome", decision.allowed() ? "allowed" : "blocked")
                .tag("degraded", Boolean.toString(decision.degraded()))
                .register(meters)
                .increment();
        return decision;
    }
}
