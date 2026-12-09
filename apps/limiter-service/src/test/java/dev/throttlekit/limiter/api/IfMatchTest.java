package dev.throttlekit.limiter.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.throttlekit.limiter.error.ApiException;

@DisplayName("If-Match parsing")
class IfMatchTest {

    @Test
    void acceptsCommonForms() {
        assertThat(RuleController.parseVersion("\"7\"")).isEqualTo(7);
        assertThat(RuleController.parseVersion("7")).isEqualTo(7);
        assertThat(RuleController.parseVersion("W/\"7\"")).isEqualTo(7);
        assertThat(RuleController.parseVersion(null)).isNull();
        assertThat(RuleController.parseVersion(" ")).isNull();
    }

    @Test
    void rejectsGarbage() {
        assertThatThrownBy(() -> RuleController.parseVersion("\"abc\"")).isInstanceOf(ApiException.class);
    }
}
