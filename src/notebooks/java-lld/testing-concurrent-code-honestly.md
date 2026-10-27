---
title: "Testing concurrent code honestly"
subtitle: "A green concurrent test is a sample of schedules, not a proof about all of them. Force the interleaving you are claiming about, check the invariant after the threads join, bound every wait, and say what a pass does not show."
description: "Test a seat-booking map under concurrency: force a check-then-act race deterministically with a hook and a barrier, contrast it with a stress run whose failure rate varies, build a small harness with a start gate and deadline, and keep the original failure when cleanup also fails. Includes what the harness cannot guarantee about uncooperative threads."
readingTime: "20 min"
---

Concurrent tests lie in a particular direction: they tend to pass. A race that needs two threads to interleave in a window of a few instructions may not occur in a thousand runs, and when it does it may not occur on the CI machine. "It passed" therefore carries far less information than it does for sequential code. This lesson sets out what to do about that honestly: force the schedule you want to talk about, check invariants only after the threads have joined, bound every wait, and write down what a pass does not show.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/testing-concurrent-code-honestly.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/testing-concurrent-code-honestly.svg" width="960" height="540" loading="lazy" alt="Two timelines for booking seat 7. Top, a forced interleaving: both threads check that the seat is free, meet at a barrier inside the check-to-act window, then both write, so both bookings return true. Bottom, an unforced stress run: most rounds the writes do not overlap and the bug stays hidden, with the double-booking rate varying between runs. A strip on the right lists the harness guarantees: start gate, deadline, original failure preserved with cleanup problems added as suppressed, and no promise to stop uncooperative threads." /></a>
  <figcaption>Figure 1. Forced schedules make claims about a specific interleaving. Unforced stress is a sample whose rate varies.</figcaption>
</figure>

## What a concurrent test can and cannot claim

| Evidence | What it supports | What it does not |
| --- | --- | --- |
| Forced interleaving that fails | The bug exists, with certainty | Anything about other bugs |
| Forced interleaving that passes | The code survives that one schedule | Other schedules |
| Stress run that fails | The bug exists (a counterexample) | How likely it is in production |
| Stress run that passes | Nothing found in this sample | Absence of races |
| Review plus forced test on the broken twin | A reasoned argument that the guard works | Completeness |

The asymmetry is the whole point: a failing concurrent test is solid evidence, a passing one is weak evidence. The JLS states that sequential consistency and freedom from data races still allow "errors arising from groups of operations that need to be perceived atomically and are not."[^jls43] The seat map below has no data race on its internals and still has a race condition, which is why a tool that only looks for data races would stay quiet.

## The contract and the bug

`SeatMap` promises that `book(seat, who)` returns `true` for exactly one caller per seat, ever. The broken implementation is built on a thread-safe map and is still wrong:

```java
@Override
public boolean book(int seat, String customer) {
    if (owners.containsKey(seat)) {
        return false;
    }
    betweenCheckAndAct.run();
    owners.put(seat, customer);
    return true;
}
```

Each map call is atomic; the pair is not. The hook, `betweenCheckAndAct`, is a `Runnable` that production code would pass as a no-op. The fixed version collapses the check and the act into one call, and the `ConcurrentHashMap` documentation describes `putIfAbsent` as equivalent to the `containsKey`/`put` pair "except atomically":[^chm]

```java
@Override
public boolean book(int seat, String customer) {
    return owners.putIfAbsent(seat, customer) == null;
}
```

## Forcing the interleaving

Instead of hoping, make both bookers wait inside the window until the other has arrived:

```java
private static Runnable rendezvousOfTwo() {
    CyclicBarrier barrier = new CyclicBarrier(2);
    return () -> {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted at rendezvous", e);
        } catch (BrokenBarrierException | TimeoutException e) {
            throw new IllegalStateException("second booker never arrived", e);
        }
    };
}
```

`forcedInterleavingMakesTheBrokenMapDoubleBookEveryTime` gives the broken map this hook and runs two bookers for seat 7. The trace is the same every run:

1. Ann calls `book(7, "ann")`; `containsKey(7)` is false; she reaches the hook and waits at the barrier.
2. Bob calls `book(7, "bob")`; `containsKey(7)` is also false, because Ann has not written; he reaches the hook.
3. Two parties have arrived, the barrier releases both.
4. Both call `put(7, ...)`; the second write wins. Both `book` calls return `true`.

The test asserts the results are `[true, true]` and that the stored owner is one of the two. It is repeated 50 times, which is not statistical: the forced schedule fails on every run, and the repetitions guard against flakiness in the harness itself. The barrier wait is bounded at five seconds, and the `CyclicBarrier` documentation says a timed-out wait leaves the barrier broken and the other waiters receive `BrokenBarrierException`,[^cyclic] so a missing partner fails loudly instead of hanging the test. The hook is a deliberate seam, like the fakes in [fakes, stubs and seams](/java-lld/fakes-stubs-and-seams-without-mock-sprawl/): without one, you cannot force the window.

## The fixed map under the same pressure

`theFixedMapGivesExactlyOneWinnerWhateverTheInterleaving` runs two bookers against `ConcurrentSeatMap` 50 times and asserts exactly one `true` and that the recorded owner is the winner. This is weaker evidence than the broken twin's failure, and the lesson should say so: no hook can place a second caller inside an atomic `putIfAbsent`, so the test samples schedules but cannot target a window. The stronger argument is structural, from the review: there is a single atomic operation covering the invariant.

## A stress test, honestly labeled

`stressOfTheFixedMapChecksTheInvariantAfterTheThreadsJoin` uses 8 threads racing for 200 seats, 100 rounds. It never asserts anything while the threads run. Each thread returns the set of seats it won, and only after `runAll` returns does the test check: the win counts add up to 200, the union has 200 distinct seats, and `ownerOf(seat)` matches the thread that won it. Asserting after the join is what makes the check meaningful, because the executor's documented memory-consistency effects make each task's actions happen-before the caller's `Future.get` return.[^exec]

To see how little an unforced run says, the manual `StressDemo` (not part of the suite) hammers the broken map with a no-op hook: four threads, 50 seats, 2,000 rounds. On this machine (Apple M5, 10 CPUs, JDK 21.0.13.0.2) five runs reported 137, 274, 153, 116 and 131 rounds with a double booking. The rate moves by a factor of more than two between runs, depends on hardware and load, and would be zero on a lucky or single-core day. A zero would prove nothing, because the same code is wrong on every one of those runs.

## A harness that does not lie to you

`ConcurrentHarness.runAll` is the small tool behind those tests. It starts each task on its own thread of a fixed pool, holds them at a start gate so they are all alive before any begins, waits for each result against one overall deadline, surfaces task exceptions as `HarnessFailure`, and shuts the pool down. The two latches carry memory-consistency guarantees: actions before `countDown()` happen-before actions after a successful `await()`.[^latch] Releasing threads together does not guarantee a particular interleaving, as the Javadoc says; only a hook or latch inside the code under test forces one.

The cleanup is where the subtlety lives. The structure is:

```java
} catch (ExecutionException e) {
    HarnessFailure failure = new HarnessFailure("task failed: " + e.getCause(), e.getCause());
    primary = failure;
    throw failure;
}
```

followed by a `finally` that calls `shutdownNow`, waits up to five seconds, and records any cleanup problem. The earlier version of this class threw from `finally` when `awaitTermination` returned false. The language rule is that if a `finally` block completes abruptly for reason S, the try statement completes abruptly for reason S, and "the throw of value V is discarded and forgotten."[^jls1420] So a stuck worker's cleanup failure replaced the real task failure, and the report pointed at the symptom instead of the cause. The current code keeps the first failure as `primary` and, in `finally`, attaches the cleanup failure with `addSuppressed`; `Throwable.addSuppressed` is documented as appending an exception "suppressed in order to deliver" another.[^suppressed] Only when there was no primary failure does a cleanup failure propagate on its own.

`cleanupTimeoutDoesNotReplaceTheTaskFailure` builds the case. One task throws an `IllegalStateException`; a second swallows every interrupt and keeps waiting on a latch. The test asserts the exception delivered is a `HarnessFailure` whose cause is the same original exception object, that it has exactly one suppressed exception, and that the suppressed message is "threads did not stop after interrupt". The test releases the stuck worker in its own `finally` and waits for it to exit, so the test itself does not leak a thread. It takes about five seconds, the bounded `awaitTermination`, in my run. `interruptedCleanupIsReportedWithoutLosingTheCallerInterrupt` starts with the calling thread already interrupted and asserts the failure's cause is an `InterruptedException`, that the interrupt flag is still set afterward, and that the suppressed cleanup failure carries an `InterruptedException` cause.

What this does not promise: the Javadoc says shutdown "requests interruption and waits a bounded time; it cannot force an uncooperative task to stop." `ExecutorService.shutdownNow` itself documents "no guarantees beyond best-effort attempts to stop processing actively executing tasks," and that any task that fails to respond to interrupts may never terminate.[^exec] The workers are daemon threads, so they do not keep the JVM alive, but the harness's Javadoc is clear that "daemon threads permit JVM exit, not resource cleanup." A task that holds a file or a lock and never checks for interrupts keeps it. The honest outcome is the suppressed cleanup failure, not a claim of success.

## Timeouts

`harnessTimesOutAndInterruptsAStuckTaskInsteadOfHanging` runs a task that waits on a latch that never opens, with a 300 ms limit. The harness throws a `HarnessFailure` whose cause is a `TimeoutException`, after the task has received an interrupt; the test asserts it saw one. In JUnit, the declarative `@Timeout` fails a test that takes too long, and by default it runs the test in the calling thread; a separate-thread mode exists, and no timeout applies unless you set one.[^junit-timeout] `@RepeatedTest` makes each repetition behave like a normal `@Test`.[^junit-repeated] The tests here use bounded waits inside the code under test, so a broken variant fails with an explanation rather than waiting for a global timeout to cut it off.

## Edge cases

- Asserting inside worker threads loses the failure: an `AssertionError` thrown in a pool thread appears only in a `Future`, and if nobody calls `get`, the test passes. Return values and check them on the test thread.
- A `CyclicBarrier` rendezvous in a hook deadlocks if the code path under test runs the hook only once. Always bound the wait.
- A test that sleeps to "let the other thread run" is a timing guess. Use a latch or a barrier.

## Trade-offs

| Technique | Benefit | Cost |
| --- | --- | --- |
| Hook plus barrier | Deterministic, failing, explanatory | Needs a seam in production code; targets one window |
| Stress with post-join check | Samples many schedules cheaply | Rate varies; a pass is weak evidence |
| Start gate | Threads begin together | Does not choose the interleaving |
| Deadline on every wait | Failures instead of hangs | Slow machines can cause false timeouts |
| Preserve the primary failure | The reported cause is the real one | Slightly more code in cleanup |

## Exercise

Write a forced-interleaving test for a counter whose `increment` reads a field, adds one, and writes it back without a lock. Acceptance criteria: add a hook between the read and the write; use a bounded two-party barrier so both threads read 0 before either writes; assert the final value is 1 after two increments; explain why the test fails every run rather than sometimes; then fix the counter with an atomic or a lock and show the same test either passes or, if the hook now sits inside the guard, fails by timing out at the barrier, and explain what that second outcome tells you about where the hook can legitimately sit.

<details class="knowledge-check">
<summary>If a worker ignores interrupts, what will the harness report, and what can't it do?</summary>

If a task already failed, the harness rethrows that original failure and adds a "threads did not stop after interrupt" failure as a suppressed exception, so the cause is not lost. If nothing else failed, the cleanup failure is thrown itself. It cannot force the worker to stop; `shutdownNow` only requests interruption, daemon threads only let the JVM exit, and anything the stuck task holds stays held.

</details>

**Takeaway:** a failing concurrent test is evidence and a passing one is a sample; force the interleaving you claim about, assert after the join, bound every wait, keep the original failure with cleanup problems suppressed, and never promise to stop a thread that will not listen.

Evidence: [ConcurrentHarness.java](/examples/java-lld/src/main/java/lld/m10/testingconcurrentcodehonestly/ConcurrentHarness.java), [ConcurrentSeatMap.java](/examples/java-lld/src/main/java/lld/m10/testingconcurrentcodehonestly/ConcurrentSeatMap.java), [CheckThenActSeatMap.java](/examples/java-lld/src/main/java/lld/m10/testingconcurrentcodehonestly/demo/CheckThenActSeatMap.java) and [StressDemo.java](/examples/java-lld/src/main/java/lld/m10/testingconcurrentcodehonestly/demo/StressDemo.java). Run `mvn -Dtest='lld.m10.testingconcurrentcodehonestly.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3 against the current harness: `HonestConcurrencyTest` ran 105 executions, 0 failures, 0 errors (two `@RepeatedTest(50)` methods plus five other tests). The two cleanup regression tests were added after review found that the earlier harness replaced the task failure; the reviewer reported they failed before the fix, and I did not rerun the old code. The stress counts come from five manual `StressDemo` runs on one machine. Limitations: forced tests prove one schedule at a time, and the fixed-map tests sample schedules without targeting a window. Related: [race conditions](/java-lld/race-conditions-check-then-act-and-read-modify-write/), [concurrent collections](/java-lld/concurrent-collections-and-compound-actions/), [interruption and cancellation](/java-lld/interruption-cancellation-and-timeouts/), [table-driven tests](/java-lld/table-driven-and-state-machine-tests/) and [a practical test portfolio](/deployments/testing-boundaries-and-a-practical-test-portfolio/).

## References

[^jls43]: JLS 21, [section 17.4.3, Programs and Program Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.3): freedom from data races still allows errors in groups of operations that must be perceived atomically.
[^chm]: JDK 21 API, [`ConcurrentHashMap.putIfAbsent`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html): equivalent to a `containsKey`/`put` check-and-store, except atomically.
[^cyclic]: JDK 21 API, [`CyclicBarrier`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CyclicBarrier.html): a broken or timed-out barrier makes waiting threads throw `BrokenBarrierException`.
[^latch]: JDK 21 API, [`CountDownLatch`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CountDownLatch.html): actions before `countDown()` happen-before actions following a successful `await()`.
[^jls1420]: JLS 21, [section 14.20.2, Execution of try-finally and try-catch-finally](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html#jls-14.20.2): an abrupt `finally` replaces the thrown value, which is discarded.
[^suppressed]: JDK 21 API, [`Throwable.addSuppressed`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Throwable.html): appends an exception suppressed in order to deliver another.
[^exec]: JDK 21 API, [`ExecutorService.shutdownNow`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ExecutorService.html): best-effort interruption; a task that ignores interrupts may never terminate.
[^junit-timeout]: JUnit 6.1.3 API, [`@Timeout`](https://docs.junit.org/6.1.3/api/org.junit.jupiter.api/org/junit/jupiter/api/Timeout.html): no timeout unless set; same-thread execution by default, configurable thread mode.
[^junit-repeated]: JUnit 6.1.3 API, [`@RepeatedTest`](https://docs.junit.org/6.1.3/api/org.junit.jupiter.api/org/junit/jupiter/api/RepeatedTest.html): each repetition behaves like a regular test.
