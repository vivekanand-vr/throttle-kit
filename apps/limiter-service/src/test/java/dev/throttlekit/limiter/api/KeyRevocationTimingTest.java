package dev.throttlekit.limiter.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import dev.throttlekit.limiter.auth.KeyScope;
import dev.throttlekit.limiter.auth.ServiceKey;
import dev.throttlekit.limiter.auth.ServiceKeyAuthenticator;
import dev.throttlekit.limiter.auth.ServiceKeyService;
import dev.throttlekit.limiter.auth.ServiceKeyService.CreatedKey;

/** Issue 002: revoking announced the change before the transaction committed. */
@DisplayName("Key revocation: evict and announce only after commit")
class KeyRevocationTimingTest extends ApiTestBase {

    @Autowired
    ServiceKeyService keys;

    @Autowired
    ServiceKeyAuthenticator authenticator;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    @DisplayName("a request that arrives between revoke and commit can't leave the key cached as valid")
    void requestBetweenRevokeAndCommit() throws Exception {
        CreatedKey created = keys.create(uniqueName("race"), KeyScope.CHECK);
        String secret = created.secret();
        assertThat(authenticator.authenticate(secret)).as("cached as valid").isPresent();

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            keys.revoke(created.key().id());

            // Another request, on another connection: it can't see the uncommitted revocation. With the old
            // code the key had already been evicted, so this request reloaded it and cached it as valid.
            Optional<ServiceKey> seenByOthers = onAnotherThread(secret);
            assertThat(seenByOthers).as("not committed yet, so still valid for everyone else").isPresent();
        });

        assertThat(authenticator.authenticate(secret))
                .as("committed: the cached copy is dropped and the next lookup sees the revocation")
                .isEmpty();
    }

    private Optional<ServiceKey> onAnotherThread(String secret) {
        try {
            return CompletableFuture.supplyAsync(() -> authenticator.authenticate(secret)).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("lookup on another thread failed", e);
        }
    }
}
