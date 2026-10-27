---
title: "Reviewing a concurrent design"
subtitle: "A review of shared state asks four questions per field: who can reach it, which strategy protects it, which invariant spans it, and where the class lets the guard leak. Writing the answers down is the deliverable."
description: "Review three small designs, a token bucket, a session registry and an event bus, with a repeatable checklist: confinement, immutability and guarded state, explicit safety levels in code, forced-interleaving tests that expose each defect, and the thread-safety notes a reviewer should leave behind."
readingTime: "19 min"
---

"Is this class thread-safe?" has no answer until you say what it must keep true and from whose point of view. A review replaces that question with a list: which state is shared, which strategy protects each piece, which invariant spans several pieces, and what a caller can do to the class that bypasses its guard. This lesson reviews three small designs, each shown in a broken and a corrected version, and ends with the written notes a reviewer should leave behind.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/reviewing-a-concurrent-design.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/reviewing-a-concurrent-design.svg" width="960" height="540" loading="lazy" alt="A review worksheet. Left: a decision list that sorts each piece of state into confined, immutable, guarded or delegated to a concurrent collection. Middle: three defect cards, a token bucket whose check and spend are separate atomic steps, a registry whose synchronized method returns its guarded set, and an event bus that calls listeners while holding its monitor, each paired with its fix. Right: the five safety levels and the note a reviewer writes for each class." /></a>
  <figcaption>Figure 1. Left: pick a strategy per piece of state. Middle: three defects and their fixes. Right: the claim a class should make about itself.</figcaption>
</figure>

## Strategies and the claim

| Strategy | What makes it safe | What a reviewer checks |
| --- | --- | --- |
| Confinement | Only one thread ever touches the object | The object is never published, and the thread rule is documented |
| Immutability | Nothing changes after construction | All fields final, no mutable component leaks, safe publication |
| Guarded state | Every access holds the same lock | Each field names its guard; compound actions sit inside one critical section |
| Delegation | A concurrent collection or atomic does the work | The operation really is one atomic call, not two |

The repository adds a small annotation, `SafetyLevel`, with five levels: `IMMUTABLE`, `THREAD_SAFE`, `CONDITIONALLY_THREAD_SAFE` (safe only if callers follow a documented protocol), `NOT_THREAD_SAFE` and `CONFINED`. Its Javadoc is blunt that "the annotation proves nothing by itself; it makes the claim explicit and test-checkable." The test `everyClassMakesAnExplicitSafetyClaimAndTheBrokenOnesAdmitIt` reads the annotation reflectively, expects `THREAD_SAFE` on the three fixed classes and `NOT_THREAD_SAFE` on the three broken ones. That checks that a claim exists, not that it is true; the behavioral tests below try to falsify it.

A reviewer needs one vocabulary fact from the memory model. A program that is correctly synchronized appears sequentially consistent, but the JLS adds that "sequential consistency and/or freedom from data races still allows errors arising from groups of operations that need to be perceived atomically and are not."[^jls43] Every defect below is of that second kind or a close cousin. Visibility is not the question; atomicity of a group of operations is.

## The review checklist

Write one line per answer, per class.

1. **Inventory.** List every non-final field and every object a final field points to that can change.
2. **Reach.** For each, which threads can obtain a reference: callers, listeners, callbacks, returned views?
3. **Strategy.** Which row of the table above applies? If the answer is "it's a concurrent collection," go to step 5.
4. **Invariant.** Write the property that spans fields (for example `0 <= tokens <= capacity`) and name the one guard that covers all of them.
5. **Compound actions.** Find every check-then-act and read-modify-write. Each must be one atomic call or inside the guard.
6. **Escape.** Does any method return, store or pass out guarded mutable state?
7. **Foreign code.** Is any caller-supplied code run while a lock is held?
8. **Blocking and cancellation.** Can a thread wait indefinitely, and can it be interrupted?
9. **Claim.** What safety level does the Javadoc state, and which test would fail if it were false?

## Design one: a token bucket that spends a token twice

`RacyTokenBucket` keeps its count in an `AtomicLong` and checks before it spends:

```java
public boolean tryAcquire() {
    if (tokens.get() > 0) {
        betweenCheckAndSpend.run();
        tokens.decrementAndGet();
        return true;
    }
    return false;
}
```

Each call on the atomic is atomic; the pair is not. The constructor takes a `Runnable` hook that production code would leave empty, so a test can place a second caller inside the window. `racyBucketSpendsTheSameTokenTwice` gives the bucket capacity 1 and a hook that is a `CyclicBarrier(2)` wait. The trace:

1. Caller A reads `tokens` and sees 1.
2. Caller B reads `tokens` and sees 1; neither has decremented yet because both are held at the barrier.
3. The barrier trips. A decrements to 0, B decrements to -1.
4. Both `tryAcquire` calls return `true`, and `tokens()` is `-1`.

The test asserts exactly that, 50 times via `@RepeatedTest`, with a 20-second `@Timeout` and an executor shut down in `finally`. Because the barrier forces the overlap, the failure does not depend on luck. The invariant `tokens >= 0` is violated by a class in which every individual operation is atomic.

The corrected `TokenBucket` puts the check, the refill and the spend in one critical section:

```java
public synchronized boolean tryAcquire() {
    refill();
    if (tokens > 0) {
        tokens--;
        return true;
    }
    return false;
}

private void refill() {
    long now = nanoClock.getAsLong();
    long added = (now - lastRefill) / nanosPerToken;
    if (added > 0) {
        tokens = Math.min(capacity, tokens + added);
        lastRefill = tokens == capacity ? now : lastRefill + added * nanosPerToken;
    }
}
```

Its Javadoc records the invariant, `0 <= tokens <= capacity`, and that `lastRefill` is never ahead of the clock, both guarded by `this`. Visibility is covered because an unlock synchronizes-with each later lock of the same monitor.[^jls44] The clock is injected, so `tokenBucketRefillsByElapsedClockTimeAndNeverBanksBeyondCapacity` advances a fake clock by hand: a full bucket does not bank elapsed time, and a one-million-tick jump still yields only the capacity. A second test, repeated 50 times, has four threads each call `tryAcquire` 100 times against capacity 100 with a frozen clock and asserts exactly 100 grants in total. That stress check is secondary evidence; the forced interleaving above is what shows the defect and, by contrast, the fix.

## Design two: synchronized everywhere, and still leaking

`LeakySessionRegistry` marks every method `synchronized`, so a quick review says "all locked." The step-6 question finds the defect: `ids()` returns the guarded `HashSet` itself.

```java
public synchronized Set<String> ids() {
    return ids;
}
```

After the method returns, any caller holds a live reference to state that the lock was supposed to own. The test registers `"s1"`, calls `leaky.ids().clear()` and observes `count()` equal to 0: state was changed without the lock by code outside the class. Iteration is worse by documentation, not by this test: `HashSet` "is not synchronized" and its iterators are fail-fast on a best-effort basis, so a caller iterating the leaked set while another thread registers a session can see a `ConcurrentModificationException`, and the Javadoc says a program must not rely on that for correctness.[^hashset]

The fix copies under the lock:

```java
public synchronized Set<String> ids() {
    return Set.copyOf(ids);
}
```

`Set.copyOf` returns an unmodifiable set, and "if the given Collection is subsequently modified, the returned Set will not reflect such modifications."[^setcopy] The test confirms `clear()` on the copy throws `UnsupportedOperationException` and that a later `register("s2")` leaves the earlier copy at size 1 while `count()` is 2. The price is a copy per call, noted in the class Javadoc; if callers only need a membership check, a narrower method is better than any view.

## Design three: calling listeners under the monitor

`LockedEventBus` holds its monitor while it invokes each listener:

```java
public synchronized void publish(E event) {
    for (Consumer<E> listener : listeners) {
        listener.accept(event);
    }
}
```

This breaks step 7. The lock now covers code the bus does not own and cannot bound. The test `listenerCallsUnderTheMonitorBlockSubscribersButTheOpenCallBusDoesNot` publishes to a listener that blocks on a latch, then tries to subscribe from a second thread. On the locked bus, `subscriber.get(20, MILLISECONDS)` throws `TimeoutException`; the test then releases the listener and the subscribe completes. The 20 ms wait is an absence check. The class Javadoc names a worse symptom, which I did not test: a listener that waits for a thread needing the bus monitor deadlocks. See the [deadlock lesson](/java-lld/deadlock-livelock-starvation-and-contention/).

`EventBus` keeps listeners in a `CopyOnWriteArrayList`, whose mutators "make a fresh copy of the underlying array" and whose iterator "provides a snapshot" that needs no synchronization and cannot throw `ConcurrentModificationException`.[^cowal] `publish` therefore iterates without any lock, so on the same scenario the subscribe finishes while the listener is still blocked; the test asserts the latch count is still 1 at that moment. The class also isolates failures: a throwing listener does not stop later ones, the first exception is rethrown after all have run, and the others are added as suppressed exceptions (`failingListenerDoesNotStopLaterListenersAndFirstFailureIsReported`). Two consequences are part of the documented contract: listeners run on the publisher's thread, and a listener subscribed during a publish does not see that event.

## What a reviewer leaves behind

Write the answer next to the code, in the shape `SessionRegistry` uses: the safety level, what is guarded by what, what never escapes, and the cost.

```java
 * <p>Guarded by {@code this}: {@code ids}. The mutable set never leaves the class: {@link #ids()}
 * returns an immutable copy made under the lock, so callers can iterate it at leisure without
 * affecting, or being affected by, concurrent registrations. The price is a copy per call; if
 * that is too expensive the answer is a narrower query method, not exposing the set.
```

A useful note has five parts: level, invariant, guard, escape policy, and blocking behavior. If you cannot fill one, that is a finding.

For the three broken designs the finished notes would read like this. `RacyTokenBucket`: level `NOT_THREAD_SAFE`; invariant `tokens >= 0` is not protected; the check and the decrement are separate atomic steps; fix by one critical section or a compare-and-set loop. `LeakySessionRegistry`: level `NOT_THREAD_SAFE` despite every method being `synchronized`; the guarded set escapes through `ids()`; fix by copying under the lock or by removing the accessor. `LockedEventBus`: level `NOT_THREAD_SAFE` in the sense that matters, because its liveness depends on code it does not control; fix by iterating a snapshot outside any lock.

## Why these tests are built the way they are

Three habits in `ConcurrentDesignReviewTest` separate a test that reviews a design from one that merely exercises it. The defect is forced, not hoped for: the hook and two-party barrier put both callers in the window every time. Every wait is bounded (barrier five seconds, futures ten, plus `@Timeout`), so a broken design yields a failure message instead of a hung build. And each executor is shut down in `finally` with `shutdownNow` and a bounded `awaitTermination`. The 50 repetitions guard against flakiness in the harness itself, not rare races. The contention test on the fixed bucket is a stress check: it says no total above 100 appeared in 50 rounds, nothing stronger. The argument for correctness is the review, one guard over the invariant, plus the forced test failing on the unguarded twin.

## Edge cases

- A `final` field that holds a mutable collection is not immutability; the reference is stable, the contents are not.
- Two atomics do not protect an invariant that spans both; use one lock or one immutable snapshot. See [atomics and compare-and-set](/java-lld/atomics-cas-and-retry-loops/).
- `EventBus.publish` catches only `RuntimeException`; an `Error` thrown by a listener propagates immediately and later listeners do not run.
- Thread-safe in isolation is not thread-safe in composition: calling `count()` then `register()` on the registry is still a check-then-act for the caller.

## Trade-offs

| Choice | Benefit | Cost |
| --- | --- | --- |
| One lock around invariant and action | Simple to prove | Contention; no listener or I/O inside |
| Copy on read (`Set.copyOf`) | No leak; stable snapshot | Allocation per call; the snapshot goes stale |
| Copy-on-write listeners | Lock-free publish | Costly writes; no mid-publish subscription |
| Atomic per field | Cheap single operations | Cannot protect multi-step invariants |
| Safety annotation | Reviewable, test-checkable claim | Can drift from reality if untested |

## Exercise

Review this class and produce notes plus a defect list: `Inventory` keeps a `ConcurrentHashMap<String, Integer> stock`, and `take(sku)` reads `stock.get(sku)`, and if the value is positive calls `stock.put(sku, value - 1)` and returns `true`. Acceptance criteria: state its safety level and invariant; name the defect and the interleaving with two callers on a stock of 1; propose a fix that is one atomic call and say why it preserves the invariant; and describe a forced-interleaving test that fails on the original without relying on timing.

<details class="knowledge-check">
<summary>What is the defect in Inventory.take, and how would you force it in a test?</summary>

The invariant is `stock >= 0` per SKU. `get` and `put` are each atomic, but the pair is a check-then-act: two callers can both read 1, both write 0 and both return `true`. The fix is one atomic update such as `computeIfPresent` that decrements only when the value is positive. To force the defect, add a hook between the read and the write, as `RacyTokenBucket` does, and hold both callers there with a bounded two-party barrier. The unfixed class returns two `true` results; the fixed class must return exactly one.

</details>

**Takeaway:** review state, not classes: for every piece say which strategy protects it, which single guard covers the invariant, that nothing guarded escapes and no foreign code runs under the lock, and record that claim where the next reader will see it.

Evidence: [TokenBucket.java](/examples/java-lld/src/main/java/lld/m09/reviewingaconcurrentdesign/TokenBucket.java), [SessionRegistry.java](/examples/java-lld/src/main/java/lld/m09/reviewingaconcurrentdesign/SessionRegistry.java), [EventBus.java](/examples/java-lld/src/main/java/lld/m09/reviewingaconcurrentdesign/EventBus.java), and the broken variants in the [demo package](/examples/java-lld/src/main/java/lld/m09/reviewingaconcurrentdesign/demo/RacyTokenBucket.java). Run `mvn -Dtest='lld.m09.reviewingaconcurrentdesign.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 154 tests, 0 failures; three tests are `@RepeatedTest(50)`. Limitations: the deadlock risk and the leaked-set iteration failure are reasoned from documentation, not reproduced. Related: [synchronized monitors](/java-lld/synchronized-monitors-and-visibility/), [race conditions](/java-lld/race-conditions-check-then-act-and-read-modify-write/), [concurrent collections](/java-lld/concurrent-collections-and-compound-actions/), [the rate limiter case](/java-lld/case-rate-limiter/) and [data races in operating systems](/os/data-races-and-happens-before/).

## References

[^jls43]: JLS 21, [section 17.4.3, Programs and Program Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.3): sequential consistency, and that freedom from data races still allows errors in groups of operations that must be atomic.
[^jls44]: JLS 21, [section 17.4.4, Synchronization Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.4): an unlock on a monitor synchronizes-with all subsequent locks on that monitor.
[^hashset]: JDK 21 API, [`HashSet`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/HashSet.html): not synchronized, and fail-fast iterators on a best-effort basis.
[^setcopy]: JDK 21 API, [`Set.copyOf`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Set.html): an unmodifiable copy that does not reflect later changes to the source.
[^cowal]: JDK 21 API, [`CopyOnWriteArrayList`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CopyOnWriteArrayList.html): mutators copy the array; the iterator is a snapshot that never throws `ConcurrentModificationException`.
