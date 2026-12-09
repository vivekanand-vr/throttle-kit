package dev.throttlekit.limiter.messaging;

/**
 * A Redis pub/sub listener. Every bean implementing this is subscribed by {@link PubSubConfig}.
 *
 * <p>Pub/sub is fire-and-forget: a node that is disconnected when a message is sent never sees it.
 * Subscribers must therefore be optimisations on top of a mechanism that heals by itself (TTLs).
 */
public interface ChannelSubscriber {

    String channel();

    void onMessage(String payload);
}
