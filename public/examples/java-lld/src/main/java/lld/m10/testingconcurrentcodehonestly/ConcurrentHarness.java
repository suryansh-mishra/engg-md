package lld.m10.testingconcurrentcodehonestly;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs tasks on separate threads released together by a start gate, waits for all of them with a
 * deadline, and surfaces any task exception as a failure.
 *
 * <p>Every task is on its own live thread before any starts. An observed task failure is
 * rethrown with any cleanup timeout or interruption suppressed, not replaced. Shutdown requests
 * interruption and waits a bounded time; it cannot force an uncooperative task to stop. Failed
 * cleanup is reported explicitly. Daemon threads permit JVM exit, not resource cleanup.
 * Releasing threads together does not guarantee any particular interleaving; only a hook or latch
 * inside the code under test forces one.
 *
 * <p>Thread safety: each call is self-contained; instances are not used.
 */
public final class ConcurrentHarness {
    private ConcurrentHarness() {}

    /** Thrown when a task fails, the harness cannot get ready, or the deadline passes. */
    public static final class HarnessFailure extends RuntimeException {
        public HarnessFailure(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static <T> List<T> runAll(List<Callable<T>> tasks, Duration timeout) {
        int n = tasks.size();
        ExecutorService pool = Executors.newFixedThreadPool(n, daemonThreads());
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        Throwable primary = null;
        try {
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return task.call();
                }));
            }
            if (!ready.await(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new HarnessFailure("threads did not become ready within " + timeout, null);
            }
            start.countDown();
            long deadline = System.nanoTime() + timeout.toNanos();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS));
            }
            return results;
        } catch (ExecutionException e) {
            HarnessFailure failure = new HarnessFailure("task failed: " + e.getCause(), e.getCause());
            primary = failure;
            throw failure;
        } catch (TimeoutException e) {
            HarnessFailure failure = new HarnessFailure("tasks did not finish within " + timeout, e);
            primary = failure;
            throw failure;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            HarnessFailure failure = new HarnessFailure("interrupted while waiting", e);
            primary = failure;
            throw failure;
        } catch (RuntimeException | Error e) {
            primary = e;
            throw e;
        } finally {
            pool.shutdownNow();
            HarnessFailure cleanupFailure = null;
            try {
                if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                    cleanupFailure = new HarnessFailure("threads did not stop after interrupt", null);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                cleanupFailure = new HarnessFailure("interrupted while awaiting worker termination", e);
            }
            if (cleanupFailure != null) {
                if (primary != null) {
                    primary.addSuppressed(cleanupFailure);
                } else {
                    throw cleanupFailure;
                }
            }
        }
    }

    private static ThreadFactory daemonThreads() {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "harness-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
