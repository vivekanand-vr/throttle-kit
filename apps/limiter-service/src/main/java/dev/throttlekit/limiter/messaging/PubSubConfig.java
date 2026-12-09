package dev.throttlekit.limiter.messaging;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration(proxyBeanMethods = false)
public class PubSubConfig {

    private static final Logger log = LoggerFactory.getLogger(PubSubConfig.class);

    @Bean
    RedisMessageListenerContainer redisMessageListenerContainer(RedisConnectionFactory connectionFactory,
                                                               List<ChannelSubscriber> subscribers) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        for (ChannelSubscriber subscriber : subscribers) {
            container.addMessageListener((message, pattern) -> {
                String payload = new String(message.getBody(), StandardCharsets.UTF_8);
                try {
                    subscriber.onMessage(payload);
                } catch (RuntimeException e) {
                    log.warn("Ignoring bad message on {}: {} ({})", subscriber.channel(), payload, e.getMessage());
                }
            }, new ChannelTopic(subscriber.channel()));
        }
        return container;
    }
}
