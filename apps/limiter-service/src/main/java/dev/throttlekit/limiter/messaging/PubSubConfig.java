package dev.throttlekit.limiter.messaging;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Subscribes every {@link ChannelSubscriber} bean.
 *
 * <p>The listener container is deliberately <b>not</b> a Spring-managed lifecycle bean: Spring would start
 * it during startup, and if Redis is down that fails the whole service, although the data plane works
 * without Redis (failure policy) and without pub/sub (cache refresh backstop). {@link PubSubStarter} starts
 * it once the app is ready instead, and keeps retrying in the background with backoff until Redis answers.
 */
@Configuration(proxyBeanMethods = false)
public class PubSubConfig {

    @Bean
    PubSubStarter pubSubStarter(RedisConnectionFactory connectionFactory, List<ChannelSubscriber> subscribers) {
        return new PubSubStarter(connectionFactory, subscribers);
    }

    /** Owns the listener container: starts it when the app is ready, retries on failure, stops it on shutdown. */
    public static final class PubSubStarter implements DisposableBean {

        private static final Logger log = LoggerFactory.getLogger(PubSubStarter.class);
        private static final Duration FIRST_RETRY = Duration.ofMillis(500);
        private static final Duration MAX_RETRY = Duration.ofSeconds(30);

        private final RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        private volatile Thread retrier;

        PubSubStarter(RedisConnectionFactory connectionFactory, List<ChannelSubscriber> subscribers) {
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
            container.afterPropertiesSet();
        }

        @EventListener(ApplicationReadyEvent.class)
        public void start() {
            if (tryStart()) {
                return;
            }
            retrier = Thread.ofVirtual().name("pubsub-starter").start(() -> {
                Duration wait = FIRST_RETRY;
                while (!container.isRunning()) {
                    try {
                        Thread.sleep(wait);
                    } catch (InterruptedException e) {
                        return; // shutting down
                    }
                    if (tryStart()) {
                        log.info("Redis pub/sub subscribed after retrying");
                        return;
                    }
                    Duration doubled = wait.multipliedBy(2);
                    wait = doubled.compareTo(MAX_RETRY) > 0 ? MAX_RETRY : doubled;
                }
            });
        }

        public boolean isSubscribed() {
            return container.isRunning();
        }

        @Override
        public void destroy() throws Exception {
            Thread t = retrier;
            if (t != null) {
                t.interrupt();
            }
            container.destroy();
        }

        private boolean tryStart() {
            try {
                container.start();
                return container.isRunning();
            } catch (RuntimeException e) {
                log.warn("Redis pub/sub not available yet ({}); rule changes from other nodes arrive via the "
                        + "periodic cache refresh until it is", e.getMessage());
                return false;
            }
        }
    }
}
