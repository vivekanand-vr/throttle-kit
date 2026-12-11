package dev.throttlekit.limiter.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.throttlekit.limiter.config.ThrottleKitProperties;
import dev.throttlekit.limiter.messaging.ChannelSubscriber;
import dev.throttlekit.limiter.messaging.Channels;

/**
 * Turns a raw bearer token into a {@link ServiceKey}, with a cache in front of Postgres so the hot path
 * doesn't hit the database. Revocations arrive on {@code keys.revoked} and take effect at once; if a node
 * misses the message, its cache entry still expires after {@code auth.cache-ttl}.
 */
@Component
public class ServiceKeyAuthenticator implements ChannelSubscriber {

    private static final Logger log = LoggerFactory.getLogger(ServiceKeyAuthenticator.class);
    private static final Duration TOUCH_INTERVAL = Duration.ofMinutes(1);
    private static final int MAX_KEY_LENGTH = 200;

    private final ServiceKeyRepository repository;
    private final ObjectMapper json;
    private final LoadingCache<String, Optional<ServiceKey>> byHash;
    /** When each key's {@code last_used_at} was last written, so a busy key causes one write per minute, not per request. */
    private final Map<UUID, Long> lastTouched = new ConcurrentHashMap<>();

    public ServiceKeyAuthenticator(ServiceKeyRepository repository, ThrottleKitProperties properties, ObjectMapper json) {
        this.repository = repository;
        this.json = json;
        this.byHash = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterWrite(properties.auth().cacheTtl())
                .build(repository::findActiveByHash);
    }

    public Optional<ServiceKey> authenticate(String rawKey) {
        if (rawKey == null || rawKey.isBlank() || rawKey.length() > MAX_KEY_LENGTH) {
            return Optional.empty();
        }
        Optional<ServiceKey> key = byHash.get(ServiceKeys.hash(rawKey));
        key.ifPresent(this::touchOccasionally);
        return key;
    }

    /**
     * Makes {@code secret} a valid CHECK key in this node's memory only (never stored), so the start-up warm-up
     * can send real requests through the whole HTTP stack. Pair with {@link #forget(String)} (issue 017).
     */
    public void admitForWarmUp(String secret) {
        byHash.put(ServiceKeys.hash(secret), Optional.of(new ServiceKey(UUID.randomUUID(), "warm-up",
                "warm-up", KeyScope.CHECK, Instant.now(), null, null)));
    }

    public void forget(String secret) {
        byHash.invalidate(ServiceKeys.hash(secret));
    }

    /** Drops a revoked key from this node's cache. */
    public void evict(String keyHash) {
        byHash.invalidate(keyHash);
    }

    @Override
    public String channel() {
        return Channels.KEYS_REVOKED;
    }

    @Override
    public void onMessage(String payload) {
        try {
            evict(json.readTree(payload).path("keyHash").asText());
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("not JSON", e);
        }
    }

    private void touchOccasionally(ServiceKey key) {
        long now = System.currentTimeMillis();
        boolean[] due = {false};
        lastTouched.compute(key.id(), (id, previous) -> {
            if (previous == null || now - previous >= TOUCH_INTERVAL.toMillis()) {
                due[0] = true; // exactly one thread per interval gets here
                return now;
            }
            return previous;
        });
        if (!due[0]) {
            return;
        }
        Thread.startVirtualThread(() -> {
            try {
                repository.touch(key.id());
            } catch (RuntimeException e) {
                log.debug("Could not update last_used_at for key {}: {}", key.keyPrefix(), e.getMessage());
            }
        });
    }
}
