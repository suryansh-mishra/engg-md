---
title: "Mutex"
description: "A lock that lets one thread at a time into a critical section, owned by the thread that holds it."
readingTime: "7 min"
---

A mutex is easy to describe as "a lock on a variable." That description is the source of a common bug, because the thing that must be protected is rarely one variable. It is a rule that several variables obey together, and a program can lock every variable and still break the rule. The experiment below does exactly that, then fixes it by changing what the lock covers.

## The lock guards an invariant

Take an invariant: `a + b == 100`. A transfer of 30 from `a` to `b` has to make two writes, and between them the invariant is false. That is fine, as long as nobody can look while it is false. The critical section is the span during which the invariant may be broken, and the mutex is what makes the span invisible to other threads that use the same lock.

So the question for any mutex is not "which variable does it protect" but "which invariant, and does every reader and writer of that invariant take the same lock." Two mutexes, one for `a` and one for `b`, give no data race, because each access is serialized. They still let an auditor run between the two writes and read 70. Correct per access, wrong per rule.

<figure class="lesson-figure">
  <a href="/images/terms/mutex.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/mutex.svg" width="960" height="440" loading="lazy" alt="Two timelines for a transfer that subtracts 30 from a and adds 30 to b. With separate locks, the transfer releases the a lock after its first write and the auditor reads a and b between the writes, seeing 70. With one pair lock, the transfer holds the lock across both writes, the auditor's trylock fails with EBUSY, and the audit after unlock sees 100." /></a>
  <figcaption>The same two writes under two locking designs. What matters is whether the lock is held across the whole span where the invariant is false.</figcaption>
</figure>

## Experiment: the same audit under two designs

[mutex.c](/examples/terms/mutex.c) is C11 with POSIX threads. A gate, built from a mutex and condition variable, forces the auditor to run exactly between the transfer's two writes, so the result is the same on every run. Variant A uses one lock per variable. Variant B uses one lock for the pair:

```c
static void *transfer_pair(void *arg)
{
    pthread_mutex_lock(&S.pair_lock);
    S.a -= AMOUNT;
    gate_open(&S.mid);                 /* broken invariant, but the lock is held */
    gate_wait(&S.audited);
    S.b += AMOUNT;
    pthread_mutex_unlock(&S.pair_lock);
    return NULL;
}

static void *audit_pair(void *arg)
{
    gate_wait(&S.mid);
    S.trylock_result = pthread_mutex_trylock(&S.pair_lock);   /* EBUSY: not allowed in yet */
    ...
    pthread_mutex_lock(&S.pair_lock);  /* waits until both writes are done */
    S.seen_total = S.a + S.b;
    pthread_mutex_unlock(&S.pair_lock);
}
```

```text
A. separate locks per variable: auditor saw a+b = 70 (invariant says 100); final a+b = 100
B. one lock for the pair: mid-transfer trylock returned EBUSY; auditor saw a+b = 100
C. error-checking mutex: relock by owner EDEADLK; unlock by another thread EPERM; unlock by owner ok
OK
```

I compiled it with Apple clang 21 at `-O2 -Wall -Wextra -Werror` and ran it on an Apple arm64 Mac, where it printed this each time. A ThreadSanitizer build reported no warnings. It was not run on Linux.

In A, every access was locked and the final total was right, yet the auditor saw 70. The transfer released the `a` lock before the gap and held no lock while it waited for the auditor, so the audit could run between the two writes and see a broken invariant. In B the transfer did hold the pair lock across the gap, which real code should avoid doing while waiting for another thread; here it only makes the schedule repeatable. The auditor's `trylock` returned `EBUSY` while the transfer sat between its writes, and the blocking audit afterward saw 100. The auditor was kept out of the critical section, not out of the variables.

## Ownership, and what the lock does not promise

A mutex has an owner: the thread that locked it must be the one that unlocks it. A semaphore has no such rule. The ownership rule is what lets an implementation do things like priority inheritance, and what makes an unlock from the wrong thread a bug. Line C asks for the checking behavior explicitly with `PTHREAD_MUTEX_ERRORCHECK`: relocking by the owner returns `EDEADLK`, and unlocking from another thread returns `EPERM`. For the default type, POSIX says those cases are undefined or may behave like one of the standard types, so the program does not do them to a default mutex.[^deep-mutex-posix]

| Property | What a mutex gives | What it does not give |
| --- | --- | --- |
| Exclusion | One holder at a time per lock | Protection for state the lock does not cover |
| Memory ordering | Lock and unlock synchronize memory[^deep-mutex-sync] | Visibility for threads that skip the lock |
| Order of entry | Scheduling policy picks among waiters[^deep-mutex-posix] | First come, first served |
| Priority | Holder runs when scheduled | Protection from a preempted low-priority holder blocking a high-priority waiter[^deep-mutex-futex] |

Fairness and priority are the assumptions people import silently. A waiter can be passed over, and a low-priority holder can be preempted by middle-priority work while a high-priority thread waits on it. Linux has priority-inheritance futexes for that problem, but you opt in.[^deep-mutex-futex]

## A mutex is not a futex

On Linux, glibc's contended mutex path uses the `futex` system call to sleep and wake. That makes a futex a building block that the mutex uses, not a synonym for it. The mutex is the lock word plus the algorithm around it: ownership, type, the retry loop, and when to spin or sleep.[^deep-mutex-ostep] The [futex](/notebook/futex/) note shows the kernel side in isolation.

## Related ideas

[Mutexes, spinlocks, and futexes](/os/mutexes-spinlocks-and-futexes/) compares sleeping and spinning locks under preemption. A mutex held while waiting on something that needs a second lock is the setup for a [deadlock](/notebook/deadlock/), and waiting for a condition while holding a mutex is the job of a [condition variable](/notebook/condition-variable/), which releases the mutex atomically as it sleeps.

<details class="knowledge-check">
<summary>A class guards `a` with `lock_a` and `b` with `lock_b`, and every getter and setter locks the right one. A method `swap_if_equal()` reads both, then writes both. Is the class safe if the invariant relates `a` to `b`?</summary>

No. Each access is race-free, but `swap_if_equal` has a window between locking the variables in which another thread can change one of them, so the condition it checked may be false by the time it acts. The mutex must cover the whole read-decide-write span, which means one lock for both fields, or both locks taken in a fixed order for the whole method. The unit of locking is the invariant.

</details>

## Takeaway

A mutex makes one span of code exclusive, and it is owned by the thread that locked it. It is correct only when every access to the shared invariant takes the same lock for the whole span where the invariant is broken. Do not read any promise of fairness, priority handling, or futex use into it. Those belong to the implementation and the scheduler.

## References

[^deep-mutex-posix]: The Open Group, [pthread_mutex_lock, POSIX.1-2024](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_mutex_lock.html), as retrieved: the mutex-type table lists error returns for error-checking mutexes (`EDEADLK` on relock, `EPERM` on unlock by a non-owner), marks those cases undefined for default non-robust mutexes, and says the scheduling policy decides which waiter acquires the mutex.
[^deep-mutex-sync]: The Open Group, [POSIX.1-2024, Base Definitions §4.15.2 "Memory Synchronization"](https://pubs.opengroup.org/onlinepubs/9799919799/basedefs/V1_chap04.html), as cited by the existing data-races lesson: mutex lock and unlock are among the functions that synchronize memory.
[^deep-mutex-futex]: Linux man-pages, [futex(2)](https://man7.org/linux/man-pages/man2/futex.2.html), as retrieved: the priority-inversion description and priority-inheritance futexes.
[^deep-mutex-ostep]: OSTEP ch. 28 "Locks" (v0.91, PDF pp. 311–327) discusses lock goals, mutual exclusion, fairness, and the Linux futex lock; this note reuses the verified citation from the existing mutex lesson and did not re-read the book. [futex(7)](https://man7.org/linux/man-pages/man7/futex.7.html) says most programmers rely on libraries such as NPTL rather than raw futexes.
