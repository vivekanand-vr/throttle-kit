package dev.throttlekit.limiter.algorithm;

import java.util.List;

import org.springframework.stereotype.Component;

import dev.throttlekit.limiter.algorithm.lua.LuaScriptExecutor;

/** Token bucket: bursts up to capacity, refills at limit ÷ window per second (docs/PRODUCT.md §9.5). */
@Component
public class TokenBucketAlgorithm extends LuaRateLimitAlgorithm {

    public TokenBucketAlgorithm(LuaScriptExecutor executor) {
        super(Algorithm.TOKEN_BUCKET, executor);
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
