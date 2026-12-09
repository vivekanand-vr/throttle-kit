package dev.throttlekit.limiter.algorithm;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

import dev.throttlekit.limiter.algorithm.lua.LuaScriptExecutor;

/** Looks up the implementation for an {@link Algorithm}, and preloads every script at startup. */
@Component
public class RateLimitAlgorithms implements SmartInitializingSingleton {

    private final Map<Algorithm, RateLimitAlgorithm> byType = new EnumMap<>(Algorithm.class);
    private final List<LuaRateLimitAlgorithm> luaAlgorithms;
    private final LuaScriptExecutor executor;

    public RateLimitAlgorithms(List<LuaRateLimitAlgorithm> algorithms, LuaScriptExecutor executor) {
        for (LuaRateLimitAlgorithm algorithm : algorithms) {
            if (byType.put(algorithm.type(), algorithm) != null) {
                throw new IllegalStateException("Two implementations for " + algorithm.type());
            }
        }
        for (Algorithm type : Algorithm.values()) {
            if (!byType.containsKey(type)) {
                throw new IllegalStateException("No implementation for " + type);
            }
        }
        this.luaAlgorithms = List.copyOf(algorithms);
        this.executor = executor;
    }

    public RateLimitAlgorithm get(Algorithm type) {
        return byType.get(type);
    }

    @Override
    public void afterSingletonsInstantiated() {
        executor.preload(luaAlgorithms.stream().map(LuaRateLimitAlgorithm::script).toList());
    }
}
