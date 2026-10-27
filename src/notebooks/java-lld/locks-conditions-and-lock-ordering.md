---
title: "Locks, conditions and lock ordering"
subtitle: "ReentrantLock adds interruptible, timed and try-only acquisition plus separate wait queues, but it keeps the monitor's visibility rules and brings its own discipline: unlock in finally, wait in a loop, and acquire locks in one global order."
description: "Build a bounded buffer with ReentrantLock and two Conditions, interrupt a blocked take without damaging the buffer, order lock acquisition to rule out transfer deadlocks, and see exactly what fairness and the read-write lock do and do not promise."
readingTime: "15 min"
---

`synchronized` covers most needs, and the [previous lessons](/java-lld/synchronized-monitors-and-visibility/) showed what it guarantees. Three situations push you past it: you must give up waiting for a lock after a timeout or because the thread was interrupted, you need to *try* a lock without blocking, or one lock guards state with more than one wait condition. `java.util.concurrent.locks` covers these. The price is that the compiler no longer releases the lock for you, so the discipline becomes your job. This lesson builds a bounded buffer with `ReentrantLock` and two `Condition`s, then moves to the other half of the topic: when a thread takes two locks, the order of acquisition decides whether the program can deadlock.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/locks-conditions-and-lock-ordering.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/locks-conditions-and-lock-ordering.svg" width="960" height="540" loading="lazy" alt="Left: one lock guarding a bounded buffer with two condition queues, notFull holding producers and notEmpty holding consumers, with signal arrows crossing between them. Right: two transfer threads taking account locks in opposite order forming a cycle, next to the same two threads both taking the lower id lock first, which removes the cycle." /></a>
  <figcaption>Figure 1. Left: one lock, two wait queues, signals cross. Right: opposite acquisition order can form a cycle; a single global order cannot.</figcaption>
</figure>

## What a `ReentrantLock` guarantees

The API describes it as "a reentrant mutual exclusion Lock with the same basic behavior and semantics as the implicit monitor lock accessed using synchronized methods and statements, but with extended capabilities."[^rl] The memory rules match too: "A successful lock operation has the same memory synchronization effects as a successful Lock action. A successful unlock operation has the same memory synchronization effects as a successful Unlock action."[^lock-mem] In JLS terms, an unlock still synchronizes-with a later lock on the same lock object, so writes made while holding it are visible to the next holder. Unsuccessful and reentrant operations, the API adds, need no such effects.

The extended capabilities come from the `Lock` interface: "a non-blocking attempt to acquire a lock (tryLock()), an attempt to acquire the lock that can be interrupted (lockInterruptibly(), and an attempt to acquire the lock that can timeout (tryLock(long, TimeUnit))."[^lock-api] The standard idiom puts `lock()` *before* the `try`, so a failed acquisition does not run an `unlock` it never earned: "It is recommended practice to always immediately follow a call to lock with a try block."[^rl] If the current thread does not hold the lock, `unlock()` throws `IllegalMonitorStateException`.[^rl]

## Conditions: waiting for a predicate

A `Condition` is a wait queue tied to a lock. The key property is that waiting "atomically releases the associated lock and suspends the current thread, just like Object.wait."[^cond] Before `await` returns, "the current thread must re-acquire the lock associated with this condition," and it "is guaranteed to hold this lock" on return.[^cond] The API also permits a "spurious wakeup" and instructs: "a Condition should always be waited upon in a loop, testing the state predicate that is being waited for."[^cond]

`BoundedBuffer` has one lock and two conditions, one per predicate:

```java
private final ReentrantLock lock = new ReentrantLock();
private final Condition notFull = lock.newCondition();
private final Condition notEmpty = lock.newCondition();

public void put(T value) throws InterruptedException {
    Objects.requireNonNull(value, "value");
    lock.lockInterruptibly();
    try {
        while (count == items.length) {
            notFull.await();
        }
        enqueue(value);
    } finally {
        lock.unlock();
    }
}
```

`enqueue` writes the slot, increments `count`, and calls `notEmpty.signal()`; `dequeue` does the mirror image and signals `notFull`. The invariant is `0 ≤ count ≤ capacity` with the live elements starting at `head`, guarded by `lock`. Because producers and consumers wait on *different* conditions, a `put` never wakes another producer by mistake; with a single wait set you would call `notifyAll` and let every thread re-test, as the previous lesson's mailbox did. `signal()` "wakes up one waiting thread", which is sufficient here because each state change makes room for exactly one waiter's predicate. That sufficiency is my analysis of this buffer, not an API guarantee, so the loop remains the safety net.

Timed variants follow the standard remaining-time pattern:

```java
long nanos = unit.toNanos(timeout);
lock.lockInterruptibly();
try {
    while (count == items.length) {
        if (nanos <= 0L) {
            return false;
        }
        nanos = notFull.awaitNanos(nanos);
    }
    enqueue(value);
    return true;
}
```

`awaitNanos` "returns an estimate of the number of nanoseconds remaining to wait", so a spurious wake or an unrelated signal continues the wait with a shrinking budget instead of restarting the timer.[^cond] Interruption is never swallowed: a thread interrupted while waiting gets `InterruptedException` and "the current thread's interrupted status is cleared,"[^cond] and every method of the buffer simply declares and propagates it. The API adds one more detail that matters for correctness: an implementation may favor an interrupt over a signal, in which case it "must ensure that the signal is redirected to another waiting thread, if there is one,"[^cond] which is why a `signal()` is not lost when its recipient is interrupted.

## Tests that cannot hang

The three buffer tests each bound their waiting, since a bug here would otherwise freeze the build:

- `producersAndConsumersMoveEveryItemExactlyOnceWithinCapacity`: three producers push 1,000 distinct integers each through a capacity-4 buffer, three consumers take 1,000 each into a map; every item is seen exactly once, the buffer ends empty, and `highWaterMark()` never exceeded 4. Each future is collected with a 20-second `get`, and the pool is shut down in `finally`.
- `timedOfferOnAFullBufferReturnsFalseAndKeepsContents`: a full buffer's timed `offer` returns `false`, and the old element is intact.
- `blockedTakeIsInterruptibleAndLeavesTheBufferUsable`, repeated 50 times in one Maven run: a latch confirms the taker thread is about to call `take`, the test interrupts it and joins it with a timeout, asserts it ended with `InterruptedException`, then proves the buffer still works with a `put` and `take`. The latch fires *before* the blocking call, so an interrupt may arrive before the thread parks; the buffer's `lockInterruptibly` and `await` both throw on an already-set interrupt, so the assertion holds in either order and the test does not depend on a sleep.

## Lock ordering

Two locks cause trouble because a thread holding one waits for another. A deadlock needs a cycle of threads, each holding a lock the next one wants; the [deadlock lesson](/java-lld/deadlock-livelock-starvation-and-contention/) reproduces one and reads it from a thread dump. The cheapest way to break the cycle is to order the locks: if every thread acquires them in the same global order, a cycle among waiters cannot form (my argument, checked by the test below only for one scenario). `OrderedBank.transfer` does this using the account id:

```java
Account first = from.id < to.id ? from : to;
Account second = first == from ? to : from;
first.lock.lock();
try {
    second.lock.lock();
    try {
        if (from.balance < amount) {
            return false;
        }
        from.balance -= amount;
        to.balance += amount;
        return true;
    } finally {
        second.lock.unlock();
    }
} finally {
    first.lock.unlock();
}
```

The failure it prevents: thread A transfers from account 1 to 2 and takes lock 1, thread B transfers from 2 to 1 and takes lock 2; each then waits for the other's lock forever. With the rule, both take lock 1 first, so one proceeds and the other waits at the first lock while holding nothing. The invariant, the sum of balances, holds because each balance is guarded by its own account's lock and both are held during the update. The test runs four threads, two in each direction, 5,000 random transfers each from seeded generators, with a 20-second bound per future, and asserts the total stays 2,000 and no balance is negative. I will be explicit about what this does and does not show: a passing run is consistent with the ordering argument; it is not what proves deadlock freedom. The argument is that waits-for edges always point from a lower id to a higher one. Callers must not hold an account lock when they call in, or the argument no longer covers them.

## `tryLock`, fairness and the read-write lock

- **`tryLock`.** The untimed `tryLock()` "will succeed if the lock is available even if other threads are waiting", it does not honor the fairness setting. On a fair lock, the timed `tryLock` does honor it, and the API suggests `lock.tryLock() || lock.tryLock(timeout, unit)` if you want barging with a timeout.[^rl] A common use is back-off: if the second lock is not free, release the first and retry.
- **Fairness.** `new ReentrantLock(true)` favors "the longest-waiting thread", and the API warns that fair locks "may display lower overall throughput (i.e., are slower; often much slower)" while having smaller variance in acquisition time and a guarantee of no starvation, and that this "does not guarantee fairness of thread scheduling."[^rl] This lesson takes no timing measurements, so it makes no throughput claim of its own.
- **Read-write lock.** `ReentrantReadWriteLock` lets many readers share the lock while writers are exclusive. It supports downgrading, "by acquiring the write lock, then the read lock and then releasing the write lock", but "upgrading from a read lock to the write lock is not possible", and "if a reader tries to acquire the write lock it will never succeed."[^rrwl] `ReadMostlyStore` shows both: `putAndReadBack` downgrades so no other writer intervenes between the write and the read, and the test proves the upgrade is refused by calling `writeLock().tryLock()` while holding the read lock, which returns `false` instead of blocking forever. The non-fair default "may indefinitely postpone one or more reader or writer threads."[^rrwl] Whether a read-write lock beats a plain lock depends on read share and critical-section length; that needs a benchmark, not a rule.

| Mechanism | Gives you | Costs you |
| --- | --- | --- |
| `synchronized` | Automatic release; simple | No timeout, no interrupt on entry, one wait set |
| `ReentrantLock` | Timed, interruptible, try-only; several conditions | Manual `try/finally`; easy to forget unlock |
| Fair lock | Bounded waiting; lower variance | The API's documented lower throughput |
| Read-write lock | Shared reads | No upgrade; possible writer postponement; more state |
| Ordered acquisition | No circular wait among those locks | A global order must exist and be known to every caller |

## Edge cases

- Calling `await` or `signal` without holding the lock: the API leaves the response to the implementation, typically an `IllegalMonitorStateException`.[^cond]
- Do not use a `Lock` object as a `synchronized` target; the API says that has "no specified relationship" to calling its `lock()`.[^lock-api]
- Reentrancy lets a method that holds the lock call another that takes it; the hold count must reach zero before the lock is free.
- Never call unknown code, such as a listener, while holding a lock; ordering arguments cover only the locks you know.

## Exercise

Add `awaitEmpty(long timeout, TimeUnit unit)` to `BoundedBuffer` returning `true` once `count == 0`, or `false` if the timeout passes first. Acceptance criteria: use the lock, wait in a loop, use remaining time from `awaitNanos`, propagate interruption, never wait while the buffer is non-empty without a path to a signal, and write a test with a latch, not a sleep, where a consumer drains the last element while a thread waits in `awaitEmpty`.

<details class="knowledge-check">
<summary>What must change so that awaitEmpty is correct and never misses its wake-up?</summary>

Add a third condition, `empty`, and signal it from `dequeue` whenever `count` reaches 0 (use `signalAll`, since several threads may be waiting for emptiness). Then write `awaitEmpty` with the same shape as `offer`: `lockInterruptibly`, `while (count != 0) { if (nanos <= 0L) return false; nanos = empty.awaitNanos(nanos); }`, `return true`, with `unlock` in `finally`. The loop re-tests the predicate after every wake-up, spurious or not, and the remaining-time budget shrinks across wake-ups. Without the signal in `dequeue`, a waiter would sleep until its timeout even though the predicate became true. The test starts the waiter, releases it with a latch once it is about to wait, has the consumer `take` the last element, and asserts a `true` result from a bounded `Future.get`. Because the waiter holds the lock only between waits, signalling after the state change inside the lock is safe whichever thread runs first.

</details>

**Takeaway:** acquire with `lock()` before `try` and release in `finally`; give each distinct wait predicate its own `Condition` and always wait in a loop; and when two locks are needed, define one global order and acquire in it.

Evidence: [BoundedBuffer.java](/examples/java-lld/src/main/java/lld/m08/locksconditionsandlockordering/BoundedBuffer.java), [OrderedBank.java](/examples/java-lld/src/main/java/lld/m08/locksconditionsandlockordering/OrderedBank.java) and [ReadMostlyStore.java](/examples/java-lld/src/main/java/lld/m08/locksconditionsandlockordering/ReadMostlyStore.java). Run `mvn -Dtest='lld.m08.locksconditionsandlockordering.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 56 tests, 0 failures; the interrupt test is `@RepeatedTest(50)`. Limitations: the transfer test is evidence consistent with the ordering argument, not a deadlock-freedom proof; no throughput or fairness measurements were taken. Related operating-system lessons: [mutexes, spinlocks and futexes](/os/mutexes-spinlocks-and-futexes/) and [condition variables and bounded queues](/os/condition-variables-and-bounded-queues/).

## References

[^rl]: JDK 21 API, [`ReentrantLock`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/ReentrantLock.html): same basic semantics as the implicit monitor lock; fairness parameter and its throughput warning; untimed `tryLock()` ignores fairness; timed `tryLock` honors it and the combined idiom; lock before try; `unlock` throws `IllegalMonitorStateException` when not held.
[^lock-api]: JDK 21 API, [`Lock`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/Lock.html): non-blocking, interruptible and timed acquisition; a `Lock` used as a `synchronized` target has no specified relationship to its `lock()` methods.
[^lock-mem]: JDK 21 API, [`Lock`, Memory Synchronization](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/Lock.html): lock and unlock have the same memory synchronization effects as the JLS Lock and Unlock actions; unsuccessful and reentrant operations need none.
[^cond]: JDK 21 API, [`Condition`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/Condition.html): atomic release and suspend; re-acquire before return; spurious wakeups and the loop rule; `awaitNanos` returns the remaining estimate; interrupt behavior and signal redirection; the caller is assumed to hold the lock.
[^rrwl]: JDK 21 API, [`ReentrantReadWriteLock`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/ReentrantReadWriteLock.html): downgrading is allowed, upgrading is not possible; a reader that tries to take the write lock never succeeds; non-fair mode may indefinitely postpone readers or writers.
