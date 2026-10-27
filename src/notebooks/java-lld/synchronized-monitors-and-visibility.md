---
title: "Synchronized, monitors and visibility"
subtitle: "A monitor does two jobs: it keeps two threads out of the same code, and its unlock-then-lock handover makes one thread's writes visible to the next. Both only work between users of the same monitor."
description: "Use synchronized for mutual exclusion and visibility, show with a forced interleaving that a reader on a different lock sees a half-done transfer, and build a wait/notify mailbox that tests its predicate in a loop and honors interruption."
readingTime: "14 min"
---

`synchronized` is the oldest concurrency tool in Java and still the one to reach for first. It is also commonly misunderstood as "a keyword that makes a method thread-safe". What it actually gives you is narrower and more useful: **mutual exclusion** on one monitor, and a **happens-before edge** from each release of that monitor to the next acquisition. Those two guarantees together make a multi-field update atomic *and* visible, provided every reader and writer of the data uses the same monitor. This lesson shows what breaks when they do not, then uses `wait` and `notifyAll` to build a blocking hand-off.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/synchronized-monitors-and-visibility.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/synchronized-monitors-and-visibility.svg" width="960" height="540" loading="lazy" alt="Left: a writer thread moving 10 from left to right under one monitor while a reader asks for a snapshot. With separate write and read locks the reader sees left 40, right 50, sum 90. With the same lock the reader waits for the unlock and sees left 40, right 60, sum 100. Right: a wait set drawn as a box beside the monitor, with arrows for wait releasing the monitor, notifyAll moving threads out, and re-locking before the loop re-tests the predicate." /></a>
  <figcaption>Figure 1. Two locks do not exclude each other, so the reader sees the transfer half done. One lock makes the update a single step and orders the reader after it. On the right, a waiting thread leaves the wait set, re-acquires the monitor, and re-tests its predicate.</figcaption>
</figure>

## What a monitor guarantees

Every Java object has a monitor, which a thread can lock and unlock. "Only one thread at a time may hold a lock on a monitor"; any other thread trying to lock it blocks until it can. A thread may lock the same monitor several times, and each unlock reverses one lock, so a synchronized method can call another synchronized method on the same object without deadlocking itself.[^jls-monitor] A `synchronized` method locks `this` for its whole body; a `synchronized (lock) { ... }` block locks the object you name.

The second guarantee lives in the memory model. The specification says "an unlock action on monitor m synchronizes-with all subsequent lock actions on m", and synchronizes-with edges are happens-before edges.[^jls-sync][^jls-hb] So when thread W unlocks `m` and thread R later locks `m`, everything W did before the unlock, to *any* variable, is visible to R after the lock, even if those variables are plain fields. This is what turns a lock from a traffic light into a way of publishing data. It is also the reason that guarded state may need no `volatile`: the lock already provides the ordering.

The phrase "on the same monitor" carries all the weight. An unlock on one monitor and a lock on a different monitor are not related at all.

## A concrete failure: reader on the wrong lock

`Ledger` holds two balances and keeps their sum constant. Its invariant is `left + right == total`, and it is broken for a moment in the middle of a transfer:

```java
public synchronized void move(int amount) {
    left -= amount;
    insideCriticalSection.run();
    right += amount;
}

public synchronized Snapshot snapshot() {
    return new Snapshot(left, right);
}
```

`WrongLockLedger` is the broken counterpart. The writer synchronizes on one private object and the reader on another:

```java
public void move(int amount) {
    synchronized (writeLock) { left -= amount; insideCriticalSection.run(); right += amount; }
}
public Snapshot snapshot() {
    synchronized (readLock) { return new Snapshot(left, right); }
}
```

Both methods *look* synchronized, and each excludes only its own kind. The trace, with the hook forcing a pause at the dangerous point, is:

1. The writer enters `move(10)`, holding `writeLock`, subtracts 10 from `left` (now 40) and reaches the hook.
2. The hook counts down a `midUpdate` latch and waits on a `resume` latch.
3. The reader, released by `midUpdate`, takes `readLock`, which nobody holds, and reads `(40, 50)`.
4. The sum is 90: a state that never exists in any serial order of whole transfers.

Because `readLock` and `writeLock` are different monitors, the reader gets no mutual exclusion and no happens-before edge from the writer. The test makes this deterministic with two latches and no sleeping, and asserts `new Snapshot(40, 50)` under `@RepeatedTest(50)`. After releasing the writer, a fresh snapshot sums to 100 again, which shows the transfer itself was fine and the *read* was the defect. The fix is the single-monitor `Ledger`: the reader's `synchronized` blocks on the same object the writer is inside, so it cannot get in until the writer unlocks, and then it sees both halves. The matching test starts the reader mid-update and asserts `(40, 60)`.

Notice what the hook is doing. Running a callback while holding a lock is normally dangerous, because the callback can block or call back into code that wants the lock; the [deadlock lesson](/java-lld/deadlock-livelock-starvation-and-contention/) shows how that goes wrong and how to avoid it. Here it exists only so a test can pause the writer deliberately, and production code would pass a no-op.

## Waiting inside a monitor

Sometimes a thread must wait for a condition that another thread will make true, not merely avoid overlapping with it. `wait`, `notify` and `notifyAll` are the monitor's built-in mechanism. Each object also has a **wait set**, a set of threads that called `wait` on it.[^jls-waitset] A thread must hold the monitor to call `wait`; the call releases the monitor and parks the thread in the wait set. Calling `wait` without owning the monitor throws `IllegalMonitorStateException`.[^jls-wait]

`SingleSlotMailbox` is a one-element hand-off built on that mechanism:

```java
public synchronized void put(T value) throws InterruptedException {
    Objects.requireNonNull(value, "value");
    while (slot != null) {
        wait();
    }
    slot = value;
    notifyAll();
}

public synchronized T take() throws InterruptedException {
    while (slot == null) {
        wait();
    }
    T value = slot;
    slot = null;
    notifyAll();
    return value;
}
```

The **predicate** is the logical condition each side waits for: `slot == null` to put, `slot != null` to take. Three rules, all visible in the code, keep the protocol correct:

- **Test the predicate in a `while` loop, never an `if`.** The specification permits "spurious wake-ups", resumption without any notification, and notes that this "necessitates the Java coding practice of using wait only within loops that terminate only when some logical condition that the thread is waiting for holds".[^jls-wait] There is a second reason that does not depend on implementations: `notify` removes a thread from the wait set, but its lock attempt "cannot succeed until some time after" the notifier fully unlocks, and another thread can take the monitor and change the state first.[^jls-notify]
- **Change the state, then notify, inside the monitor.** The predicate and the notification are protected by the same lock, so a waiter cannot test the predicate, miss the notification, and then wait forever.
- **Use `notifyAll` unless you can prove one waiter is enough.** `notify` selects one thread with "no guarantee about which thread in the wait set is selected".[^jls-notify] A mailbox has producers and consumers waiting on the same monitor for different predicates, so waking an arbitrary one can wake the wrong kind and lose the signal.

The visibility claim from earlier carries over: whatever the producer wrote before calling `put` is visible to the consumer after `take` returns, since the producer's unlock happens-before the consumer's lock. The test `mailboxHandsOverPlainDataWrittenBeforePut` writes three plain array elements before `put` and reads the last one after `take`.

## Interruption

A thread blocked in `wait` can be interrupted. The specification says `interrupt` sets the interruption status and, if the thread is in a wait set, removes it so that it resumes: it re-locks the monitor and then throws `InterruptedException`, clearing the status as it does.[^jls-interrupt] The mailbox therefore declares `throws InterruptedException` on both methods and lets it propagate. It does not catch and ignore it; swallowing the exception would discard the only signal that someone asked the thread to stop. `blockedTakeEndsWithInterruptedExceptionWhenInterrupted` starts a consumer, interrupts it, joins with a five-second bound, and asserts it finished with the exception. The full cancellation policy is the topic of the [interruption lesson](/java-lld/interruption-cancellation-and-timeouts/).

## Edge cases and pitfalls

- **Locking `this` publishes your lock.** Any code with a reference to the object can synchronize on it, and then your invariants depend on strangers. A private final lock object keeps the protocol inside the class.
- **Guard reads as well as writes.** `snapshot()` is synchronized for the same reason `move` is. An unguarded read has no edge from the writer and can see a stale or half-done state.
- **A snapshot beats two getters.** Returning both balances in one immutable record, taken under one lock hold, avoids the check-then-act split from the [previous lesson](/java-lld/race-conditions-check-then-act-and-read-modify-write/).
- **`Thread.sleep` is not a wait on a condition.** It has no synchronization semantics, as the [first lesson](/java-lld/threads-lifecycle-and-the-execution-model/) quoted from the specification.
- **Waiting needs the right lock.** `wait` on a different object than the one you hold is the same wrong-lock bug in a new costume.

## Trade-offs

| Tool | Gives you | Costs you |
| --- | --- | --- |
| `synchronized` method or block | Mutual exclusion, happens-before, built-in wait set, automatic release even on exceptions | One condition per monitor, no timed or interruptible lock attempt, no way to inspect or try the lock |
| `ReentrantLock` and `Condition` | `tryLock`, timed and interruptible acquisition, several conditions per lock; see [locks and conditions](/java-lld/locks-conditions-and-lock-ordering/) | Must unlock in `finally`, more code, no keyword scope |
| `volatile` | Visibility and ordering of one variable | No mutual exclusion; compound updates still race; see [volatile and safe publication](/java-lld/volatile-final-fields-and-safe-publication/) |
| Queue from `java.util.concurrent` | Hand-off already built and tested | A dependency on that class's contract; see [blocking queues](/java-lld/blocking-queues-semaphores-and-backpressure/) |

For operating-system background, the [mutex lesson](/os/mutexes-spinlocks-and-futexes/) and the [condition variable lesson](/os/condition-variables-and-bounded-queues/) cover the same ideas one layer down. A Java monitor combines a mutex with a single implicit condition variable.

## Exercise

Add `T poll(long timeoutNanos)` to `SingleSlotMailbox`: it returns the value if one arrives within the timeout and `null` otherwise. Acceptance criteria: use `wait` with a timeout inside a loop that recomputes the remaining time from `System.nanoTime()`; do not use `Thread.sleep`; an interrupt propagates as `InterruptedException`; a zero or negative timeout never blocks; write a test with a latch-driven producer that proves a value delivered before the deadline is returned, and a test that a never-filled mailbox returns `null` after a short bounded timeout.

<details class="knowledge-check">
<summary>Why recompute the remaining time on each loop iteration, and what happens if you pass the original timeout to every <code>wait</code>?</summary>

A wake-up, whether a `notifyAll` for a different predicate or a spurious one, ends the wait early, and the loop re-tests `slot`. If it re-waits with the original timeout, the total time grows with every wake-up, so a busy mailbox could keep a caller waiting far longer than requested. Compute `deadline = System.nanoTime() + timeoutNanos` once, and in the loop wait for `deadline - System.nanoTime()` (converted to milliseconds and nanoseconds, since `wait` takes those units), exiting when that is not positive. Compare by subtracting `nanoTime()` readings and never by comparing absolute values, because the origin is arbitrary and the values "become meaningful only when the difference between two such values, obtained within the same instance of a Java virtual machine, is computed."[^nano] For the tests, use a `CountDownLatch` so the producer calls `put` after the consumer has started `poll`, and assert both the returned value and that a second `poll` with a tiny timeout returns `null`; a timing assertion should only check an upper bound that is generous, since a loaded machine can overshoot.

</details>

**Takeaway:** `synchronized` is only as good as the monitor you pick. Guard every read and write of an invariant with the same private monitor, hold it across the whole compound step, wait only in a loop over a predicate, notify inside the lock, and never swallow the interrupt that ends a wait.

Evidence: [Ledger.java](/examples/java-lld/src/main/java/lld/m08/synchronizedmonitorsandvisibility/Ledger.java), [SingleSlotMailbox.java](/examples/java-lld/src/main/java/lld/m08/synchronizedmonitorsandvisibility/SingleSlotMailbox.java), and the broken [WrongLockLedger.java](/examples/java-lld/src/main/java/lld/m08/synchronizedmonitorsandvisibility/demo/WrongLockLedger.java). Run `mvn -Dtest='lld.m08.synchronizedmonitorsandvisibility.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 200 tests, 0 failures; all four test methods are `@RepeatedTest(50)`.

## References

[^jls-monitor]: Java Language Specification, Java SE 21, [§17.1 Synchronization](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.1): every object has a monitor; only one thread at a time may hold it; a thread may lock a monitor multiple times and each unlock reverses one lock.
[^jls-sync]: Java Language Specification, Java SE 21, [§17.4.4 Synchronization Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.4): "An unlock action on monitor m synchronizes-with all subsequent lock actions on m."
[^jls-hb]: Java Language Specification, Java SE 21, [§17.4.5 Happens-before Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5): if x synchronizes-with y then hb(x, y); happens-before is transitive.
[^jls-waitset]: Java Language Specification, Java SE 21, [§17.2 Wait Sets and Notification](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.2): every object has a wait set, manipulated solely through `wait`, `notify` and `notifyAll`.
[^jls-wait]: Java Language Specification, Java SE 21, [§17.2.1 Wait](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.2.1): `IllegalMonitorStateException` when the monitor is not held; permission for spurious wake-ups and the resulting need to wait in a loop.
[^jls-notify]: Java Language Specification, Java SE 21, [§17.2.2 Notification](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.2.2): `notify` selects some thread with no guarantee which; the resumed thread's lock action cannot succeed until the notifier fully unlocks.
[^jls-interrupt]: Java Language Specification, Java SE 21, [§17.2.3 Interruptions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.2.3) and [§17.2.1](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.2.1): `interrupt` sets the status and removes the thread from a wait set; the thread re-locks the monitor and throws `InterruptedException`, with the status set back to false.
[^nano]: JDK 21 API, [`System.nanoTime()`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime()): measures elapsed time only; the origin is fixed but arbitrary; values are meaningful only as differences within one JVM; compare with `System.nanoTime() - startTime >= timeoutNanos` to avoid overflow.
