package dev.throttlekit.limiter.algorithm;

import java.util.List;

import org.springframework.stereotype.Component;

import dev.throttlekit.limiter.algorithm.lua.LuaScriptExecutor;

/** Fixed window: count per fixed block of time. Allows up to 2× the limit across a boundary (docs/PRODUCT.md §9.3). */
@Component
public class FixedWindowAlgorithm extends LuaRateLimitAlgorithm {

    public FixedWindowAlgorithm(LuaScriptExecutor executor) {
        super(Algorithm.FIXED_WINDOW, executor);
    }

    @Override
    protected List<String> parameters(EffectiveLimit limit) {
        return List.of(Integer.toString(limit.limitCount()), Long.toString(limit.windowMillis()));
    }

    @Override
    protected long reportedLimit(EffectiveLimit limit) {
        return limit.limitCount();
    }
}
