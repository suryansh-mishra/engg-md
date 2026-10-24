---
title: "Condition variables and bounded queues"
subtitle: "A condition variable lets a thread sleep until shared state changes. It carries no state itself, so the predicate and the loop around it are the design."
description: "Build a correct bounded queue with a mutex and condition variables, understand why waits sit in while loops, what signal does and does not remember, and how closing a queue avoids stuck consumers."
readingTime: "10 min"
---

A mutex answers "who may touch this state right now". It does not answer "how do I wait until the state is what I need". Polling in a loop burns CPU, and sleeping without coordination misses the change. A **condition variable** is the missing piece: a place to sleep while the mutex is released, and a way for another thread to wake you after it changes the state.

## What the primitive actually does

`pthread_cond_wait(&cv, &mutex)` must be called with the mutex held. It **atomically releases the mutex and blocks** the caller, and before it returns the thread owns the mutex again. "Atomically" means that if another thread can acquire the mutex after the waiter released it, a later signal from that thread behaves as though the waiter was already blocked, so the wakeup cannot slip between the release and the sleep.[^posix-wait]

POSIX also says what the return means, or rather does not mean. Every wait is associated with a Boolean predicate over shared variables. A return does not imply the predicate is true, because spurious wakeups may occur, so the predicate should be re-evaluated.[^posix-wait] The book arrives at the same rule from the other direction: a signal only moves the sleeper to the ready queue, so between the wakeup and the sleeper running, another thread may change the state. This is the "Mesa semantics" nearly every system uses, and the practical rule is to use `while`, never `if`.[^ostep-mesa]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/condition-variable-recheck.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/condition-variable-recheck.svg" width="960" height="540" loading="lazy" alt="Three lanes over time. Consumer A locks, finds the queue empty, and waits. The producer locks, pushes one item, signals, and unlocks, making A runnable but not running. Consumer B locks, sees one item, pops it, and unlocks. A wakes, reacquires the lock, re-checks the predicate, finds the queue empty, and waits again. Notes explain that wait releases and sleeps as one step, that state can change before A returns, and that a signal with no waiter is not stored." />
  </a>
  <figcaption>Figure 1. Between the signal and the waiter's return, another thread can take the item. The waiter must check again.</figcaption>
</figure>

Three more facts follow from the specification:

- **A signal is not a stored permit.** If no thread is blocked, `pthread_cond_signal` and `pthread_cond_broadcast` have no effect.[^posix-signal] A thread that arrives later and waits will sleep, even though the event already happened. The state variable, such as a count or a `closed` flag, must hold the information, and the waiter checks it *before* sleeping.
- **`signal` unblocks at least one** waiter, and which one is a scheduling decision. It is not "exactly one in FIFO order".[^posix-signal]
- **Signaling with the mutex held** is advice, not a universal rule. POSIX allows signaling whether or not the caller owns the mutex, and says that if *predictable scheduling behavior* is required, the mutex shall be held.[^posix-signal] The book similarly says it is strictly unnecessary in all cases but simplest and best to hold the lock.[^ostep-signal] Signaling after unlocking can avoid waking a thread that immediately blocks on the mutex, but only do it when you have reasoned about the predicate and the object's lifetime.

All the `pthread_*` calls return an error number, not `errno`. The example checks every one.

## A bounded queue

The producer/consumer problem is this pattern in practice: producers insert work, consumers remove it, and a fixed-size buffer in between provides **backpressure** when producers outrun consumers.[^ostep-pc] A pipe is exactly such an in-kernel bounded buffer, as the [pipes lesson](/os/#processes) showed. The same shape is behind [workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/) and [queue lag and backpressure](/system/learn/queue-lag-and-backpressure/).

The [example](/examples/os/bounded_queue.c) is a ring buffer of four slots guarded by one mutex and two condition variables, `not_full` and `not_empty`. The design points:

| Decision | Reason |
| --- | --- |
| One predicate per condition variable | A producer waits for "not full" and a consumer for "not empty". Mixing them on one variable lets a signal wake the wrong kind of thread, so you would need `broadcast`. |
| `while (count == CAPACITY) wait` | The predicate is re-checked with the mutex held after every wake. |
| State changes before the signal | The count changes under the mutex, so the signal conveys a true fact. |
| `closed` flag plus `broadcast` | Consumers drain remaining items and then see "closed and empty". A bare signal could be lost or wake only one of several waiting consumers. |
| Check and join everything | Producers finish and are joined, then the queue closes, then consumers are joined, so shutdown does not depend on timing. |

This `close` has a restricted contract: it is called only after every producer has been joined. It does not handle `close` racing with a producer blocked in `push` on a full queue, because that producer waits on `not_full` and would never be woken. A queue that must support that needs a closed-aware `push` that fails on a closed queue, and a `broadcast` on `not_full` from `close`.

When different waiters wait for different predicates on the same variable, as in the book's memory allocator example where one thread needs 100 bytes and another 10, a `signal` may wake the wrong thread. The classic fix is `broadcast`, a "covering condition", at the cost of waking threads that go straight back to sleep.[^ostep-cover] Splitting the predicates is usually cheaper.

Three producers pushed 2,000 items each into the four-slot queue and two consumers drained it. Compiled with Apple clang on macOS, the program reported the same result and exit status 0 on three runs, and a ThreadSanitizer build reported no data races:

```text
delivered 6000 of 6000 items; ids missing 0, duplicated 0, out of range 0; max queue depth 4 (capacity 4)
```

Each item carries a unique ID (producer number and sequence). Each consumer counts the IDs it received in a private array, and after the joins the counts are merged, so every ID must have occurred exactly once. A count-and-sum check is not enough: the item sets {0, 1, 2, 3} and {0, 0, 3, 3} have the same count and the same sum. A scratch copy of the program that made one producer send a duplicate ID in place of a real one kept the total at 6000 but reported 3 missing and 3 duplicated IDs, and exited 1. The program also checks that the queue never exceeded its capacity.

## Failure trace: the lost wakeup

1. A consumer tests `if (queue_empty)` without holding the mutex, then calls `wait`.
2. Between the test and the wait, a producer pushes an item and signals. No thread is blocked yet, so the signal has no effect.
3. The consumer now sleeps on a non-empty queue and sees nothing until the next producer signals. If that was the last item, it sleeps forever, and shutdown hangs at `pthread_join`.
4. Fix: test the predicate and call `wait` while holding the mutex, in a `while` loop, and change the state under the same mutex. The wait's atomic release makes the gap impossible.

<details class="knowledge-check">
<summary>Why does the wait loop test the predicate again after waking, even though the producer only signals after adding an item?</summary>

The signal wakes the waiter but does not hand it the item. Before the waiter reacquires the mutex, another consumer can take it, or the wakeup can be spurious. Re-testing the predicate with the mutex held is the only way to know the state the thread needs actually exists. The `while` loop makes the code correct for any of these cases.

</details>

**Takeaway:** use condition variables as "sleep until the predicate over shared state is true": hold the mutex, loop on the predicate, change state before signaling, keep predicates separate, and give the queue a close path so shutdown never depends on one last signal.

## References

[^posix-wait]: The Open Group, [pthread_cond_wait, POSIX.1-2024](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_cond_wait.html), as retrieved: mutex must be locked by the caller; atomic release and block; mutex owned on return; Boolean predicate and spurious wakeups.
[^posix-signal]: The Open Group, [pthread_cond_broadcast and pthread_cond_signal, POSIX.1-2024](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_cond_broadcast.html), as retrieved: "unblock at least one" thread, scheduling policy chooses the order, may be called with or without the mutex ("predictable scheduling behavior" requires holding it), and no effect when no threads are blocked.
[^ostep-mesa]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 30 "Condition Variables," footers read as version 0.91, chapter-local pp. 8-9 (PDF pp. 353-354), the `if` versus `while` failure and Mesa semantics. Chapter 30 begins at PDF p. 346.
[^ostep-signal]: OSTEP ch. 30 (v0.91), chapter-local p. 5 (PDF p. 350), the tip on holding the lock while signaling, and the producer/consumer introduction.
[^ostep-pc]: OSTEP ch. 30 (v0.91), chapter-local p. 5 (PDF p. 350), the bounded buffer and the pipe as an in-kernel bounded buffer.
[^ostep-cover]: OSTEP ch. 30 (v0.91), chapter-local pp. 13-14 (PDF pp. 358-359), "Use while (not if)," spurious wakeups, and covering conditions.
