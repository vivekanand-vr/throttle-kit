package dev.throttlekit.limiter.algorithm.lua;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Runs Lua scripts with {@code EVALSHA}, so only the 40-character digest travels on every call.
 *
 * <p>If Redis replies {@code NOSCRIPT} (its script cache is empty after a restart, a
 * {@code SCRIPT FLUSH}, or a failover), the script is loaded with {@code SCRIPT LOAD} and the call is
 * retried once.
 */
@Component
public class LuaScriptExecutor {

    private static final Logger log = LoggerFactory.getLogger(LuaScriptExecutor.class);

    private final StringRedisTemplate redis;
    private final MeterRegistry meters;
    private final Map<String, Timer> timers = new ConcurrentHashMap<>();
    private final AtomicLong noScriptReloads = new AtomicLong();

    public LuaScriptExecutor(StringRedisTemplate redis, MeterRegistry meters) {
        this.redis = redis;
        this.meters = meters;
    }

    /**
     * Runs a single-key script.
     *
     * @return the script's reply: a list of {@link Long} for the rate-limit scripts
     */
    public List<Object> execute(LuaScript script, String key, List<String> args) {
        byte[][] keysAndArgs = new byte[1 + args.size()][];
        keysAndArgs[0] = key.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < args.size(); i++) {
            keysAndArgs[i + 1] = args.get(i).getBytes(StandardCharsets.UTF_8);
        }

        Timer.Sample sample = Timer.start();
        try {
            return evalSha(script, keysAndArgs);
        } catch (RuntimeException e) {
            if (!isNoScript(e)) {
                throw e;
            }
            noScriptReloads.incrementAndGet();
            log.info("Redis replied NOSCRIPT for {}; reloading it", script);
            load(script);
            return evalSha(script, keysAndArgs);
        } finally {
            sample.stop(timer(script));
        }
    }

    private Timer timer(LuaScript script) {
        return timers.computeIfAbsent(script.name(), name -> Timer.builder("throttlekit.redis")
                .description("Redis round trip for one rate-limit script, including NOSCRIPT reloads")
                .tag("script", name)
                .register(meters));
    }

    /** Loads a script into Redis' script cache. Safe to call repeatedly. */
    public void load(LuaScript script) {
        String sha = redis.execute((RedisCallback<String>) connection ->
                connection.scriptingCommands().scriptLoad(script.sourceBytes()));
        if (!script.sha1().equals(sha)) {
            throw new IllegalStateException(
                    "Redis returned SHA " + sha + " for " + script.name() + ", expected " + script.sha1());
        }
    }

    /**
     * Loads every script up front so the first real request doesn't pay for a {@code NOSCRIPT}
     * round trip. Best effort: if Redis is down at startup, scripts load on first use instead.
     */
    public void preload(Collection<LuaScript> scripts) {
        try {
            scripts.forEach(this::load);
            log.info("Loaded {} Lua scripts into Redis: {}", scripts.size(), scripts);
        } catch (RuntimeException e) {
            log.warn("Could not preload Lua scripts ({}); they will load on first use", e.getMessage());
        }
    }

    /** How many times a {@code NOSCRIPT} reply forced a reload. Exposed for tests and metrics. */
    public long noScriptReloads() {
        return noScriptReloads.get();
    }

    private List<Object> evalSha(LuaScript script, byte[][] keysAndArgs) {
        return redis.execute((RedisCallback<List<Object>>) (RedisConnection connection) ->
                connection.scriptingCommands().evalSha(script.sha1(), ReturnType.MULTI, 1, keysAndArgs));
    }

    private static boolean isNoScript(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && message.contains("NOSCRIPT")) {
                return true;
            }
        }
        return false;
    }
}
