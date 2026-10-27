package lld.m09.virtualthreadsandtheirlimits;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Helpers that make the virtual-thread rules from JEP 444 observable without timing claims.
 *
 * <ul>
 *   <li>{@link #blockOnGate}: submits tasks that each announce arrival and then block on a gate.
 *       A virtual thread per task lets arbitrarily many tasks be blocked at once; a small
 *       platform pool admits only as many as it has threads.
 *   <li>{@link #limited}: caps concurrency with a {@link Semaphore} (JEP 444 recommends this
 *       instead of pooling virtual threads), recording the maximum number inside.
 * </ul>
 *
 * <p>Thread safety: methods are stateless; the executor lifecycle belongs to the caller. Nothing
 * here measures speed.
 */
public final class VirtualThreadLimits {
    private VirtualThreadLimits() {}

    public static List<Future<Integer>> blockOnGate(
            ExecutorService executor, int tasks, CountDownLatch arrivals, CountDownLatch gate) {
        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < tasks; i++) {
            int id = i;
            futures.add(executor.submit(() -> {
                arrivals.countDown();
                if (!gate.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("gate never opened");
                }
                return id;
            }));
        }
        return futures;
    }

    /** Result of running tasks behind a semaphore of the given size. */
    public record Limited(int completed, int maxInside) {}

    public static Limited limited(int permits, int tasks, Callable<Void> insideWork) throws Exception {
        Semaphore semaphore = new Semaphore(permits);
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger max = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < tasks; i++) {
                futures.add(executor.submit(() -> {
                    semaphore.acquire();
                    try {
                        max.accumulateAndGet(inside.incrementAndGet(), Math::max);
                        insideWork.call();
                    } finally {
                        inside.decrementAndGet();
                        semaphore.release();
                    }
                    completed.incrementAndGet();
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }
        }
        return new Limited(completed.get(), max.get());
    }
}
