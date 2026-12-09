package dev.throttlekit.limiter.auth;

import java.time.Instant;
import java.util.UUID;

/** A stored service key. The secret itself is never stored, only its hash. */
public record ServiceKey(UUID id, String name, String keyPrefix, KeyScope scope, Instant createdAt,
                         Instant lastUsedAt, Instant revokedAt) {

    public boolean revoked() {
        return revokedAt != null;
    }
}
