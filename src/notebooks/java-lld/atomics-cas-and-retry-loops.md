---
title: "Atomics, compare-and-set and retry loops"
subtitle: "An atomic variable makes one memory location's update indivisible. Anything involving two variables needs a single immutable snapshot, and a retry loop is only safe if its function can be run again without side effects."
description: "Use AtomicReference and compareAndSet to update an immutable pair lock-free, see why two atomics cannot protect an invariant, when a stale compare-and-set succeeds (ABA), and why LongAdder.sum is not an atomic snapshot."
readingTime: "16 min"
---

An atomic variable is the smallest unit of correct sharing: one location whose read-modify-write is a single indivisible step. That is powerful, and it is also a trap, because the invariants that matter in real classes usually span *two* fields, and no number of individually atomic fields adds up to an atomic pair. This lesson shows the broken version, the repair (put the whole state in one immutable object behind one reference), the retry loop that applies it, and the three places where atomics bite: side effects in the update function, ABA, and statistics counters that are not snapshots.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/atomics-cas-and-retry-loops.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/atomics-cas-and-retry-loops.svg" width="960" height="540" loading="lazy" alt="Left: two atomic integers low and high, with a writer updating low then pausing before high, and a reader between the writes seeing low 10 and high 5. Middle: a compare-and-set loop with read current, compute next, compareAndSet, and a retry arrow, with a note that the compute step must be pure. Right: an ABA timeline where a reference goes A to B to A and a compare-and-set against A still succeeds, while a stamped reference rejects it; plus a LongAdder with cells and a sum that is not a snapshot." /></a>
  <figcaption>Figure 1. Left: two atomics, one broken pair. Middle: the retry loop and its purity rule. Right: ABA and the adder snapshot caveat.</figcaption>
</figure>

## What the atomic classes promise

The package describes itself as "a small toolkit of classes that support lock-free thread-safe programming on single variables."[^pkg] The phrase *on single variables* is the whole lesson in four words. Each operation on an `AtomicReference` is atomic and carries volatile-style memory effects: `compareAndSet` is specified "with memory effects as specified by VarHandle.compareAndSet", and it "atomically sets the value to newValue if the current value == expectedValue", returning `false` when "the actual value was not equal to the expected value."[^atomicref] Note `==`: for references that is identity, a fact that matters in the ABA section.

## Two atomics do not make an invariant

`TwoAtomicsInterval` keeps `low` and `high` in two `AtomicInteger`s with the invariant `low ≤ high`. A shift moves both:

```java
public void shiftUp(int delta) {
    low.addAndGet(delta);
    betweenWrites.run();
    high.addAndGet(delta);
}
```

Each `addAndGet` is atomic. The pair is not. The trace, with the hook forcing the interleaving:

1. The interval is (0, 5). The writer executes `low.addAndGet(10)`, so `low` is 10.
2. The writer pauses in the hook, after signalling a latch; the reader runs.
3. The reader reads `low == 10` and `high == 5`: `low > high`, a state no whole shift ever produces.
4. The writer resumes and `high` becomes 15.

The test `readerBetweenTwoAtomicWritesSeesLowAboveHigh` forces this with two latches, no sleeps, and asserts the broken values 10 and 5 under `@RepeatedTest(50)`, then that the writer finishes with `high == 15`. This is a race condition with no data race, in the vocabulary of the [memory-model lesson](/java-lld/the-java-memory-model-in-practice/): every access is a synchronization action, and the logic is still wrong.

## The repair: one immutable snapshot

Put the invariant in the type, and put the whole value behind one reference. `RangeTracker` tracks the smallest and largest value seen:

```java
public record Range(int min, int max) {
    public Range {
        if (min > max) {
            throw new IllegalArgumentException("min > max");
        }
    }

    Range include(int value) {
        if (value >= min && value <= max) {
            return this;
        }
        return new Range(Math.min(min, value), Math.max(max, value));
    }
}
```

The compact constructor enforces the invariant at construction, so no `Range` object can ever violate it, and readers who call `range()` receive an immutable snapshot, internally consistent whenever they read it. Updates swap the reference with a retry loop:

```java
public int record(int value) {
    int attempts = 0;
    while (true) {
        attempts++;
        Range current = ref.get();
        Range next = current.include(value);
        if (next == current || ref.compareAndSet(current, next)) {
            return attempts;
        }
        failedAttempts.incrementAndGet();
    }
}
```

Read the loop as a claim about the state: "if nobody changed the reference since I read it, replace it with my computed next state". If another thread's update won, `compareAndSet` fails, and the loop re-reads and recomputes from the newer state. A thread retries only because another thread's update *succeeded*, so some thread always makes progress; this is the usual meaning of **lock-free**, as opposed to wait-free, in which every thread finishes in a bounded number of steps. That classification is my analysis of this loop; the API says only that the classes "support lock-free thread-safe programming on single variables."[^pkg] The test runs four threads times 20,000 seeded updates with a barrier start and 20-second bounds, and checks `min ≤ max`, both inside 0..999, and, because the seeds are fixed, that the extremes 0 and 999 were reached. Nothing in the test depends on timing.

## Purity: the update function may run more than once

The convenient form `ref.updateAndGet(f)` hides the loop, and its documentation states the contract plainly: the function "should be side-effect-free, since it may be re-applied when attempted updates fail due to contention among threads."[^atomicref] A function that increments a counter, appends to a log, or sends a message will do so once per *attempt*, not once per update. The test `updateFunctionIsReappliedWhenAnotherWriterWinsTheRace` makes the first attempt lose deliberately by setting the reference to 100 from inside the function. It then shows that the function ran twice, and the result is 101. A pure function is harmless to repeat; an impure one is a bug that only appears under contention. Keep the computation a pure function of its argument and do effects *after* the successful swap.

## ABA

`compareAndSet` compares by `==`. It cannot tell "nothing happened" from "something happened and then happened in reverse". If the reference goes A to B and back to A between your read and your CAS, the CAS succeeds. The test `compareAndSetCannotSeeAnAbaChangeButAStampCan` does exactly that: another thread sets B then A, and the first thread's `compareAndSet(A, C)` returns `true`. `AtomicStampedReference` pairs the reference with an integer stamp that "may be used for example, to represent version numbers corresponding to series of updates",[^pkg] and its `compareAndSet` requires "the current reference is == to the expected reference and the current stamp is equal to the expected stamp."[^asr] In the test the stamp moved from 0 to 2, so the stamped CAS returns `false`.

When does ABA actually matter? When the *meaning* of the reference matters beyond its value: a recycled node in a lock-free stack, a pointer whose referent was freed and reallocated. With immutable snapshots like `Range`, A-B-A leaves an identical state, so a successful CAS is correct. That is a design reason to prefer immutable snapshots; it is not a reason to skip the thinking.

## `LongAdder`: statistics, not control flow

For a counter that many threads update and few read, `LongAdder` spreads increments across internal cells. The API says it is "usually preferable to AtomicLong when multiple threads update a common sum that is used for purposes such as collecting statistics, not for fine-grained synchronization control", and expects higher throughput under high contention at the cost of space.[^adder] I am not repeating a speed claim as a measurement; this lesson takes none. The correctness caveat is the one that matters: `sum()` "is NOT an atomic snapshot; invocation in the absence of concurrent updates returns an accurate result, but concurrent updates that occur while the sum is being calculated might not be incorporated."[^adder] So a `sum()` read while writers run is an estimate; do not use it to decide whether a limit is exceeded. `HitStats` uses it correctly: four threads each call `hit("home")` 25,000 times, the test joins all of them, and only then asserts `sum("home") == 100_000`.

`HitStats` holds a `ConcurrentHashMap<String, LongAdder>` and creates adders with `computeIfAbsent(key, k -> new LongAdder())`. That matches the API's own example and its constraints: the function runs once if the key is absent, "should be short and simple", and "must not modify this map during computation."[^chm]

| Approach | Atomic for | Fails when |
| --- | --- | --- |
| Several `AtomicInteger` fields | Each field alone | The invariant spans fields |
| `AtomicReference` to an immutable snapshot | The whole state | Update function has side effects |
| `AtomicStampedReference` | Value plus version | You skip it where identity recycling occurs |
| `LongAdder` | Contended counting | You treat `sum()` as exact during updates |
| A lock around everything | Any size of invariant | Contention, deadlock risk, held-across-call hazards |

## Edge cases

- A failed CAS can be returned or counted but never ignored; `RangeTracker` exposes `failedAttempts()`, useful for noticing contention in a test.
- `weakCompareAndSet` on `AtomicReference` is deprecated because it "has plain memory effects but the method name implies volatile memory effects"[^atomicref]; use the documented `compareAndSet` unless you have read `VarHandle`'s modes.
- Atomic classes are "poor choices for hash table keys" because they are mutated and define no `equals` or `hashCode`.[^pkg]
- Unbounded retry under extreme contention can burn CPU; the repository's loop is not bounded because every failure means another thread succeeded, but a loop whose function is slow makes the window for failure wider.

## Exercise

Extend `RangeTracker` to also count the samples it has recorded, exposing `count()` alongside `range()`. Acceptance criteria: a reader must never see a count that disagrees with the range, for example a count of 0 with a range wider than one point; no lock; the update function stays pure; and a forced-interleaving test, with latches and no sleeps, shows that a version using a separate `AtomicLong` for the count lets a reader see a range already widened while the count is still old.

<details class="knowledge-check">
<summary>How do you add a count safely, and what does the failing version look like?</summary>

Put the count into the immutable snapshot: `record Stats(int min, int max, long count)` with the invariant in the compact constructor, and `include` returning `new Stats(min', max', count + 1)` every time, even when the range is unchanged. That removes the `next == current` shortcut, because the state changes on every sample, so the loop now always allocates; that cost is the price of an atomic pair. The failing version keeps `AtomicReference<Range>` and a separate `AtomicLong count`; the writer does `ref.compareAndSet` then `count.incrementAndGet()`. A hook between the two (a latch pair, as in `TwoAtomicsInterval`) lets the reader observe the new range with the old count, which proves the two atomics are not a unit. The snapshot version has no gap between the two updates, so the same kind of test finds nothing to pause between: the reader sees either the old (range, count) pair or the new one.

</details>

**Takeaway:** an atomic protects one variable; when an invariant spans two, put the whole state in one immutable object behind one `AtomicReference`, keep the retry function pure, and treat `LongAdder.sum()` as a statistic, not a decision input.

Evidence: [RangeTracker.java](/examples/java-lld/src/main/java/lld/m08/atomicscasandretryloops/RangeTracker.java), [HitStats.java](/examples/java-lld/src/main/java/lld/m08/atomicscasandretryloops/HitStats.java) and the broken [TwoAtomicsInterval.java](/examples/java-lld/src/main/java/lld/m08/atomicscasandretryloops/demo/TwoAtomicsInterval.java). Run `mvn -Dtest='lld.m08.atomicscasandretryloops.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 55 tests, 0 failures; the forced-interleaving test is `@RepeatedTest(50)`. Limitations: the ABA test is a deterministic replay of A-B-A on one reference, not a lock-free data structure; no performance claim is made for `LongAdder` or CAS loops. Operating-system background: [atomics, memory order and safe publication](/os/atomics-memory-order-and-safe-publication/).

## References

[^pkg]: JDK 21 API, [`java.util.concurrent.atomic` package summary](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/package-summary.html): lock-free thread-safe programming on single variables; `compareAndSet` and `getAndUpdate`; atomic classes as poor hash keys; `AtomicStampedReference` associates an integer, for example a version number, with a reference.
[^atomicref]: JDK 21 API, [`AtomicReference`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/AtomicReference.html): `compareAndSet` semantics and `==` comparison; `updateAndGet` requires a side-effect-free function that may be re-applied; deprecated `weakCompareAndSet`.
[^asr]: JDK 21 API, [`AtomicStampedReference`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/AtomicStampedReference.html): `compareAndSet` requires the reference to be `==` to the expected reference and the stamp to equal the expected stamp.
[^adder]: JDK 21 API, [`LongAdder`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/LongAdder.html): preferable to `AtomicLong` for statistics under high contention, with higher space use; `sum()` is not an atomic snapshot; the `computeIfAbsent` frequency-map example.
[^chm]: JDK 21 API, [`ConcurrentHashMap.computeIfAbsent`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html): invoked once if the key is absent; other updates may block, so the computation should be short and simple; the function must not modify the map.
