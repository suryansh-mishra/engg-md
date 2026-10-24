---
title: "Condition variable"
description: "A way for threads to wait until a condition on shared state becomes true; always re-check it in a loop."
readingTime: "7 min"
---

A condition variable does not store a condition. It stores a queue of sleeping threads, and nothing else: no flag, no count, no memory of past signals. The condition lives in your own variables, guarded by your own mutex. Most condition-variable bugs come from forgetting that division of labor, and the experiment below runs each one.

## Three parts that must agree

A correct wait has three parts: a **mutex**, a **predicate** that is a Boolean over shared state protected by that mutex, and the **condition variable** itself. The waiter locks the mutex, tests the predicate, and calls `pthread_cond_wait` if it is false. That call atomically releases the mutex and blocks the thread, then reacquires the mutex before returning.[^deep-condition-variable-wait] "Atomically" means no other thread can lock the mutex, change the predicate, and signal in the gap between the waiter deciding to sleep and actually being registered as a waiter. Take the gap away from the design and a notifier that needs the mutex cannot get ahead of a waiter that is about to sleep.

The notifier changes the state while holding the mutex, then signals. A signal wakes a waiter if one exists and does nothing if none does.[^deep-condition-variable-signal] That asymmetry is the rule behind everything else. A condition variable remembers sleeping threads, not signals.

<figure class="lesson-figure">
  <a href="/images/terms/condition-variable.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/condition-variable.svg" width="960" height="440" loading="lazy" alt="Two timelines. In the broken one, the waiter checks the flag outside the mutex and sees false, the notifier sets the flag and signals with nobody waiting so the signal is lost, and the waiter then sleeps with the flag already true and times out. In the correct one, the waiter holds the mutex, tests the predicate, and cond_wait releases the mutex and sleeps in one step; the notifier locks the mutex, sets the flag, signals, and the waiter wakes holding the mutex and re-tests in a while loop." /></a>
  <figcaption>The broken order checks the predicate outside the guard, so the signal arrives before the sleep and is lost. In the correct order the test happens under the mutex, and `cond_wait` releases the mutex and starts waiting as one step, so the waiter does not hold the mutex while it is blocked.</figcaption>
</figure>

## Experiment: a lost signal, then a loop that survives

[condition-variable.c](/examples/terms/condition-variable.c) is C11 with POSIX threads. Gates, which are themselves built from a mutex and condition variable, force each schedule, so no sleep sets the order. The waiter in the correct version is the whole idiom:

```c
pthread_mutex_lock(&m);
if (r->wait_first)
    gate_signal(&r->entered);       /* signalled while holding m */
...
while (!r->ready) {                 /* the predicate, under the mutex */
    r->waits++;
    pthread_cond_wait(&c, &m);      /* release m and sleep, atomically */
    gate_signal(&r->woke);
}
r->proceeded_ready = r->ready;
pthread_mutex_unlock(&m);
```

```text
A. flag checked outside the mutex: the signal was lost, and a 100 ms timed wait timed out while the flag was true
B. notify first: the waiter never had to wait and went on with ready=true
   wait first: the waiter slept, was woken, and went on with ready=true
C. wakeup with predicate false, while version: waiter went on with ready=true after waiting again
C. wakeup with predicate false, if version: waiter went on with ready=false (wrong)
OK
```

I compiled it with Apple clang 21 at `-O2 -Wall -Wextra -Werror` and ran it on an Apple arm64 Mac. The output was byte-identical across five runs, and a ThreadSanitizer build reported no warnings. It was not run on Linux.

In **A** the waiter looked at the flag, saw `false`, and was then held up by a gate while the notifier set the flag and signaled. That signal found no waiter and was discarded. When the waiter finally slept, the flag was already true, and the bounded 100 ms wait timed out. In a real program that wait would be unbounded and the thread would sleep for ever with the answer sitting in memory. The flag is atomic here so the program has no data race, which shows that the failure is a missing atomic check-and-sleep, not a torn read.

In **B** the `while` form is right in both orders. If the notifier runs first, the predicate is already true and the waiter never calls `wait`. If the waiter runs first, the notifier's `lock` can only succeed after the waiter has released the mutex inside `cond_wait`, so the waiter is already registered as a waiter when the signal arrives. POSIX makes releasing the mutex and starting to wait atomic with respect to signaling; it does not promise that the thread is already parked in the kernel, only that a signal sent after the mutex was released cannot miss it. The gate is signaled while the waiter holds the mutex, which is how the program forces that order without a sleep.

## Wakeups without a true predicate

In **C** the notifier broadcasts while the predicate is still false. A real spurious wakeup cannot be ordered on demand, so this stands in for one, and it models other legitimate cases too: another waiter may have consumed the state first, or a broadcast may serve several different predicates. POSIX says the predicate must be re-evaluated whenever a wait returns, because a return does not prove that the condition holds, and recommends a `while` loop.[^deep-condition-variable-wait] The book's `if`-versus-`while` failure under Mesa semantics is the same bug.[^deep-condition-variable-ostep] The `while` version went back to sleep and went on only after `ready` became true. The `if` version went on with `ready=false` and would have run code that depends on a state that does not exist yet. A timed wait has a similar subtlety: the predicate may be true even when the call reports a timeout, so a timed wait also needs a recheck.

| Mistake | What goes wrong | Fix |
| --- | --- | --- |
| Checking the predicate outside the mutex | The signal can fall between the check and the sleep | Test and wait under one mutex |
| `if` instead of `while` | Runs on a wakeup that the predicate does not support | Loop on the predicate |
| Signaling without changing shared state | Waiter wakes, finds nothing, sleeps again | Change the state first, under the mutex |
| Assuming a signal is stored | A later waiter sleeps for ever | Keep the fact in a variable, not in the signal |

## Related ideas

A [mutex](/notebook/mutex/) is the other half of every wait. A [semaphore](/notebook/semaphore/) contrasts neatly: its count remembers a post that arrived early, while a condition variable needs the predicate to do that job. [Condition variables and bounded queues](/os/condition-variables-and-bounded-queues/) builds a producer-consumer queue from these rules and shows when `broadcast` is needed.

<details class="knowledge-check">
<summary>A worker does `lock(m); if (queue_empty()) cond_wait(&c, &m); item = pop(); unlock(m);`. Two workers wait and a producer pushes one item and calls `cond_broadcast`. What can go wrong, and what is the minimal fix?</summary>

Both workers wake. One locks first and pops the item. The second then gets the mutex, does not re-test, and calls `pop()` on an empty queue. The `if` assumed that a wakeup means an item exists for this thread, but the wakeup only says the state may have changed. Replace `if` with `while (queue_empty()) cond_wait(&c, &m);` so the second worker sees the empty queue and sleeps again.

</details>

## Takeaway

A condition variable is a place to sleep, not a flag. Test the predicate under the mutex, wait in a `while` loop, and change the state under the same mutex before signaling. Then it does not matter whether the signal comes before the wait, after it, or twice.

## References

[^deep-condition-variable-wait]: The Open Group, [pthread_cond_wait, POSIX.1-2024](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_cond_wait.html), as retrieved: the functions atomically release the mutex and block, with a Boolean predicate over shared variables that must be re-evaluated on return; spurious wakeups may occur; the timeout error may be returned even though the predicate is true; use the equivalent of a while loop.
[^deep-condition-variable-signal]: The Open Group, [pthread_cond_broadcast and pthread_cond_signal, POSIX.1-2024](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_cond_broadcast.html), as retrieved: both "shall have no effect if they determine that there are no threads blocked on cond."
[^deep-condition-variable-ostep]: OSTEP ch. 30 "Condition Variables" (v0.91, PDF pp. 346–359), including the `if` versus `while` failure and Mesa semantics; this note reuses the verified citation from the existing condition-variable lesson (chapter-local pp. 8–9, PDF pp. 353–354) and did not re-read the book.
