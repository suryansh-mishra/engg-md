---
title: "Deadlocks, livelocks, and starvation"
subtitle: "Three ways a correct-looking concurrent program stops making progress, and the design rules that prevent each one."
description: "Recognize the four conditions for deadlock, prevent circular wait with lock ordering, use trylock carefully, distinguish deadlock from livelock and starvation, and read the signs in a stuck process."
readingTime: "9 min"
---

A data race corrupts state. A deadlock does the opposite: the state may be perfectly fine and nothing moves. These failures are less about instructions and more about **waiting structure**, so the cure is design, not a clever fix at one line.

## Deadlock

A deadlock is a set of threads each waiting for something only another thread in the set can provide. The classic form is two locks acquired in opposite order: thread 1 holds L1 and wants L2, while thread 2 holds L2 and wants L1. The book gives this and notes that it does not occur on every run; it needs the unlucky switch between the first and second acquisition.[^ostep-dead] That is why such bugs survive testing and appear under load.

Four conditions must all hold, and removing any one prevents deadlock:[^ostep-conditions]

| Condition | Meaning | Practical way to break it |
| --- | --- | --- |
| Mutual exclusion | A resource has one holder at a time | Share it, or avoid the lock with a different design |
| Hold and wait | A thread keeps what it has while it waits for more | Take everything at once, or use `trylock` (or a timed wait) and release what you hold on failure |
| No preemption | A holder cannot be forced to give the resource up | Only where the owner can be rolled back, such as a database aborting a transaction; an ordinary mutex owner cannot be forced to release |
| Circular wait | The wait-for graph contains a cycle | A global lock order |

A timeout does not take a mutex away from another thread. A timed wait lets the *waiter* give up and release the resources it already holds, which breaks hold-and-wait, not no-preemption. A system can truly preempt a resource only if it can undo the owner's work, as a database does when it aborts a victim transaction.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/deadlock-cycle-conditions.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/deadlock-cycle-conditions.svg" width="960" height="540" loading="lazy" alt="Left: thread 1 holds lock 1 and waits for lock 2, thread 2 holds lock 2 and waits for lock 1, forming a cycle. Right: the four conditions for deadlock with one way to break each. Bottom: three boxes describing deadlock as blocked threads, livelock as running threads without progress, and starvation as progress for the system but not for one thread." />
  </a>
  <figcaption>Figure 1. A wait-for cycle, the four conditions, and how deadlock differs from livelock and starvation.</figcaption>
</figure>

## Prevention that works in practice

**Lock ordering** attacks circular wait. Give every lock a rank, and always acquire in ascending rank. A cycle needs some thread to wait for a lower-ranked lock while holding a higher one, which the rule forbids. The book points out that large systems often use a **partial** order, citing the long ordering comments in the Linux memory-mapping code.[^ostep-order] The cost is that ordering is only a convention. One careless path breaks it, so write the order down next to the lock definitions and check it in review.

When a function receives two locks and cannot know their natural order, the book suggests ordering by lock address.[^ostep-address] That works if you take care with the comparison. In ISO C, relational comparison of pointers to unrelated objects is undefined, so convert to `uintptr_t` first, or give each object an explicit ID or rank. Also handle the case where both arguments are the same lock, which would self-deadlock on a normal mutex.

The [example](/examples/os/lock_order.c) transfers between accounts and always locks the lower account index first. Four threads running 5000 transfers each, in all directions, finish with the total unchanged.

**Hidden locks** are what make ordering hard. The book describes how `v1.AddAll(v2)` takes both vectors' locks internally, so a concurrent `v2.AddAll(v1)` can deadlock with nothing suspicious visible to the caller.[^ostep-hidden] Any function that locks two things on the caller's behalf needs a documented order.

Two related hazards deserve a mention. Calling unknown code, such as callbacks or virtual methods, while holding a lock invites a cycle you cannot see. And a thread that blocks on a second resource while holding a lock the waker needs is the semaphore-queue trap from the previous lesson, [Semaphores and resource limits](/os/#concurrency).

## Livelock

`trylock` breaks hold-and-wait: take the first lock, try the second, and if that fails, release everything and retry.[^ostep-trylock] Two threads using that protocol with opposite orders can never block each other permanently, but they can repeatedly collide, retry in lockstep, and make no progress while burning CPU. That is **livelock**. The book's remedy is a random delay before retrying.[^ostep-trylock] Randomization lowers the probability of staying in lockstep. It does not guarantee that any particular thread completes, so cap the retries or fall back to a fixed lock order.

The example's third demo does this. Even threads send from account 0 to 1 and odd threads the other way, each taking the source lock first, which would deadlock with blocking locks. Each thread uses `pthread_mutex_trylock`, releases the source on `EBUSY`, and pauses for a short, varying time before retrying. All 20000 transfers complete and the total is preserved.

```text
demo 1: thread 1 holds A and tries B -> EBUSY; thread 2 holds B and tries A -> EBUSY
        each holds what the other wants: a blocking lock would deadlock
demo 2: ordered locking, 4 threads x 5000 transfers: total 4000 (expected 4000) OK
demo 3: trylock backoff, 4 threads x 5000 transfers: total 4000 OK, finished (retries occurred)
```

This output is from three runs with Apple clang on macOS, and a ThreadSanitizer build was clean. Demo 1 uses a rendezvous to put both threads in the dangerous state, then probes with `trylock`, so it shows the cycle without hanging. The retry count varies from run to run, so the program prints only whether retries occurred. `trylock` has costs the book also notes: you must release every other resource acquired along the way, and it gets awkward when a lock is hidden inside another function.[^ostep-trylock]

## Starvation

Starvation means the system progresses but one thread, request, or class of work does not. It is a fairness failure, not a cycle. Causes include an unfair lock under sustained contention, a reader-heavy workload that never lets a writer in, a low-priority thread that never gets CPU, and a hot tenant that always wins a queue. POSIX does not promise FIFO ordering for mutex waiters: the scheduling policy decides which thread acquires a contended mutex.[^posix-mutex] If one class must not starve, make that explicit with queues, priorities, or quotas, as discussed in [scheduling and fairness](/os/#processes) and [tail latency and saturation](/system/learn/tail-latency-and-saturation/).

## Failure trace: the symmetrical transfer

1. `transfer(a, b)` locks `a` then `b`. `transfer(b, a)` is called by another thread at the same moment.
2. Thread 1 locks `a`. Thread 2 locks `b`.
3. Thread 1 blocks on `b`. Thread 2 blocks on `a`. Both stay blocked and CPU use drops.
4. A thread dump, for example `gdb` with `thread apply all bt`, shows both threads in `pthread_mutex_lock` with different lock addresses. On glibc, the mutex structure records the owner thread, which confirms each lock is held by the other thread.
5. The fix is a single rule: compute `lo` and `hi` from the account identifiers and always lock `lo` first. For a deadlock in production, restarting only hides it, so find the second lock that creates the cycle.

The core lesson [Locks and deadlocks](/system/learn/locks-and-deadlocks/) covers the same pattern for database row locks, where the system can detect a cycle and abort a victim. Most thread mutexes cannot, which is why prevention matters.

<details class="knowledge-check">
<summary>Two threads use lock-then-trylock-then-release-and-retry with no delay. The program never hangs, yet throughput is zero. Why, and what is the smallest fix?</summary>

Neither thread is blocked, so it is not a deadlock. They collide and retry in lockstep, which is a livelock. Adding a short randomized or varying delay before retrying makes lockstep unlikely, though it does not guarantee completion. A better fix is to remove the need to retry by acquiring both locks in a fixed order.

</details>

**Takeaway:** deadlock needs a cycle, so give locks a global order and avoid calling foreign code while holding a lock. Use `trylock` with backoff only when ordering is impossible, and treat starvation as a fairness problem that needs its own policy.

## References

[^ostep-dead]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 32 "Common Concurrency Problems," footers read as version 0.91, chapter-local pp. 5-6 (PDF pp. 383-384), deadlock definition and dependency graph. Chapter 32 begins at PDF p. 379.
[^ostep-conditions]: OSTEP ch. 32 (v0.91), chapter-local p. 7 (PDF p. 385), the four conditions and the circular-wait prevention discussion.
[^ostep-order]: OSTEP ch. 32 (v0.91), chapter-local pp. 7-8 (PDF pp. 385-386), total and partial lock ordering and the Linux memory-mapping example.
[^ostep-address]: OSTEP ch. 32 (v0.91), chapter-local p. 8 (PDF p. 386), the tip on ordering by lock address. The note about pointer comparison in ISO C is this lesson's addition (C11 6.5.8).
[^ostep-hidden]: OSTEP ch. 32 (v0.91), chapter-local p. 6 (PDF p. 384), the `AddAll` example of encapsulation hiding locks.
[^ostep-trylock]: OSTEP ch. 32 (v0.91), chapter-local p. 9 (PDF p. 387), trylock, livelock, the random-delay remedy, and the release-everything caveat.
[^posix-mutex]: The Open Group, [pthread_mutex_lock, POSIX.1-2024](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_mutex_lock.html), as retrieved: `pthread_mutex_trylock` returns `EBUSY` when the mutex is held, and the scheduling policy determines which waiting thread acquires the mutex.
