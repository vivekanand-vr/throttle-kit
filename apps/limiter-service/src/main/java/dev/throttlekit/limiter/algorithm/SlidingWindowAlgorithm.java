package dev.throttlekit.limiter.algorithm;

import java.util.List;

import org.springframework.stereotype.Component;

import dev.throttlekit.limiter.algorithm.lua.LuaScriptExecutor;

/** Sliding window counter: weights the previous window by its overlap. Recommended default (docs/PRODUCT.md §9.4). */
@Component
public class SlidingWindowAlgorithm extends LuaRateLimitAlgorithm {

    public SlidingWindowAlgorithm(LuaScriptExecutor executor) {
        super(Algorithm.SLIDING_WINDOW, executor);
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
