package dev.throttlekit.limiter.auth;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import dev.throttlekit.limiter.error.ApiException;
import dev.throttlekit.limiter.messaging.Channels;

/** Creates, lists and revokes service keys. */
@Service
public class ServiceKeyService {

    private static final Logger log = LoggerFactory.getLogger(ServiceKeyService.class);

    private final ServiceKeyRepository repository;
    private final ServiceKeyAuthenticator authenticator;
    private final StringRedisTemplate redis;

    public ServiceKeyService(ServiceKeyRepository repository, ServiceKeyAuthenticator authenticator,
                             StringRedisTemplate redis) {
        this.repository = repository;
        this.authenticator = authenticator;
        this.redis = redis;
    }

    /** The only time the full secret is available. */
    public record CreatedKey(ServiceKey key, String secret) {}

    @Transactional
    public CreatedKey create(String name, KeyScope scope) {
        String secret = ServiceKeys.generate();
        ServiceKey key = repository.insert(name, ServiceKeys.displayPrefix(secret), ServiceKeys.hash(secret), scope);
        return new CreatedKey(key, secret);
    }

    @Transactional(readOnly = true)
    public List<ServiceKey> list() {
        return repository.findAll();
    }

    @Transactional
    public void revoke(UUID id) {
        String hash = repository.revoke(id).orElseThrow(() -> repository.exists(id)
                ? ApiException.conflict("key_already_revoked", "Key " + id + " is already revoked")
                : ApiException.notFound("key_not_found", "No key with id " + id));
        authenticator.evict(hash);
        try {
            redis.convertAndSend(Channels.KEYS_REVOKED, "{\"keyHash\":\"" + hash + "\"}");
        } catch (RuntimeException e) {
            log.warn("Could not publish {} ({}); other nodes drop the key when their cache expires",
                    Channels.KEYS_REVOKED, e.getMessage());
        }
    }

    /**
     * Stores a known secret as an ADMIN key, but only if no keys exist yet. Used once, so a fresh
     * install has a way in (docs/PRODUCT.md §17.1).
     *
     * @return true if the key was created
     */
    @Transactional
    public boolean bootstrapAdminKey(String secret) {
        if (repository.count() > 0) {
            return false;
        }
        repository.insert("bootstrap-admin", ServiceKeys.displayPrefix(secret), ServiceKeys.hash(secret), KeyScope.ADMIN);
        return true;
    }
}
