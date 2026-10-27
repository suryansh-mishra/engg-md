package lld.m08.threadslifecycleandtheexecutionmodel;

import lld.m08.threadslifecycleandtheexecutionmodel.demo.UnsafeCounter;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Small, bounded demonstrations of the platform-thread lifecycle.
 *
 * <p>Thread safety: stateless; every method creates and joins its own threads before returning.
 */
public final class ThreadFacts {
    private static final long JOIN_LIMIT_MILLIS = 5_000;

    private ThreadFacts() {
    }

    public static Thread.State stateBeforeStart() {
        return new Thread(() -> { }).getState();
    }

    public static Thread.State stateAfterJoin() throws InterruptedException {
        Thread thread = new Thread(() -> { });
        thread.start();
        joinOrFail(thread);
        return thread.getState();
    }

    /** A thread can be started at most once; the second call throws IllegalThreadStateException. */
    public static boolean secondStartIsRejected() throws InterruptedException {
        Thread thread = new Thread(() -> { });
        thread.start();
        joinOrFail(thread);
        try {
            thread.start();
            return false;
        } catch (IllegalThreadStateException expected) {
            return true;
        }
    }

    /** Runs the task on a new thread and returns what escaped it; the caller keeps running either way. */
    public static Throwable uncaughtFailureOf(Runnable task) throws InterruptedException {
        AtomicReference<Throwable> escaped = new AtomicReference<>();
        Thread thread = new Thread(task, "failing-worker");
        thread.setUncaughtExceptionHandler((t, e) -> escaped.set(e));
        thread.start();
        joinOrFail(thread);
        return escaped.get();
    }

    /**
     * A plain (non-volatile) field written by a thread is visible after join, because JLS 17.4.5
     * orders all actions of a thread before a successful join on it.
     */
    public static int valueWrittenByThreadReadAfterJoin() throws InterruptedException {
        int[] box = new int[1];
        Thread thread = new Thread(() -> box[0] = 42);
        thread.start();
        joinOrFail(thread);
        return box[0];
    }

    public static boolean threadCreatedByNonDaemonCallerIsNonDaemon() {
        return !new Thread(() -> { }).isDaemon();
    }

    /**
     * Forces both threads to read the counter before either writes, so one increment is lost.
     * The barrier wait is bounded; a timeout surfaces as a failure instead of a hang.
     */
    public static int twoIncrementsWithForcedInterleaving() throws InterruptedException {
        CyclicBarrier bothHaveRead = new CyclicBarrier(2);
        UnsafeCounter counter = new UnsafeCounter(() -> awaitBarrier(bothHaveRead));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread first = new Thread(counter::increment, "incrementer-1");
        Thread second = new Thread(counter::increment, "incrementer-2");
        first.setUncaughtExceptionHandler((t, e) -> failure.compareAndSet(null, e));
        second.setUncaughtExceptionHandler((t, e) -> failure.compareAndSet(null, e));
        first.start();
        second.start();
        joinOrFail(first);
        joinOrFail(second);
        if (failure.get() != null) {
            throw new IllegalStateException("incrementer failed", failure.get());
        }
        return counter.value();
    }

    private static void awaitBarrier(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted at rendezvous", e);
        } catch (BrokenBarrierException | TimeoutException e) {
            throw new IllegalStateException("rendezvous failed", e);
        }
    }

    private static void joinOrFail(Thread thread) throws InterruptedException {
        thread.join(JOIN_LIMIT_MILLIS);
        if (thread.isAlive()) {
            throw new IllegalStateException(thread.getName() + " did not finish within the limit");
        }
    }
}
