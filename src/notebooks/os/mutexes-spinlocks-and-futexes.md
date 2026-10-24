---
title: "Mutexes, spinlocks, and futexes"
subtitle: "A lock must give mutual exclusion and ordering. Whether waiters spin or sleep, and who goes next, is the implementation's business."
description: "Compare mutexes and spin locks by what they guarantee and what they cost under contention and preemption, see how a Linux futex lets a fast user-space lock sleep only when needed, and avoid common assumptions about fairness."
readingTime: "9 min"
---

A lock has one job in the memory model: make critical sections mutually exclusive and order them, so the unlock of one is visible to the next lock. Everything else is performance policy. The important questions are how waiters wait, who runs next, and what happens when the lock holder is descheduled.

## What a mutex promises

The book's evaluation criteria for a lock are mutual exclusion, fairness, and performance.[^ostep-eval] A POSIX mutex gives you the first and, per [the previous lesson](/os/#concurrency), the memory synchronization that goes with it. It does **not** give you a first-in-first-out queue. POSIX says that when a mutex is released with threads blocked on it, the *scheduling policy* decides which thread acquires it.[^posix-mutex] A thread that arrives just as the lock is released may win ahead of one that waited, and that is often faster overall. If you need strict ordering, such as a ticket queue, you have to build it, and you pay for it.

Also keep the error convention in mind. The `pthread_mutex_*` functions return an error number directly rather than setting `errno`. Relocking a default mutex from the owner is undefined behavior, while an error-checking mutex returns an error such as `EDEADLK`.[^posix-mutex] Check every return value; a failed unlock is a bug worth finding.

## Spinning versus sleeping

A spin lock waits by repeatedly testing the lock word. It is the simplest lock to build from an atomic test-and-set, but the book is blunt about the trade: it provides no fairness, a spinning thread may spin forever, and on one CPU it can burn entire time slices when the holder is preempted inside the critical section.[^ostep-spin] On multiple CPUs with short critical sections and about as many threads as CPUs, spinning can be reasonable, since the wait is brief.[^ostep-spin]

The book's ticket lock shows a fairness alternative: a fetch-and-add hands out tickets, so each waiter gets a turn in arrival order.[^ostep-ticket] That order is a bound in *turns*, and it assumes each holder gets to run and finishes: it is not a wall-clock bound, and a preempted holder delays everyone behind it. It is still spinning, so it shares the preemption problem. A sleeping lock avoids that by blocking the waiter in the kernel until the lock is released. That costs a system call and a context switch, so it is slower for very short waits, and much better when the holder may be preempted or the critical section is long.[^ostep-queue]

The [example](/examples/os/spin_vs_mutex.c) implements a deliberately naive test-and-set spin lock with C11 `atomic_flag` and compares it with `pthread_mutex_t`. Each thread increments a plain counter 20,000 times under the lock, and the program checks that the total is exact. Run on a 10-CPU Apple arm64 host with `-O2`, the counts were correct. These are the elapsed times of the first of two runs; the second run showed the same pattern (0.002 s and 0.010 s, then 0.006 s and 0.482 s):

| Threads | Mutex | Spin lock |
| --- | --- | --- |
| 4 (fewer than CPUs) | 0.001 s | 0.008 s |
| 20 (twice the CPUs) | 0.006 s | 0.383 s |

The oversubscribed case is where spinning hurt most here: a spinner can occupy a CPU while the thread that holds the lock waits to be scheduled. These runs are tiny and noisy, and they say nothing about a tuned spin lock with backoff, a different core count, or a real workload. The behavior they illustrate is the useful part. A ThreadSanitizer build reported no data races, since the flag's acquire and release operations order the plain counter.

## Futexes: a Linux building block

Real mutexes are usually hybrids. A **futex** is the Linux kernel's primitive for this: a 32-bit word in user memory plus two operations, wait-if-value-equals and wake. The kernel blocks the caller only if the word still has the expected value, and the load, comparison, and blocking happen atomically with respect to other futex operations on that word.[^futex2] In the uncontended case no system call occurs at all, and the kernel is involved only to arbitrate contention.[^futex7] Bare futexes are not meant as an application API; libraries such as the NPTL pthreads implementation build mutexes, condition variables, and semaphores on them.[^futex7]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/futex-fast-path.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/futex-fast-path.svg" width="960" height="540" loading="lazy" alt="Two columns, user space and kernel. Lock does an atomic compare-and-swap on a lock word. If it succeeds, the thread enters the critical section with no system call. If it fails, a futex wait asks the kernel to sleep the thread only if the word still equals the expected value. Unlock does a release store and, if waiters may exist, a futex wake of one waiter. A woken thread retries the compare-and-swap. Notes say futex is Linux-specific and that no first-in first-out order is promised." />
  </a>
  <figcaption>Figure 1. A futex-style lock stays in user space until it must sleep or wake someone.</figcaption>
</figure>

The book's tour of the glibc lock shows the same shape and ends with the **two-phase lock**: spin briefly in case the lock is about to be released, then sleep.[^ostep-futex] That is a design pattern, not a requirement of every mutex.

The [Linux-only companion](/examples/os/futex_mutex.c) writes a small three-state mutex (unlocked, locked, locked with possible waiters) directly on `futex`. **It was not compiled or executed on macOS**, which has no `futex`; on other systems it only prints a notice, and that fallback was the only path run here. Do not use it in place of `pthread_mutex_t`. Futexes are specific to Linux, and other systems implement blocking differently. On Linux, glibc's mutex uses futexes on its contended paths, but the mutex is a lock word plus an algorithm layered on the futex calls, not the system call itself.

## Failure trace: the preempted holder

1. A service guards a short in-memory map with a home-made spin lock. On an idle test box with four threads on eight cores, it looks fine.
2. In production it shares a 4-vCPU container with other work and runs 16 threads. A holder is preempted mid-section.
3. Fifteen threads spin through their time slices, CPU usage reaches 100%, and throughput collapses while the lock holder waits to run.
4. Fix: use a sleeping mutex, shorten or split the critical section, or make the structure per-thread. If spinning is truly needed, bound it and fall back to sleeping, and measure with the real thread-to-CPU ratio.

<details class="knowledge-check">
<summary>Thread A has waited for a mutex for a long time, and thread B calls lock just after it is released. Can B get it first?</summary>

Yes. POSIX leaves the choice to the scheduling policy and does not promise FIFO order, and allowing barging often improves throughput. The cost is possible unfairness under heavy contention. If you need bounded waiting in turns, use a queue-based or ticket scheme and check its cost; it still assumes holders get to run and finish, so it does not bound wall-clock time. Or reduce contention so ordering rarely matters.

</details>

**Takeaway:** a mutex gives exclusion and memory ordering, not first-come-first-served, and a pure spin lock wastes CPU whenever a holder can be preempted. Futexes are how Linux libraries avoid system calls on the fast path: glibc mutexes use them under contention, but a futex is a building block, not a portable definition of a mutex.

## References

[^ostep-eval]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 28 "Locks," footers read as version 0.91, chapter-local pp. 2-3 (PDF pp. 311-312): lock semantics, POSIX mutex, and evaluation criteria. Chapter 28 begins at PDF p. 310.
[^ostep-spin]: OSTEP ch. 28 (v0.91), chapter-local p. 9 (PDF p. 318), "Evaluating Spin Locks," and pp. 13-14 (PDF pp. 322-323), "Too Much Spinning."
[^ostep-ticket]: OSTEP ch. 28 (v0.91), chapter-local p. 13 (PDF p. 322), the ticket lock via fetch-and-add. The book's code is not reproduced here.
[^ostep-queue]: OSTEP ch. 28 (v0.91), chapter-local pp. 14-17 (PDF pp. 323-326), "Just Yield" and sleeping with queues.
[^ostep-futex]: OSTEP ch. 28 (v0.91), chapter-local pp. 17-18 (PDF pp. 326-327), the Linux futex discussion and "Two-Phase Locks." The book's account of glibc reflects its 2014 source and may differ from current implementations.
[^posix-mutex]: The Open Group, [pthread_mutex_lock, POSIX.1-2024](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_mutex_lock.html), as retrieved: mutex types and behaviors, and "the scheduling policy shall determine which thread shall acquire the mutex" when waiters exist.
[^futex2]: Linux man-pages 6.19, [futex(2)](https://man7.org/linux/man-pages/man2/futex.2.html): futex word, compare-and-block atomicity.
[^futex7]: Linux man-pages 6.19, [futex(7)](https://man7.org/linux/man-pages/man7/futex.7.html): futexes as a building block, uncontended operation in user space, and the note that most programmers rely on libraries such as NPTL.
