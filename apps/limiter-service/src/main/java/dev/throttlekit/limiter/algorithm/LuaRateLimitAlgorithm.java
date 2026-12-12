package dev.throttlekit.limiter.algorithm;

import java.math.BigDecimal;
import java.util.List;

import dev.throttlekit.limiter.algorithm.lua.LuaScript;
import dev.throttlekit.limiter.algorithm.lua.LuaScriptExecutor;

/**
 * Shared plumbing for the four Lua-backed algorithms: build the key, call the script, map the reply.
 *
 * <p>Every script takes {@code ARGV = [p1, p2, cost, now_ms]} (with {@code now_ms = 0} meaning "use
 * Redis TIME") and returns {@code {allowed, remaining, retry_after_ms, reset_after_ms, now_ms}}.
 * Subclasses only supply {@code p1} and {@code p2} (docs/PRODUCT.md §9.1) and the reported limit.
 */
public abstract class LuaRateLimitAlgorithm implements RateLimitAlgorithm {

    /** Tells the script to read the time from Redis instead of trusting the caller. */
    static final long USE_REDIS_TIME = 0;

    private final Algorithm type;
    private final LuaScript script;
    private final LuaScriptExecutor executor;

    protected LuaRateLimitAlgorithm(Algorithm type, LuaScriptExecutor executor) {
        this.type = type;
        this.script = LuaScript.fromClasspath(type.scriptPath());
        this.executor = executor;
    }

    /** The two algorithm-specific parameters, in script order. */
    protected abstract List<String> parameters(EffectiveLimit limit);

    /** The value reported as {@code limit} / {@code X-RateLimit-Limit}. */
    protected abstract long reportedLimit(EffectiveLimit limit);

    @Override
    public final Algorithm type() {
        return type;
    }

    public final LuaScript script() {
        return script;
    }

    @Override
    public final Decision check(EffectiveLimit limit, String identity, int cost) {
        return run(limit, identity, cost, USE_REDIS_TIME);
    }

    @Override
    public final Decision checkAt(EffectiveLimit limit, String identity, int cost, long nowMillis) {
        if (nowMillis <= 0) {
            throw new IllegalArgumentException("nowMillis must be > 0");
        }
        return run(limit, identity, cost, nowMillis);
    }

    /**
     * Runs the script against an explicit Redis key at an explicit time. For the simulator only, which uses
     * throwaway {@code sim:} keys so previews never touch real counters.
     */
    public final Decision checkAtKey(String key, EffectiveLimit limit, int cost, long nowMillis) {
        if (nowMillis <= 0) {
            throw new IllegalArgumentException("nowMillis must be > 0");
        }
        return run(key, limit, cost, nowMillis);
    }

    private Decision run(EffectiveLimit limit, String identity, int cost, long nowMillis) {
        return run(RedisKeys.rateLimitKey(limit.keyScope(), identity, type), limit, cost, nowMillis);
    }

    private Decision run(String key, EffectiveLimit limit, int cost, long nowMillis) {
        if (limit.algorithm() != type) {
            throw new IllegalArgumentException("limit is for " + limit.algorithm() + ", not " + type);
        }
        if (cost < 1) {
            throw new IllegalArgumentException("cost must be >= 1");
        }

        List<String> p = parameters(limit);
        List<Object> reply = executor.execute(script, key,
                List.of(p.get(0), p.get(1), Integer.toString(cost), Long.toString(nowMillis)));

        boolean allowed = asLong(reply, 0) == 1L;
        long remaining = Math.max(0, asLong(reply, 1));
        long retryAfterMs = Math.max(0, asLong(reply, 2));
        long resetAfterMs = Math.max(0, asLong(reply, 3));
        long scriptNow = asLong(reply, 4);
        long resetAtEpochSeconds = ceilDiv(scriptNow + resetAfterMs, 1000);

        return new Decision(allowed, reportedLimit(limit), remaining, retryAfterMs,
                resetAtEpochSeconds, limit.ruleVersion(), false);
    }

    /** Plain decimal (never scientific notation), so Lua's {@code tonumber} always parses it. */
    protected static String number(double value) {
        return BigDecimal.valueOf(value).toPlainString();
    }

    private static long asLong(List<Object> reply, int index) {
        if (reply == null || reply.size() <= index || !(reply.get(index) instanceof Number n)) {
            throw new IllegalStateException("Unexpected script reply: " + reply);
        }
        return n.longValue();
    }

    private static long ceilDiv(long a, long b) {
        return Math.floorDiv(a + b - 1, b);
    }
}
