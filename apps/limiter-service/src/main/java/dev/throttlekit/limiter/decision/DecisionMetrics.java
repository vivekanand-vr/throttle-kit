package dev.throttlekit.limiter.decision;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import dev.throttlekit.limiter.algorithm.Algorithm;
import dev.throttlekit.limiter.rules.FailureMode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Hot-path meters (docs/PRODUCT.md §16.1), created once per tag combination and then reused, so a
 * decision costs a map lookup instead of building a new meter id every time.
 *
 * <p>Tags hold rule names and fixed values only, never identities: millions of identities would mean
 * millions of time series.
 */
@Component
public class DecisionMetrics {

    private final MeterRegistry meters;
    private final Map<String, Timer> timers = new ConcurrentHashMap<>();
    private final Map<String, Counter> decisions = new ConcurrentHashMap<>();
    private final Map<String, Counter> fallbacks = new ConcurrentHashMap<>();

    public DecisionMetrics(MeterRegistry meters) {
        this.meters = meters;
    }

    /**
     * Removes every meter of rules whose name starts with {@code rulePrefix}, and forgets the cached references.
     * For the start-up warm-up, whose throwaway rules must not show up as time series.
     */
    public void forget(String rulePrefix) {
        for (Meter meter : List.copyOf(meters.getMeters())) {
            String rule = meter.getId().getTag("rule");
            if (rule != null && rule.startsWith(rulePrefix)) {
                meters.remove(meter);
            }
        }
        timers.keySet().removeIf(key -> key.startsWith(rulePrefix));
        decisions.keySet().removeIf(key -> key.startsWith(rulePrefix));
        fallbacks.keySet().removeIf(key -> key.startsWith(rulePrefix));
    }

    public Timer decisionTimer(String rule, Algorithm algorithm) {
        return timers.computeIfAbsent(rule + '|' + algorithm, k -> Timer.builder("throttlekit.decision")
                .description("Time to make one decision, including Redis or the fallback")
                .tag("rule", rule)
                .tag("algorithm", algorithm.name())
                .register(meters));
    }

    public void decided(String rule, boolean allowed, boolean degraded) {
        decisions.computeIfAbsent(rule + '|' + allowed + '|' + degraded, k -> Counter.builder("throttlekit.decisions")
                .description("Decisions made, by outcome")
                .tag("rule", rule)
                .tag("outcome", allowed ? "allowed" : "blocked")
                .tag("degraded", Boolean.toString(degraded))
                .register(meters)).increment();
    }

    public void fellBack(String rule, FailureMode mode) {
        fallbacks.computeIfAbsent(rule + '|' + mode, k -> Counter.builder("throttlekit.fallback.decisions")
                .description("Decisions made by the failure policy because Redis was unavailable")
                .tag("rule", rule)
                .tag("mode", mode.name())
                .register(meters)).increment();
    }
}
