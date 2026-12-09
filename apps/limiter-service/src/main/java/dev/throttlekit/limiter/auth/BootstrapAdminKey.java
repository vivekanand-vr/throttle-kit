package dev.throttlekit.limiter.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import dev.throttlekit.limiter.config.ThrottleKitProperties;

/** Creates the first ADMIN key from {@code TK_BOOTSTRAP_ADMIN_KEY} when the key table is empty. */
@Component
public class BootstrapAdminKey implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminKey.class);
    private static final int MIN_LENGTH = 16;

    private final ServiceKeyService keys;
    private final String secret;

    public BootstrapAdminKey(ServiceKeyService keys, ThrottleKitProperties properties) {
        this.keys = keys;
        this.secret = properties.bootstrapAdminKey();
    }

    @Override
    public void run(ApplicationArguments args) {
        if (secret == null || secret.isBlank()) {
            return;
        }
        if (secret.length() < MIN_LENGTH) {
            log.warn("Ignoring throttlekit.bootstrap-admin-key: it must be at least {} characters", MIN_LENGTH);
            return;
        }
        if (keys.bootstrapAdminKey(secret)) {
            log.info("Created bootstrap ADMIN key '{}…'. Create real keys and revoke it.", ServiceKeys.displayPrefix(secret));
        }
    }
}
