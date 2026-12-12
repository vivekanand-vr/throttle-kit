package dev.throttlekit.limiter.rules;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import dev.throttlekit.limiter.messaging.ChannelSubscriber;
import dev.throttlekit.limiter.messaging.Channels;

/**
 * Tells every node about rule changes. Runs only after the change has committed, so nobody reloads a
 * rule before Postgres has it.
 */
@Component
public class RuleChangeBroadcaster implements ChannelSubscriber {

    private static final Logger log = LoggerFactory.getLogger(RuleChangeBroadcaster.class);

    private final RuleCache cache;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    public RuleChangeBroadcaster(RuleCache cache, StringRedisTemplate redis, ObjectMapper json) {
        this.cache = cache;
        this.redis = redis;
        this.json = json;
    }

    @TransactionalEventListener
    public void afterCommit(RuleChangedEvent event) {
        // This node first, so it's consistent even if Redis pub/sub is down.
        cache.onRuleChanged(event.ruleId(), event.version(), event.deleted());
        try {
            String payload = json.writeValueAsString(event);
            redis.convertAndSend(Channels.RULES_UPDATED, payload);
        } catch (RuntimeException e) { // includes JacksonException, which is unchecked in Jackson 3
            log.warn("Could not publish {} for {} ({}); other nodes will pick it up on their next cache refresh",
                    Channels.RULES_UPDATED, event.ruleId(), e.getMessage());
        }
    }

    @Override
    public String channel() {
        return Channels.RULES_UPDATED;
    }

    @Override
    public void onMessage(String payload) {
        try {
            JsonNode node = json.readTree(payload);
            cache.onRuleChanged(node.path("ruleId").asString(), node.path("version").asLong(),
                    node.path("deleted").asBoolean(false));
        } catch (JacksonException e) {
            throw new IllegalArgumentException("not JSON", e);
        }
    }
}
