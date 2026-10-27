---
title: "Interruption, cancellation and timeouts"
subtitle: "Interruption is a cooperative request, not a kill. Propagate it, restore it, or fence off a documented region that defers it, and make every timeout say whether the work really stopped."
description: "Show how InterruptedException is swallowed and lost, three policies that keep the request alive, what Future.cancel does and does not stop, and a timeout runner that reports whether the task stopped, with bounded tests."
readingTime: "16 min"
---

Java threads cannot be killed safely, so stopping one is a conversation. The owner says "please stop"; the thread has to hear it and act. The word for the request is *interruption*, and almost every bug in this area comes from one of two mistakes: the thread heard the request and dropped it, or the owner assumed the request meant the work had stopped. This lesson shows both, with tests that cannot hang, and ends with a runner that makes a timeout honest about which of the two happened.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/interruption-cancellation-and-timeouts.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/interruption-cancellation-and-timeouts.svg" width="960" height="540" loading="lazy" alt="Left: the interrupt flag of one thread, set by interrupt, cleared when a blocking call throws InterruptedException, and three handler policies: propagate, restore, and defer then reassert, with the swallowing handler crossed out. Middle: Future.cancel true versus false on a queued task and a running task, showing which cases stop work. Right: a timeout runner state machine with pending, running and abandoned states and three outcomes: completed, timed out and stopped, timed out and still running." /></a>
  <figcaption>Figure 1. Left: one flag, three honest policies. Middle: what cancel reaches. Right: a timeout that reports what happened.</figcaption>
</figure>

## What interruption is

A thread has an *interrupted status*. `Thread.interrupt()` sets it, unless the target is blocked in one of the listed methods: for a thread blocked in `wait`, `join` or `sleep`, "its interrupt status will be cleared and it will receive an `InterruptedException`."[^thread] The Java tutorial puts the contract plainly: "an interrupt is an indication to a thread that it should stop what it is doing and do something else. It's up to the programmer to decide exactly how a thread responds", and "for the interrupt mechanism to work correctly, the interrupted thread must support its own interruption."[^tutorial] Code that blocks for long stretches without throwing `InterruptedException` must poll `Thread.interrupted()`, which "returns true if an interrupt has been received" and clears the status.[^thread][^tutorial]

Interruption also carries ordering. The JLS says "the interrupt by T1 synchronizes-with any point where any other thread (including T2) determines that T2 has been interrupted", whether by an exception or by `interrupted()` or `isInterrupted()`.[^jls] Writes made before `interrupt()` are therefore visible to the thread that notices it. The status is consumed by the check or the exception, so *whoever consumes it owns the obligation to pass it on*.

## Broken: the swallowed interrupt

`SwallowingAwait` is the bug, kept small:

```java
public static boolean await(CountDownLatch latch, long timeout, TimeUnit unit) {
    try {
        return latch.await(timeout, unit);
    } catch (InterruptedException e) {
        return false;
    }
}
```

`CountDownLatch.await` throws "if the current thread has its interrupted status set on entry to this method, or is interrupted while waiting", and "the current thread's interrupted status is cleared."[^cdl] After the catch, the request is gone. The caller sees only `false`, indistinguishable from a timeout. A worker loop that calls this will go around again and never stop. The test sets the flag, calls the method, and asserts the status is *false* afterwards: "swallowed: the request is gone." This is the misleading-success failure: nothing crashes, and the owner's stop request has silently failed.

## Three honest policies

`InterruptPolicies` holds the three you should know, each with a different answer to "what happens to the request?"

**Propagate** is the default: declare `throws InterruptedException` and let it travel. The test checks the exception is thrown and the status cleared, which is correct, because the exception is the signal.

**Restore** is for code that cannot throw, such as a `Runnable`:

```java
try {
    return latch.await(timeout, unit);
} catch (InterruptedException e) {
    Thread.currentThread().interrupt();
    return false;
}
```

It re-sets the flag so the next check, or the next blocking call, sees it. The test asserts the status is *true* afterwards. Note a trap: restoring and then calling another blocking method makes that call throw at once, which is usually what you want.

**Defer** is the exceptional case: a region that must finish, such as releasing a resource, where abandoning the wait is worse. `awaitUninterruptibly` remembers an interrupt, keeps waiting against a *fixed deadline*, and re-asserts the status on exit:

```java
long deadline = System.nanoTime() + unit.toNanos(timeout);
boolean interrupted = false;
try {
    while (true) {
        long remaining = deadline - System.nanoTime();
        try {
            return latch.await(Math.max(remaining, 0L), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            interrupted = true;
        }
    }
} finally {
    if (interrupted) {
        Thread.currentThread().interrupt();
    }
}
```

Three details separate this from swallowing. The wait is bounded by `timeout`, so a stop request is delayed, never ignored. The interrupt is re-asserted in `finally`, so it is not lost. And the code says so: it is a documented non-cancellable region. The test uses an already-open latch and an interrupted thread, and asserts both that the call returns `true` and that the status is set afterwards. Use the pattern sparingly; every deferred region is time during which a shutdown cannot proceed.

## A consumer that stops

`CancellableConsumer` is a daemon thread looping on `queue.take()`. Its stop policy is written in the class comment: `stop` interrupts, joins with a timeout, and returns whether the thread ended. The loop treats `InterruptedException` from `take()` as the exit signal. In `consumerStopsPromptlyOnInterruptAfterProcessingWhatWasQueued`, three items are queued, a latch is counted down by the handler, and only after all three were handled does the test call `stop(5, SECONDS)`. It then asserts the thread ended, `processed()` is 3, and the exit was by interruption. Fifty repetitions run in one Maven execution.

Read the test name carefully: stop does *not* promise to drain. `take()` is documented to throw when interrupted while waiting, and I do not rely on it handing over queued items after an interrupt. A graceful drain needs a different protocol (see the poison-pill shutdown in the [queues lesson](/java-lld/blocking-queues-semaphores-and-backpressure/)). Also, an interrupt that arrives while the handler is busy but not blocking leaves the flag set until the next `take()`, so a long handler makes `stop` take as long as the item.

## `Future.cancel` is not a stop button

`Future.cancel(boolean)` "attempts to cancel execution of this task." If the task has not started, "this task should never run." If it has started, the flag decides whether the executing thread "is interrupted in an attempt to stop the task", and "otherwise, in-progress tasks are allowed to complete."[^future] The return value "does not necessarily indicate whether the task is now cancelled; use `isCancelled()`."[^future] The test runs both flags on a started task:

1. With `cancel(false)`: the call returns true, `isCancelled()` is true, and `get()` throws `CancellationException`, but the task's `ended` latch still has count 1. The task is still running, and finishes only when the test releases it.
2. With `cancel(true)`: the task sees `InterruptedException` and ends.

A cancelled future with a running task is exactly the "leaked work" bug. A third test cancels a *queued* task behind a blocker: `cancel(false)` returns true, the task never runs. Even `cancel(true)` can only interrupt; a task that ignores interrupts keeps running.

## Timeouts that say what happened

`Future.get(timeout)` throws `TimeoutException` and leaves the task running unless you cancel it. `TimeoutRunner` closes the gap with a small state machine:

```java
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
```

On timeout the caller cancels with interruption and tries `state.compareAndSet(PENDING, ABANDONED)`. Exactly one side wins that compare-and-set:

- If the caller wins, the task had not started and now never will: `TIMED_OUT_STOPPED`.
- If the task won, the caller waits up to a `grace` period on the `finished` latch, which the task releases in `finally`. If it arrives: `TIMED_OUT_STOPPED`; if not: `TIMED_OUT_STILL_RUNNING`.

Three tests cover the outcomes. An interruptible task blocked on a latch times out at 10 ms and is reported stopped (repeated 50 times). A task that defers interrupts with `awaitUninterruptibly` is reported `TIMED_OUT_STILL_RUNNING` after a 30 ms grace (its timeout is 500 ms so the task has started before the timeout fires), and the test releases it and waits for it in `finally`, so nothing leaks. A queued task behind a blocker is abandoned and never runs. The status that matters is the one the caller can *act* on: if the task held a connection, `TIMED_OUT_STILL_RUNNING` means do not reuse it yet. If the caller itself is interrupted while waiting, it cancels and rethrows.

| Situation | What `cancel(true)` does | What the runner reports |
| --- | --- | --- |
| Task not started | Never runs | `TIMED_OUT_STOPPED` |
| Task blocked, interruptible | Interrupts; task exits | `TIMED_OUT_STOPPED` after grace |
| Task ignoring interrupts | Sets the flag; nothing changes | `TIMED_OUT_STILL_RUNNING` |
| Task finished in time | No effect | `COMPLETED` with the value |

## Edge cases

- Interrupt a thread that is not blocked and it keeps running with the flag set. Code that never checks never stops.
- Do not call `Thread.interrupted()` to "just look": it clears the status. Use `isInterrupted()`.
- An executor you own must be shut down: `shutdownNow` interrupts workers, and the test helpers pair it with a bounded `awaitTermination`.
- Timeouts bound the *caller's* wait. Only the task's own cooperation bounds the *work*.

## Exercise

Write `copyAll(List<Path>)` that copies files in a loop and must be cancellable between files. Acceptance criteria: it checks for interruption between files; on interruption it stops, restores the status, and reports how many files were copied; it never swallows the signal; and a test proves cancellation without `sleep`.

<details class="knowledge-check">
<summary>How should the loop honour interruption, and how do you test it without sleeping?</summary>

Check `Thread.currentThread().isInterrupted()` at the top of each iteration (or call a blocking method that throws), and on seeing it stop, leave the flag set (or restore it after catching `InterruptedException`), and return a result that includes the count copied and a flag saying it was cancelled. Never catch the exception and continue. To test: make the copy step take an injected action; the test's action for file 2 counts down a latch and then waits on a second latch; the test waits on the first latch, calls `interrupt()` on the worker, releases the second, joins with a bound, and asserts the count is 2, the cancelled flag is true, and the thread ended. Every wait has a timeout, so a regression fails instead of hanging. A mid-file interrupt of a plain `FileInputStream` read is not guaranteed to unblock, so the check between files is the only guaranteed point; say so in the contract.

</details>

**Takeaway:** treat interruption as a request you must either act on or pass on, never absorb; and make every timeout and cancel report whether the work actually stopped.

Evidence: [InterruptPolicies.java](/examples/java-lld/src/main/java/lld/m09/interruptioncancellationandtimeouts/InterruptPolicies.java), [CancellableConsumer.java](/examples/java-lld/src/main/java/lld/m09/interruptioncancellationandtimeouts/CancellableConsumer.java), [TimeoutRunner.java](/examples/java-lld/src/main/java/lld/m09/interruptioncancellationandtimeouts/TimeoutRunner.java) and the broken [SwallowingAwait.java](/examples/java-lld/src/main/java/lld/m09/interruptioncancellationandtimeouts/demo/SwallowingAwait.java). Run `mvn -Dtest='lld.m09.interruptioncancellationandtimeouts.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 107 tests, 0 failures; two tests are `@RepeatedTest(50)`. Limitations: the still-running test assumes the task starts within its 500 ms timeout (a stalled machine could make it report stopped instead); interruption of blocking I/O is described from the API and not exercised. Related: [signals, cancellation and shutdown](/os/signals-cancellation-and-shutdown/) in the OS notes.

## References

[^thread]: JDK 21 API, [`Thread`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.html): `interrupt()` sets the status or, for threads blocked in `wait`, `join` or `sleep`, clears it and throws `InterruptedException`; `interrupted()` tests and clears; `isInterrupted()` tests without clearing.
[^tutorial]: The Java Tutorials, Concurrency: [Interrupts](https://docs.oracle.com/javase/tutorial/essential/concurrency/interrupt.html): interruption as an indication to stop; the thread must support its own interruption; polling `Thread.interrupted()` in long computations.
[^jls]: JLS 21, [§17.4.4 Synchronization Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.4): an interrupt synchronizes-with any point where another thread determines the target was interrupted.
[^cdl]: JDK 21 API, [`CountDownLatch.await(long, TimeUnit)`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CountDownLatch.html): throws `InterruptedException` if the status is set on entry or the thread is interrupted while waiting, and clears the status; returns false when the time elapses.
[^future]: JDK 21 API, [`Future.cancel`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Future.html): a task that has not started should never run; for a started task the flag decides whether the executing thread is interrupted; the return value does not necessarily indicate cancellation, use `isCancelled()`.
