---
title: "Data races and happens-before"
subtitle: "A data race is a defect in how threads touch memory. A race condition is a defect in the logic. You can have either without the other."
description: "Separate data races from race conditions, learn what creates a happens-before edge in POSIX threads and C11, and see why locking every access is not enough to make a multi-step decision correct."
readingTime: "9 min"
---

"Race" gets used for two different problems, and mixing them up leads to wrong fixes. One is about **memory access rules**: two threads touching the same location without ordering. The other is about **program logic**: the answer depends on timing. They need different tools, and a program can have one, both, or neither.

## Two kinds of race

The book introduces a **critical section** as code that accesses a shared resource and must not run concurrently in more than one thread, and a **race condition** as the situation where several threads enter it at roughly the same time and produce a surprising result.[^ostep-terms] That is the logic-level meaning. It also explains why an increment is not one step: it is a load, an add, and a store, so another thread can run in between.[^ostep-atomic]

C11 and POSIX use a narrower, formal notion. Two evaluations **conflict** if one writes a memory location and the other reads or writes it. A program has a **data race** if it contains two conflicting accesses in different threads, at least one of which is not atomic, and neither *happens-before* the other, so they are potentially concurrent. A data race makes the behavior of the program undefined.[^cppref] "Undefined" is not "a stale value sometimes": the compiler may assume it never happens and, for example, hoist a load out of a loop, so a thread waiting on a plain flag can spin forever.

| | Data race | Race condition |
| --- | --- | --- |
| Level | Memory model, language rules | Program logic and protocol |
| Definition | Unordered conflicting accesses in different threads, at least one non-atomic | Outcome depends on interleaving |
| Consequence | Undefined behavior in C and C++ | Wrong result, broken invariant |
| Survives locking every access? | No, locking orders the accesses | Yes, the logic can still be wrong |
| Typical tool | Thread sanitizer, review of ownership | Design: make the decision atomic |

## Happens-before

**Happens-before** is the ordering that makes one thread's writes visible to another's reads. It is built from rules, not wall-clock time. Within one thread, earlier statements are ordered before later ones. Between threads, an edge exists only through a synchronizing operation.

POSIX lists the functions that synchronize memory on every successful call, among them `pthread_create`, `pthread_join`, `pthread_cond_signal` and `pthread_cond_broadcast`, `sem_post` and `sem_wait`, and `fork`. Mutex locking synchronizes memory when it acquires, and unlocking synchronizes when it releases. `pthread_cond_wait` synchronizes when it releases and again when it re-acquires the mutex.[^posix-sync] That list does not publish your writes to every thread. An edge exists between a particular pair of operations, and you must be able to name the pair:

- an unlock and a later lock of the *same* mutex, so everything the first thread did in its critical section is ordered before what the second does after acquiring;[^cppref]
- the writes before `pthread_create` and the new thread's start, and the thread's last writes and a `pthread_join` that returns for it;
- a `sem_post` and the `sem_wait` that consumes that post, not any other waiter on another semaphore;
- a condition variable's signal and a waiter, only through the shared **predicate** that both sides read and write under the same mutex. The signal call alone is a wake-up hint, not a data channel.

Two consequences follow. First, a plain variable is safe to share when access is ordered by such an edge. A parent that writes a config struct and then calls `pthread_create` can let the child read it without further locking, because creation synchronizes. The same applies to results read after `pthread_join`. Second, a "volatile" or a hunch about the hardware is not an edge. Atomics with the right ordering are, and are covered in [Atomics, memory order, and safe publication](/os/#concurrency).

Also note what is allowed. Different threads may always access *different* memory locations concurrently with no synchronization requirement.[^cppref] Whether such locations share a cache line is a performance matter, not a correctness one, as the [cache lesson](/os/#memory) showed.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/race-condition-vs-data-race.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/race-condition-vs-data-race.svg" width="960" height="540" loading="lazy" alt="Two timelines for two threads. In the first, each thread locks, checks that the balance is at least 80, and unlocks; both see 100, so both then withdraw and the balance ends at negative 60. Every access held the mutex, so this is a race condition without a data race. In the second, thread 1 checks and updates in one critical section leaving 20, and thread 2 then sees 20 and declines; the unlock and subsequent lock order the sections. A note defines data race versus race condition." />
  </a>
  <figcaption>Figure 1. Every access is locked, and the result is still wrong. A data race and a race condition are different defects.</figcaption>
</figure>

## A race condition with no data race

The [example](/examples/os/check_then_act.c) models two withdrawals of 80 from a balance of 100. In the first version, each thread locks, reads the balance to decide, and unlocks; later it locks again and subtracts. Every access to `balance` is under the mutex, so there is no data race. A mutex-and-condition-variable rendezvous makes both threads finish their check before either updates, so the interleaving that is possible in production happens on every run here. The second version checks and subtracts within one critical section. Compiled with Apple clang on macOS, with the output identical on a second run and a ThreadSanitizer build reporting nothing:

```text
start balance 100, 2 threads each withdraw 80
check then act (forced interleave) balance= -60 succeeded=2 <- invariant broken
check and act in one section       balance=  20 succeeded=1 ok
```

ThreadSanitizer says the first version is data-race free, because it is. It cannot know that your intended invariant is "balance never below zero". Race detectors can flag an executed memory-ordering defect, but a clean run is not a proof of absence, and they do not find broken protocols, so design review has to.

## What to do about each

- **Data race:** make the access ordered. Protect shared mutable state with one mutex, hand off ownership through a queue, publish with an atomic, or avoid sharing. Treat it as a bug even if the test passes: the guarantee is gone, not weakened.
- **Race condition:** widen the critical section so the check and the action are one atomic step, or change the protocol. Examples are a compare-and-swap loop, a transaction, or a single owner thread that serializes decisions. Locks held per field do not give you a consistent view across fields.
- **Between components:** the same trap appears across processes and databases. A unique-constraint or conditional write is the equivalent of one critical section, as in [Locks and deadlocks](/system/learn/locks-and-deadlocks/).

## Failure trace: the shutdown flag

1. A worker loop reads `while (!stop) { do_work(); }` where `stop` is a plain `bool` that the main thread sets.
2. Under a debug build it works. With optimizations, the compiler may keep `stop` in a register because no ordered access tells it that another thread writes it.
3. The worker never exits, `pthread_join` hangs at shutdown, and the failure depends on compiler version and flags.
4. Fix: make `stop` a C11 atomic with acquire/release or relaxed semantics, since only the flag itself is communicated, or use a mutex and condition variable. A sanitizer can flag the original if a run actually executes both unsynchronized accesses; a clean run proves nothing about paths it did not execute.

<details class="knowledge-check">
<summary>Every access to a shared account is inside a mutex, but the balance goes negative. Is there a data race?</summary>

No. All conflicting accesses are ordered by the mutex, so the program is data-race-free and well defined. It still has a race condition: the check and the update were separate critical sections. The fix is to perform the check and the update in the same critical section.

</details>

**Takeaway:** a data race breaks the memory-model contract and is fixed by establishing happens-before. A race condition breaks your invariant and is fixed by making the whole decision atomic. Test for both, and do not assume a clean sanitizer run proves the logic is right.

## References

[^ostep-terms]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 26 "Concurrency: An Introduction," footers read as version 0.91, chapter-local pp. 9-10 (PDF pp. 292-293), critical section, race condition, indeterminate program, and mutual exclusion. Chapter 26 begins at PDF p. 284. The book's "race condition" is the logic-level term used here.
[^ostep-atomic]: OSTEP ch. 26 (v0.91), chapter-local p. 9 (PDF p. 292), "The Wish For Atomicity": the counter update as load, add, and store.
[^cppref]: cppreference.com, [Memory model (C)](https://en.cppreference.com/w/c/language/memory_model), "Threads and data races": conflicting evaluations, data race definition, undefined behavior, and the mutex synchronizes-with/happens-before note. This summarizes ISO C11 section 5.1.2.4; the standard is the normative source.
[^posix-sync]: The Open Group, [POSIX.1-2024 Base Definitions, section 4.15.2 "Memory Synchronization"](https://pubs.opengroup.org/onlinepubs/9799919799/basedefs/V1_chap04.html), as retrieved: lists the functions that synchronize memory, including thread creation and join, mutex lock and unlock, condition variable wait, signal and broadcast, semaphores, and `fork`.
