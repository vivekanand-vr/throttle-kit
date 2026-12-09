package dev.throttlekit.limiter.rules;

import java.util.Optional;

import org.springframework.stereotype.Component;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;

import dev.throttlekit.limiter.config.ThrottleKitProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.cache.CaffeineCacheMetrics;

/**
 * In-memory copy of rules for the hot path (docs/PRODUCT.md §5.3, §6.5).
 *
 * <ul>
 *   <li>A cold miss loads from Postgres once. After that, reads never touch Postgres.</li>
 *   <li>Entries <b>refresh</b> in the background after {@code cache-ttl} rather than expiring. A failed
 *       refresh keeps the last known rule, so checks keep working while Postgres is down.</li>
 *   <li>A {@code rules.updated} message with a newer version triggers an immediate background refresh.
 *       If a node misses the message, the {@code cache-ttl} refresh still corrects it.</li>
 *   <li>Unknown rule names are cached as empty too, so unknown ruleIds don't hit Postgres on every check.
 *       Creating a rule publishes a message that replaces the empty entry.</li>
 * </ul>
 */
@Component
public class RuleCache {

    private static final long MAX_RULES = 10_000;

    private final LoadingCache<String, Optional<Rule>> cache;
    private final Counter loads;
    private final Counter pubsubRefreshes;

    public RuleCache(RuleRepository repository, ThrottleKitProperties properties, MeterRegistry meterRegistry) {
        this.loads = reloads(meterRegistry, "load");
        this.pubsubRefreshes = reloads(meterRegistry, "pubsub");
        this.cache = Caffeine.newBuilder()
                .maximumSize(MAX_RULES)
                .refreshAfterWrite(properties.rules().cacheTtl())
                .expireAfterAccess(properties.rules().idleEviction())
                .recordStats()
                .build(name -> {
                    loads.increment(); // cold miss or periodic refresh
                    return repository.findByName(name);
                });
        CaffeineCacheMetrics.monitor(meterRegistry, cache, "rules");
    }

    public Optional<Rule> get(String name) {
        return cache.get(name);
    }

    /**
     * Reacts to a change announced by any node, including this one. Refreshes in the background only
     * if this node holds an older copy, so duplicate or late messages are harmless.
     */
    public void onRuleChanged(String name, long version, boolean deleted) {
        Optional<Rule> cached = cache.getIfPresent(name);
        if (cached == null) {
            return; // not cached here: the next check loads the current version anyway
        }
        boolean stale = deleted || cached.isEmpty() || cached.get().version() < version;
        if (stale) {
            pubsubRefreshes.increment();
            cache.refresh(name);
        }
    }

    private static Counter reloads(MeterRegistry meters, String reason) {
        return Counter.builder("throttlekit.rule.cache.reloads")
                .description("Rule reloads from Postgres: 'load' = miss or periodic refresh, 'pubsub' = change message")
                .tag("reason", reason)
                .register(meters);
    }

    /** For tests and diagnostics. */
    Optional<Rule> peek(String name) {
        Optional<Rule> cached = cache.getIfPresent(name);
        return cached == null ? Optional.empty() : cached;
    }
}
