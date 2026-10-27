---
title: "Case: an in-process job scheduler"
subtitle: "A scheduler is a priority queue plus a wait with a changing deadline. Due-ordered jobs, a worker that wakes when the earliest deadline changes, fixed-rate and fixed-delay repetition, cancellation, shutdown, and one execution per trigger on a bounded set of workers."
description: "Build a bounded in-process job scheduler in Java 21: delayed one-shot, fixed-rate and fixed-delay jobs on a fixed pool of named workers, a lock and condition that wake on earlier inserts, cancellation and shutdown semantics, one execution per trigger, tests on a fake ticker driven by observer events, and a flawed lost-wakeup timer shown failing."
readingTime: "24 min"
---

"Run this later" and "run this every ten seconds" are among the most common requests a program makes of itself, and the standard library already answers them well. This studio exists because building one teaches what the library is protecting you from. A scheduler is a deceptively small structure: a queue ordered by due time and some threads that sleep until the front of the queue is due. Nearly every bug lives in the word *until*. What if a job arrives that is due sooner than the one being waited for? What if the front job is cancelled? What if a periodic job runs longer than its period? What if two threads both see the same job as due?

The studio builds a bounded Java 21 scheduler and states its guarantees plainly: each trigger **runs exactly once**, a periodic job **never overlaps itself**, a **bounded number of worker threads** and a **bounded number of live jobs** are used, and cancel and shutdown have precise, tested meanings. As in every studio in this section the guarantee is **in-process**. It describes threads sharing one `JobScheduler`, not a durable or distributed scheduler, and the last section is explicit about that.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-job-scheduler.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-job-scheduler.svg" width="960" height="540" loading="lazy" alt="Three panels and a band. Left: a due-ordered queue with a worker that waits for the head's remaining delay and is signalled when an earlier job is inserted, the head is cancelled or the scheduler shuts down. Middle: a 25 second task with a 10 second period starts at 0, 25, 50, 75 under fixed rate and at 0, 35, 70, 105 under fixed delay. Right: the job states scheduled, running, done, failed and cancelled. Bottom: lock held to take a job, released to run it, held again to record the result." /></a>
  <figcaption>Figure 1. Wait for the earliest deadline, wake whenever that deadline can change, run the task outside the lock, and decide the next due time only after the run.</figcaption>
</figure>

## S0. Scope

Requirements:

1. `schedule(task, delay)` runs a task once after a delay.
2. `scheduleAtFixedRate(task, initialDelay, period)` and `scheduleWithFixedDelay(task, initialDelay, delay)` repeat a task.
3. A job handle exposes state, run count, failure and `cancel()`.
4. A fixed number of worker threads run tasks; a fixed number of live jobs may be held.
5. `shutdown`, `shutdownNow`, `awaitTermination` and `close` end the scheduler.
6. Time comes from an injected monotonic ticker.

The ordering contract follows the JDK's scheduling documentation: delayed tasks execute no sooner than enabled, with no real-time guarantee afterwards, and tasks with the same execution time are enabled in first-in-first-out order.[^stpe]

Non-goals:

- No persistence, no recovery of missed runs across restarts, no cron expressions.
- No exactly-once across processes. Two processes each running this class will each run every job.
- No priorities beyond due time, no job dependencies, no retry policy.
- No real-time guarantees. A task starts when its deadline has passed *and a worker is free*.

## S1. Model

A `ScheduledJob` carries the task, a kind (once, fixed rate or fixed delay), a period, and mutable scheduling fields: the next due tick, a sequence number, a cancel-requested flag. Its public state is one of five: SCHEDULED, RUNNING, DONE, FAILED or CANCELLED. The scheduling fields are written only while holding the scheduler's lock; the public accessors read volatile fields, so a caller can look at a job from any thread.

The queue is a `PriorityQueue` ordered by due tick and then by submission sequence, so ties are first-in-first-out. The comparison deserves care:

```java
private static int compare(ScheduledJob a, ScheduledJob b) {
    long difference = a.due - b.due;
    if (difference != 0) {
        return difference < 0 ? -1 : 1;
    }
    return Long.compare(a.seq, b.seq);
}
```

It compares the *difference* of two ticks, because the ticker is `System.nanoTime`-like. That method's documentation says the origin is arbitrary and that its value is only meaningful as a difference, and it warns that differences spanning about 292 years overflow.[^nano] A due tick computed near the end of the `long` range can wrap to a negative number; comparing the raw values would then put a job that is *later* ahead of one that is *sooner*. A subtraction orders them correctly as long as two due times are within half the range of each other. The scheduler enforces that with a cap: a delay or period may be at most `Long.MAX_VALUE / 4` nanoseconds (roughly 73 years), and anything larger is rejected. The wraparound test starts the fake ticker five ticks below the maximum, submits three jobs, moves past the wrap, and asserts the order `first, second, late`.

## S2. API

```text
JobScheduler(String name, int workerCount, int maxJobs, Ticker ticker, SchedulerObserver observer)
ScheduledJob schedule(Runnable task, long delay, TimeUnit unit)
ScheduledJob scheduleAtFixedRate(Runnable task, long initialDelay, long period, TimeUnit unit)
ScheduledJob scheduleWithFixedDelay(Runnable task, long initialDelay, long delay, TimeUnit unit)
void   shutdown() / void shutdownNow() / boolean awaitTermination(long, TimeUnit) / void close()
int    liveJobs()
```

`ScheduledJob.cancel()` returns true **only if it prevented a future start**: a SCHEDULED job is removed and cancelled; a *periodic* job that is currently RUNNING has its current run finish and no further run starts. It returns false for a finished job and for a one-shot job already running, and it never interrupts a running task.

Submissions past the live-job limit or after shutdown throw `RejectedExecutionException`. Rejecting is the alternative to growing without bound: the JDK documents its delay-queue class as unbounded,[^delayq] and an unbounded schedule is a leak waiting for an overload.

`close()` makes the object usable in try-with-resources: it shuts down, waits up to five seconds for workers to finish, then interrupts them and waits once more. If the *caller* is interrupted while waiting it interrupts the workers and restores its own interrupt flag.

## S3. State and invariants

One `ReentrantLock` guards the queue, every job's scheduling state, the counters and the shutdown flag. Two conditions hang off it: `wake` (the head may have changed) and `terminated` (the last worker has exited).

- **I1. One start per trigger.** A job is removed from the queue by exactly one worker, under the lock, before its task runs. A periodic job is put back only after its run finishes.
- **I2. No overlap.** Consequence of I1: while a periodic job is running it is *not in the queue*, so no other worker can take it.
- **I3. Bounded jobs.** `liveJobs`, the number of jobs SCHEDULED or RUNNING, never exceeds `maxJobs`; it is incremented and checked in the same critical section.
- **I4. Bounded threads.** Exactly `workerCount` threads, started at construction, named with a `job-scheduler-` prefix plus the scheduler name and an index, and marked daemon.
- **I5. Fresh deadline.** A worker never sleeps toward a deadline that is stale: every change that can alter the earliest due time signals the condition, and a woken worker recomputes the head from scratch.
- **I6. Terminal states are final.** DONE, FAILED and CANCELLED never change again.

## S4. Core mechanism

### The worker loop

```java
while (!shutdown) {
    ScheduledJob head = queue.peek();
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
    queue.poll();
    head.setState(JobState.RUNNING);
    head.markStarted();
    lock.unlock();
    try { head.task.run(); } catch (Throwable t) { failure = t; } finally { lock.lock(); }
    finishRunLocked(head, failure);
}
```

(This is the shape of the real `workerLoop`, with interrupt handling elided.) Waiting on a `Condition` releases the lock atomically and re-acquires it before returning, so the check of the head and the decision to wait cannot be split by an insert. The Condition documentation says a waiting thread can experience a spurious wakeup and that a condition should always be waited upon in a loop, testing the predicate the waiter is waiting for.[^condition] The `continue` after every wait is exactly that loop: whatever woke the worker, it recomputes the head and the remaining delay.

The task runs with the lock **released**. A task is foreign code that can be slow, block, throw, or call back into the scheduler; holding the lock during it would stop every other worker and every `schedule` call. The lock is reacquired in `finally` so the result is recorded under it even if the task threw. A task that throws is caught as a `Throwable`, recorded as the job's failure and the job ends in FAILED; the worker survives and continues. The JDK's scheduled executor makes the same choice for periodic tasks: if an execution throws, subsequent executions are suppressed.[^stpe]

### Waking on a changed deadline

A worker waiting with a timeout for the head's due time must be woken whenever the earliest due time may have changed. In this scheduler three things signal `wake`: inserting a job that becomes the new head, cancelling the head, and shutting down. The insert case is the subtle one, and the code is one line:

```java
if (queue.peek() == job) {
    wake.signalAll();
}
```

If a worker is waiting an hour for job B and job A, due in ten seconds, is inserted, A becomes the head and the worker is signalled; it wakes, recomputes (ten seconds), and waits again for the right deadline. Without this, A would run an hour late. The flawed `LostWakeupTimer` in the `demo` package signals only when the queue was *empty*, which is the natural first idea (a thread waits indefinitely when idle, so only an idle thread needs waking), and it loses exactly this wakeup. The test `theLostWakeupTimerIgnoresAnEarlierJobUntilSomethingElseWakesIt` shows it: the timer waits for a job an hour away, a job due now is added, and a 300-millisecond negative wait shows it did not run; calling `nudge()`, which stands in for a timeout or spurious wakeup, makes it run. That negative wait is an honest limitation: it shows the job did *not* run in that window, not that it never would, so the bug is established by reading code and test together. The correct scheduler passes the mirrored test `anEarlierJobInsertedWhileTheWorkerWaitsWakesItImmediately` with no negative wait at all.

### Fixed rate and fixed delay

After a periodic run finishes, `finishRunLocked` computes the next due tick:

```java
job.due = job.kind == ScheduledJob.Kind.FIXED_RATE
        ? job.due + job.periodNanos
        : ticker.nanos() + job.periodNanos;
enqueueLocked(job);
```

*Fixed rate* adds the period to the *previous due time*: the schedule is anchored to the start, so after a long run the next trigger may already be overdue and runs immediately. *Fixed delay* measures from the *finish* of the run: the gap between a run ending and the next starting is constant. The JDK states both contracts: fixed-rate executions commence at the initial delay, then initial delay plus period, plus twice the period and so on, and if any execution takes longer than its period, later executions may start late but will not execute concurrently; fixed-delay runs have the given delay between the termination of one execution and the commencement of the next.[^stpe]

The test `fixedRateCatchesUpAfterALongRunWhileFixedDelayRestartsTheGap` makes the difference concrete. The task takes 25 seconds of *fake* time (it advances the fake ticker itself) and the period is 10 seconds. The recorded start ticks are `0, 25, 50, 75` seconds for fixed rate, where every run is overdue the moment the previous one ends so they run back to back, and `0, 35, 70, 105` seconds for fixed delay. Note what fixed rate does *not* do: it does not run two copies at once. Run N+1 is not even in the queue until run N finishes.

### Cancellation

`cancel` takes the lock and switches on the state. SCHEDULED: remove from the queue, mark CANCELLED, decrement the live count, and, if it was the head, signal, because a worker sleeping toward a deadline that no longer exists would otherwise wake late or sleep for nothing. The test `cancellingAScheduledJobPreventsItAndRefreshesTheWorkersWait` waits for the worker to report a one-hour wait, cancels, and then waits for the worker to report that it is idle. RUNNING and periodic: set a flag, which `finishRunLocked` reads to end the job instead of requeueing it. RUNNING and one-shot: return false, because the run cannot be prevented and the scheduler does not interrupt tasks on `cancel`. That is a deliberate, documented limit; the JDK likewise notes that a cancelled task in its scheduled executor stays in the queue by default until its delay elapses unless a remove-on-cancel policy is set, which can retain cancelled tasks.[^stpe] This design removes the job at once.

### Shutdown

`shutdown()` sets the flag under the lock, marks every queued job CANCELLED, clears the queue and signals all workers. Workers check the flag in their loop condition and exit; a task already running finishes normally, and a periodic job running at shutdown is *not* requeued (`aPeriodicJobRunningAtShutdownIsNotRescheduled`). `shutdownNow()` additionally interrupts each worker so a task blocked in an interruptible call can stop; `shutdownNowInterruptsABlockedTask` shows a task blocked forever on a latch seeing the interrupt. `awaitTermination` waits on the `terminated` condition in a loop with `awaitNanos`, a bounded wait that returns false if time runs out.

## S5. Concurrency and failure

**Why a single lock.** The decision to wait must be atomic with the inspection of the queue, and the earliest deadline is a global property, so sharding would complicate the wakeup. One lock with one condition is the smallest design that meets I5.

**Why `signalAll`.** A change of head affects every waiting worker's deadline, and waking all is cheap for a handful of workers.

**Several workers share one deadline.** When it expires, all wake, one takes the job under the lock, and the rest find a different head or an empty queue and wait again. That is a little wasteful; exactly-once comes from the removal under the lock, not from the wakeup.

**Deterministic coordination.** The scheduler takes a `SchedulerObserver` whose two callbacks, `onTimedWait(delay)` and `onIdleWait()`, are called *while the worker holds the lock*, immediately before it waits. Any thread that then calls into the scheduler can only do so after the worker is actually waiting, because the worker releases the lock only by waiting. A test can therefore block on "the worker is waiting for exactly an hour", then act, then block on "the worker is now waiting for ten seconds", with a queue of events instead of a sleep. The fake clock is moved by the test and `poke()` signals the condition so the worker re-reads it. See the [testing concurrent code honestly lesson](/java-lld/testing-concurrent-code-honestly/).

A pitfall found while writing the tests: fake-clock delays must be second-sized. With tiny delays the worker's *real* timed wait expires before the test moves the fake clock, flooding the observer with events. Hence the `SEC` constant.

**Memory visibility.** All scheduling state is read and written under the lock, so state written before releasing it is visible to the next thread that acquires it.[^conc] The volatile fields on `ScheduledJob` make the *handle* safe to read from outside.

## S6. Tests

All in `JobSchedulerTest`, with a fake ticker and an observer feeding a queue; the class has a 60-second `@Timeout` and an `@AfterEach` that closes every scheduler it created:

- **Deadline.** `aDelayedJobRunsOnlyOnceItsDeadlineHasPassed`: a job 1 000 seconds out; at 999 the worker waits one more second and the job has not run; at 1 000 it runs once and ends DONE.
- **Wakeups.** The earlier-insert test above and its flawed mirror, and the cancel test.
- **Order and wraparound.** The wrap test above.
- **Cancel semantics.** `aRunningOneShotCannotBeCancelledButARunningPeriodicJobStopsAfterItsCurrentRun`, using latches to hold both kinds inside a run.
- **Rate versus delay.** The `0, 25, 50, 75` against `0, 35, 70, 105` test.
- **Shutdown.** Pending jobs cancelled and new ones rejected while running work finishes; a periodic job running at shutdown not requeued; `shutdownNow` interrupts.
- **Bounds.** `theNumberOfLiveJobsIsBounded` (the third submission is rejected, a cancel frees a slot) and `threadCountStaysAtTheConfiguredNumberOfWorkers` (100 jobs, three workers, exactly three `job-scheduler-` threads alive).
- **Failure.** `aFailingTaskIsRecordedStopsItsPeriodicJobAndDoesNotKillTheWorker`: the failure is the same exception object; a failed periodic job ran once; a later job on the same single worker still runs.
- **Two races.** Both `@RepeatedTest(50)`. `everyTriggerRunsExactlyOnceEvenWithManyWorkers`: 40 jobs due now, four workers, a per-job counter that must be exactly one for every job. `aPeriodicJobNeverOverlapsItselfAcrossWorkers`: a one-nanosecond fixed-rate job on four workers, 30 runs, with the maximum concurrent executions required to be exactly one.
- **Real clock.** `realClockSmokeTestRunsADelayedJobOnTheSystemTicker` schedules a 20-millisecond job on the system ticker, waits with a ten-second ceiling and asserts it did not run early. It checks the real ticker is wired, not timing.

Repetition happens inside one Maven run.[^junit] Some latch waits in task bodies have no timeout of their own, so a hang is caught by the class `@Timeout`; a stricter suite would bound every wait.

## A concrete failure trace

Take the lost-wakeup timer with one worker.

1. The queue is empty; the worker is waiting with no timeout.
2. Job B, due in one hour, is inserted. The queue *was* empty, so the code signals. The worker wakes, finds B, and waits for 60 minutes.
3. Job A, due in 10 seconds, is inserted. The queue was not empty, so no signal is sent.
4. The worker keeps waiting toward B's deadline. At ten seconds A is due and nothing happens. A runs when B's wait ends, an hour late, or when an unrelated spurious wakeup happens to occur.

No exception is thrown; only a test that watches *when* A runs sees the bug. The fix is the `if (queue.peek() == job)` signal in `enqueueLocked`, plus the same wake in `cancel` where the head is removed.

## Trade-offs, with the answers hidden

| Decision | Chosen here | Alternative | The deciding fact |
| --- | --- | --- | --- |
| Structure | One lock, one priority queue, N workers | Delay queue plus an executor | Total control of wakeups, bounds and cancel semantics |
| Task execution | On the worker, outside the lock | Hand to a separate pool | Long tasks delay others once workers are busy |
| Fixed rate | Catch up back to back | Skip missed triggers | Preserves the schedule; may burst after a stall |
| Failure | Record and stop the job | Log and keep repeating | Silent endless failure is worse than a visible stop |

**Prompt 1.** Why not just use `ScheduledThreadPoolExecutor`?

<details class="tradeoff-answer">
<summary>Answer</summary>

In production code, you should. Writing your own is justified only by a requirement it cannot meet: a hard bound on queued jobs with rejection, an injectable ticker for deterministic tests, or a particular cancel or shutdown contract. This studio explains what that class does so you can use it with understanding, for example that a cancelled task stays queued until its delay elapses unless a remove-on-cancel policy is set, and that a thrown exception silently suppresses a periodic task's later runs. If you use the library, wrap tasks so failures are logged and add your own admission control.

</details>

**Prompt 2.** Should a periodic task that throws be retried on the next tick?

<details class="tradeoff-answer">
<summary>Answer</summary>

Here it stops, and the failure is recorded on the job handle, matching the JDK executor's rule. The alternative, swallow and continue, keeps the heartbeat alive but can hide a task that fails every time. A common pattern is a wrapper inside the task that catches, logs and counts, so the *task author* chooses to continue. Either way the failure must be observable, and a repeating failure wants a retry budget and back-off in the task or a layer above; see the HLD lesson on [retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/).

</details>

**Prompt 3.** Should fixed-rate catch up after a stall or skip the missed triggers?

<details class="tradeoff-answer">
<summary>Answer</summary>

Catching up preserves the count, which suits a job that accumulates (flush a batch, emit a sample), but after a long pause it fires a burst of back-to-back runs that may overload whatever the task touches. Skipping keeps load smooth and suits a job that only cares about the latest state (refresh a cache). Fixed delay avoids the question by construction. This scheduler follows the documented fixed-rate contract and catches up; a skip variant is a small change in `finishRunLocked` and needs its own tests.

</details>

**Prompt 4.** Tasks run on the workers. What are the consequences, and what is the alternative?

<details class="tradeoff-answer">
<summary>Answer</summary>

Running on the workers keeps the thread count fixed and the design small, and gives backpressure of a kind: when every worker is busy, due jobs wait. The cost is head-of-line blocking: enough slow tasks delay everything, including unrelated jobs. The alternative is for the scheduler to only *trigger* and hand each task to a separate bounded executor with its own rejection policy; see the [executors, bounded queues and rejection lesson](/java-lld/executors-bounded-queues-and-rejection/). That adds a second queue and failure mode, so choose it when task durations vary widely.

</details>

## S7. Extensions

1. **Skip-missed fixed rate.** After a run, set the next due to the first multiple of the period that is not in the past. Test it with the same 25-second-task scenario.
2. **Jitter.** Add a bounded random offset so jobs created together do not fire in the same instant.
3. **A separate execution pool.** Decide what happens when that executor rejects.
4. **Metrics.** Lateness (start tick minus due tick) per job is the best single health signal for a scheduler.
5. **Timing wheel.** Very many timers may favour a bucketed structure over a heap; justify it by measurement.

## S8. Production boundary

Inside one JVM and one `JobScheduler`, the tests show one run per trigger, no overlap for a periodic job, bounded threads and jobs, correct cancel and shutdown behaviour, and a wakeup on every deadline change. They show nothing about:

- **Several application instances.** Each instance runs every job. A job that must run once per interval across a fleet needs a claim: a lease, a lock with a fencing token or a conditional update in a shared store. See [scheduling and work claims](/system/learn/scheduling-and-work-claims/), [leases and fencing tokens](/system/learn/leases-and-fencing-tokens/) and [conditional updates, versioning and locks](/java-lld/conditional-updates-versioning-and-locks/).
- **Restarts.** Jobs live in memory. A restart forgets everything scheduled, including a job that was due during the downtime. Durable schedules store the next due time and recompute on startup, and they need an idempotent task, as in [idempotent commands and request ids](/java-lld/idempotent-commands-and-request-ids/).
- **Clocks.** A monotonic tick measures a delay on one machine. It is not a calendar: "run at 09:00 local time" needs wall time, time zones and daylight-saving rules, none of which are in this class. See [clocks and causality](/system/learn/clocks-and-causality/).
- **Task behaviour.** A task that blocks forever blocks its worker for ever, which `shutdownNow` can break only if the task honours interrupts; see [interruption, cancellation and timeouts](/java-lld/interruption-cancellation-and-timeouts/).
- **Exactly-once effects.** A run is once per trigger *inside the scheduler*. If a task has an external effect and the process dies mid-run, the effect may or may not have happened; the [dedupe, outbox and side effects lesson](/java-lld/dedupe-outbox-and-side-effects/) covers the pattern.

The OS view of this lock and condition is in [condition variables and bounded queues](/os/condition-variables-and-bounded-queues/).

## Exercise: timed cold rerun

Set a 45-minute timer, close this page and the source, and rebuild a scheduler with one-shot and fixed-rate jobs on a fake ticker.

Acceptance criteria:

- A due-ordered queue with first-in-first-out ties and a subtraction-based comparison, with a ticker-wraparound test.
- A worker that waits with a timeout equal to the head's remaining delay, re-checks in a loop, and is signalled on an earlier insert, a head cancel and shutdown.
- An observer or equivalent seam so a test knows the worker is waiting, with no `sleep`.
- A test that an earlier job inserted during a long wait runs on time, and a flawed variant that signals only when the queue was empty, shown failing.
- Fixed rate and fixed delay with the 25-second-task start times asserted exactly.
- `cancel()` semantics stated and tested for scheduled, running one-shot and running periodic jobs.
- A bound on live jobs with rejection and a fixed worker count, both tested.
- One `@RepeatedTest(50)` test that every trigger runs exactly once across several workers, with a `@Timeout`.

<details class="knowledge-check">
<summary>Why must inserting an earlier job wake the waiting worker, and what makes each trigger run exactly once even with several workers awake?</summary>

A worker waiting with a timeout is sleeping toward the due time of the job that was at the head when it started waiting. If an earlier job arrives and the worker is not woken, it keeps sleeping toward the old, later deadline and the new job runs late by the difference; so every change that can alter the earliest deadline (an insert that becomes the head, a cancel of the head, shutdown) must signal, and a woken worker must recompute the head from the queue rather than trust what it had. Exactly-once comes from a different mechanism: all workers share one lock, and a trigger is claimed by removing the job from the priority queue while holding it. Whichever worker gets the lock first polls the job and marks it RUNNING; any other worker finds a different head or an empty queue. A periodic job is not in the queue during its run, which is why it cannot overlap itself. Wakeups only tell workers to look; the removal under the lock is the decision.

</details>

**Takeaway:** a scheduler is a queue ordered by due time plus a wait whose deadline can change. Signal on every change to the head, re-check the queue after every wake, claim a trigger by removing it under the lock, run the task outside the lock, and compute the next due time only after the run ends.

Evidence: source in [JobScheduler.java](/examples/java-lld/src/main/java/lld/cases/scheduler/JobScheduler.java), [ScheduledJob.java](/examples/java-lld/src/main/java/lld/cases/scheduler/ScheduledJob.java) and the deliberately flawed [LostWakeupTimer.java](/examples/java-lld/src/main/java/lld/cases/scheduler/demo/LostWakeupTimer.java); tests in [JobSchedulerTest.java](/examples/java-lld/src/test/java/lld/cases/scheduler/JobSchedulerTest.java). Run `mvn -Dtest='lld.cases.scheduler.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 115 invocations, 0 failures, including two `@RepeatedTest(50)` races. This is the author's own run, not an independent review.

## References

[^stpe]: Oracle, Java SE 21 API, [`ScheduledThreadPoolExecutor`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ScheduledThreadPoolExecutor.html) and [`ScheduledExecutorService`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ScheduledExecutorService.html): delayed tasks execute no sooner than enabled, with no real-time guarantee after that, and tasks with the same execution time are enabled in FIFO order of submission; a task cancelled before it runs is by default not removed from the queue until its delay elapses, which can retain cancelled tasks unless `setRemoveOnCancelPolicy` is used; for a fixed-rate task, if any execution takes longer than its period, later executions may start late but will not execute concurrently; a fixed-delay task waits the given delay between the termination of one execution and the commencement of the next; if an execution throws, subsequent executions are suppressed.
[^nano]: Oracle, Java SE 21 API, [`System.nanoTime`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime()): the value can only be used to measure elapsed time, has a fixed but arbitrary origin and may be negative; differences spanning more than about 292 years do not compute correctly because of numerical overflow.
[^delayq]: Oracle, Java SE 21 API, [`DelayQueue`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/DelayQueue.html): an unbounded blocking queue of delayed elements.
[^condition]: Oracle, Java SE 21 API, [`Condition`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/Condition.html): waiting on a condition atomically releases the associated lock and the lock is reacquired before the wait returns; a "spurious wakeup" is permitted, so a condition should always be waited upon in a loop that tests the predicate.
[^conc]: Oracle, Java SE 21 API, [`java.util.concurrent` package summary, Memory Consistency Properties](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/package-summary.html): actions in a thread prior to releasing a `Lock` happen-before actions following a successful lock acquisition in another thread.
[^junit]: JUnit User Guide, [Repeated Tests](https://docs.junit.org/current/user-guide/#writing-tests-repeated-tests) and [Timeouts](https://docs.junit.org/current/user-guide/#writing-tests-declarative-timeouts): `@RepeatedTest` declares a fixed number of repetitions, each run as its own invocation; `@Timeout` fails a test that exceeds the declared duration.
