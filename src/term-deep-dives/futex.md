---
title: "Futex"
description: "A Linux kernel mechanism for waiting on a user-space word, used to build locks; not itself a mutex."
readingTime: "7 min"
---

A futex is two kernel operations on a 32-bit integer that lives in your own memory: *sleep if the word still has this value*, and *wake some sleepers on this word*. For the ordinary `FUTEX_WAIT` and `FUTEX_WAKE` operations used here, the kernel keeps no lock, no owner, and no meaning for the number. (The Linux priority-inheritance futex operations are different: they define an ownership protocol for the word and are not covered in this note.) Every policy, including what the value means, who may change it, and what a wakeup entitles a thread to do, is up to the code that uses it. That is why a futex is a building block for locks and not a lock.

## Compare-and-block closes the check-sleep gap

Suppose a thread reads a flag, sees `0`, and decides to sleep until another thread sets it. If the setter runs and wakes sleepers between the read and the sleep, the wakeup finds nobody and the thread sleeps for ever. This is the same lost-signal shape as in a [condition variable](/notebook/condition-variable/), but a futex fixes it inside the kernel: `FUTEX_WAIT` takes the value the caller *expects*. The kernel checks the word and blocks the thread as one atomic step, ordered against other futex operations on that word, and returns `EAGAIN` instead of sleeping if the word has changed.[^deep-futex-wait]

<figure class="lesson-figure">
  <a href="/images/terms/futex.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/futex.svg" width="960" height="440" loading="lazy" alt="A user-space word and a kernel wait queue. In the first timeline, a waiter reads 0 and decides to sleep, another thread sets the word to 1 and calls wake which finds nobody asleep, and the waiter then calls FUTEX_WAIT expecting 0; the kernel sees 1 and returns EAGAIN, so the waiter rechecks and proceeds. In the second timeline, two waiters are woken for one token, one wins it with compare-and-swap, and the other goes back to waiting." /></a>
  <figcaption>The kernel compares the word with the expected value at the moment of sleeping. A wake only unblocks sleepers; it does not hand anything to them.</figcaption>
</figure>

The common outcomes of a futex wait are: it is woken (return 0), the word differs (`EAGAIN`), a signal arrives (`EINTR`), or a timeout expires (`ETIMEDOUT`). Other errors exist, such as `EINVAL` for bad arguments or `EFAULT` for an unreadable address, and real code must treat them as failures.[^deep-futex-man2] A return of 0 does not prove the predicate is true, because implementations such as pthread's can wake unrelated users of a word. So the wait always sits in a loop that rechecks the real state, exactly like a condition-variable wait.

## Experiment: the lost wakeup, refused

[futex.c](/examples/terms/futex.c) has one real branch and one honest one. On Linux it calls `syscall(SYS_futex, ...)` directly. On any other platform, including macOS, it prints that futex is unsupported and exits 0. The forced schedule for the lost-wakeup case is:

```c
/* waiter: decide to sleep, then pause while the word changes and a wake happens */
unsigned seen = atomic_load(&word2);         /* reads 0 */
gate_signal(&decided);
gate_wait_for(&wake_done, 1);
w2_result = futex_wait(&word2, seen, 1000);  /* word is 1 now, so no sleep */

/* main: between those two steps */
atomic_store(&word2, 1);
long woken = futex_wake(&word2, 1);          /* nobody is asleep yet */
```

```text
1. expected 0 but the word was 1: EAGAIN at once; matching word with no waker: ETIMEDOUT after 50 ms
2. the waiter had decided to sleep; the word changed and the wake found 0 sleepers; the waiter's FUTEX_WAIT then returned EAGAIN instead of sleeping for ever
3. two consumers woken for one token: winners = 1; the other re-checked, found no token and timed out
OK
```

**Read the platform line carefully.** This machine is macOS on arm64, which has no futex. The plain build printed the "unsupported" message and exited 0. The text above is from running the Linux branch's own code on macOS with the `syscall` call replaced by a small user-space imitation of `FUTEX_WAIT` and `FUTEX_WAKE`, which I wrote for this check. It shows that the program's logic and schedule are sound and deterministic across three runs. It is **not** output from a Linux kernel: I did not compile or run the real `futex` branch on Linux, so the real system call behavior here rests on the man pages and not on a run.

Line 1 is the contract in two calls. Line 2 is the schedule from the opening: the wake found zero sleepers, yet the later wait returned `EAGAIN` because the kernel compared the word, saw `1` against the expected `0`, and declined to sleep. No signal was lost, because the *state* lived in the word and the kernel's check was part of the sleep. Line 3 is the part that surprises people. The program woke two consumers for one token, and exactly one took it with a compare-and-swap. The other was awake and had gained nothing, so it went back to waiting and gave up after its timeout. `FUTEX_WAKE` wakes at most the number you ask for and does not say which sleepers, and a wakeup is not a grant of ownership.[^deep-futex-wait]

## Why this is not a mutex

A mutex is a lock with an owner, an unlock rule, and a policy for contention. An ordinary `FUTEX_WAIT`/`FUTEX_WAKE` futex has none of those; the priority-inheritance operations add an ownership protocol that this note does not cover. glibc's contended mutex path uses futexes to sleep and wake, and the uncontended path stays in user space.[^deep-futex-man7] The [mutex](/notebook/mutex/) is the algorithm around the word, so the lock-word values, the retry loop, and the decision of when to spin or sleep belong to the library. Linux documentation says most programmers rely on libraries such as NPTL, not raw futexes, and the book's account of the Linux lock shows the same layering.[^deep-futex-ostep] Hand-written futex locks are for runtime and library authors who are ready to test them against the kernel's rules.

| Question | Answer from the kernel | Answer from your code |
| --- | --- | --- |
| Who holds the lock? | Does not know | The word's value |
| Who wakes next? | Unspecified among sleepers | Whatever the loop re-checks |
| Is a wake a grant? | No | Take it with a compare-and-swap |
| Did a wake mean the condition holds? | Not necessarily | Recheck the predicate |

## Related ideas

[Mutexes, spinlocks, and futexes](/os/mutexes-spinlocks-and-futexes/) walks a three-state futex lock and the two-phase spin-then-sleep design. Every futex call is a [system call](/notebook/system-call/), which is why the fast path in user space matters: it avoids that entry whenever nobody has to sleep.

<details class="knowledge-check">
<summary>A thread calls `FUTEX_WAIT` on `word` with expected value 0, and the call returns 0. Can the thread assume that `word` is now 1 and use the protected data?</summary>

No. A return of 0 only means the thread was woken, and wakeups can be spurious or can wake several threads for one event. Reload the word and test the real predicate. If the design hands out one token, take it with a compare-and-swap, and go back to waiting if that fails. `EAGAIN` and `EINTR` get the same treatment: recheck, then decide whether to wait again.

</details>

## Takeaway

A futex is "sleep if this word still holds this value" plus "wake some sleepers", and the atomic compare is what prevents a lost wakeup. For ordinary wait and wake it gives no ownership, no fairness, and no promise that a wakeup means the condition is true, so every user needs a loop that rechecks the word. It is the primitive under mutexes and condition variables on Linux, not a replacement for them.

## References

[^deep-futex-wait]: Linux man-pages, [FUTEX_WAIT(2const)](https://man7.org/linux/man-pages/man2/FUTEX_WAIT.2const.html) and [FUTEX_WAKE(2const)](https://man7.org/linux/man-pages/man2/FUTEX_WAKE.2const.html), as retrieved: the load, comparison, and block are atomic with respect to other futex operations on the word; a changed word gives `EAGAIN`; the timeout is relative; `FUTEX_WAKE` wakes at most the requested number, and which waiters is unspecified.
[^deep-futex-man2]: Linux man-pages, [futex(2)](https://man7.org/linux/man-pages/man2/futex.2.html), as retrieved: the futex word is a 4-byte aligned integer, a successful return may be spurious in pthread-style implementations, and `EINTR`, `EAGAIN`, and `ETIMEDOUT` are the common outcomes of a wait, and the ERRORS section lists others such as `EINVAL` and `EFAULT`; the priority-inheritance operations (for example `FUTEX_LOCK_PI`) are described separately there; `FUTEX_PRIVATE_FLAG` marks process-private futexes.
[^deep-futex-man7]: Linux man-pages, [futex(7)](https://man7.org/linux/man-pages/man7/futex.7.html), as retrieved: uncontended operations stay in user space and the kernel is involved to arbitrate contention; most programmers rely on libraries such as NPTL. The existing mutex lesson cites the same page and says glibc's mutex uses futexes on its contended paths.
[^deep-futex-ostep]: OSTEP ch. 28 "Locks" (v0.91, PDF pp. 326–327), the Linux futex discussion and two-phase locks; this note reuses the verified citation from the existing mutex lesson and did not re-read the book. That account reflects 2014 glibc source and may differ from current implementations.
