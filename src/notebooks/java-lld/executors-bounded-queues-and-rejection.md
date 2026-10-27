---
title: "Executors, bounded queues and rejection"
subtitle: "A thread pool has three limits: threads, queue slots and what happens when both are full. Make all three explicit, choose the rejection policy on purpose, and shut the pool down so it cannot leak."
description: "Explain ThreadPoolExecutor admission order, build a pool with a bounded queue and named daemon threads, compare the four rejection policies with deterministic saturation tests, and show orderly versus forced shutdown and the unbounded queue behind newFixedThreadPool."
readingTime: "16 min"
---

Most production pools fail the same way: not by crashing, but by never saying no. Tasks arrive faster than they complete, a queue absorbs the difference, and the queue has no bound, so the symptom is latency that grows without limit and then memory. `ThreadPoolExecutor` gives you everything needed to avoid this, but it asks you to decide three things the convenient factory methods decide for you: how many threads, how many waiting slots, and what to do when both are full. This lesson makes the decisions visible and tests each one on a pool saturated *deterministically*, with latches instead of sleeps.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/executors-bounded-queues-and-rejection.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/executors-bounded-queues-and-rejection.svg" width="960" height="540" loading="lazy" alt="Left: the admission order of a thread pool as four steps: start a thread below core, enqueue, grow to max only if the queue is full, then reject. Middle: a saturated pool of one thread and one queue slot, with the four rejection policies and their effect on the overflow task: abort throws, caller runs on the submitter, discard drops silently, discard oldest drops the queued task. Right: shutdown versus shutdownNow and the two-phase shutdown idiom, plus a warning that a fixed thread pool uses an unbounded queue." /></a>
  <figcaption>Figure 1. Left: the order in which a pool admits work. Middle: four answers to "full". Right: orderly and forced shutdown.</figcaption>
</figure>

## The admission order

The `ThreadPoolExecutor` documentation fixes the sequence. "If fewer than corePoolSize threads are running, a new thread is created to handle the request, even if other worker threads are idle. Else if fewer than maximumPoolSize threads are running, a new thread will be created to handle the request only if the queue is full."[^tpe] Between those two sits the queue: a task goes to the queue when the core threads are busy, and only when the queue refuses it does the pool grow toward the maximum. When both limits are reached, "New tasks submitted in method execute(Runnable) will be rejected when the Executor has been shut down, and also when the Executor uses finite bounds for both maximum threads and work queue capacity, and is saturated."[^tpe]

So the order is: start a core thread, then enqueue, then grow to the maximum, then reject. Two consequences surprise people. A large maximum is *ignored* with an unbounded queue, because the queue never reports full: "no more than corePoolSize threads will ever be created. (And the value of the maximumPoolSize therefore doesn't have any effect.)"[^tpe] And a bounded queue means the pool starts extra threads only *after* the queue fills, so a bigger queue delays growth.

The test `poolGrowsBeyondCoreOnlyAfterTheQueueIsFull` shows the order with core 1, max 2 and a one-slot queue:

1. First task starts and blocks on a latch: pool size 1.
2. Second task is queued: pool size is still 1 and `remainingCapacity()` is 0.
3. Third task finds the queue full, so a second thread starts to run it: pool size 2.
4. Fourth task is rejected with `RejectedExecutionException`.

## A pool with explicit limits

`BoundedPools.create` makes the three limits arguments:

```java
public static ThreadPoolExecutor create(
        String name, int core, int max, int queueCapacity, RejectedExecutionHandler onRejected) {
    return new ThreadPoolExecutor(
            core, max, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(queueCapacity),
            namedDaemonThreads(name),
            onRejected);
}
```

The queue is an `ArrayBlockingQueue`, bounded by construction. The thread factory returns named *daemon* threads (`orders-1`, `orders-2`, ...): names make pools identifiable in a thread dump, and daemon status means a forgotten pool cannot keep the JVM alive. The test `workerThreadsAreNamedDaemons` checks both on a real worker. Daemon status is not a substitute for shutdown; it only limits the damage of forgetting.

## Saturating a pool deterministically

To test rejection you must reach "full" reliably. The helper `Saturated` creates a pool of one thread and one queue slot and parks a task on a latch until it has *started*, so the running slot is certainly occupied. After one more `execute` fills the queue, `remainingCapacity()` is 0 and everything else the test submits meets a full pool. No sleeps, no guessing: the latch is released in `close()`, which then runs a bounded two-phase shutdown and asserts it terminated.

## Four policies for "full"

The four predefined handlers each choose a different cost:

| Policy | What happens to the overflow task | Test result | Documentation's caution |
| --- | --- | --- | --- |
| `AbortPolicy` (default) | `RejectedExecutionException` to the submitter | Throws once the queue is full; the running task keeps running | None; the submitter must handle it |
| `CallerRunsPolicy` | The submitting thread runs it | Ran on the test thread's own name | "A simple feedback control mechanism that will slow down the rate that new tasks are submitted" |
| `DiscardPolicy` | Dropped, silently | `ran` stays false; no signal | "Designed only for those rare cases in which task completion is never relied upon" |
| `DiscardOldestPolicy` | Head of the queue dropped, new task retried | Old task never ran, new one did | "Rarely acceptable" |

All of those descriptions come from the class documentation.[^tpe] Choosing among them is a design decision with a caller-visible consequence. `Abort` is the honest default, since the submitter finds out. `CallerRuns` turns overload into slowness for the producer, which is useful backpressure but runs work on whatever thread submitted it, possibly a latency-sensitive one. The two discard policies lose work without telling the submitter. My reasoning, not a documented guarantee: a `Future` created by `submit` for a dropped task is never run or cancelled by the pool, so an untimed `get()` on it would wait forever. I treat both policies as hazards.

Aborting is only useful if you can see it happen, so `RejectionRecorder` counts and then throws:

```java
public void rejectedExecution(Runnable task, ThreadPoolExecutor executor) {
    rejected.incrementAndGet();
    throw new RejectedExecutionException("queue full or pool shut down: " + executor);
}
```

The test submits three tasks to a full pool and asserts three exceptions *and* a recorded count of 3. This test and the abort test are `@RepeatedTest(50)`, so the fifty reruns happen inside one Maven execution. A metric on rejection is the signal an operator needs: it is the pool telling you the system is overloaded, in a form a dashboard can alert on.

## Shutdown, orderly and forced

`shutdown()` "initiates an orderly shutdown in which previously submitted tasks are executed, but no new tasks will be accepted", and does not wait: "use awaitTermination to do that."[^es] `shutdownNow()` "attempts to stop all actively executing tasks, halts the processing of waiting tasks, and returns a list of the tasks that were awaiting execution", with the caveat that "there are no guarantees beyond best-effort attempts... typical implementations will cancel via Thread.interrupt(), so any task that fails to respond to interrupts may never terminate."[^es]

Two tests pin the difference. After `shutdown()` with one running and two queued tasks, a new submission is rejected, and after the release all three tasks have run (`done == 3`). After `shutdownNow()` on the same shape, the running task receives `InterruptedException` and the call returns the two tasks that never started. That return value is how you avoid silent loss: you can resubmit, persist or log them.

`BoundedPools.shutdownAndAwait` follows the two-phase idiom printed in the `ExecutorService` documentation, with its timeouts parameterized:

```java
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
```

It re-cancels and *preserves* the interrupt status if the shutting-down thread is itself interrupted, which is the policy from the [interruption lesson](/java-lld/interruption-cancellation-and-timeouts/). The JDK 21 `ExecutorService` also has `close()`, which initiates an orderly shutdown and "waits until all tasks have completed execution and the executor has terminated."[^es] It has no timeout parameter, so this repository's code uses explicit shutdown where bounded waits matter.

## The factory that hides the queue

`Executors.newFixedThreadPool(n)` "creates a thread pool that reuses a fixed number of threads operating off a shared unbounded queue."[^exec] The thread count is bounded and the backlog is not, which is the hidden failure described at the start. The test `fixedThreadPoolFactoryQueueIsEffectivelyUnbounded` observes `remainingCapacity() == Integer.MAX_VALUE` on the JDK that ran it; this is an observation, and the API's claim is only "unbounded". Use the factories for scripts and tests, and `ThreadPoolExecutor` with a bounded queue for services.

Scheduled pools have a quieter version of the same issue. A cancelled `ScheduledFuture` is not removed from the queue by default: "such a cancelled task is not automatically removed from the work queue until its delay elapses... it may also cause unbounded retention of cancelled tasks", and `setRemoveOnCancelPolicy(true)` avoids it.[^stpe] The test schedules a task an hour out in two pools and cancels both: the default pool still holds one queue entry; the pool with the policy holds none.

## Edge cases

- Direct hand-off queues (`SynchronousQueue`) never hold work, so they need an unbounded maximum to avoid rejection, which "admits the possibility of unbounded thread growth."[^tpe] A bound moved is not a bound removed.
- A bounded queue with a blocking `CallerRuns` and a submitter that holds a lock the workers need can deadlock; the submitter runs the task *while holding that lock*.
- Rejection in `execute` is synchronous, but a rejected `submit` never produces a `Future` to cancel.
- Tuning numbers (core, max, queue size) depend on the workload. I took no throughput measurements and do not suggest values.

## Exercise

Design the pool for an image-resize service. Requests are CPU-bound, 8 cores, bursts of 200 requests arrive for a few seconds, and callers can retry. Acceptance criteria: choose core, max, queue capacity and policy with a reason for each; say what the caller sees in overload; and name the metric you would watch.

<details class="knowledge-check">
<summary>What pool would you choose, and how does it behave when overloaded?</summary>

CPU-bound work gains nothing from many more threads than cores, so core equals max equals about the core count (8), which avoids the "grow only after the queue is full" subtlety. The queue should absorb a short burst but not hide a long one: a modest bounded `ArrayBlockingQueue` (for example a few multiples of the thread count, tuned with measurement, not guessed) keeps latency visible. Use `AbortPolicy`, wrapped in a recorder, so callers who can retry get a fast, explicit refusal instead of a growing delay. `CallerRunsPolicy` is a defensible alternative only if running resize work on the submitting thread is acceptable. The overload behavior seen by a caller is a `RejectedExecutionException` mapped to a retryable "busy" response. Watch the rejection count and the queue's current size alongside latency; a rising rejection rate means capacity, not a bug. All numbers here are reasoning, not measurements, and need load testing before use.

</details>

**Takeaway:** pick the three limits and the rejection policy on purpose, record every rejection, and always end a pool with a bounded two-phase shutdown, because a pool that never says no is a queue that never stops growing.

Evidence: [BoundedPools.java](/examples/java-lld/src/main/java/lld/m09/executorsboundedqueuesandrejection/BoundedPools.java). Run `mvn -Dtest='lld.m09.executorsboundedqueuesandrejection.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 158 tests, 0 failures; three tests are `@RepeatedTest(50)`. Limitations: pool sizing is reasoned, not measured; the unbounded-queue test observes one JDK's implementation behavior; the `CallerRuns`, `DiscardPolicy` and `DiscardOldestPolicy` tests run once each, and the deadlock-with-lock caveat is described, not reproduced. Related: [workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/) and [backpressure and bounded concurrency](/networking/backpressure-and-bounded-concurrency/).

## References

[^tpe]: JDK 21 API, [`ThreadPoolExecutor`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.html): core and maximum pool sizes and admission order; direct hand-off, unbounded and bounded queue strategies; rejected tasks and the four predefined handler policies with their cautions.
[^es]: JDK 21 API, [`ExecutorService`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ExecutorService.html): `shutdown`, `shutdownNow` and best-effort interruption, the two-phase `shutdownAndAwaitTermination` example, `close()`, and the memory-consistency effects of submission.
[^exec]: JDK 21 API, [`Executors.newFixedThreadPool`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Executors.html): a fixed number of threads operating off a shared unbounded queue.
[^stpe]: JDK 21 API, [`ScheduledThreadPoolExecutor`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ScheduledThreadPoolExecutor.html): cancelled tasks stay queued until their delay elapses unless `setRemoveOnCancelPolicy(true)` is set.
