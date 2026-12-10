package dev.throttlekit.spring;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Everything needed for {@link RateLimit}: add the dependency, set {@code throttlekit.api-key}, annotate.
 * Turn it off with {@code throttlekit.enabled=false}.
 */
@AutoConfiguration
@ConditionalOnClass(RestClient.class)
@ConditionalOnProperty(prefix = "throttlekit", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ThrottleKitProperties.class)
public class ThrottleKitAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    ThrottleKitClient throttleKitClient(ThrottleKitProperties properties, ObjectProvider<ObjectMapper> objectMapper) {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new IllegalStateException("throttlekit.api-key is required: a ThrottleKit service key with CHECK "
                    + "scope (or set throttlekit.enabled=false)");
        }
        return new RestThrottleKitClient(properties, objectMapper.getIfAvailable(ObjectMapper::new));
    }

    @Bean
    @ConditionalOnMissingBean
    ThrottleKitErrorListener throttleKitErrorListener() {
        return ThrottleKitErrorListener.rateLimitedLog();
    }

    @Bean
    @ConditionalOnMissingBean
    RateLimitAspect rateLimitAspect(ThrottleKitClient client, ThrottleKitProperties properties,
                                    ThrottleKitErrorListener errors) {
        return new RateLimitAspect(client, properties, errors);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    RateLimitExceptionHandler rateLimitExceptionHandler() {
        return new RateLimitExceptionHandler();
    }

    /** See {@link ThrottleKitWarmUp}: warms the client up before the web server accepts requests. */
    @Bean
    @ConditionalOnProperty(prefix = "throttlekit", name = "warm-up", havingValue = "true", matchIfMissing = true)
    ThrottleKitWarmUp throttleKitWarmUp(ThrottleKitClient client) {
        return new ThrottleKitWarmUp(client);
    }
}
