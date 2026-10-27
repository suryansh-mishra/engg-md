---
title: "Deadlock, livelock, starvation and contention"
subtitle: "A deadlock is a cycle of waiting you can reproduce, read from the JVM's own report and remove by ordering. Livelock, starvation and contention are different failures with different cures, and none of them is a correctness proof when a test passes."
description: "Reproduce a real two-lock deadlock deterministically, read it from the JVM's deadlock report, fix it with rank-ordered locking, and compare tryLock back-off, calling foreign code under a lock, and lock striping, with livelock, starvation and contention kept distinct."
readingTime: "17 min"
---

A deadlock is the one concurrency bug that announces itself by *stopping*. That makes it sound easy, and it is not: it appears only under a particular interleaving, it takes a production system's worth of load to hit by chance, and a plain `lock()` call that is part of it can never be cancelled. So this lesson does three things that make deadlocks tractable. It reproduces one on demand, with a barrier that forces the bad interleaving every time. It reads the cycle from the JVM's own report. And it fixes it with a rule you can check by reading the code. Along the way it separates four words that are often blurred together: deadlock, livelock, starvation and contention.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/deadlock-livelock-starvation-and-contention.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/deadlock-livelock-starvation-and-contention.svg" width="960" height="540" loading="lazy" alt="Left: a wait-for cycle between thread one holding lock A waiting for lock B and thread two holding lock B waiting for lock A, beside the same two threads both taking the lower-ranked lock first so no cycle can form. Middle: three escape routes: rank ordering, tryLock with bounded attempts that releases between attempts, and an open call that copies listeners under the lock and calls them after releasing it. Right: four failures compared by whether threads are blocked and whether any progress occurs: deadlock, livelock, starvation, and contention." /></a>
  <figcaption>Figure 1. Left: a wait-for cycle, and the same locks taken in rank order. Middle: three ways out of a cycle. Right: four failures, told apart.</figcaption>
</figure>

## Four words, four different problems

The Java tutorial's definitions are the cleanest. **Deadlock** is "a situation where two or more threads are blocked forever, waiting for each other." **Starvation** is "a situation where a thread is unable to gain regular access to shared resources and is unable to make progress", typically because "greedy" threads hold a resource for long periods. **Livelock** looks like deadlock without the blocking: the threads "are not blocked — they are simply too busy responding to each other to resume work."[^tutorial] **Contention** is none of those: every thread makes progress, but they queue for the same lock, so throughput falls. It is a performance problem, and this lesson makes no timing claim about it.

Deadlock needs four things at once: exclusive resources, a thread that holds one while waiting for another (hold-and-wait), no way to take a resource away from its holder (no preemption), and a cycle of waiters (circular wait). Each cure removes one. Ordering removes the cycle. A timed `tryLock` that releases the first lock between attempts removes hold-and-wait. I name the four conditions from the standard operating-systems formulation rather than from a source I read for this lesson; the [OS lesson on deadlocks](/os/deadlocks-livelocks-and-starvation/) treats them in depth.

## Reproducing a deadlock, deterministically

`CyclicLocking` has two methods that take the same two locks in opposite orders, with a hook between the first and second acquisition:

```java
private void takeBoth(ReentrantLock first, ReentrantLock second) throws InterruptedException {
    first.lock();
    try {
        holdingFirst.run();
        second.lockInterruptibly();
        second.unlock();
    } finally {
        first.unlock();
    }
}
```

The test installs a two-party `CyclicBarrier` as the hook, with a 5-second bound. Thread `cycle-1` runs `aThenB`, `cycle-2` runs `bThenA`. The barrier does not release until *both* threads hold their first lock, so the interleaving that normally needs luck happens on every run:

1. `cycle-1` holds A and reaches the barrier; `cycle-2` holds B and reaches the barrier.
2. The barrier opens. `cycle-1` asks for B, `cycle-2` asks for A. Each owns what the other wants.
3. Neither can proceed. No exception, no log line.

The second acquisition uses `lockInterruptibly()` on purpose. With a plain `lock()` the two threads could never be stopped, and a test would leak two stuck threads and hang the build. Interruptibility is what lets the test clean up, which is the same lesson as in [interruption and cancellation](/java-lld/interruption-cancellation-and-timeouts/).

## Reading the cycle from the JVM

A deadlocked program shows no stack trace on its own, but the JVM can report the cycle. `ThreadMXBean.findDeadlockedThreads()` "finds cycles of platform threads that are in deadlock waiting to acquire object monitors or ownable synchronizers", defined as each thread owning "one lock while trying to acquire another lock already held by another platform thread in the cycle."[^mx] Two caveats come with it. It is "designed for troubleshooting use, but not for synchronization control" and "might be an expensive operation", so it is a diagnostic, not a recovery mechanism. And "cycles that include virtual threads are not found by this method", which matters in the [virtual threads lesson](/java-lld/virtual-threads-and-their-limits/).[^mx]

The test polls it with a bounded deadline (10 seconds), because the JVM offers no event for "a deadlock now exists"; that poll is a diagnostic, not coordination. It then asserts that both thread IDs are in the result. To see what you would read in practice, the manual demo `DeadlockReport` prints the same fields. Output from one run on OpenJDK 21.0.13.0.2, abridged (lock identity hashes replaced by `<id>`):

```text
cycle-1 state=WAITING
  waiting for java.util.concurrent.locks.ReentrantLock$NonfairSync@<id>
  which is held by cycle-2
  owns java.util.concurrent.locks.ReentrantLock$NonfairSync@<id>
    at ...AbstractQueuedSynchronizer.acquireInterruptibly(...:1044)
    at ...ReentrantLock.lockInterruptibly(ReentrantLock.java:372)
    at app//lld...demo.CyclicLocking.takeBoth(CyclicLocking.java:37)
    at app//lld...demo.CyclicLocking.aThenB(CyclicLocking.java:26)
cycle-2 state=WAITING
  waiting for ReentrantLock$NonfairSync@<id>
  which is held by cycle-1
  ...
```

Reading it is a loop: pick a thread, note the lock it waits for, follow "held by" to the next thread, and repeat until you return to the start. `cycle-1` waits on a lock held by `cycle-2`, which waits on a lock held by `cycle-1`. The stack names the exact line of the *second* acquisition (`takeBoth`, line 37), and the owner line tells you the first lock is held. Both threads are `WAITING`, not `BLOCKED`, because `ReentrantLock` parks them rather than blocking on a monitor. The test then interrupts only `cycle-1` and joins both with a bound. Its interrupted acquisition throws, and its `finally` releases the first lock, allowing `cycle-2` to finish normally. The assertions require both threads to have terminated, exactly one `InterruptedException`, and no held locks. Interrupting both threads instead would not guarantee two exceptions: the first interruption can release a lock before the second thread is interrupted. A separate `finally` still interrupts and joins both workers to clean up if any assertion fails.

## The fix: one global order

`LockOrdering.withBothOrdered` takes the lock with the smaller rank first, whichever order the caller supplied:

```java
Lock first = rankA < rankB ? lockA : lockB;
Lock second = rankA < rankB ? lockB : lockA;
first.lock();
try {
    second.lock();
    try { action.run(); } finally { second.unlock(); }
} finally {
    first.unlock();
}
```

Why this cannot deadlock is an argument, not an observation: if every thread acquires locks in increasing rank, a waiting thread always waits for a higher-ranked lock than any it holds, so a cycle would require a rank to be greater than itself. The method throws `IllegalArgumentException` for equal ranks, since a tie cannot be ordered; real ranks must be unique and stable, such as account IDs. The test `rankOrderedLockingNeverCyclesUnderOppositeRequests` runs 20,000 forward and 20,000 backward acquisitions and expects a shared counter of 40,000 with both futures finishing within 20 seconds. Be careful what that proves: it is evidence the code finishes and excludes each other correctly in one run, while the rank argument is what makes the claim general. The [lock ordering lesson](/java-lld/locks-conditions-and-lock-ordering/) applies the same idea to bank transfers.

## `tryLock` back-off

If you cannot impose an order, a timed `tryLock` turns "wait forever" into "give up". `Lock.tryLock(long, TimeUnit)` "acquires the lock if it is free within the given waiting time and the current thread has not been interrupted."[^lock] `tryBoth` makes a bounded number of attempts, and on a failed second acquisition it releases the first lock before trying again. The test holds lock B in another thread behind a latch, calls `tryBoth(a, b, 3, 1, ...)`, and expects `false`, the action *not* run, and lock A *not* held afterwards. After the holder releases, the same call returns `true`. That 1 ms timeout is a bound, not a coordination mechanism: the result is the same under any scheduling because B stays held until the test releases it.

Back-off has its own failure. Two threads that retry in lockstep with identical timeouts can keep colliding, which is livelock; here the attempt count is bounded, so the worst outcome is a refusal and the caller decides. I did not implement randomized delays or reproduce a livelock, so that cost remains described, not demonstrated. The documentation adds a fairness caveat: the untimed `tryLock()` "does not honor the fairness setting" and succeeds if the lock is free even if others are waiting, which is one route to starvation.[^rl]

## Foreign code under a lock

A subtler cycle is invisible in your own code: you hold a lock and call something you do not control (a listener, a callback, an overridable method). If it blocks on another thread that needs your lock, you have a deadlock with no second lock in sight. The rule is the open call: copy what you need under the lock, release, then call out. `OpenCallEvents.publish` does exactly that:

```java
List<Consumer<E>> snapshot;
lock.lock();
try {
    snapshot = List.copyOf(listeners);
} finally {
    lock.unlock();
}
for (Consumer<E> listener : snapshot) {
    listener.accept(event);
}
```

The test registers a listener that records `lockHeldByCurrentThread()` and finds it `false`; the broken `CallbackUnderLockEvents` records `true`. I assert only that precondition, *the lock is held during the callback*, because I did not reproduce the cross-thread cycle it enables. A second test shows a listener subscribing during a publish: the open-call version does not call the new listener for that publish (1 call), and calls both on the next (3 calls in total). The price is a snapshot copy per publish and the semantic that a listener added mid-publish misses that event.

## Striping, and what it does not fix

Contention on one hot lock can be reduced by partitioning: `Striped` keeps four locks, hashes each key to a stripe, and takes multi-stripe operations in stripe-index order, the same ordering rule at a smaller scale. `moveOne` locks the lower index first, and `total()` locks *every* stripe in index order, so its sum is a consistent snapshot. The test runs four threads of 5,000 increments and moves, then asserts the total is exactly 20,000. I take no timing measurement, so "less contention" remains the design intent, not a measured result. Striping buys nothing for an operation that spans all stripes, and it reintroduces ordering as a rule every method must follow.

| Failure | Threads blocked? | Progress? | Typical cause | Cure in this lesson |
| --- | --- | --- | --- | --- |
| Deadlock | Yes, forever | None for the cycle | Cyclic lock order | Global rank order; interruptible acquires; diagnose with the JVM report |
| Livelock | No | None, but busy | Symmetric retry or back-off | Bounded attempts; randomization (not demonstrated) |
| Starvation | Some | Others run | Greedy holder; barging | Shorter critical sections; fair lock at a cost |
| Contention | Briefly | Yes, slowly | One hot lock | Shorter sections; striping; measure first |

## Exercise

A `Directory` class has `synchronized` methods `rename(a, b)` that lock two `Entry` objects, and `Entry.notifyWatchers()` calls watcher callbacks while holding the entry lock. Acceptance criteria: name two distinct deadlock risks; give the fix for each; and describe a deterministic test for one of them that cannot hang the build.

<details class="knowledge-check">
<summary>What are the two risks, their fixes, and a hang-proof test?</summary>

Risk one is two-entry locking in caller order: `rename(x, y)` and `rename(y, x)` can each hold one entry and wait for the other. Fix by locking the entries in a stable rank (for example by an immutable ID), as `withBothOrdered` does. Risk two is calling watcher callbacks while holding an entry lock: a watcher that waits on another thread needing that entry creates a cycle with no visible second lock. Fix with an open call: copy the watchers under the lock, release, then notify. A hang-proof test for risk one uses a two-party barrier between the first and second acquisition with a 5-second bound, runs both renames on named threads, polls `findDeadlockedThreads` within a bounded deadline, asserts both thread IDs are reported, and then interrupts and joins both within a bound, so the cleanup requires interruptible acquisition (`lockInterruptibly`) in the test double. Afterwards the ordered version is run with the same barrier-free load and must finish within a bounded `Future.get`.

</details>

**Takeaway:** make lock order a rule everyone follows, never call foreign code under a lock, give waits a bound or an interrupt, and treat a green test as evidence that one run finished, not that deadlock is impossible.

Evidence: [LockOrdering.java](/examples/java-lld/src/main/java/lld/m08/deadlocklivelockstarvationandcontention/LockOrdering.java), [OpenCallEvents.java](/examples/java-lld/src/main/java/lld/m08/deadlocklivelockstarvationandcontention/OpenCallEvents.java), the broken [CyclicLocking.java](/examples/java-lld/src/main/java/lld/m08/deadlocklivelockstarvationandcontention/demo/CyclicLocking.java) and the report demo [DeadlockReport.java](/examples/java-lld/src/main/java/lld/m08/deadlocklivelockstarvationandcontention/demo/DeadlockReport.java). Run `mvn -Dtest='lld.m08.deadlocklivelockstarvationandcontention.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 104 tests, 0 failures; two forced-interleaving tests are `@RepeatedTest(50)`. Limitations: livelock and starvation are described, not reproduced; the cross-thread callback-under-lock cycle is asserted only through its precondition; contention was not measured. Related: [deadlocks, livelocks and starvation](/os/deadlocks-livelocks-and-starvation/) in the OS notes and [locks and deadlocks](/system/learn/locks-and-deadlocks/).

## References

[^tutorial]: The Java Tutorials, Concurrency: [Deadlock](https://docs.oracle.com/javase/tutorial/essential/concurrency/deadlock.html) and [Starvation and Livelock](https://docs.oracle.com/javase/tutorial/essential/concurrency/starvelive.html): definitions of deadlock, starvation and livelock quoted above.
[^mx]: JDK 21 API, [`ThreadMXBean`](https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/ThreadMXBean.html): `findDeadlockedThreads` finds cycles of platform threads waiting for object monitors or ownable synchronizers; troubleshooting use only; may be expensive; cycles that include virtual threads are not found.
[^lock]: JDK 21 API, [`Lock`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/Lock.html): `tryLock(long, TimeUnit)` acquires the lock if it is free within the waiting time and the thread is not interrupted; `tryLock()` acquires only if free at the time of invocation.
[^rl]: JDK 21 API, [`ReentrantLock`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/ReentrantLock.html): optional fairness; fair locks may have lower throughput but guarantee lack of starvation; the untimed `tryLock()` does not honor the fairness setting.
