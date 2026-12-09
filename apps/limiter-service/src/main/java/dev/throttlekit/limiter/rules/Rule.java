package dev.throttlekit.limiter.rules;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.throttlekit.limiter.algorithm.Algorithm;

/**
 * A stored rule. {@code name} is the public, immutable ruleId. {@code version} goes up on every change
 * and is how nodes decide whether a cached copy is stale.
 *
 * @param overrides keyed by {@link RuleOverride#match()}, for O(1) lookup on the hot path
 */
public record Rule(
        UUID id,
        String name,
        String description,
        Algorithm algorithm,
        int limitCount,
        int windowSeconds,
        Integer burst,
        FailureMode failureMode,
        boolean enabled,
        long version,
        Instant createdAt,
        Instant updatedAt,
        Map<String, RuleOverride> overrides) {

    public Rule {
        overrides = Collections.unmodifiableMap(new LinkedHashMap<>(overrides));
    }

    public static Map<String, RuleOverride> byMatch(List<RuleOverride> overrides) {
        Map<String, RuleOverride> map = new LinkedHashMap<>();
        overrides.forEach(o -> map.put(o.match(), o));
        return map;
    }
}
