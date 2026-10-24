---
title: "Semaphores and resource limits"
subtitle: "A semaphore is a counter of permits with blocking. It limits concurrency well, but it has no owner, and a count above one does not protect data."
description: "Use counting semaphores for resource limits and ordering, understand how they differ from mutexes and condition variables, avoid the lock-ordering trap in semaphore-based queues, and handle platform differences."
readingTime: "9 min"
---

A mutex is about exclusive access to data. Many problems are about **how many**: at most 20 open connections, at most 3 concurrent uploads, a pool of 8 buffers. A counting semaphore models that directly. It is a nonnegative counter with two operations: take a permit, blocking if none is available, and return one.

## The definition

The book defines a semaphore as an object with an integer value, manipulated by `sem_wait` and `sem_post`. `sem_wait` returns immediately if the value is at least one, and otherwise suspends the caller. `sem_post` never waits: it increments the value and wakes a waiter if there is one.[^ostep-def] POSIX describes the same thing from the user's side: a post that makes the value positive lets a blocked `sem_wait` proceed.[^sem-post]

Two clarifications keep implementations and mental models consistent.

- **Do not rely on the value of a negative count.** The book mentions that a negative value can equal the number of waiters.[^ostep-def] POSIX permits `sem_getvalue` to return either 0 or a negative number when threads are blocked, and Linux returns 0.[^sem-getvalue] Never branch on the value. It is stale the moment you read it.
- **A semaphore has no owner.** Any thread may post. The thread that waits and the thread that posts can be different, which is precisely what makes semaphores usable for handoff. It also means semaphores give none of the safety checks of an error-checking mutex.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/semaphore-permits.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/semaphore-permits.svg" width="960" height="540" loading="lazy" alt="Top row: a semaphore starts with three permits. Thread 1 waits, leaving two. Threads 2 and 3 wait, leaving zero. Thread 4 waits and blocks. Thread 1 posts and thread 4 proceeds. Below, a mutex box lists: has an owner, non-owner unlock is an error or undefined, protects an invariant. A counting semaphore box lists: no owner, value counts permits, a post before any wait is remembered. Notes say a limit does not protect shared data, that sem functions use errno, and that macOS does not support unnamed sem_init." />
  </a>
  <figcaption>Figure 1. Permits are counted, not owned. Any thread can return one.</figcaption>
</figure>

## Semaphore, mutex, or condition variable?

| Need | Tool | Why |
| --- | --- | --- |
| Exclusive access to a data structure | Mutex | One owner, memory ordering, optional checks for misuse |
| Wait until a predicate over shared state holds | Condition variable with a mutex | The predicate can be any expression; the signal carries no state |
| At most N concurrent users of a resource | Counting semaphore | The count is the state, and a post is remembered |
| One thread must finish X before another starts Y | Semaphore initialized to 0, or a condition variable with a flag | The semaphore remembers an early post |

The last row shows the key behavioral difference from [condition variables](/os/#concurrency): a condition variable signal with no waiter is lost, whereas a semaphore post increments the count and is kept. The [example](/examples/os/semaphore_limit.c) shows this directly. It posts twice to a semaphore with value 0 before anyone waits, and then calls `sem_trywait` three times. Two succeed and one reports `EAGAIN`.

The book shows both use as a lock (initialize to 1) and as an ordering primitive (initialize to 0), and also that either can be built from the other with some care.[^ostep-uses] A correctly paired semaphore with count 1 can provide mutual exclusion and memory ordering. What it lacks is a mutex's ownership: it cannot reject an unlock by a non-owner, report relocking, or take part in priority protocols. Prefer a real mutex for protecting data, and keep semaphores for limits and signaling.

## Limiting concurrency

The first demo in the example starts 8 workers that each enter a limited section 5 times, using a semaphore with 3 permits. It records the peak number inside at once, and checks it stays within the limit:

```text
demo 1: 8 workers, 3 permits: 40 entries, max inside at once = 3 (within limit)
demo 2: 2 posts before any wait, then 3 trywait calls: 2 succeeded, 1 got EAGAIN
```

Compiled with Apple clang on macOS; the output was the same on repeated runs, and a ThreadSanitizer build reported no data races. The permits limit **how many threads are in the section**, nothing more. The statistics counters inside the section still need their own mutex, which is why the example takes one. A limit of 3 on a non-thread-safe structure is still unsafe: with a count of 1 the section is exclusive, but with a count above 1 it is not.

This is the shape of a connection pool or a "bounded parallelism" helper, as in [workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/): a *concurrency* limit, where a permit is returned when the work completes. It is not a *rate* limit. Limiting requests per second needs permits that are refilled over time (a token bucket or a timed refill), not returned on completion, and a fast operation under a concurrency limit can still exceed any request rate. Two design points matter in production:

- **Release on every path.** A permit taken and never returned, because of an early return, an exception, or a crashed thread, shrinks capacity forever. Tie release to scope or a `finally`/destructor, and treat a leaked permit as a resource leak.
- **Choose what blocking means.** A plain `sem_wait` can wait forever, so give callers a timeout (`sem_timedwait` uses an absolute deadline) or a non-blocking `sem_trywait`, and decide whether overload should queue or be rejected.

## Portability

The `sem_*` functions return -1 and set `errno`, unlike `pthread_*`, and `sem_wait` can return `EINTR` when a signal handler interrupts it, so loop and retry.[^sem-wait] `sem_post` is async-signal-safe, which is why it appears in signal handlers that wake a worker.[^signalsafety]

There are two kinds of POSIX semaphore. **Unnamed** semaphores use `sem_init` on memory you provide. They work on Linux, but **macOS does not support `sem_init`**, which fails there. **Named** semaphores use `sem_open`, live in a system namespace, and persist until `sem_unlink`, so a crashed process can leave one behind.[^sem-open] The example uses the named form and unlinks it immediately after opening so that the name vanishes while the handle remains valid. That is what let it run on macOS, and the same code is valid on Linux, but the cleanup rule remains: unlink every name you create. If you only need in-process permits, a mutex and a condition variable guarding a counter is portable and easy to reason about.[^ostep-impl]

## Failure trace: the semaphore queue deadlock

1. A bounded buffer uses `empty` and `full` semaphores, which works with one producer and one consumer.
2. To make `put` and `get` safe with several threads, someone wraps each loop body in a third semaphore used as a mutex: take the mutex first, then wait on `empty` or `full`.
3. The queue becomes empty. A consumer takes the mutex, then blocks on `full` while holding it. A producer needs the mutex to add an item and blocks forever.
4. The book walks through exactly this deadlock.[^ostep-dead] The fix is to wait for the permit first and hold the mutex only around the actual buffer update. The general rule is not to block on a second resource while holding a lock that the waker needs. The next lesson, [Deadlocks, livelocks, and starvation](/os/#concurrency), generalizes it.

<details class="knowledge-check">
<summary>A semaphore with initial value 1 guards a critical section. A different thread calls sem_post by mistake while the first is inside. What happens?</summary>

The first thread's `sem_wait` took the only permit, leaving 0. The stray `sem_post` raises the count to 1, not 2, so a second thread's `sem_wait` succeeds and it enters while the first is still inside. A semaphore does not know who holds a permit, so it cannot reject the extra post. A mutex with error checking would report the misuse. This is why semaphores suit counting and signaling, and mutexes suit protecting data.

</details>

**Takeaway:** use a semaphore when the thing you are managing is a count of permits or a remembered event, always return permits on every path, and use a mutex for protecting data. On macOS prefer named semaphores or a mutex and condition variable counter.

## References

[^ostep-def]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 31 "Semaphores," footers read as version 0.91, chapter-local pp. 1-2 (PDF pp. 361-362), definition of `sem_wait` and `sem_post` and the negative-value invariant. Chapter 31 begins at PDF p. 361.
[^ostep-uses]: OSTEP ch. 31 (v0.91), chapter-local pp. 3-4 (PDF pp. 363-364), semaphores as locks and as ordering primitives.
[^ostep-dead]: OSTEP ch. 31 (v0.91), chapter-local pp. 7-10 (PDF pp. 367-370), the full and empty semaphores and the deadlock when a mutex wraps the waits.
[^ostep-impl]: OSTEP ch. 31 (v0.91), chapter-local p. 15 (PDF p. 375), building semaphores from locks and condition variables.
[^sem-post]: Linux man-pages 6.19, [sem_post(3)](https://man7.org/linux/man-pages/man3/sem_post.3.html): increments the value and wakes a blocked waiter when the value becomes positive.
[^sem-getvalue]: Linux man-pages 6.19, [sem_getvalue(3)](https://man7.org/linux/man-pages/man3/sem_getvalue.3.html): POSIX permits 0 or a negative count of waiters; Linux returns 0.
[^sem-wait]: Linux man-pages 6.19, [sem_wait(3)](https://man7.org/linux/man-pages/man3/sem_wait.3.html): `EINTR`, `sem_trywait`, and `sem_timedwait`; and [sem_init(3)](https://man7.org/linux/man-pages/man3/sem_init.3.html) for unnamed semaphores and `ENOSYS`. The statement that macOS does not support `sem_init` was observed on the author's macOS host.
[^sem-open]: Linux man-pages 6.19, [sem_open(3)](https://man7.org/linux/man-pages/man3/sem_open.3.html) and [sem_overview(7)](https://man7.org/linux/man-pages/man7/sem_overview.7.html): named semaphores, `O_CREAT`, and `sem_unlink`.
[^signalsafety]: Linux man-pages 6.19, [signal-safety(7)](https://man7.org/linux/man-pages/man7/signal-safety.7.html): `sem_post` is listed among the async-signal-safe functions.
