---
title: "Virtual threads and their limits"
subtitle: "A virtual thread makes blocking cheap, not free and not infinite. The rules that matter on JDK 21 are who limits concurrency, what pins a carrier, and which workloads gain nothing."
description: "Run blocking tasks on virtual threads and a small platform pool, bound concurrency with a Semaphore instead of pooling, observe monitor pinning starve a one-carrier scheduler on JDK 21 and not on a newer JDK, and state what CPU-bound work, ThreadLocal caches and preview structured concurrency do and do not change."
readingTime: "21 min"
---

A virtual thread is a `Thread` that the JDK schedules itself, so a program can keep thousands of blocked threads without thousands of operating-system threads. That removes one historical reason for pools, and with it an accidental concurrency limit that many services relied on without writing it down. This lesson uses a small helper class and four tests to pin down what a virtual thread changes, what it leaves alone, and the one place where JDK 21 and later releases behave differently.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/virtual-threads-and-their-limits.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/virtual-threads-and-their-limits.svg" width="960" height="540" loading="lazy" alt="Left: many virtual threads queue for a few carrier threads; a blocked virtual thread unmounts and frees its carrier. Middle: a semaphore with five permits sits in front of a scarce resource while a thousand virtual threads wait on it. Right: a one-carrier scheduler on JDK 21 where virtual thread A holds a monitor and waits while virtual thread B cannot run, compared with JDK 24 and later where A unmounts and B releases it." /></a>
  <figcaption>Figure 1. Left: mounting and unmounting. Middle: the semaphore, not the thread count, is the limit. Right: the same pinning probe on two JDK generations.</figcaption>
</figure>

## Terms

| Term | Meaning in this lesson |
| --- | --- |
| Platform thread | A `Thread` backed one-to-one by an OS thread; expensive, so usually pooled. |
| Virtual thread | A `Thread` scheduled by the JDK, typically cheap, short-lived and numerous. |
| Carrier | The platform thread a virtual thread is currently mounted on. |
| Mount / unmount | Assigning a virtual thread to a carrier / releasing the carrier when the virtual thread blocks. |
| Pinned | A virtual thread that cannot unmount while it blocks, so it also blocks its carrier. |
| Scheduler | A work-stealing `ForkJoinPool` in FIFO mode that picks which virtual thread gets a carrier. |

## What a virtual thread is, observed

The Javadoc of `Thread` says virtual threads are "typically user-mode threads scheduled by the Java runtime rather than the operating system", that they "do not have a thread name by default" (`getName` returns the empty string), and that they "are daemon threads and so do not prevent the shutdown sequence from beginning."[^thread] The first test checks those three facts from inside a task and then does something a platform pool cannot do:

```java
public static List<Future<Integer>> blockOnGate(
        ExecutorService executor, int tasks, CountDownLatch arrivals, CountDownLatch gate) {
    List<Future<Integer>> futures = new ArrayList<>();
    for (int i = 0; i < tasks; i++) {
        int id = i;
        futures.add(executor.submit(() -> {
            arrivals.countDown();
            if (!gate.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("gate never opened");
            }
            return id;
        }));
    }
    return futures;
}
```

Each task announces arrival on a latch, then blocks on a gate the test owns. `virtualThreadsAreDaemonUnnamedAndThousandsCanBlockAtOnce` submits 1,000 of them to `Executors.newVirtualThreadPerTaskExecutor()` and waits for all 1,000 arrivals before opening the gate. Every task is therefore blocked at the same moment, and the sum of the returned ids (0 to 999) is checked afterwards. `Executors` documents that this executor "starts a new virtual Thread for each task" and that "the number of threads created by the Executor is unbounded."[^executors] That last sentence is the whole lesson in miniature: the executor will happily admit any number of tasks.

The contrast test, `aFourThreadPlatformPoolCannotHaveMoreThanFourTasksBlockedThenDrainsAfterRelease`, runs the same helper on `Executors.newFixedThreadPool(4)`. Four workers can be inside the gate wait; the other 996 tasks sit in the pool's queue. The test waits 100 ms for an arrival count that cannot be reached, asserts `arrivals.getCount() >= tasks - 4`, then opens the gate and checks that every future completes. That 100 ms wait is an absence check: a correct pool can never fail it, but a too-short wait could let a wrong implementation pass, so it is the one place in these tests where a bounded wait stands in for a proof of "never". Neither test measures speed.

## Mounting, carriers and what the scheduler guarantees

JEP 444 describes the mechanism. The scheduler "assigns the virtual thread for execution on a platform thread by mounting the virtual thread", and the platform thread becomes its carrier. A virtual thread "will unmount when it blocks on I/O or some other blocking operation in the JDK, such as `BlockingQueue.take()`", and when the operation can complete it is submitted back to the scheduler.[^jep444] By default the scheduler's parallelism equals the number of available processors, tunable with `jdk.virtualThreadScheduler.parallelism`. Locks, semaphores and blocking queues unmount gracefully because `LockSupport` park and unpark support virtual threads.[^jep444]

Two consequences follow from sentences in the same JEP, and neither depends on a benchmark.

First, **CPU-bound work gains nothing**. The JEP lists as a condition for benefit that "the workload is not CPU-bound, since having many more threads than processor cores cannot improve throughput in that case", and the `Thread` Javadoc says virtual threads "are not intended for long running CPU intensive operations."[^jep444][^thread] A thread that computes never blocks, so it never unmounts; running it as a virtual thread adds a scheduler and keeps the same number of cores.

Second, **there is no time slicing**. "The scheduler does not currently implement time sharing for virtual threads."[^jep444] My inference, not something the repository tests: if as many virtual threads as there are carriers run a long loop that never blocks, other virtual threads, including ones whose I/O has already completed, wait for a carrier until a loop ends. If you mix long computations with latency-sensitive blocking tasks, give the computations a bounded platform pool and keep the virtual threads for the waiting.

## Do not pool them; limit with a semaphore

A thread pool shares an expensive resource. A virtual thread is not expensive, so JEP 444 says "there is never a need to pool them." It also names the trap: platform-thread pools were used to cap concurrent access to a limited resource, "but do not be tempted to pool virtual threads in order to limit concurrency. Instead use constructs specifically designed for that purpose, such as semaphores."[^jep444]

That sentence describes a real migration hazard. Suppose a service called a downstream system through a pool of 20 threads, and the downstream system could handle exactly 20 concurrent calls. The pool size was the limit, though no comment said so. Replace the pool with a virtual-thread-per-task executor and nothing stops 5,000 simultaneous calls, because the executor is unbounded. This is a reasoned trace from the documentation, not an experiment, but `blockOnGate` shows its shape: 1,000 tasks, 1,000 concurrent bodies.

The repository makes the limit explicit, in code that names the resource:

```java
public static Limited limited(int permits, int tasks, Callable<Void> insideWork) throws Exception {
    Semaphore semaphore = new Semaphore(permits);
    AtomicInteger inside = new AtomicInteger();
    AtomicInteger max = new AtomicInteger();
    AtomicInteger completed = new AtomicInteger();
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < tasks; i++) {
            futures.add(executor.submit(() -> {
                semaphore.acquire();
                try {
                    max.accumulateAndGet(inside.incrementAndGet(), Math::max);
                    insideWork.call();
                } finally {
                    inside.decrementAndGet();
                    semaphore.release();
                }
                completed.incrementAndGet();
                return null;
            }));
        }
        for (Future<?> future : futures) {
            future.get(20, TimeUnit.SECONDS);
        }
    }
    return new Limited(completed.get(), max.get());
}
```

The shape matters. `acquire` happens before the `try`, so a thread interrupted while waiting for a permit never reaches the `finally` and never releases a permit it did not take. The count of threads inside is incremented only after a permit is held and decremented before it is returned, so the counter can never legitimately exceed the permit count; `maxInside` records the largest value any thread observed. `Semaphore` is documented as keeping "just a count of the number available" with no permit objects, and a `release` happens-before a later successful `acquire` in another thread.[^semaphore]

`semaphoreLimitsConcurrencyOfVirtualThreadsToItsPermitCount` uses 5 permits, 200 tasks and a `CyclicBarrier(5)` inside the guarded region. The barrier only trips when five tasks are inside together, so the test proves both halves of the claim at once: the semaphore admits five (otherwise the barrier would time out after 10 seconds), and `maxInside` equals five, never six. The unbounded executor stays unbounded; only the guarded section is limited.

A semaphore limits concurrency, not admission. The 195 tasks waiting for a permit are still 195 existing virtual threads, each holding a stack and any captured data. If a million requests can arrive faster than they drain, the right tool is a bounded queue or rejection in front of the executor, as in the [executors lesson](/java-lld/executors-bounded-queues-and-rejection/) and the [backpressure lesson](/java-lld/blocking-queues-semaphores-and-backpressure/). The HLD view of the same hazard is in [workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/).

## Pinning on JDK 21 and after JEP 491

JEP 444 names "two scenarios in which a virtual thread cannot be unmounted during blocking operations because it is pinned to its carrier": executing inside a `synchronized` block or method, and executing a native method or foreign function.[^jep444] Pinning "does not make an application incorrect, but it might hinder its scalability", and "the scheduler does not compensate for pinning by expanding its parallelism."[^jep444] The advice there is to move frequent, long-held, blocking `synchronized` sections to `ReentrantLock`, and to leave infrequent ones and ones that guard only in-memory work alone.

JEP 491, delivered in JDK 24, explains the cause and the remedy. The JVM records which platform thread holds a monitor, not which virtual thread, so if a virtual thread unmounted inside `synchronized`, another virtual thread could mount on the same carrier and be treated as the owner, and "mutual exclusion would be lost."[^jep491] The JEP changes the JVM so virtual threads can acquire, hold and release monitors independently of their carriers, and `Object.wait()` unmounts too. It also lists cases that still pin: native frames that call back into blocking Java code, blocking during class loading, and blocking in or waiting for a class initializer.[^jep491]

`PinningProbe` turns this into a bounded experiment that runs in a child JVM:

```java
Thread a = Thread.ofVirtual().name("probe-a").start(() -> {
    synchronized (monitor) {
        aInsideMonitor.countDown();
        try {
            aSawRelease[0] = release.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
});
```

The test starts the probe with `-Djdk.virtualThreadScheduler.parallelism=1` and `-Djdk.virtualThreadScheduler.maxPoolSize=1`, so the scheduler has one carrier and may not add another. Virtual thread A enters the monitor and waits up to two seconds for a latch. Virtual thread B, which needs a carrier, only counts that latch down. The failure trace on JDK 21 is:

1. A mounts on the only carrier, takes the monitor, and calls `release.await`.
2. `await` parks A, but A is pinned, so the carrier is parked with it.
3. B is runnable and has no carrier; the scheduler may not add one.
4. After two seconds A's wait times out with `aSawRelease[0]` false; only then can B run.
5. The probe prints `PROBE starved`.

Without the pin, step 2 frees the carrier, B runs at once, and the probe prints `PROBE progressed`. The bounds are real: A's wait is two seconds and the joins are ten, so a broken JVM cannot hang the test.

What I ran: the Maven test passed on OpenJDK 21.0.13 (`PROBE starved java=21` when I ran the class directly). On this machine, the Homebrew `openjdk@24` and `openjdk@25` prefixes both resolve to OpenJDK 26.0.1, and the same compiled classes printed `PROBE progressed java=26` there. I did **not** run JDK 24 itself, so the claim for 24 rests on JEP 491's "Release 24" status; the test only asserts the 21 and 24+ branches and is skipped by `assumeTrue` for 22 and 23.

| Aspect | JDK 21 (JEP 444) | JDK 24 and later (JEP 491) |
| --- | --- | --- |
| Blocking inside `synchronized` | Pins the carrier | Unmounts, with remaining native and class-initialization cases |
| Diagnostics | `jdk.tracePinnedThreads`, JFR `jdk.VirtualThreadPinned` | The system property is removed; the JFR event remains for other cases |
| Advice for long blocking sections | Prefer `ReentrantLock` | Choose by fit; no need to revert earlier migrations |

## ThreadLocal and preview structured concurrency

Virtual threads support `ThreadLocal`, but JEP 444 warns that because they "can be very numerous, use thread locals only after careful consideration," and in particular not to cache costly resources per thread: a thread-local connection that was amortized over a pool becomes one connection per virtual thread.[^jep444] The system property `jdk.traceVirtualThreadLocals` prints a stack trace when a virtual thread sets a thread-local value. The repository does not test any of this and makes no measurement; treat it as documented guidance.

Structured concurrency, which tracks the tasks one operation starts as a unit, is a preview API in JDK 21 (JEP 453) and must be enabled with `--enable-preview`.[^jep453] This course uses no preview features, so `StructuredTaskScope` is named here and not taught. A plain `try` with `newVirtualThreadPerTaskExecutor()` closes the executor, which `ExecutorService.close` documents as waiting for submitted tasks to terminate.[^executorservice]

## Edge cases

- `Thread.currentThread()` inside a virtual thread is the virtual thread, never the carrier, and thread locals of the carrier are invisible to it.[^jep444]
- A permit is returned in `finally`; a task that fails while holding it must not leak it.
- `semaphore.acquire()` is interruptible and the permit queue is not bounded; unbounded waiters are memory.
- Setting `maxPoolSize` to 1 is a probe, not a production setting.
- Native and foreign-function frames can still pin on any JDK.
- An executor that is never closed keeps accepting tasks; use try-with-resources or an explicit shutdown.

## Trade-offs

| Choice | Benefit | Cost |
| --- | --- | --- |
| Virtual thread per task | Blocking code stays simple; huge concurrency of waiting tasks | No built-in limit; per-thread caches multiply |
| Small platform pool | Hard cap on concurrency, familiar tuning | Blocked workers hold OS threads; head-of-line waiting |
| Virtual threads plus a semaphore | Limit is stated where the resource is | Waiters still exist; no admission control |
| `ReentrantLock` instead of `synchronized` on 21 | No pinning during blocking | More code, `try/finally` discipline |
| Bounded platform pool for CPU work | Cores are the cap | Two thread kinds to understand |

## Exercise

Write a test that runs the same simulated I/O task (a latch-gated wait) on a four-thread platform pool and on `newVirtualThreadPerTaskExecutor()` with a semaphore of four. Acceptance criteria: with the pool, at most four tasks are inside at once; with the virtual executor and semaphore, exactly four are inside at once and the remaining tasks are waiting for permits; both finish all tasks; no `Thread.sleep` and no timing assertion; and a short note states what `jdk.tracePinnedThreads` and the JFR event would add on JDK 21 versus what changes on JDK 24 and later.

<details class="knowledge-check">
<summary>Why is a virtual-thread executor with a semaphore of four not the same thing as a fixed pool of four?</summary>

The pool of four limits the number of threads, so only four tasks exist as running or blocked threads and the rest are queued objects. The semaphore limits only the guarded section: all tasks can have a thread, but only four may be inside the section at once. The second design keeps the blocking code simple and lets tasks do unguarded blocking work, such as waiting on a different resource, concurrently, but the waiting tasks still occupy memory. If the work is CPU-bound the semaphore of four gains nothing over a pool of four, because the carriers are the real limit. If the guarded section contains a long block inside `synchronized` on JDK 21, the carrier is pinned, and the semaphore does not help; change the lock or the JDK.

</details>

**Takeaway:** virtual threads make blocking cheap, so state the concurrency limit yourself with a semaphore at the resource, never pool the threads, keep CPU-bound work off them, and on JDK 21 treat long blocking inside `synchronized` as a pinning hazard that JEP 491 removes in later releases.

Evidence: [VirtualThreadLimits.java](/examples/java-lld/src/main/java/lld/m09/virtualthreadsandtheirlimits/VirtualThreadLimits.java) and [PinningProbe.java](/examples/java-lld/src/main/java/lld/m09/virtualthreadsandtheirlimits/PinningProbe.java). Run `mvn -Dtest='lld.m09.virtualthreadsandtheirlimits.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 4 tests, 0 failures. Manual probe runs: JDK 21.0.13 printed `PROBE starved`, JDK 26.0.1 printed `PROBE progressed`; JDK 24 was not available. Limitations: no performance claim and no measurement of `ThreadLocal` cost; the CPU-starvation consequence is reasoned from the documentation, not reproduced. Related: [interruption](/java-lld/interruption-cancellation-and-timeouts/), [futures](/java-lld/futures-and-completablefuture-composition/), [synchronized monitors](/java-lld/synchronized-monitors-and-visibility/), [semaphores in operating systems](/os/semaphores-and-resource-limits/) and [backpressure in networks](/networking/backpressure-and-bounded-concurrency/).

## References

[^thread]: JDK 21 API, [`Thread`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.html), section "Virtual threads": user-mode scheduling, empty default name, daemon status, carrier threads, and the note that they are not for long-running CPU-intensive work.
[^executors]: JDK 21 API, [`Executors.newVirtualThreadPerTaskExecutor`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Executors.html): one new virtual thread per task and an unbounded number of threads.
[^executorservice]: JDK 21 API, [`ExecutorService.close`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ExecutorService.html): orderly shutdown that waits for submitted tasks to complete.
[^semaphore]: JDK 21 API, [`Semaphore`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Semaphore.html): the permit count and the memory-consistency effect of `release` before a later `acquire`.
[^jep444]: [JEP 444: Virtual Threads](https://openjdk.org/jeps/444) (final in JDK 21): scheduler and carriers, "Do not pool virtual threads", the two pinning scenarios, no compensation for pinning, thread-local guidance, and the CPU-bound and time-sharing statements.
[^jep491]: [JEP 491: Synchronize Virtual Threads without Pinning](https://openjdk.org/jeps/491) (delivered in JDK 24): why monitors pinned, the new behavior, the cases that still pin, and the removal of `jdk.tracePinnedThreads`.
[^jep453]: [JEP 453: Structured Concurrency (Preview)](https://openjdk.org/jeps/453) (preview in JDK 21): the section stating the API is disabled by default and needs `--enable-preview`.
