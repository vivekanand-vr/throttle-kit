package dev.throttlekit.spring;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@AutoConfiguration
@EnableConfigurationProperties(ThrottleKitProperties.class)
public class ThrottleKitAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    ThrottleKitClient throttleKitClient(ThrottleKitProperties props) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory();
        requestFactory.setReadTimeout(props.timeout());
        RestClient restClient = RestClient.builder()
                .baseUrl(props.baseUrl())
                .defaultHeader("Authorization", "Bearer " + (props.apiKey() == null ? "" : props.apiKey()))
                .requestFactory(requestFactory)
                .build();
        return new RestThrottleKitClient(restClient);
    }

    @Bean
    @ConditionalOnMissingBean
    RateLimitAspect rateLimitAspect(ThrottleKitClient client, ThrottleKitProperties props) {
        return new RateLimitAspect(client, props);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    RateLimitExceptionHandler rateLimitExceptionHandler() {
        return new RateLimitExceptionHandler();
    }
}
