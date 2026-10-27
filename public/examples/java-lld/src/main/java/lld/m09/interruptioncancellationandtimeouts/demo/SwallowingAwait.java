package lld.m09.interruptioncancellationandtimeouts.demo;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Broken on purpose: catches {@link InterruptedException} and carries on. The stop request is
 * cleared and nobody can see it any more.
 *
 * <p>Thread safety: stateless.
 */
public final class SwallowingAwait {
    private SwallowingAwait() {}

    public static boolean await(CountDownLatch latch, long timeout, TimeUnit unit) {
        try {
            return latch.await(timeout, unit);
        } catch (InterruptedException e) {
            return false;
        }
    }
}
