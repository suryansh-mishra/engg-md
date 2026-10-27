---
title: "Threads, lifecycle and the execution model"
subtitle: "A thread is a path of execution that the JVM schedules independently of the code that started it. Know its six states, who sees its failures, and what a join guarantees."
description: "Start and join platform threads in Java 21, read the six Thread.State values, see where uncaught exceptions go, and use one forced interleaving to show why two threads sharing an int lose an update."
readingTime: "9 min"
---

Every Java program starts with one thread running `main`. As soon as a second thread exists, two things stop being true: statements in different threads no longer run in a single predictable order, and an exception in one place no longer stops the program. This lesson builds the vocabulary for the rest of the concurrency section: what a thread is, which states it moves through, what `join` gives you, and why shared mutable data is where the trouble starts.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/threads-lifecycle-and-the-execution-model.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/threads-lifecycle-and-the-execution-model.svg" width="960" height="540" loading="lazy" alt="Three panels. Top left: the six Thread.State values, with NEW to RUNNABLE to TERMINATED and BLOCKED, WAITING and TIMED_WAITING reachable from RUNNABLE. Top right: four numbered steps in which two threads both read zero and both write one, leaving the counter at one. Bottom: a main lane and a worker lane with a start edge into the worker and a join edge back to main." /></a>
  <figcaption>Figure 1. The six thread states, the start and join edges that order memory, and the forced interleaving that loses an increment.</figcaption>
</figure>

## A thread is a schedulable path of execution

A **platform thread** is a Java thread backed by an operating-system thread, so the OS scheduler decides when it runs; the [OS lesson on processes, threads and context switches](/os/processes-threads-and-context-switches/) covers that machinery. In Java you create one with `new Thread(task)`, where the task is a `Runnable`, and you begin it with `start()`. Platform threads are "suitable for executing all types of tasks but may be a limited resource"; the JDK 21 `Thread` documentation says so directly, and the [virtual threads lesson](/java-lld/virtual-threads-and-their-limits/) returns to that limit.[^thread-api]

Two beginner mistakes live here. Calling `run()` instead of `start()` runs the task on the *calling* thread, and nothing concurrent happens. And a `Thread` object is single-use: "a thread can be started at most once", and it cannot be restarted after it terminates, so a second `start()` throws `IllegalThreadStateException`.[^thread-api] The code in `ThreadFacts` checks exactly that:

```java
Thread thread = new Thread(() -> { });
thread.start();
joinOrFail(thread);
try {
    thread.start();
    return false;
} catch (IllegalThreadStateException expected) {
    return true;
}
```

## The six states

`Thread.getState()` returns one of six values: `NEW` (created, not started), `RUNNABLE` (started and able to run, whether or not it holds a CPU right now), `BLOCKED` (waiting to enter a monitor), `WAITING` and `TIMED_WAITING` (waiting for another thread's action, with or without a timeout), and `TERMINATED`.[^thread-state] The state is a snapshot for monitoring, not a synchronization tool: it can change the instant after you read it, so code that branches on `getState()` has already created a race. What the lesson's tests can safely assert are the two ends, because nothing else can change them: a new thread is `NEW`, and a thread that has been joined is `TERMINATED`.

| State | Entered by | Left by |
| --- | --- | --- |
| `NEW` | `new Thread(...)` | `start()` |
| `RUNNABLE` | `start()` | blocking, waiting, or finishing |
| `BLOCKED` | contending for a `synchronized` monitor | acquiring it |
| `WAITING` / `TIMED_WAITING` | `join()`, `wait()`, `park` (timed forms use a timeout) | notify, unpark, interrupt, timeout |
| `TERMINATED` | `run` completes or throws | never |

The later lessons on [synchronized](/java-lld/synchronized-monitors-and-visibility/) and [locks](/java-lld/locks-conditions-and-lock-ordering/) explain how threads enter `BLOCKED` and `WAITING`.

## Failures stay on the thread that had them

If `run` completes abruptly, the thread terminates after its uncaught-exception handler runs. The thread that called `start()` is not told: it simply keeps going.[^thread-api] A background worker can therefore die silently while the rest of the program looks healthy. `ThreadFacts.uncaughtFailureOf` installs a handler, joins, and returns what escaped:

```java
AtomicReference<Throwable> escaped = new AtomicReference<>();
Thread thread = new Thread(task, "failing-worker");
thread.setUncaughtExceptionHandler((t, e) -> escaped.set(e));
thread.start();
joinOrFail(thread);
return escaped.get();
```

The handler is the minimum: it makes the failure observable. Later lessons replace raw threads with executors and `Future`s, where a failure is captured and rethrown from `get()`, which is a more reliable way to hand a failure back.

## When the JVM exits

A platform thread is either daemon or non-daemon. "The shutdown sequence begins when all started non-daemon threads have terminated"; unstarted threads do not hold the JVM open.[^thread-api] A forgotten non-daemon worker therefore keeps a program alive after `main` returns. Making a worker daemon is not a fix for a leak: the JVM will abandon it mid-task at exit. Shut workers down on purpose, which is the subject of the [executors lesson](/java-lld/executors-bounded-queues-and-rejection/).

## What `join` guarantees

`join` waits for a thread to terminate. It also does something less obvious: it orders memory. The Java Language Specification says "the final action in a thread T1 synchronizes-with any action in another thread T2 that detects that T1 has terminated. T2 may accomplish this by calling T1.isAlive() or T1.join()."[^jls-sw] A synchronizes-with edge becomes a happens-before edge, and happens-before is transitive.[^jls-hb] So after a successful `join`, everything the thread wrote is visible to the joiner even if the fields are plain:

```java
int[] box = new int[1];
Thread thread = new Thread(() -> box[0] = 42);
thread.start();
joinOrFail(thread);
return box[0];
```

The reverse edge exists at the start: "an action that starts a thread synchronizes-with the first action in the thread it starts", so values written before `start()` are visible to the new thread.[^jls-sw] These two edges are why you can hand a thread its input before `start()` and read its result after `join()` without any other synchronization. What `Thread.sleep` and `Thread.yield` do *not* give you is ordering: the specification says neither has synchronization semantics.[^jls-sleep] A test that sleeps and then reads another thread's field has no guarantee about what it sees. The tests here never coordinate by sleeping.

`joinOrFail` uses the timed `join(long)` and then checks `isAlive()`. An untimed `join` on a thread that never finishes would hang the test run; a timeout turns that into a visible failure.

## A concrete failure: the lost increment

Two threads each add one to a shared `int`. `increment` is three steps: read, add, write. If both read before either writes, both write the same value, and one update vanishes. `UnsafeCounter` makes that interleaving *forced* instead of hoped for, by running a hook between the read and the write:

```java
public void increment() {
    int observed = value;
    betweenReadAndWrite.run();
    value = observed + 1;
}
```

The test passes a hook that waits on a two-party `CyclicBarrier`, so neither thread can write until both have read:

1. Thread 1 reads `value == 0` and reaches the barrier.
2. Thread 2 reads `value == 0` and reaches the barrier; both are released.
3. Thread 1 writes 1; thread 2 writes 1.
4. After joining both, `value()` is 1, not 2.

`ThreadFacts.twoIncrementsWithForcedInterleaving()` returns 1 on every run, and the test asserts that result under `@RepeatedTest(50)`, so 50 repetitions run inside one Maven execution. This counter also has a *data race*, since the two threads touch a plain field with no happens-before ordering between them, but the bug demonstrated is the lost update, which the [next lesson](/java-lld/race-conditions-check-then-act-and-read-modify-write/) separates carefully from a data race.[^jls-race] The [OS lesson on data races and happens-before](/os/data-races-and-happens-before/) draws the same distinction for C.

## Exercise

Write `Thread.State stateWhileBlocked()` that starts a thread which waits on a `CountDownLatch`, and returns that thread's state while it is waiting. Acceptance criteria: no `Thread.sleep`; the latch is released and the thread joined before the method returns; every wait has a limit; the returned state is `WAITING`.

<details class="knowledge-check">
<summary>Why is polling <code>getState()</code> until it reports WAITING the only reasonable approach, and why is it still weaker than it looks?</summary>

There is no signal that says "the thread is now inside `await`", so a test must poll the state with a deadline (park briefly between checks, give up after a bound, and fail if the state never appears). Once it reads `WAITING` the thread is certainly blocked on the latch, because only the test can release it. The weakness is the snapshot problem: you may only assert the state because you control every way out of it. Release the latch in a `finally` block, then `join` with a timeout, and fail if the thread is still alive. Do not use the observed state to decide anything about the thread's data.

</details>

**Takeaway:** start a thread once, join it with a limit, and treat its state and its exceptions as things you must go and observe. `start` and `join` order memory, `sleep` does not, and two threads writing one plain field can lose updates in a schedule you can force on demand.

Evidence: [ThreadFacts.java](/examples/java-lld/src/main/java/lld/m08/threadslifecycleandtheexecutionmodel/ThreadFacts.java) and the broken [UnsafeCounter.java](/examples/java-lld/src/main/java/lld/m08/threadslifecycleandtheexecutionmodel/demo/UnsafeCounter.java). Run `mvn -Dtest='lld.m08.threadslifecycleandtheexecutionmodel.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 55 tests, 0 failures, including the 50 repetitions of the forced interleaving.

## References

[^thread-api]: JDK 21 API, [`java.lang.Thread`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.html): class description on platform threads and daemon status (shutdown begins when all started non-daemon threads have terminated); `start()` ("a thread can be started at most once", `IllegalThreadStateException`); thread termination on an abrupt `run` and the uncaught-exception handler.
[^thread-state]: JDK 21 API, [`Thread.State`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.State.html): the enum constants NEW, RUNNABLE, BLOCKED, WAITING, TIMED_WAITING and TERMINATED, and the statement that these states are virtual-machine states, not operating-system thread states.
[^jls-sw]: Java Language Specification, Java SE 21, [§17.4.4 Synchronization Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.4): thread start synchronizes-with the first action of the new thread; the final action of T1 synchronizes-with any action that detects termination via `isAlive()` or `join()`.
[^jls-hb]: Java Language Specification, Java SE 21, [§17.4.5 Happens-before Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5): program order within a thread gives happens-before; synchronizes-with implies happens-before; happens-before is transitive.
[^jls-sleep]: Java Language Specification, Java SE 21, [§17.3 Sleep and Yield](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.3): neither `Thread.sleep` nor `Thread.yield` has any synchronization semantics.
[^jls-race]: Java Language Specification, Java SE 21, [§17.4.5](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5): definition of a data race as conflicting accesses not ordered by happens-before.
