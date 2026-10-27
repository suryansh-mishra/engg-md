---
title: "Concurrent collections and compound actions"
subtitle: "A concurrent map makes each call thread-safe, not each sequence of calls. Use the atomic compound methods, keep their callbacks short and map-free, and read iterators and size as estimates."
description: "Show with a forced interleaving that get-then-put loses an update on ConcurrentHashMap, repair it with merge and computeIfAbsent under their documented callback constraints, and compare weakly consistent, fail-fast and copy-on-write iteration."
readingTime: "15 min"
---

Swapping a `HashMap` for a `ConcurrentHashMap` is the most common concurrency "fix" in Java, and it fixes less than it appears to. The map's own invariants, its table and bins, become safe. Your *program's* invariants, "count each word once per call" or "create the expensive value once per key", live in the sequence of calls you make, and the map cannot see sequences. This lesson makes that concrete with two broken classes that pass any single-threaded test, shows the documented atomic methods that repair them, states the exact constraints on the functions you pass to them, and then covers the three iteration guarantees you meet in practice.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/concurrent-collections-and-compound-actions.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/concurrent-collections-and-compound-actions.svg" width="960" height="540" loading="lazy" alt="Left: two threads each calling get, both seeing nothing, each then calling put 1, so the final count is 1; beside it the merge version where one atomic call per thread yields 2. Middle: a ConcurrentHashMap with a callback box listing allowed and forbidden contents: short and simple allowed, modifying the map forbidden, other updates may block. Right: three iterator behaviors side by side: fail-fast ArrayList throwing, weakly consistent map iterator, and copy-on-write snapshot." /></a>
  <figcaption>Figure 1. Left: two correct calls make an incorrect sequence; merge is one call. Middle: what a callback may do. Right: three iterator contracts.</figcaption>
</figure>

## What the map guarantees, and what it does not

`ConcurrentHashMap` offers "full concurrency of retrievals and high expected concurrency for updates", and the documentation specifies a visibility rule in happens-before terms: "an update operation for a given key bears a happens-before relation with any (non-null) retrieval for that key reporting the updated value."[^chm] Retrievals "generally do not block, so may overlap with update operations" and reflect "the most recently completed update operations holding upon their onset."[^chm] For aggregate operations such as `putAll` and `clear`, concurrent retrievals "may reflect insertion or removal of only some entries."[^chm] None of this makes two calls one operation. The class also rejects nulls: "this class does not allow null to be used as a key or value," which removes the ambiguity of `get` returning null for "absent" or "mapped to null". The test `concurrentMapRejectsNullKeysAndValues` shows both `put(null, "v")` and `put("k", null)` throwing `NullPointerException`.

## Broken: every call is safe, the sequence is not

`CheckThenActMaps` wraps a `ConcurrentHashMap` and has two compound methods. The first is the classic read-modify-write:

```java
public void increment(String key) {
    Integer current = counts.get(key);
    betweenCheckAndAct.run();
    counts.put(key, current == null ? 1 : current + 1);
}
```

The trace, with the hook turned into a two-party `CyclicBarrier` so both threads have read before either writes:

1. Threads A and B each call `increment("k")`; both `get` returns `null`.
2. The barrier releases both. A puts 1; B puts 1.
3. `count("k")` is 1, not 2.

The second is check-then-create:

```java
public Object getOrCreate(String key, Function<String, Object> factory) {
    Object existing = registry.get(key);
    if (existing != null) {
        return existing;
    }
    Object created = factory.apply(key);
    betweenCheckAndAct.run();
    registry.put(key, created);
    return created;
}
```

With the same barrier, both threads find the key absent, *both* run the factory, and each returns its own object: the test asserts two creations and two different objects for one key. If the factory opens a connection or starts a thread, that is a leaked resource. Both tests are `@RepeatedTest(50)` in one Maven execution, with 20-second timeouts, and the barrier waits are bounded by five seconds, so a wrong expectation fails instead of hanging. There is no data race here: every `get` and `put` is a properly ordered, atomic call. The defect is a race condition, exactly the check-then-act shape from the [earlier lesson](/java-lld/race-conditions-check-then-act-and-read-modify-write/).

## Fixed: one atomic call per key

The documented repair is to hand the whole decision to the map. `CompoundActions` uses two methods:

```java
public void count(String word) {
    counts.merge(word, 1, Integer::sum);
}

public V getOrCreate(K key) {
    return entries.computeIfAbsent(key, factory);
}
```

For `merge`, the API says "the entire method invocation is performed atomically." For `computeIfAbsent`: "The entire method invocation is performed atomically. The supplied function is invoked exactly once per invocation of this method if the key is absent, else not at all."[^chm] So two racing threads produce one creation: the test `computeIfAbsentRunsTheFactoryOnceAndSharesTheResult` has both threads rendezvous at a barrier, asserts the counter shows exactly one factory run and that both callers got the *same* object, fifty times. `mergeCountsEveryIncrementFromManyThreads` runs four threads times 10,000 increments over two keys and asserts 20,000 each and a total of 40,000 after all tasks have finished.

## The callback constraints

These methods hold something for the duration of your function, and the specification tells you what that costs: "Some attempted update operations on this map by other threads may be blocked while computation is in progress, so the computation should be short and simple."[^chm] Three rules follow directly from the documentation:

- **Short and simple.** Other updates may be blocked while it runs. A callback that performs I/O, takes another lock, or waits on a future can stall every writer that hits the same part of the table. The `HitStats` class in the [atomics lesson](/java-lld/atomics-cas-and-retry-loops/) passes `k -> new LongAdder()` for this reason.
- **Must not modify this map.** For `computeIfAbsent` and `compute`: "The mapping function must not modify this map during computation." For `merge`, it "must not attempt to update any other mappings of this Map."[^chm] Calling back into the same map from the function is the forbidden case, so `computeIfAbsent(a, k -> map.computeIfAbsent(b, ...))` is out.
- **Recursion may fail or never finish.** `IllegalStateException` is documented "if the computation detectably attempts a recursive update to this map that would otherwise never complete",[^chm] which is a best-effort check, not a guarantee, so the rule is to avoid it. This repository deliberately does not run a recursive example, since the failure mode includes a hang.

If the function throws, the API says the mapping is left unchanged (`merge`) or unestablished (`computeIfAbsent`), so a failed factory does not leave a half-created entry, but it does propagate to the caller.[^chm] Compound actions that span *two* keys are out of reach: no single-key method can move value between two entries atomically. For that you need a lock around the whole operation or a single immutable snapshot of the state.

## Iteration: three contracts

The same loop behaves three different ways depending on the collection, and the test `concurrentMapIteratorToleratesChangesButArrayListIteratorFailsFast` plus `copyOnWriteIteratorIsASnapshotOfTheMomentItWasCreated` pin each down.

| Collection | Iterator contract | What the test shows |
| --- | --- | --- |
| `ArrayList` | Fail-fast, best effort: throws `ConcurrentModificationException` on structural change | Adding during the loop throws |
| `ConcurrentHashMap` | Weakly consistent: reflects the table "at some point at or since the creation" of the iterator; never throws CME; one thread at a time | Adding during iteration does not throw; at least the three original keys visited |
| `CopyOnWriteArrayList` | Snapshot of the array at creation; never reflects later changes | Loop adds two elements; the iterator still sees exactly the two original ones; list ends with 4 |

The sources: `ArrayList`'s iterators are "fail-fast ... on a best-effort basis", and the documentation warns "it would be wrong to write a program that depended on this exception for its correctness".[^arraylist] The map's iterators "do not throw ConcurrentModificationException" and "are designed to be used by only one thread at a time."[^chm] `CopyOnWriteArrayList` is described as "ordinarily too costly, but may be more efficient than alternatives when traversal operations vastly outnumber mutations", and its snapshot iterator "will not reflect additions, removals, or changes to the list since the iterator was created."[^cowal] I take no timing measurement here, so the "too costly" statement stays the documentation's, not mine. The general rule for the whole package is that weakly consistent iterators "are guaranteed to traverse elements as they existed upon construction exactly once, and may (but are not guaranteed to) reflect any modifications subsequent to construction."[^pkg]

Aggregate status methods follow suit: for `size`, `isEmpty` and `containsValue`, the results "are typically useful only when a map is not undergoing concurrent updates", and otherwise "reflect transient states that may be adequate for monitoring or estimation purposes, but not for program control."[^chm] That is why `WordCounts` names its total `totalWhenQuiescent()`, and the test calls it only after every writer finished.

## Edge cases

- Atomic `merge` with a function returning null removes the key; do not use null as a "no value" signal unless you mean removal.
- `getOrDefault` followed by `put` is the same bug as `get` then `put`; the check-then-act shape does not care which read method you use.
- A weakly consistent iterator may miss entries added during traversal. If you need a consistent view, take a snapshot copy under a lock or use an immutable map in an atomic reference.
- A concurrent map does not make *values* thread-safe. A `ConcurrentHashMap<String, List<String>>` holding `ArrayList`s still needs the lists protected.

| Choice | Strength | Cost |
| --- | --- | --- |
| `HashMap` behind one lock | Any compound operation, any invariant across keys | One lock for all readers and writers |
| `ConcurrentHashMap` with `merge` or `compute*` | Atomic per-key updates; mostly non-blocking reads | Callbacks constrained; no cross-key atomicity |
| `ConcurrentHashMap` with get-then-put | Looks fine | Lost updates; duplicate creation |
| `CopyOnWriteArrayList` | Interference-free traversal | Whole-array copy on every write |

## Exercise

You keep balances in `ConcurrentHashMap<String, Long>` and need `transfer(from, to, amount)` that never creates or destroys money and never lets a balance go below zero. Acceptance criteria: explain why two `merge` calls are not enough; propose a correct design; name what your design makes unnecessary; and describe a test, with a barrier and no sleeps, that interleaves a transfer with a total-balance read.

<details class="knowledge-check">
<summary>Why are two merges insufficient, and what is a correct design?</summary>

Each `merge` is atomic for its own key, but the pair is not: between the debit and the credit, another thread can read a total that is short by `amount`, and a crash or exception between them destroys money. The no-negative rule is a check-then-act across one key and the debit, and also cannot be enforced by a plain `merge` that always subtracts. Correct designs: guard every transfer and every total read with one lock (or ordered per-account locks, as in the lock-ordering lesson) so the pair is atomic; or hold the whole map as one immutable snapshot behind an `AtomicReference` and swap it with a pure compare-and-set loop. Either makes the concurrent map's per-key atomicity unnecessary for this invariant. The test starts a transfer whose hook, placed between debit and credit in the broken version, waits on a barrier with a reader that sums all balances, and asserts the broken version reads a total short by `amount` while the locked version never does; the reader's sum is meaningful only because it runs under the same lock, since `ConcurrentHashMap` aggregate reads are estimates.

</details>

**Takeaway:** a concurrent collection makes each call safe, not each sequence; express the sequence as one `merge` or `compute*` call with a short, map-free function, or protect it with a lock, and treat iterators and `size()` as estimates.

Evidence: [CompoundActions.java](/examples/java-lld/src/main/java/lld/m08/concurrentcollectionsandcompoundactions/CompoundActions.java) and the broken [CheckThenActMaps.java](/examples/java-lld/src/main/java/lld/m08/concurrentcollectionsandcompoundactions/demo/CheckThenActMaps.java). Run `mvn -Dtest='lld.m08.concurrentcollectionsandcompoundactions.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 154 tests, 0 failures; three forced-interleaving tests are `@RepeatedTest(50)`. Limitations: recursive `computeIfAbsent` is described from the API and deliberately not run; no performance measurement of copy-on-write or concurrent maps was taken. Related: [blocking queues, semaphores and backpressure](/java-lld/blocking-queues-semaphores-and-backpressure/) and the system-design view in [locks and deadlocks](/system/learn/locks-and-deadlocks/).

## References

[^chm]: JDK 21 API, [`ConcurrentHashMap`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html): concurrency of retrievals and updates; happens-before for a keyed update and a retrieval that reports it; aggregate operations may reflect partial changes; iterators do not throw `ConcurrentModificationException` and are for one thread at a time; size and similar are for estimation, not control; no null keys or values; `compute`, `computeIfAbsent` and `merge` atomicity, "short and simple", must not modify the map, recursive-update `IllegalStateException`, exception leaves the mapping unchanged or unestablished.
[^arraylist]: JDK 21 API, [`ArrayList`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ArrayList.html): not synchronized; iterators are fail-fast on a best-effort basis and should be used only to detect bugs.
[^cowal]: JDK 21 API, [`CopyOnWriteArrayList`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CopyOnWriteArrayList.html): every mutative operation copies the array; "ordinarily too costly"; the snapshot iterator never throws `ConcurrentModificationException` and does not reflect later changes.
[^pkg]: JDK 21 API, [`java.util.concurrent` package summary, "Weakly consistent" iterators](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/package-summary.html): traverse elements as they existed upon construction exactly once; may reflect later modifications; never throw `ConcurrentModificationException`.
