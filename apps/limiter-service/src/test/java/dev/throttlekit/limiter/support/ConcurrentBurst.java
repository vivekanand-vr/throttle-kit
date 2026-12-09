package dev.throttlekit.limiter.support;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntPredicate;

/**
 * Fires {@code requests} calls at the same instant, one virtual thread each, and counts how many
 * were admitted. All threads park on a start gate first, so the calls overlap as much as possible.
 *
 * <p>Used by the Phase 1 race test, and by Phase 2 to show the Lua algorithms admit exactly the limit.
 */
public final class ConcurrentBurst {

    private ConcurrentBurst() {}

    public record Result(int requests, int admitted, int rejected, Duration elapsed) {
        @Override
        public String toString() {
            return "%d requests -> %d admitted, %d rejected in %d ms"
                    .formatted(requests, admitted, rejected, elapsed.toMillis());
        }
    }

    /**
     * @param requests how many concurrent calls to make
     * @param call     the call under test; receives the request index, returns {@code true} if admitted
     */
    public static Result fire(int requests, IntPredicate call) throws InterruptedException {
        CountDownLatch ready = new CountDownLatch(requests);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(requests);
        AtomicInteger admitted = new AtomicInteger();
        Queue<Throwable> errors = new ConcurrentLinkedQueue<>();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < requests; i++) {
                int index = i;
                executor.submit(() -> {
                    ready.countDown();
                    try {
                        go.await();
                        if (call.test(index)) {
                            admitted.incrementAndGet();
                        }
                    } catch (Throwable t) {
                        errors.add(t);
                    } finally {
                        done.countDown();
                    }
                });
            }

            if (!ready.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("threads did not reach the start gate in time");
            }
            long start = System.nanoTime();
            go.countDown();
            if (!done.await(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("burst did not finish in time");
            }
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

            if (!errors.isEmpty()) {
                AssertionError failure = new AssertionError(errors.size() + " call(s) threw during the burst");
                List<Throwable> sample = new ArrayList<>(errors).subList(0, Math.min(3, errors.size()));
                sample.forEach(failure::addSuppressed);
                throw failure;
            }
            int a = admitted.get();
            return new Result(requests, a, requests - a, elapsed);
        }
    }
}
