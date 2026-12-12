package dev.throttlekit.limiter.rules;

import java.util.List;
import java.util.Optional;
import java.util.Set;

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
 *   <li>The names of all existing rules are kept in a small set. A name that isn't in it is answered
 *       "not found" from memory, so a flood of made-up ruleIds costs no Postgres queries and fills no cache
 *       (issue 004). Any rule-change message reloads the set; it is also refreshed every {@code cache-ttl}.
 *       If Postgres is unreachable and the set was never loaded, lookups fall back to one query per name.</li>
 * </ul>
 */
@Component
public class RuleCache {

    private static final long MAX_RULES = 10_000;

    private final RuleRepository repository;
    private final LoadingCache<String, Optional<Rule>> cache;
    /** One entry: the names of every rule. */
    private final LoadingCache<Boolean, Set<String>> names;
    private final Counter loads;
    private final Counter pubsubRefreshes;

    public RuleCache(RuleRepository repository, ThrottleKitProperties properties, MeterRegistry meterRegistry) {
        this.repository = repository;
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
        Counter nameLoads = reloads(meterRegistry, "names");
        this.names = Caffeine.newBuilder()
                .refreshAfterWrite(properties.rules().cacheTtl())
                .build(key -> {
                    nameLoads.increment();
                    return Set.copyOf(repository.findAllNames());
                });
        CaffeineCacheMetrics.monitor(meterRegistry, cache, "rules");
    }

    /**
     * Loads every rule (and the name set) up front, so the first check of each rule after a restart doesn't pay
     * for a Postgres query (issue 017). Best effort: if Postgres is down, rules load on first use as usual.
     *
     * @return how many rules were loaded, or -1 if it failed
     */
    public int preload() {
        try {
            List<Rule> all = repository.findAll();
            all.forEach(rule -> cache.put(rule.name(), Optional.of(rule)));
            names.put(Boolean.TRUE, all.stream().map(Rule::name).collect(java.util.stream.Collectors.toUnmodifiableSet()));
            return all.size();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    public Optional<Rule> get(String name) {
        if (!exists(name)) {
            return Optional.empty();
        }
        return cache.get(name);
    }

    private boolean exists(String name) {
        try {
            return names.get(Boolean.TRUE).contains(name);
        } catch (RuntimeException e) {
            return true; // names never loaded and Postgres unreachable: let the per-rule lookup decide
        }
    }

    /**
     * Reacts to a change announced by any node, including this one. Refreshes in the background only
     * if this node holds an older copy, so duplicate or late messages are harmless.
     */
    public void onRuleChanged(String name, long version, boolean deleted) {
        // A rule appeared or disappeared (or changed): reload the name set on its next use, synchronously, so a
        // check right after "create rule" never sees a stale "not found".
        names.invalidate(Boolean.TRUE);
        if (deleted) {
            // Drop it now instead of refreshing in the background: a rule created again right after (same
            // name, same version number, new UUID) must never be answered from the old copy (issue 005).
            cache.invalidate(name);
            return;
        }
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
                .description("Rule reloads from Postgres: 'load' = miss or periodic refresh, 'pubsub' = change message, "
                        + "'names' = reload of the set of rule names")
                .tag("reason", reason)
                .register(meters);
    }

    /** For tests and diagnostics. */
    Optional<Rule> peek(String name) {
        Optional<Rule> cached = cache.getIfPresent(name);
        return cached == null ? Optional.empty() : cached;
    }
}
