package lld.m08.blockingqueuessemaphoresandbackpressure;

import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Caps how many callers are inside a section at once, with a {@link Semaphore}.
 *
 * <p>Permits are released in {@code finally}, so a failing task cannot leak one. The observed
 * maximum is recorded with an atomic accumulate so tests can assert the bound.
 *
 * <p>Thread safety: thread-safe. A semaphore permit has no owner (the API does not require the
 * releasing thread to be the acquiring thread), so every acquire must be matched by exactly one
 * release in the same method.
 */
public final class ConcurrencyLimiter {
    private final Semaphore permits;
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger maxObserved = new AtomicInteger();

    public ConcurrencyLimiter(int limit) {
        this.permits = new Semaphore(limit);
    }

    public <T> T run(Callable<T> task) throws Exception {
        permits.acquire();
        return runHoldingPermit(task);
    }

    /** Empty if no permit became available within the timeout. */
    public <T> Optional<T> tryRun(Callable<T> task, long timeout, TimeUnit unit) throws Exception {
        if (!permits.tryAcquire(timeout, unit)) {
            return Optional.empty();
        }
        return Optional.ofNullable(runHoldingPermit(task));
    }

    private <T> T runHoldingPermit(Callable<T> task) throws Exception {
        try {
            int now = inFlight.incrementAndGet();
            maxObserved.accumulateAndGet(now, Math::max);
            try {
                return task.call();
            } finally {
                inFlight.decrementAndGet();
            }
        } finally {
            permits.release();
        }
    }

    public int maxObserved() {
        return maxObserved.get();
    }

    public int availablePermits() {
        return permits.availablePermits();
    }
}
