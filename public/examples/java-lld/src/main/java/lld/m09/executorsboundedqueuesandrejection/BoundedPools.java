package lld.m09.executorsboundedqueuesandrejection;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Factory and helpers for a pool whose three limits are explicit: thread count, queue capacity
 * and what happens when both are full.
 *
 * <p>{@code ThreadPoolExecutor} admits work in a fixed order: below {@code core} threads it starts
 * a thread; otherwise it tries to enqueue; only if the queue is full does it try to grow to
 * {@code max}; if that fails the rejection handler runs. A bounded {@link ArrayBlockingQueue}
 * makes the second and third steps real; with an unbounded queue {@code max} is never reached.
 *
 * <p>Thread safety: the pool is thread-safe; {@link RejectionRecorder} uses atomics.
 */
public final class BoundedPools {
    private BoundedPools() {}

    /** Daemon, named threads so a leaked pool cannot keep the JVM alive and shows up in dumps. */
    public static ThreadFactory namedDaemonThreads(String prefix) {
        AtomicInteger next = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + next.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
    }

    public static ThreadPoolExecutor create(
            String name, int core, int max, int queueCapacity, RejectedExecutionHandler onRejected) {
        return new ThreadPoolExecutor(
                core,
                max,
                30,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                namedDaemonThreads(name),
                onRejected);
    }

    /** Counts a rejection, then fails the submitter: back-pressure with a metric. */
    public static final class RejectionRecorder implements RejectedExecutionHandler {
        private final AtomicLong rejected = new AtomicLong();

        @Override
        public void rejectedExecution(Runnable task, ThreadPoolExecutor executor) {
            rejected.incrementAndGet();
            throw new RejectedExecutionException("queue full or pool shut down: " + executor);
        }

        public long rejected() {
            return rejected.get();
        }
    }

    /**
     * The shutdown idiom from the {@code ExecutorService} API: stop intake, wait, then force, then
     * wait again. Returns true if the pool terminated; re-asserts the interrupt if interrupted.
     */
    public static boolean shutdownAndAwait(ThreadPoolExecutor pool, long timeout, TimeUnit unit) {
        pool.shutdown();
        try {
            if (pool.awaitTermination(timeout, unit)) {
                return true;
            }
            pool.shutdownNow();
            return pool.awaitTermination(timeout, unit);
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
