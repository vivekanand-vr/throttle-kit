package dev.throttlekit.limiter.rules;

import dev.throttlekit.limiter.algorithm.EffectiveLimit;

/**
 * Picks the limit that applies to one check (docs/PRODUCT.md §10.2):
 * identity override, then tier override, then the rule's own numbers.
 */
public final class OverrideResolver {

    private OverrideResolver() {}

    public static EffectiveLimit resolve(Rule rule, String identity, String tier) {
        RuleOverride override = rule.overrides().get(RuleOverride.KEY_PREFIX + identity);
        if (override == null && tier != null) {
            override = rule.overrides().get(RuleOverride.TIER_PREFIX + tier);
        }
        if (override == null) {
            return new EffectiveLimit(rule.name(), rule.id().toString(), rule.version(), rule.algorithm(),
                    rule.limitCount(), rule.windowSeconds(), rule.burst());
        }
        return new EffectiveLimit(rule.name(), rule.id().toString(), rule.version(), rule.algorithm(),
                override.limitCount(), override.windowSeconds(), override.burst());
    }
}
