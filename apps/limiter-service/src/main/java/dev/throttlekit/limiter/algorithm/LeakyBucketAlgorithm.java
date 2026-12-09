package dev.throttlekit.limiter.algorithm;

import java.util.List;

import org.springframework.stereotype.Component;

import dev.throttlekit.limiter.algorithm.lua.LuaScriptExecutor;

/** Leaky bucket (meter): level rises per request, drains at limit ÷ window per second (docs/PRODUCT.md §9.6). */
@Component
public class LeakyBucketAlgorithm extends LuaRateLimitAlgorithm {

    public LeakyBucketAlgorithm(LuaScriptExecutor executor) {
        super(Algorithm.LEAKY_BUCKET, executor);
    }

    @Override
    protected List<String> parameters(EffectiveLimit limit) {
        return List.of(Integer.toString(limit.capacity()), number(limit.ratePerSecond()));
    }

    @Override
    protected long reportedLimit(EffectiveLimit limit) {
        return limit.capacity();
    }
}
