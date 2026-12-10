package dev.throttlekit.spring;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@DisplayName("Auto-configuration")
class ThrottleKitAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ThrottleKitAutoConfiguration.class));

    @Test
    @DisplayName("registers the client, aspect and error listener, with documented defaults")
    void defaults() {
        runner.withPropertyValues("throttlekit.api-key=tk_live_x").run(ctx -> {
            assertThat(ctx).hasSingleBean(ThrottleKitClient.class);
            assertThat(ctx).hasSingleBean(RateLimitAspect.class);
            assertThat(ctx).hasSingleBean(ThrottleKitErrorListener.class);
            ThrottleKitProperties p = ctx.getBean(ThrottleKitProperties.class);
            assertThat(p.baseUrl()).isEqualTo("http://localhost:8080");
            assertThat(p.onError()).isEqualTo(ThrottleKitProperties.OnError.FAIL_OPEN);
            assertThat(p.timeout().toMillis()).isEqualTo(50);
            assertThat(p.headers()).isTrue();
            assertThat(p.warmUp()).isTrue();
        });
    }

    @Test
    @DisplayName("binds on-error written as in the docs (fail-closed)")
    void bindsKebabCase() {
        runner.withPropertyValues("throttlekit.api-key=x", "throttlekit.on-error=fail-closed")
                .run(ctx -> assertThat(ctx.getBean(ThrottleKitProperties.class).onError())
                        .isEqualTo(ThrottleKitProperties.OnError.FAIL_CLOSED));
    }

    @Test
    @DisplayName("refuses to start without an api-key, and says how to fix it")
    void apiKeyRequired() {
        runner.run(ctx -> assertThat(ctx).hasFailed()
                .getFailure().rootCause().hasMessageContaining("throttlekit.api-key is required"));
    }

    @Test
    @DisplayName("throttlekit.enabled=false turns everything off, api-key not needed")
    void canBeDisabled() {
        runner.withPropertyValues("throttlekit.enabled=false").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).doesNotHaveBean(RateLimitAspect.class);
        });
    }

    @Test
    @DisplayName("an application's own client bean replaces the default")
    void customClient() {
        runner.withPropertyValues("throttlekit.api-key=x")
                .withBean(ThrottleKitClient.class, () -> request -> new Decision(true, 1, 1, 0, 0, 1, false))
                .run(ctx -> assertThat(ctx.getBean(ThrottleKitClient.class)).isNotInstanceOf(RestThrottleKitClient.class));
    }
}
