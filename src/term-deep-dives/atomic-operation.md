---
title: "Atomic operation"
description: "An operation other threads see as all-or-nothing; one atomic step does not make a multi-step rule safe."
readingTime: "8 min"
---

"Atomic" describes one operation: no other thread can observe it half done. It says nothing about the program around it. Two atomic steps in a row are still two steps, and another thread can run in between. Most atomic bugs are programs where every access was atomic and the rule they were supposed to enforce was not.

## What a single atomic step gives you

An atomic operation on one object is indivisible, and the C library lets you choose how much it also orders surrounding memory accesses. Three things are worth keeping apart:

- **Atomicity:** a load, store, or read-modify-write on one object is all-or-nothing. A fetch-and-add or an exchange is one step, not a load and a store.
- **Lock-freedom:** whether an atomic type is implemented with hardware instructions or with a hidden lock is a property of the type and the platform. The same type gives the same answer for all objects of that type, and a large struct may report `false`.[^deep-atomic-lockfree] Ask with `atomic_is_lock_free` or the `ATOMIC_*_LOCK_FREE` macros before assuming.
- **Ordering:** by default every atomic operation is sequentially consistent. A `seq_cst` load acts as an acquire, a store as a release, and a read-modify-write as both, and all `seq_cst` operations also share one total order. Weaker orders such as release and acquire give less. Mixing them in does not remove the total order among the `seq_cst` operations themselves, but the program as a whole is no longer guaranteed to behave as one sequentially consistent interleaving, so do not reason about it as if it were.[^deep-atomic-order]

<figure class="lesson-figure">
  <a href="/images/terms/atomic-operation.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/atomic-operation.svg" width="960" height="440" loading="lazy" alt="Two timelines of two threads incrementing a counter that starts at 0. With atomic load then atomic store, both threads load 0 before either stores, and both store 1, so the result is 1. With atomic fetch-add, each thread does one indivisible read-modify-write and the result is 2. A third panel shows a check that the balance is at least 10 followed by a separate subtract; both threads pass the check, both subtract, and the balance is minus 10." /></a>
  <figcaption>Every box is an atomic operation, yet the rule is broken whenever a decision and its update are separate steps. One read-modify-write, or a compare-and-swap loop, makes them one.</figcaption>
</figure>

## Experiment: atomic steps, broken rules

[atomic-operation.c](/examples/terms/atomic-operation.c) is C11 with POSIX threads. Barriers built from a mutex and condition variable fix each schedule, and the program is the same on every run. Experiments 2 and 3 are the core:

```c
int seen = atomic_load(&counter);        /* both threads hold a stale 0 here */
barrier2_wait(&loaded);
atomic_store(&counter, seen + 1);        /* each store is atomic; the sequence is not */

bool can_pay = atomic_load(&balance) >= 10;       /* the rule: never below zero */
barrier2_wait(&checked);
if (can_pay) atomic_fetch_sub(&balance, 10);      /* both threads pass the check */

int seen = atomic_load(&balance);                 /* the fix: CAS makes check+update one step */
while (seen >= 10)
    if (atomic_compare_exchange_weak(&balance, &seen, seen - 10)) break;
```

```text
1. lock-free here (the answer depends on type and platform): int yes, long long yes, pointer yes; ATOMIC_LLONG_LOCK_FREE = 2
2. two increments: atomic load then store gives 1; atomic_fetch_add gives 2
3. balance 10, two withdrawals of 10: atomic check then atomic subtract ends at -10; CAS loop ends at 0 (1 paid)
4. weak CAS retry loop, 2 x 20000 increments: total = 40000 (as expected)
5. release store / acquire load: reader saw the flag and then read payload 7 8 9
6. two threads exchange(slot, NULL): took the object = 1, freed it = 1, slot now empty
OK
```

I compiled it with Apple clang 21 at `-O0` and `-O2` with `-Wall -Wextra -Werror` and ran it on an Apple arm64 Mac. The output was byte-identical across three runs at `-O2` and a ThreadSanitizer build reported no warnings. It was not run on Linux, and line 1 would differ on other types or platforms.

Line 2 is the lost update. Both threads loaded 0 before either stored, so two increments gave 1, and `atomic_fetch_add` gave 2 because the read and the write were one step. Line 3 is the lesson of the definition. The rule "never go below zero" needs the check and the subtraction to be indivisible, and two separately atomic steps let both withdrawals pass the check. The balance ended at -10 without any data race. The CAS loop checks and updates as one step: on failure `seen` holds the fresh value and the loop checks it again, so exactly one withdrawal was paid.

## Retry loops and publication

A weak compare-and-swap may fail even when the values are equal, so it belongs in a loop. When it fails it reloads the expected value.[^deep-atomic-cas] Line 4 counts 40000 increments through such a loop, and the program caps retries so that a missing progress guarantee shows up as an error rather than a hang. Lock-free means some thread makes progress, not that every thread does.[^deep-atomic-progress]

Line 5 publishes a plain three-field object with a **release** store to a flag. The reader spins on an **acquire** load and reads the object only after seeing the flag value. That is the whole guarantee: if the acquire load reads the value the release store wrote, everything written before the store is visible after the load. It holds only when the reader actually sees that value or a later one in the release sequence.[^deep-atomic-order] The program does not run the broken variant, a relaxed flag, because that would be a data race on the payload and undefined behavior, which is not something a demonstration may rely on. Line 6 hands ownership off with `atomic_exchange`: of two threads that race to take a heap object from a slot, exactly one receives the pointer, and that thread frees it.

| Operation | One step? | Typical use | Does not do |
| --- | --- | --- | --- |
| `atomic_load`, `atomic_store` | Each one | Flags, publication | Make "load, compute, store" safe |
| `atomic_fetch_add` | Yes | Counters, tickets | Enforce a limit by itself |
| `atomic_compare_exchange_*` | Yes, may fail | Check-and-update loops | Guarantee a retry loop finishes |
| `atomic_exchange` | Yes | Take ownership | Protect a pointer you did not take |

## The reclamation trap

A shared pointer plus a reference count looks like an atomic design: load the pointer, then increment the count. But another thread may drop the last reference and free the block between the load and the increment, so the increment writes into freed memory. Replacing it with a compare-and-swap that refuses to go from zero fixes the resurrection of a dead object. It still cannot protect the access, because reading the counter inside a freed block is already a use-after-free. Safe reclamation needs a scheme that decides when the block can be freed, such as hazard pointers, epochs, or RCU, which defers the free until readers are known to be done.[^deep-atomic-rcu] The simpler fix is the one in line 6: only the thread that obtained the pointer by exchange may free it.

## Related ideas

[Atomics, memory order, and safe publication](/os/atomics-memory-order-and-safe-publication/) covers the orders and reclamation in more depth, and [Data races and happens-before](/os/data-races-and-happens-before/) explains why the unordered variant is undefined. When more than one variable has to change together, a [mutex](/notebook/mutex/) is usually simpler than an atomic scheme.

<details class="knowledge-check">
<summary>A rate limiter does `if (atomic_load(&tokens) > 0) { atomic_fetch_sub(&tokens, 1); allow(); }`. Every access is atomic. Under load it sometimes allows more requests than tokens. Why, and what is a minimal fix?</summary>

The check and the decrement are separate steps. With one token left, two threads can both see `tokens > 0`, and both decrement, so two requests are allowed for one token and the counter goes negative. Make the check and the update one step with a compare-and-swap loop: load `tokens`, stop if it is 0, otherwise try `compare_exchange_weak(&tokens, &seen, seen - 1)` and allow the request only if that succeeds. A mutex around the whole check-and-decrement works too.

</details>

## Takeaway

An atomic operation makes one access indivisible, not the rule that the access belongs to. Use read-modify-write or a compare-and-swap loop when a decision and its update must be one step, use release and acquire only when you can name the flag the reader observes, check lock-freedom instead of assuming it, and never read through a pointer you do not own.

## References

[^deep-atomic-lockfree]: cppreference.com, [atomic_is_lock_free (C)](https://en.cppreference.com/w/c/atomic/atomic_is_lock_free), as retrieved: the result is the same for all objects of the same type in a given execution, and the page's own example reports a struct type that is not lock-free. The `ATOMIC_*_LOCK_FREE` macros are listed on the same page. This is a reference summary of ISO C11, which is normative.
[^deep-atomic-order]: cppreference.com, [memory_order (C)](https://en.cppreference.com/w/c/atomic/memory_order), as retrieved: sequentially consistent ordering is the default; a `seq_cst` load acts as acquire, a store as release, and a read-modify-write as both, with one total order; release-acquire synchronization holds only if the load reads the value written by the store or a later value in the release sequence; the page notes that sequential consistency of the program as a whole is lost once non-`seq_cst` operations are mixed in, while the `seq_cst` operations keep their single total order.
[^deep-atomic-cas]: cppreference.com, [atomic_compare_exchange (C)](https://en.cppreference.com/w/c/atomic/atomic_compare_exchange), as retrieved: weak forms are allowed to fail spuriously, and the strong form is preferable when a weak one would otherwise need a loop it does not already have. [atomic_exchange](https://en.cppreference.com/w/c/atomic/atomic_exchange) is an atomic read-modify-write that returns the previous value.
[^deep-atomic-progress]: Progress definitions follow the standard literature, such as Herlihy and Shavit, *The Art of Multiprocessor Programming*, as cited by the existing atomics lesson; they are not taken from the supplied OSTEP PDF. This note did not re-read the book. OSTEP ch. 28 (v0.91, PDF pp. 316–321) covers compare-and-swap and fetch-and-add as hardware primitives; that citation is reused from the existing lesson.
[^deep-atomic-rcu]: Linux kernel documentation, [What is RCU?](https://docs.kernel.org/RCU/whatisRCU.html), as cited by the existing atomics lesson: separate removal and reclamation phases, with reclamation delayed until readers are known to be finished. Hazard pointers and epoch schemes are named here as other approaches in the literature and were not separately retrieved.
