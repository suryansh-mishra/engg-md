package lld.m09.interruptioncancellationandtimeouts;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs a task with a deadline and reports whether it really stopped.
 *
 * <p>{@code Future.cancel(true)} returns as soon as the future is cancelled; it does not wait for
 * the task. This runner wraps the task with a small state machine ({@code PENDING}, {@code
 * RUNNING}, {@code ABANDONED}) and a "finished" latch released in {@code finally}. After a
 * timeout it cancels with interruption; if the task had not started it is marked abandoned and
 * will never run, otherwise the runner waits up to a grace period for the latch. The result
 * distinguishes {@code TIMED_OUT_STOPPED} from {@code TIMED_OUT_STILL_RUNNING}, which is what a
 * caller needs to know before it reuses resources the task was holding.
 *
 * <p>Thread safety: stateless apart from the caller's executor, whose lifecycle the caller owns.
 */
public final class TimeoutRunner {
    private static final int PENDING = 0;
    private static final int RUNNING = 1;
    private static final int ABANDONED = 2;

    private TimeoutRunner() {}

    public enum Status {
        COMPLETED,
        TIMED_OUT_STOPPED,
        TIMED_OUT_STILL_RUNNING
    }

    public record Result<T>(Status status, T value) {}

    public static <T> Result<T> call(ExecutorService executor, Callable<T> task, long timeout, long grace, TimeUnit unit)
            throws InterruptedException, ExecutionException {
        CountDownLatch finished = new CountDownLatch(1);
        AtomicInteger state = new AtomicInteger(PENDING);
        Future<T> future = executor.submit(() -> {
            if (!state.compareAndSet(PENDING, RUNNING)) {
                return null;
            }
            try {
                return task.call();
            } finally {
                finished.countDown();
            }
        });
        try {
            return new Result<>(Status.COMPLETED, future.get(timeout, unit));
        } catch (TimeoutException timedOut) {
            future.cancel(true);
            if (state.compareAndSet(PENDING, ABANDONED)) {
                return new Result<>(Status.TIMED_OUT_STOPPED, null);
            }
            boolean stopped = finished.await(grace, unit);
            return new Result<>(stopped ? Status.TIMED_OUT_STOPPED : Status.TIMED_OUT_STILL_RUNNING, null);
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            throw interrupted;
        }
    }
}
