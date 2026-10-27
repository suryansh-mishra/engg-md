package lld.cases.scheduler;

/**
 * Test seam. Both callbacks run while a worker holds the scheduler lock, immediately before it waits, so any other
 * thread that then calls into the scheduler is guaranteed to do so after the worker is waiting. Implementations must be
 * non-blocking (for example, offering to a queue) and must not call back into the scheduler.
 */
public interface SchedulerObserver {
    SchedulerObserver NONE = new SchedulerObserver() { };

    /** A worker is about to wait {@code delayNanos} (> 0) for the head job to become due. */
    default void onTimedWait(long delayNanos) { }

    /** A worker is about to wait with nothing queued. */
    default void onIdleWait() { }
}
