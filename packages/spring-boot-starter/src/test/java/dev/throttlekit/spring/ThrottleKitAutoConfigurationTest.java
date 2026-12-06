package dev.throttlekit.spring;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ThrottleKitAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ThrottleKitAutoConfiguration.class))
            .withPropertyValues("throttlekit.base-url=http://localhost:8080", "throttlekit.api-key=test");

    @Test
    void registersClientAndAspect() {
        runner.run(ctx -> {
            assertThat(ctx).hasSingleBean(ThrottleKitClient.class);
            assertThat(ctx).hasSingleBean(RateLimitAspect.class);
            assertThat(ctx.getBean(ThrottleKitProperties.class).onError())
                    .isEqualTo(ThrottleKitProperties.OnError.FAIL_OPEN);
        });
    }
}
