package dev.throttlekit.spring;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Warms the {@link ThrottleKitClient} up during startup, <b>before the web server accepts requests</b>.
 *
 * <p>Without it, the first protected request after each start pays for class loading and a new connection
 * (~100 ms measured), exceeds the 50 ms timeout, and goes through unlimited (fail-open) or gets a 503
 * (fail-closed). Running in an early lifecycle phase (the embedded web server starts in a later one)
 * means no request can arrive before the warm-up has finished. Disable with {@code throttlekit.warm-up=false}.
 */
public class ThrottleKitWarmUp implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ThrottleKitWarmUp.class);

    private final ThrottleKitClient client;
    private volatile boolean running;

    public ThrottleKitWarmUp(ThrottleKitClient client) {
        this.client = client;
    }

    @Override
    public void start() {
        long start = System.nanoTime();
        client.warmUp();
        running = true;
        log.debug("ThrottleKit client warmed up in {} ms", (System.nanoTime() - start) / 1_000_000);
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Well before the embedded web server's phase, so warm-up completes before traffic can arrive. */
    @Override
    public int getPhase() {
        return 0;
    }
}
