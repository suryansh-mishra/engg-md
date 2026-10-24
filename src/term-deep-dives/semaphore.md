---
title: "Semaphore"
description: "A counter of permits that threads wait on and post to, with no owner."
readingTime: "7 min"
---

A semaphore is a number with two operations. `wait` takes a permit, blocking if there is none, and `post` adds one. Nothing records who took a permit or who gives one back. That missing owner is what makes a semaphore flexible, and it is also what makes the common "semaphore of 1 is a mutex" shortcut only half true.

## A counter that remembers

A semaphore holds a count of available permits. `sem_wait` decrements it when it is positive and otherwise sleeps until it is. `sem_post` increments it and wakes a waiter if one is blocked.[^deep-semaphore-post] Two consequences follow from that definition:

- **A post is remembered.** If the count is 0 and nobody is waiting, `sem_post` raises it to 1, and a later `sem_wait` returns immediately. A condition-variable signal with no waiter is simply lost, which is why condition variables need a predicate.
- **Permits are not tied to threads.** Any thread may post. The count can end higher than it started if posts and waits are unbalanced, and the semaphore will not detect the misuse; the only limit is `SEM_VALUE_MAX`, beyond which `sem_post` fails with `EOVERFLOW`.[^deep-semaphore-post]

<figure class="lesson-figure">
  <a href="/images/terms/semaphore.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/semaphore.svg" width="960" height="440" loading="lazy" alt="A timeline of the count of a semaphore that starts at 1. Thread T1 waits and the count goes to 0. A stray thread that never waited posts and the count goes to 1. Thread T2 waits successfully and the count goes to 0, so two threads are inside. When both post, the count ends at 2." /></a>
  <figcaption>The count is the only state. A post from a thread that never waited creates a permit, and the semaphore cannot tell it from a legitimate one.</figcaption>
</figure>

## Experiment: a count of 1 can exclude, but it has no owner

[semaphore.c](/examples/terms/semaphore.c) is C11 with POSIX threads. It uses named semaphores that it unlinks immediately, because macOS does not implement unnamed `sem_init`. Gates built from a mutex and condition variable fix the schedule, so no sleep is involved. In part A the semaphore starts at 1:

```c
static void *thread_one(void *arg)
{
    sem_wait(bin);                      /* count 1 -> 0: T1 is "inside" */
    enter();
    ...
    sem_post(bin);
}

static void *stray_poster(void *arg)
{
    gate_wait_for(&t1_inside, 1);
    sem_post(bin);                      /* this thread never waited, and nothing objects */
}

static void *thread_two(void *arg)
{
    gate_wait_for(&stray_posted, 1);
    t2_trywait_result = sem_trywait(bin);   /* succeeds: a permit appeared */
    ...
}
```

```text
A. semaphore started at 1: stray post let T2 in (trywait succeeded); peak threads inside = 2; permits left after both finished = 2
B. post with nobody waiting: later wait returned at once; second wait would block
C. 5 workers, 2 permits: while all permits are held, inside = 2 and a further try-wait fails with EAGAIN
   all 5 workers finished; peak inside = 2
OK
```

I compiled it with Apple clang 21 at `-O2 -Wall -Wextra -Werror` and ran it on an Apple arm64 Mac. The output was byte-identical across eight runs, and a ThreadSanitizer build reported no warnings. It was not run on Linux.

Part A is the failure case. T1 waited and was inside with the count at 0. A third thread that had never waited posted, so the count went to 1, and T2 got in. The program's own counter recorded two threads inside a semaphore that started at 1. When both finished and posted, the count was 2, and the semaphore now permits two holders for ever after. An error-checking mutex would have refused: the stray unlock returns `EPERM`, as the [mutex](/notebook/mutex/) experiment shows.

Part B shows the remembered post. Part C uses the semaphore for what it is good at: with 2 permits and 5 workers, exactly 2 were inside while all permits were held, a further try-wait failed with `EAGAIN`, and the peak never exceeded 2 as the other three entered one by one.

## What a semaphore is for

| Use | Initial count | Who posts | Caution |
| --- | --- | --- | --- |
| Limit concurrency to N | N | The thread that finished | Every exit path, including errors, must post exactly once |
| One-shot signal "it happened" | 0 | The thread that makes it happen | Remembers a single event; extra posts accumulate |
| Count items in a buffer | 0 | The producer | Guards the count, not the data structure; add a lock for that |
| Exclusion | 1 | Should be the holder | Not enforced; no owner, so no priority handling or misuse detection |

The count of 1 as exclusion is allowed, and OSTEP uses it as an introduction, but the book treats it as one of several uses of the same primitive rather than a mutex substitute.[^deep-semaphore-ostep] When ownership matters, use a mutex.

The permit count also does not describe speed. Part C bounds how many workers run at the same time. It says nothing about how many start per second: if each worker finishes instantly, thousands may pass through a two-permit semaphore in a blink. A rate limit needs a clock, such as a token bucket refilled on a timer. A semaphore is a concurrency cap, not a rate limiter.

## Reading the counter

`sem_getvalue` is a snapshot that may be stale the instant it returns, and POSIX allows a negative result to mean the number of waiters, while Linux returns 0.[^deep-semaphore-getvalue] The program therefore never branches on it. It drains with `sem_trywait` in a controlled place, after all the threads have been joined, to find out how many permits remain.

## Related ideas

[Semaphores and resource limits](/os/semaphores-and-resource-limits/) covers the OS-level details, including the two POSIX flavors and a bounded-buffer deadlock. [Workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/) shows the same concurrency cap in a service. A [mutex](/notebook/mutex/) adds the owner a semaphore lacks, and a [condition variable](/notebook/condition-variable/) waits on a predicate rather than a count.

<details class="knowledge-check">
<summary>A pool uses `sem_t slots` initialized to 4. A worker does `sem_wait(&slots)`, then work that can fail with an early `return -1`, then `sem_post(&slots)`. After a while the service stalls with idle CPU. What happened?</summary>

Each early return skipped the post, so a permit was taken and never given back. After enough failures the count reached 0, and every later `sem_wait` blocks for ever. Because the semaphore has no owner, it cannot notice that the holder is gone, so nothing releases the permit for you. Post on every exit path, with a single exit point or a cleanup block, and consider a wait with a timeout so a stall becomes an error you can see.

</details>

## Takeaway

A semaphore is a count of permits with no owner. Posts are remembered, any thread can post, and a count of 1 gives exclusion only if every thread pairs its own wait with its own post. It is the right tool for capping how many things run at once. When ownership and misuse detection matter, as when protecting an invariant, a mutex is usually the better choice, and a concurrency cap is not a rate limit.

## References

[^deep-semaphore-post]: Linux man-pages, [sem_post(3)](https://man7.org/linux/man-pages/man3/sem_post.3.html), as cited by the existing semaphore lesson: `sem_post` increments the value and wakes a blocked waiter when the value becomes positive; it fails with `EOVERFLOW` if the value would exceed `SEM_VALUE_MAX` and with `EINVAL` for an invalid semaphore. [sem_wait(3)](https://man7.org/linux/man-pages/man3/sem_wait.3.html) covers `sem_wait` and `sem_trywait`, which fails with `EAGAIN` instead of blocking.
[^deep-semaphore-ostep]: OSTEP ch. 31 "Semaphores" (v0.91, PDF pp. 361–378), including semaphores as locks and as ordering primitives; this note reuses the verified citation from the existing semaphore lesson (chapter-local pp. 1–4, PDF pp. 361–364) and did not re-read the book.
[^deep-semaphore-getvalue]: Linux man-pages, [sem_getvalue(3)](https://man7.org/linux/man-pages/man3/sem_getvalue.3.html), as cited by the existing semaphore lesson: POSIX permits 0 or a negative count of waiters, and Linux returns 0. [sem_open(3)](https://man7.org/linux/man-pages/man3/sem_open.3.html) describes named semaphores and `sem_unlink`. That macOS lacks `sem_init` was observed on the author's macOS host.
