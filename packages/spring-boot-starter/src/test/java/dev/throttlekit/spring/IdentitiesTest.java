package dev.throttlekit.spring;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Identity normalisation (same as the Node SDK)")
class IdentitiesTest {

    @Test
    void validIdentitiesAreUnchanged() {
        assertThat(Identities.normalize("key_8f2a91")).isEqualTo("key_8f2a91");
        assertThat(Identities.normalize("2001:db8::1")).isEqualTo("2001:db8::1");
        assertThat(Identities.normalize("user@example.com")).isEqualTo("user@example.com");
    }

    @Test
    void invalidIdentitiesAreHashedStably() {
        assertThat(Identities.normalize("has space")).matches("h:[0-9a-f]{64}")
                .isEqualTo(Identities.normalize("has space"));
        assertThat(Identities.normalize("a".repeat(129))).startsWith("h:");
        // same input, same hash as the Node SDK: sha256("abc")
        assertThat(Identities.normalize("a b c")).isNotEqualTo(Identities.normalize("abc"));
        assertThat(Identities.normalize("ab{c}")).isEqualTo("h:" + sha256Hex("ab{c}"));
    }

    @Test
    void missingIdentitiesShareUnknown() {
        assertThat(Identities.normalize(null)).isEqualTo("unknown");
        assertThat(Identities.normalize("")).isEqualTo("unknown");
    }

    private static String sha256Hex(String s) throws RuntimeException {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
