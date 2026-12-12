package dev.throttlekit.limiter.rules;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import dev.throttlekit.limiter.algorithm.Algorithm;
import dev.throttlekit.limiter.algorithm.RedisKeys;
import dev.throttlekit.limiter.error.ApiException;

/**
 * Rules that span several fields, which bean validation on the DTO can't express. Field-level checks
 * (required, ranges) happen on the API DTO first.
 */
public final class RuleValidator {

    /** Longest window allowed: 31 days, enough for monthly quotas. */
    public static final int MAX_WINDOW_SECONDS = 31 * 24 * 3600;
    public static final Pattern TIER = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");

    private RuleValidator() {}

    public static void validate(RuleDefinition d) {
        if (d.name() == null || !RedisKeys.RULE_ID.matcher(d.name()).matches()) {
            throw ApiException.badRequest("name must be a lowercase slug (a-z, 0-9, '-'), max 120 characters");
        }
        if (d.algorithm() == null) {
            throw ApiException.badRequest("algorithm is required");
        }
        if (d.failureMode() == null) {
            throw ApiException.badRequest("failureMode is required");
        }
        checkNumbers("rule", d.algorithm(), d.limitCount(), d.windowSeconds(), d.burst());

        Set<String> seen = new HashSet<>();
        for (RuleOverride o : d.overrides()) {
            String match = o.match();
            if (match == null || !isValidMatch(match)) {
                throw ApiException.badRequest(
                        "override match must be 'key:<identity>' or 'tier:<tier>', got: " + match);
            }
            if (!seen.add(match)) {
                throw ApiException.badRequest("duplicate override: " + match);
            }
            checkNumbers("override " + match, d.algorithm(), o.limitCount(), o.windowSeconds(), o.burst());
        }
    }

    private static boolean isValidMatch(String match) {
        if (match.startsWith(RuleOverride.KEY_PREFIX)) {
            return RedisKeys.IDENTITY.matcher(match.substring(RuleOverride.KEY_PREFIX.length())).matches();
        }
        if (match.startsWith(RuleOverride.TIER_PREFIX)) {
            return TIER.matcher(match.substring(RuleOverride.TIER_PREFIX.length())).matches();
        }
        return false;
    }

    /** Validates one set of limit numbers for an algorithm (also used for simulator drafts). */
    public static void checkNumbers(String what, Algorithm algorithm, int limitCount, int windowSeconds, Integer burst) {
        if (limitCount < 1) {
            throw ApiException.badRequest(what + ": limitCount must be >= 1");
        }
        if (windowSeconds < 1 || windowSeconds > MAX_WINDOW_SECONDS) {
            throw ApiException.badRequest(what + ": windowSeconds must be between 1 and " + MAX_WINDOW_SECONDS);
        }
        if (burst != null) {
            if (algorithm != Algorithm.TOKEN_BUCKET && algorithm != Algorithm.LEAKY_BUCKET) {
                throw ApiException.badRequest(what + ": burst only applies to TOKEN_BUCKET and LEAKY_BUCKET");
            }
            if (burst < 1) {
                throw ApiException.badRequest(what + ": burst must be >= 1");
            }
        }
    }
}
