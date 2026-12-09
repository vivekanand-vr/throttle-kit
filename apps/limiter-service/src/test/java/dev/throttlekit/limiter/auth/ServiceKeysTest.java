package dev.throttlekit.limiter.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Service key format and hashing")
class ServiceKeysTest {

    @Test
    @DisplayName("keys are tk_live_ + 43 base62 characters, and unique")
    void format() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            String key = ServiceKeys.generate();
            assertThat(key).matches("tk_live_[0-9A-Za-z]{43}");
            assertThat(seen.add(key)).isTrue();
        }
    }

    @Test
    @DisplayName("hash is SHA-256 hex; the display prefix is 12 characters")
    void hashAndPrefix() {
        assertThat(ServiceKeys.hash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(ServiceKeys.displayPrefix("tk_live_9f2cXYZ")).isEqualTo("tk_live_9f2c");
    }

    @Test
    @DisplayName("ADMIN can do what CHECK can; CHECK can't administer")
    void scopes() {
        assertThat(KeyScope.ADMIN.allows(KeyScope.CHECK)).isTrue();
        assertThat(KeyScope.ADMIN.allows(KeyScope.ADMIN)).isTrue();
        assertThat(KeyScope.CHECK.allows(KeyScope.CHECK)).isTrue();
        assertThat(KeyScope.CHECK.allows(KeyScope.ADMIN)).isFalse();
    }
}
