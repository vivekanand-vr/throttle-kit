package dev.throttlekit.limiter.rules;

import java.util.List;

import dev.throttlekit.limiter.algorithm.Algorithm;

/** What a caller asks for when creating or replacing a rule. Validated by {@link RuleValidator}. */
public record RuleDefinition(
        String name,
        String description,
        Algorithm algorithm,
        int limitCount,
        int windowSeconds,
        Integer burst,
        FailureMode failureMode,
        boolean enabled,
        List<RuleOverride> overrides) {

    public RuleDefinition {
        overrides = overrides == null ? List.of() : List.copyOf(overrides);
    }
}
