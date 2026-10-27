package lld.cases.scheduler;

import java.util.Objects;
import java.util.PriorityQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A small in-process scheduler: delayed one-shot jobs and fixed-rate / fixed-delay periodic jobs, run by a fixed number
 * of named daemon worker threads, with a hard bound on live jobs.
 *
 * <p>Structure: one {@link ReentrantLock} guards a priority queue ordered by (due tick, submission sequence) and all job
 * state. Idle workers wait on one {@link Condition}: with a timeout equal to the head job's remaining delay, or
 * indefinitely when the queue is empty. Every change that can alter the earliest due time (an insert that becomes the
 * head, a cancel, shutdown) calls {@code signalAll}, and a woken worker recomputes the head from scratch, so a waiter
 * never sleeps toward a stale deadline. Waits are always re-checked in a loop (spurious wakeups are allowed).
 *
 * <p>Execution guarantees: a job is removed from the queue by exactly one worker under the lock, so each trigger runs
 * once; a periodic job is re-queued only after its current run finishes, so its runs never overlap. Fixed rate: next
 * due = previous due + period, so a late run is followed by catch-up runs back to back (one per missed trigger).
 * Fixed delay: next due = completion tick + delay. A task that throws is recorded as the job's failure and the job
 * stops; the worker survives. Tasks run on the workers themselves, so long tasks delay other jobs once all workers are
 * busy; use {@link #shutdownNow()} to interrupt them.
 *
 * <p>Time: due ticks come from an injected monotonic {@link Ticker}; ordering uses tick differences, correct across
 * counter wraparound provided delays are at most {@link #MAX_DELAY_NANOS}. Not provided: persistence, missed-run
 * recovery across restarts, cron expressions, exactly-once across processes.
 */
public final class JobScheduler implements AutoCloseable {
    public static final long MAX_DELAY_NANOS = Long.MAX_VALUE / 4;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition wake = lock.newCondition();
    private final Condition terminated = lock.newCondition();
    private final PriorityQueue<ScheduledJob> queue = new PriorityQueue<>(JobScheduler::compare);
    private final Thread[] workers;
    private final int maxJobs;
    private final Ticker ticker;
    private final SchedulerObserver observer;
    private boolean shutdown;
    private int liveWorkers;
    private int liveJobs;
    private long nextId = 1;
    private long nextSeq;

    public JobScheduler(String name, int workerCount, int maxJobs, Ticker ticker, SchedulerObserver observer) {
        if (workerCount < 1 || maxJobs < 1) {
            throw new IllegalArgumentException("workerCount and maxJobs must be >= 1");
        }
        this.maxJobs = maxJobs;
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.observer = Objects.requireNonNull(observer, "observer");
        this.workers = new Thread[workerCount];
        this.liveWorkers = workerCount;
        for (int i = 0; i < workerCount; i++) {
            workers[i] = new Thread(this::workerLoop, "job-scheduler-" + name + "-" + i);
            workers[i].setDaemon(true);
        }
        for (Thread worker : workers) {
            worker.start();
        }
    }

    public static JobScheduler create(String name, int workerCount, int maxJobs) {
        return new JobScheduler(name, workerCount, maxJobs, Ticker.system(), SchedulerObserver.NONE);
    }

    public ScheduledJob schedule(Runnable task, long delay, TimeUnit unit) {
        return submit(task, ScheduledJob.Kind.ONCE, unit.toNanos(delay), 0);
    }

    public ScheduledJob scheduleAtFixedRate(Runnable task, long initialDelay, long period, TimeUnit unit) {
        return submit(task, ScheduledJob.Kind.FIXED_RATE, unit.toNanos(initialDelay), unit.toNanos(period));
    }

    public ScheduledJob scheduleWithFixedDelay(Runnable task, long initialDelay, long delay, TimeUnit unit) {
        return submit(task, ScheduledJob.Kind.FIXED_DELAY, unit.toNanos(initialDelay), unit.toNanos(delay));
    }

    /** Jobs that are SCHEDULED or RUNNING. Never exceeds the configured bound. */
    public int liveJobs() {
        lock.lock();
        try {
            return liveJobs;
        } finally {
            lock.unlock();
        }
    }

    /** Stops accepting jobs, cancels everything not yet started, lets running tasks finish. Idempotent. */
    public void shutdown() {
        lock.lock();
        try {
            if (shutdown) {
                return;
            }
            shutdown = true;
            for (ScheduledJob job : queue) {
                job.setState(JobState.CANCELLED);
                liveJobs--;
            }
            queue.clear();
            wake.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** {@link #shutdown()} plus an interrupt to every worker, so tasks blocked in interruptible calls can stop. */
    public void shutdownNow() {
        shutdown();
        for (Thread worker : workers) {
            worker.interrupt();
        }
    }

    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        long remaining = unit.toNanos(timeout);
        lock.lockInterruptibly();
        try {
            while (liveWorkers > 0) {
                if (remaining <= 0) {
                    return false;
                }
                remaining = terminated.awaitNanos(remaining);
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** Graceful shutdown with a bounded wait, then interrupts. Restores the interrupt flag if interrupted. */
    @Override
    public void close() {
        shutdown();
        try {
            if (!awaitTermination(5, TimeUnit.SECONDS)) {
                shutdownNow();
                awaitTermination(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /** Makes workers re-read the ticker. Only needed when a test moves a fake ticker. */
    void poke() {
        lock.lock();
        try {
            wake.signalAll();
        } finally {
            lock.unlock();
        }
    }

    boolean cancel(ScheduledJob job) {
        lock.lock();
        try {
            switch (job.state()) {
                case SCHEDULED -> {
                    boolean wasHead = queue.peek() == job;
                    queue.remove(job);
                    job.setState(JobState.CANCELLED);
                    liveJobs--;
                    if (wasHead) {
                        wake.signalAll();
                    }
                    return true;
                }
                case RUNNING -> {
                    if (!job.isPeriodic() || job.cancelRequested) {
                        return false;
                    }
                    job.cancelRequested = true;
                    return true;
                }
                default -> {
                    return false;
                }
            }
        } finally {
            lock.unlock();
        }
    }

    private ScheduledJob submit(Runnable task, ScheduledJob.Kind kind, long initialDelayNanos, long periodNanos) {
        Objects.requireNonNull(task, "task");
        if (initialDelayNanos < 0 || initialDelayNanos > MAX_DELAY_NANOS) {
            throw new IllegalArgumentException("delay must be in 0.." + MAX_DELAY_NANOS + " ns: " + initialDelayNanos);
        }
        if (kind != ScheduledJob.Kind.ONCE && (periodNanos < 1 || periodNanos > MAX_DELAY_NANOS)) {
            throw new IllegalArgumentException("period must be in 1.." + MAX_DELAY_NANOS + " ns: " + periodNanos);
        }
        lock.lock();
        try {
            if (shutdown) {
                throw new RejectedExecutionException("scheduler is shut down");
            }
            if (liveJobs >= maxJobs) {
                throw new RejectedExecutionException("scheduler already holds the maximum of " + maxJobs + " live jobs");
            }
            ScheduledJob job = new ScheduledJob(this, nextId++, task, kind, periodNanos);
            job.due = ticker.nanos() + initialDelayNanos;
            liveJobs++;
            enqueueLocked(job);
            return job;
        } finally {
            lock.unlock();
        }
    }

    private void enqueueLocked(ScheduledJob job) {
        job.seq = nextSeq++;
        job.setState(JobState.SCHEDULED);
        queue.add(job);
        if (queue.peek() == job) {
            wake.signalAll();
        }
    }

    private void workerLoop() {
        lock.lock();
        try {
            while (!shutdown) {
                ScheduledJob head = queue.peek();
                try {
                    if (head == null) {
                        observer.onIdleWait();
                        wake.await();
                        continue;
                    }
                    long delay = head.due - ticker.nanos();
                    if (delay > 0) {
                        observer.onTimedWait(delay);
                        wake.awaitNanos(delay);
                        continue;
                    }
                } catch (InterruptedException interrupted) {
                    // Workers are interrupted only by shutdownNow(); the loop condition ends them.
                    continue;
                }
                queue.poll();
                head.setState(JobState.RUNNING);
                head.markStarted();
                lock.unlock();
                Throwable failure = null;
                try {
                    head.task.run();
                } catch (Throwable t) {
                    failure = t;
                } finally {
                    lock.lock();
                }
                finishRunLocked(head, failure);
            }
        } finally {
            liveWorkers--;
            if (liveWorkers == 0) {
                terminated.signalAll();
            }
            lock.unlock();
        }
    }

    private void finishRunLocked(ScheduledJob job, Throwable failure) {
        if (failure != null) {
            job.setFailure(failure);
            job.setState(JobState.FAILED);
            liveJobs--;
        } else if (!job.isPeriodic()) {
            job.setState(JobState.DONE);
            liveJobs--;
        } else if (job.cancelRequested || shutdown) {
            job.setState(JobState.CANCELLED);
            liveJobs--;
        } else {
            job.due = job.kind == ScheduledJob.Kind.FIXED_RATE
                    ? job.due + job.periodNanos
                    : ticker.nanos() + job.periodNanos;
            enqueueLocked(job);
        }
    }

    private static int compare(ScheduledJob a, ScheduledJob b) {
        long difference = a.due - b.due;
        if (difference != 0) {
            return difference < 0 ? -1 : 1;
        }
        return Long.compare(a.seq, b.seq);
    }
}
