package lld.m09.interruptioncancellationandtimeouts;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Three policies for handling {@link InterruptedException} in code that cannot simply propagate it.
 *
 * <p>Interruption is a cooperative request. {@code Thread.interrupt()} sets the status; blocking
 * methods such as {@code CountDownLatch.await} clear it and throw. If you catch the exception
 * and neither rethrow nor restore the status, the request is lost and the owner of the thread
 * never learns that it was asked to stop.
 *
 * <p>Thread safety: stateless; every method acts on the calling thread's interrupt status only.
 */
public final class InterruptPolicies {
    private InterruptPolicies() {}

    /** Propagate: the preferred policy. The method simply declares the exception. */
    public static boolean awaitOrThrow(CountDownLatch latch, long timeout, TimeUnit unit) throws InterruptedException {
        return latch.await(timeout, unit);
    }

    /** Restore: convert to a boolean result and re-assert the status for the caller to see. */
    public static boolean awaitRestoringStatus(CountDownLatch latch, long timeout, TimeUnit unit) {
        try {
            return latch.await(timeout, unit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Defer: a documented non-cancellable region. The wait cannot be abandoned by an interrupt, but
     * the request is remembered and re-asserted on exit, and the wait itself is bounded by
     * {@code timeout}.
     */
    public static boolean awaitUninterruptibly(CountDownLatch latch, long timeout, TimeUnit unit) {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        boolean interrupted = false;
        try {
            while (true) {
                long remaining = deadline - System.nanoTime();
                try {
                    return latch.await(Math.max(remaining, 0L), TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
