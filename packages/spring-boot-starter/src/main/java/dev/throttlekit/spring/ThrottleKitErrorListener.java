package dev.throttlekit.spring;

import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Told whenever ThrottleKit couldn't make a decision (then {@code throttlekit.on-error} applies).
 * Define a bean of this type to send these to your own logging or metrics.
 */
@FunctionalInterface
public interface ThrottleKitErrorListener {

    void onError(ThrottleKitException error, String rule);

    /** Default: a WARN log at most once every 10 seconds, with a count of the ones it skipped. */
    static ThrottleKitErrorListener rateLimitedLog() {
        Logger log = LoggerFactory.getLogger(ThrottleKitErrorListener.class);
        AtomicLong lastLogged = new AtomicLong();
        AtomicLong suppressed = new AtomicLong();
        return (error, rule) -> {
            long now = System.currentTimeMillis();
            long last = lastLogged.get();
            if (now - last < 10_000 || !lastLogged.compareAndSet(last, now)) {
                suppressed.incrementAndGet();
                return;
            }
            long skipped = suppressed.getAndSet(0);
            log.warn("ThrottleKit could not decide for rule '{}': {}{}", rule, error.getMessage(),
                    skipped > 0 ? " (" + skipped + " similar errors suppressed)" : "");
        };
    }
}
