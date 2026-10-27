package lld.cases.scheduler;

import java.util.Optional;

/**
 * Handle to a scheduled task. Mutable scheduling state ({@code due}, {@code seq}, state transitions) is written only
 * while holding the owning scheduler's lock; the public accessors read volatile fields and are safe from any thread.
 */
public final class ScheduledJob {
    enum Kind { ONCE, FIXED_RATE, FIXED_DELAY }

    private final JobScheduler owner;
    private final long id;
    final Runnable task;
    final Kind kind;
    final long periodNanos;
    long due;
    long seq;
    boolean cancelRequested;
    private volatile JobState state = JobState.SCHEDULED;
    private volatile Throwable failure;
    private volatile long runs;

    ScheduledJob(JobScheduler owner, long id, Runnable task, Kind kind, long periodNanos) {
        this.owner = owner;
        this.id = id;
        this.task = task;
        this.kind = kind;
        this.periodNanos = periodNanos;
    }

    public long id() {
        return id;
    }

    public JobState state() {
        return state;
    }

    /** The exception that ended the job, if it FAILED. */
    public Optional<Throwable> failure() {
        return Optional.ofNullable(failure);
    }

    /** Number of times the task has started. */
    public long runCount() {
        return runs;
    }

    public boolean isPeriodic() {
        return kind != Kind.ONCE;
    }

    /**
     * Prevents any future start of this job. Returns true if it did: the job was SCHEDULED, or it is a periodic job
     * currently RUNNING (the current run completes, no further run starts). Returns false if the job already finished
     * or is a one-shot job already running; a running task is never interrupted by this method.
     */
    public boolean cancel() {
        return owner.cancel(this);
    }

    void setState(JobState next) {
        this.state = next;
    }

    void setFailure(Throwable failure) {
        this.failure = failure;
    }

    void markStarted() {
        runs++;
    }
}
