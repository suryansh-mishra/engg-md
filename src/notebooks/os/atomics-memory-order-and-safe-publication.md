---
title: "Atomics, memory order, and safe publication"
subtitle: "How to share a value between threads without a lock, what release and acquire actually guarantee, and what lock-free does and does not promise."
description: "Use C11 atomics for safe publication and compare-and-swap loops, choose memory orders deliberately, separate atomicity of one word from atomicity of an operation, and understand why lock-free structures need safe memory reclamation."
readingTime: "10 min"
---

Locks are not the only way to share data. If threads exchange a single flag, counter, or pointer, atomic operations can be simpler and faster than a mutex. They are also where mistakes become subtle, so this lesson keeps to a small set of patterns that are easy to reason about.

## What an atomic gives you

An atomic operation on a variable cannot be observed half-done, and concurrent atomic accesses to the same variable are not a data race. That is all **atomicity** means. Hardware provides the building blocks: the book describes test-and-set, compare-and-swap, load-linked/store-conditional, and fetch-and-add as the instructions that make locks possible.[^ostep-prims] C11's `<stdatomic.h>` exposes portable versions.

**Ordering** is a separate question: what other memory operations become visible, and when. C lets you choose a memory order for each atomic operation:[^cppref-order]

| Order | Guarantee | Typical use |
| --- | --- | --- |
| `memory_order_relaxed` | Atomicity of this operation, and a consistent order of operations on this one variable; no ordering of other accesses | Statistics counters, and the retry reads inside a CAS loop |
| `memory_order_release` (store) | Earlier reads and writes in this thread cannot move after the store | Publishing data |
| `memory_order_acquire` (load) | Later reads and writes in this thread cannot move before the load | Consuming published data |
| `memory_order_seq_cst` | A load acts as acquire, a store as release, a read-modify-write as both, plus a single total order of all seq_cst operations | The default; use it unless you can justify weaker |

When an acquire load reads the value written by a release store (or by a read-modify-write in that store's release sequence), everything the writer did before the store is visible to the reader after the load. This is the same guarantee that a mutex provides when it is released by one thread and acquired by another.[^cppref-order] The Linux kernel documentation describes acquire and release as one-way barriers that should almost always be used in pairs.[^kernel-barriers] A release that no acquire ever observes, or an acquire on a different variable, still keeps each variable's own operations consistent, but it creates no cross-thread happens-before edge, so it publishes nothing.

C atomics are also not necessarily lock-free. Whether an operation on a given type is implemented without a lock depends on the type and platform; `atomic_is_lock_free` and the `ATOMIC_*_LOCK_FREE` macros report it.[^cppref-cas] The atomicity and ordering rules above hold either way, but progress and signal-handler suitability do not.

## Safe publication

The most useful and least risky pattern is **publish an immutable object**:

1. Build the object completely with ordinary writes. No other thread knows it exists yet.
2. Store its pointer into an atomic variable with release ordering.
3. Readers load the pointer with acquire ordering. If it is non-null, they may read all fields with plain loads.
4. To change the configuration, build a new object and publish a new pointer. Never edit a published object.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/atomic-publication-cas.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/atomic-publication-cas.svg" width="960" height="540" loading="lazy" alt="A writer thread performs plain writes to build an object, then a release store publishes a pointer. A reader thread's acquire load sees the pointer and then reads the whole object with plain reads, linked by a dashed synchronizes-with arrow. Below, a compare-and-swap loop for a running maximum, a box stating that lock-free does not mean starvation-free and that CAS makes one word atomic rather than a multi-step operation, and a note on safe reclamation of removed nodes." />
  </a>
  <figcaption>Figure 1. A release store and a matching acquire load make the object's plain writes visible.</figcaption>
</figure>

The [example](/examples/os/atomic_publish.c) uses three reader threads that wait for the pointer. Each then checks the version, array, and string in the struct, all read without a lock. Waiting for another thread is a spin with `sched_yield` and a five-second deadline, after which the program exits with an error; the CAS retry loop in demo 2 has its own retry cap. The program also exits nonzero if any demo's invariant fails (readers see an incomplete config, the CAS maximum differs from the serial one, or the two-step observer does not see the half-applied pair). Output:

```text
demo 1: 3 of 3 readers saw a fully built config after the acquire load
demo 2: CAS maximum over 40000 values = 999968, serial maximum = 999968 (match)
demo 3: both updates atomic, but the observer saw a+b = 990 in between (after: 1000)
```

These came from Apple clang on macOS arm64, with repeated runs giving the same lines, exit status 0, and a ThreadSanitizer build reporting no races. A scratch copy with a deliberately wrong expected version exited 1 and printed the failed demo, which shows the invariant checks can fail. Passing on one machine does not prove the orderings are right. On x86, release/acquire is nearly free and some mistakes stay hidden, so the real argument is the happens-before reasoning, which is why the roles of release and acquire are spelled out in the code. If the pointer were stored with `memory_order_relaxed`, the program would have a data race on the struct fields and a compiler or CPU could expose a half-built object. A plain, non-atomic pointer would be a data race too. `volatile` is not a substitute for atomics in C.[^cppref-order]

## Compare-and-swap loops

Compare-and-swap writes `desired` only if the variable still equals `expected`, and otherwise reports the current value.[^cppref-cas] A running maximum fits it well: load the current value, stop if the new value is not larger, then try to swap, and on failure retry with the reloaded value. Demo 2 runs four threads over 40,000 values and matches a serial computation.

Details that matter:

- `atomic_compare_exchange_weak` may fail spuriously even when the values are equal, so it belongs in a loop; consequently a failed weak CAS does not always mean another thread succeeded. `strong` does not fail spuriously but can be slower on some hardware.[^cppref-cas]
- The check-and-store pair is only one operation if the whole decision depends on one word. If a decision depends on two words, one CAS cannot protect it.
- A CAS compares **bit patterns**. If a value goes A, B, A between your read and your CAS, the CAS succeeds although the state changed. That is the ABA problem, and it hurts most with pointers whose nodes are freed and reused.

## CAS and atomics are not whole-operation atomicity

Demo 3 moves 10 units between two accounts with `fetch_sub` on one and `fetch_add` on the other. Each call is atomic and there is no data race, but the pair is not. A handshake forces an observer to run between them and it reads a total of 990 instead of 1000. For an invariant over several variables, use a mutex, or combine the state into one object and publish or CAS a pointer to it.

## Lock-free is not starvation-free

The usual definitions: an operation is **lock-free** if, whenever threads are running it, some thread's operation completes in a finite number of system-wide steps, so the system as a whole keeps making progress. It gives no bound on any one thread. An operation is **wait-free** if every thread finishes in a bounded number of its own steps. A CAS retry loop built on a lock-free strong CAS is typically lock-free: when the strong CAS fails, it is because another thread's update succeeded. A weak CAS can fail spuriously with no other thread having succeeded, so a loop on it is lock-free only if you also assume the implementation does not let spurious failures repeat forever, which the language does not promise by itself. Yet one unlucky thread can fail repeatedly. So lock-free does not mean fair, does not mean starvation-free, does not mean fast under heavy contention, and does not mean simple.[^herlihy]

## Safe memory reclamation

A lock-free structure that removes nodes has a second problem. After you unlink a node, another thread may still hold a pointer to it. Freeing it immediately causes use-after-free, and reusing it creates ABA. Real solutions defer the free: hazard pointers, epoch-based schemes, reference counts, or read-copy-update, in which a reclaimer waits until all pre-existing readers have finished.[^rcu] Reference counts need care: a reader that loads a raw pointer and *then* increments the count can race with the last owner freeing the node, so acquiring a reference must itself be made safe (for example, under a lock, or with a hazard pointer). A CAS that refuses to increment a zero count is not enough on its own: if the control block may already be freed when the CAS runs, the CAS itself is a use-after-free. It works only if that counter lives in a separately retained control block, as with a weak-reference scheme, that stays valid while any raw pointer to it can still be loaded. This is why lock-free linked lists and queues are best left to a reviewed library. In ordinary application code, publishing one immutable object by pointer, with its retirement handled by a clear rule such as "free after joining the readers", is a much better trade.

## Failure trace: the half-published object

1. A writer allocates a config, stores the pointer in a global with a plain assignment, and then fills in the fields. Or it fills them first but publishes with `memory_order_relaxed`.
2. A reader sees the non-null pointer and reads `limits[3]`. It gets zero, or a stale value.
3. With plain assignment, this is a data race, so the behavior is undefined. With relaxed ordering, the pointer itself is atomic, but nothing orders the field writes before it.
4. The fix is a release store after the fields are complete and an acquire load before reading them, or simply a mutex around both sides.

<details class="knowledge-check">
<summary>A thread does <code>fetch_add</code> on a relaxed atomic counter, then reads a plain variable that another thread wrote before its own relaxed <code>fetch_add</code>. Is the plain read safe?</summary>

No, not as written. Relaxed atomics give atomicity but no ordering between other accesses, so the plain variable is not synchronized and this is a data race. Switching the writer's operation to release and the reader's to acquire fixes it only if the reader's operation actually observes the writer's (or a value in its release sequence). If the reader's `fetch_add` happens to execute *before* the writer's, there is no edge, and the reader must not touch the plain variable. So the reader has to check the value it got, for example by testing a flag or count, and read the data only when it shows the writer has gone first. Or protect the variable with a mutex.

</details>

**Takeaway:** prefer to publish one immutable object with a release store and read it with an acquire load, keep seq_cst unless you can justify weaker orders, remember that CAS makes one word atomic rather than a multi-step operation, and do not claim lock-free until you have a safe plan for freeing memory.

## References

[^ostep-prims]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 28 "Locks," footers read as version 0.91, chapter-local pp. 7-12 (PDF pp. 316-321), test-and-set, compare-and-swap, load-linked/store-conditional, and fetch-and-add. Chapter 28 begins at PDF p. 310.
[^cppref-order]: cppreference.com, [memory_order (C)](https://en.cppreference.com/w/c/atomic/memory_order), as retrieved: definitions of relaxed, acquire, release, and seq_cst; release-acquire ordering; mutexes as release-acquire synchronization; `volatile`. This is a reference summary of the ISO C11 memory model, not the standard text.
[^cppref-cas]: cppreference.com, [atomic_compare_exchange (C)](https://en.cppreference.com/w/c/atomic/atomic_compare_exchange), as retrieved: reload of `expected` on failure and spurious failure of the weak forms. The `atomic_is_lock_free` and `ATOMIC_*_LOCK_FREE` names appear in the same reference index; their own pages were not separately retrieved, and the standard is the normative source for what they guarantee.
[^kernel-barriers]: Linux kernel documentation, [Linux kernel memory barriers](https://docs.kernel.org/core-api/wrappers/memory-barriers.html) (docs.kernel.org, Linux 7.3.0 build as retrieved), implicit varieties: ACQUIRE and RELEASE operations.
[^herlihy]: Progress definitions follow the standard literature, for example Maurice Herlihy and Nir Shavit, *The Art of Multiprocessor Programming*, on lock-free and wait-free progress. They are not taken from the supplied OSTEP PDF.
[^rcu]: Linux kernel documentation, [What is RCU?](https://docs.kernel.org/RCU/whatisRCU.html) (docs.kernel.org, Linux 7.3.0 build as retrieved), removal and reclamation phases and how a reclaimer knows readers are done.
