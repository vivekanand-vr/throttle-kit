package dev.throttlekit.limiter.rules;

/**
 * A different limit for one identity ({@code key:<identity>}) or one tier ({@code tier:<tier>}).
 * Algorithm and failure mode always come from the rule; overrides only change the numbers.
 */
public record RuleOverride(String match, int limitCount, int windowSeconds, Integer burst) {

    public static final String KEY_PREFIX = "key:";
    public static final String TIER_PREFIX = "tier:";
}
