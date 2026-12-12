package dev.throttlekit.limiter.config;

import java.time.Duration;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.protocol.CommandType;
import io.lettuce.core.protocol.RedisCommand;

/**
 * Lettuce settings for the hot path.
 *
 * <ul>
 *   <li><b>Two timeouts.</b> The rate-limit scripts ({@code EVAL}/{@code EVALSHA}) get
 *       {@code throttlekit.redis.script-timeout} (50 ms). Everything else (connection handshake, pub/sub,
 *       {@code SCRIPT LOAD}, {@code PUBLISH}) keeps {@code spring.data.redis.timeout}. A single 50 ms timeout
 *       would also apply to the connection handshake, so a slightly slow network could never connect.</li>
 *   <li><b>Reject, don't queue, while disconnected.</b> By default Lettuce queues commands during a
 *       disconnect and replays them after reconnecting. For a rate limiter that's the wrong trade: every check
 *       would wait out the timeout during an outage, and a reconnect would replay a flood of stale checks.
 *       With {@code REJECT_COMMANDS}, checks fail at once, the circuit breaker opens quickly, and the failure
 *       policy answers instead. Lettuce still reconnects (and re-subscribes pub/sub) in the background.</li>
 *   <li><b>One shared connection for the hot path</b> (Lettuce multiplexes every thread over it), unless
 *       {@code throttlekit.redis.share-connection=false}: then each command borrows a pooled connection
 *       ({@code spring.data.redis.lettuce.pool.*}). Measured in docs/notes/benchmarks.md.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class RedisClientConfig {

    /** Lettuce's own default when {@code spring.data.redis.timeout} isn't set. */
    private static final Duration LETTUCE_DEFAULT_TIMEOUT = Duration.ofSeconds(60);

    @Bean
    LettuceClientConfigurationBuilderCustomizer throttleKitLettuceOptions(DataRedisProperties redis,
                                                                          ThrottleKitProperties throttleKit) {
        Duration defaultTimeout = redis.getTimeout() != null ? redis.getTimeout() : LETTUCE_DEFAULT_TIMEOUT;
        Duration scriptTimeout = throttleKit.redis().scriptTimeout();
        return builder -> {
            SocketOptions.Builder socket = SocketOptions.builder();
            if (redis.getConnectTimeout() != null) {
                socket.connectTimeout(redis.getConnectTimeout());
            }
            builder.clientOptions(ClientOptions.builder()
                    .autoReconnect(true)
                    .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                    .timeoutOptions(TimeoutOptions.builder()
                            .timeoutCommands(true)
                            .timeoutSource(new HotPathTimeouts(scriptTimeout, defaultTimeout))
                            .build())
                    .socketOptions(socket.build())
                    .build());
        };
    }

    @Bean
    static BeanPostProcessor throttleKitConnectionSharing(Environment environment) {
        boolean share = environment.getProperty("throttlekit.redis.share-connection", Boolean.class, true);
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof LettuceConnectionFactory factory) {
                    factory.setShareNativeConnection(share);
                }
                return bean;
            }
        };
    }

    /** Short timeout for the rate-limit scripts, the normal one for everything else. */
    static final class HotPathTimeouts extends TimeoutOptions.TimeoutSource {

        private final long scriptMillis;
        private final long defaultMillis;

        HotPathTimeouts(Duration scriptTimeout, Duration defaultTimeout) {
            this.scriptMillis = scriptTimeout.toMillis();
            this.defaultMillis = defaultTimeout.toMillis();
        }

        @Override
        public long getTimeout(RedisCommand<?, ?, ?> command) {
            return command.getType() == CommandType.EVALSHA || command.getType() == CommandType.EVAL
                    ? scriptMillis
                    : defaultMillis;
        }
    }
}
