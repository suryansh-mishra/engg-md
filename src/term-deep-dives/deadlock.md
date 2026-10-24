---
title: "Deadlock"
description: "Threads that wait on each other forever, and the lock-ordering habit that prevents it."
readingTime: "8 min"
---

A deadlock is a cycle of waiting. Each thread holds something another thread needs and waits for something that is held by a thread in the cycle, so none can run and no outside event will release them. The definition has two consequences that matter in practice: you can recover only by breaking the cycle, and no thread can be forced to give up a lock it owns, so recovery means a thread abandoning its wait or releasing its own locks.

## Mental model: a graph, not a clock

Draw a node for each thread and each lock, an arrow from a lock to its owner, and an arrow from a waiting thread to the lock it wants. A deadlock is a cycle in that graph.[^deep-deadlock-ostep] The classic conditions are mutual exclusion, hold-and-wait, no preemption, and circular wait; remove any one and the cycle cannot form.

<figure class="lesson-figure">
  <a href="/images/terms/deadlock.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/deadlock.svg" width="960" height="440" loading="lazy" alt="Left panel: thread 1 owns lock A and waits for lock B, thread 2 owns lock B and waits for lock A, forming a cycle; a note shows the lock manager refusing the second request and thread 2 releasing its own lock B. Right panel: both threads name the locks in opposite orders, but a rule locks the lower-addressed lock first, so one thread waits and no cycle forms." /></a>
  <figcaption>Left: the wait-for cycle, and the only safe way out, in which a thread gives up what it owns. Right: a global lock order makes the cycle impossible.</figcaption>
</figure>

A raw mutex does not expose this graph: nothing tells a waiting thread who owns the lock it needs, and a blocked thread cannot be asked to let go. So an approach has to either keep its own graph, as a database lock manager does, or avoid creating the cycle at all.

## Experiment: four ways a cycle behaves

[deadlock.c](/examples/terms/deadlock.c) is C11 with POSIX threads and never hangs: gates and barriers fix every schedule, a short timeout bounds one wait, and a 20-second alarm kills the program if a bug breaks that. It uses a small lock manager that records each resource's owner and what each thread waits for. The essential step walks the graph before sleeping:

```c
while (m->owner[res] != FREE) {
    if (closes_cycle(m, tid, res)) { rc = EDEADLK; break; }   /* waiting would complete a cycle */
    m->wants[tid] = res;
    if (pthread_cond_timedwait(&m->changed, &m->lock, &until) == ETIMEDOUT) { rc = ETIMEDOUT; break; }
}
```

```text
1. T1 holds A wants B, T2 holds B wants A: manager returned EDEADLK to T2 1 time(s); T2 released its own B and retried; T1 got B = 1, T2 finished = 1
2. 50 ms timeout on B held by a slow owner: ETIMEDOUT; cycle in the graph = 0; owner of B still T2; releasing it from the waiter gives EPERM; after the owner finished, acquire gives 0
3. trylock, release, retry in lockstep: 3 rounds, T1 failed 3, T2 failed 3, completed 0 of 2 (backing off alone does not guarantee progress)
4. both threads lock the lower-addressed mutex first, although they name them in opposite order: completed 2 of 2
OK
```

Compiled with Apple clang 21 at `-O0` and `-O2` with `-Wall -Wextra -Werror` and run on an Apple arm64 Mac; eight runs were byte-identical, ThreadSanitizer reported no warnings, and an ASan+UBSan build passed. It was not run on Linux.

**Line 1** is the cycle. T2 asked for A while T1 held A and was waiting for B, which T2 held. The manager saw that waiting would close the loop and returned `EDEADLK`. T2 then released B, a resource it owned, and T1 could continue. This is a recovery that works: some thread must give up a wait or release something it owns, and here an owner released its own lock.

**Line 2** is the common misreading. A timeout of 50 ms elapsed because the owner of B was slow, not stuck; the graph had no cycle. And the timeout changed nothing about ownership: the waiter's attempt to release B returned `EPERM`, because only the owner can release. A timeout tells the waiter to stop waiting, not the owner to stop holding.

**Line 3** is livelock. Each thread holds its first lock, `trylock`s the second, fails, releases its own lock, and retries. In this lockstep schedule they fail in all three rounds. Real programs add randomness to the delay, which makes the lockstep unlikely but does not make progress certain.[^deep-deadlock-trylock] Backing off is probabilistic and it is not a proof.

**Line 4** is prevention. Both threads name the locks in opposite orders, but a helper locks the lower address first, so a cycle cannot form. The program compares `uintptr_t` values of the addresses because relational comparison of unrelated pointers is not defined by ISO C.[^deep-deadlock-order]

| Technique | How it breaks the cycle | Cost or caveat |
| --- | --- | --- |
| Global lock order | No circular wait | Every code path must follow it, including ones hidden behind other functions |
| `trylock` and release | No hold-and-wait | Livelock without good back-off |
| Timeout | Gives up waiting | Cannot take the lock from the owner; may be a false alarm |
| Detect and abort | Breaks the cycle at an owner | Needs a system that owns the work and can undo it |

## Why a database can abort and a mutex cannot

PostgreSQL detects a deadlock and resolves it by aborting one of the transactions, and which one is aborted is not predictable.[^deep-deadlock-pg] That works because the database owns the transaction: it can roll back the work and release its locks. A thread holding a plain mutex has done arbitrary work that nobody can undo from outside. Code that fails an acquire must itself release what it already holds, as line 1 does, and then retry or report failure. Anywhere that cannot do that should be using the global lock order.

## Related ideas

[Deadlocks, livelocks, and starvation](/os/deadlocks-livelocks-and-starvation/) and [Locks and deadlocks](/system/learn/locks-and-deadlocks/) give the longer treatment. The cycle needs a lock that has an owner, which is what a [mutex](/notebook/mutex/) has. A [semaphore](/notebook/semaphore/) has no built-in owner, so a cycle through semaphores leaves no obvious thread to blame; an application can still record who holds which permit and who waits for which semaphore, and build the same graph. A timeout is one signal, not the only diagnostic.

<details class="knowledge-check">
<summary>A service adds `pthread_mutex_timedlock` with a 2-second timeout to every lock and says deadlocks are now impossible. What is true and what is not?</summary>

It is true that a waiter no longer sleeps forever, so the process can report an error instead of hanging. A timeout removes that waiting edge from the graph, but it does not release locks the thread already holds and does not guarantee progress: the other owner still holds its lock, the timeout cannot force it to unlock, and a slow but healthy owner will also cause a timeout. The thread that times out should release every lock it already holds, then retry or fail; if it keeps them, the other threads may still be blocked behind it, and if every thread retries in step the system can livelock. Reliable prevention is a global lock order, or a system that can detect the cycle and abort a transaction it owns.

</details>

## Takeaway

Only an owner letting go of its own lock, or a waiter abandoning its wait, breaks a cycle. Timeouts and back-off stop a thread from waiting, but they do not take a lock from its owner and do not by themselves guarantee progress. Prevent the cycle with one global lock order, and release your own resources when an acquisition fails.

## References

[^deep-deadlock-ostep]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF, ch. 32 "Common Concurrency Problems," footers read as version 0.91, chapter-local pp. 5-7 (PDF pp. 383-385), deadlock definition, dependency graph, and the four conditions. Citation reused from the existing deadlock lesson; this note did not re-read the book.
[^deep-deadlock-trylock]: OSTEP ch. 32 (v0.91), chapter-local p. 9 (PDF p. 387), trylock, livelock, and the random-delay remedy; and The Open Group, [pthread_mutex_lock, POSIX.1-2024](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_mutex_lock.html), `pthread_mutex_trylock` returns `EBUSY` when the mutex is held. The "random delay is probabilistic" conclusion is this note's, not the book's wording.
[^deep-deadlock-order]: OSTEP ch. 32 (v0.91), chapter-local pp. 7-8 (PDF pp. 385-386), total and partial lock ordering and the tip on ordering by lock address. The remark about pointer comparison follows ISO C11 6.5.8, as in the existing lesson.
[^deep-deadlock-pg]: PostgreSQL documentation, ["Explicit Locking," section 13.3.4 Deadlocks](https://www.postgresql.org/docs/current/explicit-locking.html#LOCKING-DEADLOCKS), as retrieved: two transactions each hold locks the other wants; PostgreSQL detects the situation and resolves it by aborting one of the transactions, and which one is aborted should not be relied upon.
