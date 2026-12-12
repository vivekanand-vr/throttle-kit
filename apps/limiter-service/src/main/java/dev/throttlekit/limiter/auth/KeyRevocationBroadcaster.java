package dev.throttlekit.limiter.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import dev.throttlekit.limiter.messaging.Channels;

/**
 * Drops a revoked key from this node's cache and tells every other node, but only after the revocation
 * has committed.
 *
 * <p>Doing it inside the transaction left a window: a request arriving after the eviction but before the
 * commit reloaded the key from Postgres, where it was not revoked yet, and cached it as valid for up to
 * {@code auth.cache-ttl}. The same pattern as {@code RuleChangeBroadcaster}.
 */
@Component
public class KeyRevocationBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(KeyRevocationBroadcaster.class);

    private final ServiceKeyAuthenticator authenticator;
    private final StringRedisTemplate redis;

    public KeyRevocationBroadcaster(ServiceKeyAuthenticator authenticator, StringRedisTemplate redis) {
        this.authenticator = authenticator;
        this.redis = redis;
    }

    @TransactionalEventListener
    public void afterCommit(KeyRevokedEvent event) {
        authenticator.evict(event.keyHash()); // this node first, so it holds even if Redis pub/sub is down
        try {
            redis.convertAndSend(Channels.KEYS_REVOKED, "{\"keyHash\":\"" + event.keyHash() + "\"}");
        } catch (RuntimeException e) {
            log.warn("Could not publish {} ({}); other nodes drop the key when their cache expires",
                    Channels.KEYS_REVOKED, e.getMessage());
        }
    }
}
