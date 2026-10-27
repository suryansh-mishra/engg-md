---
title: "Case: an in-memory cache"
subtitle: "A cache is a bounded, aging map whose hardest requirement is what happens on a miss. Strict LRU under one lock, a precise TTL boundary, one loader per key, and a loader that never runs while the lock is held."
description: "Build a bounded in-process cache in Java 21: strict LRU on an access-ordered linked hash map, expire-after-write on an injected monotonic ticker, single-flight loading with shared failures, loader and callbacks outside the lock, guaranteed cleanup, and a deterministic demonstration of why loading under a lock is the flaw to avoid."
readingTime: "23 min"
---

Everyone has written the first version of a cache: a map, and a method that looks in the map and calls the slow thing on a miss. It works in a demo. It then fails in three different ways in production. It grows without bound. It serves a value that expired an hour ago, or never expires at all. And when a hot key expires, a hundred threads notice at once and all call the slow thing together. The last failure is the interesting one, because the obvious fix, doing the load while holding the cache's lock, trades a stampede for something worse.

This studio builds a bounded Java 21 cache and makes four promises about it: the **size** never exceeds a limit, an entry is never returned **past its age limit**, **one loader runs per key** no matter how many callers ask, and **nothing slow ever runs while the lock is held**. As in every studio in this section the guarantee is **in-process**: it holds for threads sharing one `BoundedCache` object. The last section says what changes with several processes and a shared store.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-in-memory-cache.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-in-memory-cache.svg" width="960" height="540" loading="lazy" alt="Three panels and a band. Left: an access-ordered list with capacity 3 where a read moves an entry to the most recent end and inserting a fourth evicts the least recent. Middle: a time axis where an entry is live until the ttl and expired from the ttl onward. Right: three callers for one missing key, where the leader runs the loader and two followers wait on one shared future. Bottom: what runs under the lock versus outside it." /></a>
  <figcaption>Figure 1. Bound the size with recency, bound the age with a tick difference, collapse concurrent misses into one load, and keep every slow thing outside the lock.</figcaption>
</figure>

## S0. Scope

Requirements:

1. `put`, `getIfPresent`, `invalidate` and `getOrCompute(key, loader)`.
2. **Bounded size.** At most `maxEntries` live entries; on overflow the least recently used entry goes.
3. **Bounded age.** Expire-after-write: an entry is unusable once a fixed time has passed since it was written. Reads do not extend it.
4. **Single flight.** Concurrent `getOrCompute` calls for one missing key run the loader once; the other callers wait for that result.
5. **Failure policy.** A failed or null load is not cached, every waiting caller sees the failure, and the next call retries.
6. **No loader under the lock.** A slow load for one key must not stall other keys.
7. Counters for hits, misses, loads, failures, evictions and expirations, and an observer for events.

Non-goals:

- No persistence, no cross-process sharing, no distributed invalidation.
- No weighted entries, no soft references, no asynchronous refresh-ahead.
- No claim to match the hit rate of a production library. Strict LRU is simple and predictable; the closing section compares it with what mature caches do.

## S1. Model

A cache entry is an immutable pair: the value and the tick at which it was written. Time comes from a tiny port:

```java
@FunctionalInterface
public interface Ticker {
    long nanos();

    static Ticker system() {
        return System::nanoTime;
    }
}
```

The default is `System.nanoTime`, whose documentation says it can only be used to measure elapsed time, that its origin is arbitrary, and that it is "not related to any other notion of system or wall-clock time".[^nano] That is exactly what a TTL needs: a *difference* between two readings on one clock, immune to someone setting the wall clock. Tests inject a fake whose `advance` method moves time by an exact amount, which is the pattern from the [clocks as dependencies lesson](/java-lld/clocks-as-dependencies-and-monotonic-time/) and why this studio can test a boundary "one tick before the deadline" without a single sleep.

The container is a `LinkedHashMap` constructed in *access order*. The JDK documents this mode as one that orders entries from least recently accessed to most, well suited to building LRU caches, but also gives two warnings that shape the whole design: the implementation is not synchronized, and in an access-ordered map "merely querying the map with get is a structural modification".[^lhm] A `get` rewires the linked list. So a plain read needs *exclusive* access, and a read-write lock or a concurrent reader would corrupt the order. That is why this design takes one lock for every operation, reads included; the [access order and fail-fast iterators lesson](/java-lld/access-order-iteration-and-fail-fast-iterators/) covers the structure itself.

The in-flight table is a plain `HashMap` from key to a `Flight`, which wraps a `CompletableFuture`. A `Flight` exists only while a load is running.

## S2. API

```text
BoundedCache(int maxEntries, long ttlNanos, Ticker ticker, CacheEvents<K> events)
V       getIfPresent(K key)                         // live value or null
void    put(K key, V value)
V       getOrCompute(K key, Function loader)        // single flight, throws CacheLoadException
boolean invalidate(K key)
int     purgeExpired()                              // optional; expiry is also lazy
int     size()
CacheStats stats()
```

`CacheLoadException` is unchecked and carries the key and the original cause. It is thrown when a load fails, when the loader returns null, and when a waiting caller is interrupted. Failures of type `Error` are different: the *leader* rethrows the original error unchanged rather than wrapping it, because wrapping an `OutOfMemoryError` into an application exception hides a condition the application should not try to handle. Followers still see a `CacheLoadException` whose cause is the error.

Constructor arguments are validated: a capacity below one or a non-positive TTL is rejected immediately, because a cache that can hold nothing would silently turn every call into a load.

## S3. State and invariants

All of this is guarded by one `ReentrantLock`:

- the access-ordered map of entries;
- the in-flight table;
- the counters.

Invariants:

- **I1. Bounded size.** The number of entries never exceeds `maxEntries` after any operation returns. Enforced in the single place that inserts.
- **I2. Strict expiry.** An entry is never returned once `now - written` reaches the TTL. Checked on every lookup, and the expired entry is removed.
- **I3. Recency order.** The map's order is exact least-to-most recently used. A hit moves the entry; an insert places it last.
- **I4. At most one load per key.** At most one in-flight entry per key, created and looked up under the lock.
- **I5. No stuck keys.** An in-flight entry is removed on *every* exit path of a load, including failure and `Error`.
- **I6. No stale resurrection.** `invalidate` or `put` during a load detaches that load, so its older result is not inserted afterwards.

Note I2 is *lazy*. An expired entry lingers until it is touched or `purgeExpired` runs; it is never *returned*, and the size bound counts lingering entries. That keeps the code free of background threads and lifecycle, at the cost that memory is not reclaimed at the instant of expiry. S7 covers the alternative.

## S4. Core mechanism

### Strict LRU on a hit and on insert

`lookupLocked` is the only read path. A miss returns null. A hit checks the age; an expired entry is removed, counted and reported as an expiry. Otherwise the access-ordered `get` has already moved it to the most-recent end. The expiry test is one line:

```java
private boolean isExpired(Entry<V> entry, long now) {
    return now - entry.writtenNanos() >= ttlNanos;
}
```

Use the *difference* and never compare absolute tick values. The `nanoTime` documentation notes that the origin is arbitrary, so values may be negative, and that differences spanning more than about 292 years overflow.[^nano] A subtraction of two readings from one monotonic clock is the only operation that is meaningful. The boundary is exact and tested: one tick before the deadline the entry is returned; at the deadline it is gone. Reads do not extend the lifetime, which the same test asserts, and rewriting a key restarts its clock.

`insertLocked` puts the entry last, then loops removing the first (least recent) entry while the size exceeds the bound. Eviction events are *collected* in a list while the lock is held and fired after it is released; that is how callbacks stay outside the lock.

### Single flight

`getOrCompute` splits into three phases:

```java
lock.lock();
try {
    cached = lookupLocked(key, evictions);
    if (cached != null) {
        hits++;
    } else {
        misses++;
        flight = inFlight.get(key);
        if (flight == null) {
            flight = new Flight<>();
            inFlight.put(key, flight);
            leader = true;
        }
    }
} finally {
    lock.unlock();
}
```

Phase one is the decision, under the lock: hit, join an existing flight, or become the leader and register a new one. The check and the registration are one critical section, which is what prevents two callers from both deciding to lead; this is the check-then-act pattern from the [race conditions lesson](/java-lld/race-conditions-check-then-act-and-read-modify-write/) closed with a lock. Phase two, outside the lock, is the work: the leader runs the loader, followers block on the leader's future. Phase three is the commit, under the lock again: the leader removes its in-flight entry, and if the load succeeded and its flight is still the current one, inserts the value.

The followers wait on a `CompletableFuture`, whose documented contract is that `get` throws an `ExecutionException` wrapping the cause if it completed exceptionally, so one `completeExceptionally` call delivers the same failure to everyone.[^cf]

### Why the loader runs outside the lock

Put the loader inside the critical section and the cache is simple, and wrong:

```java
public synchronized V get(K key, Function<K, V> loader) {
    V value = map.get(key);
    if (value == null) {
        value = loader.apply(key);
        map.put(key, value);
    }
    return value;
}
```

This is the deliberately flawed `LoaderUnderLockCache` in the `demo` package. It has no stampede for one key, because the lock serialises everything, but a slow load for key A blocks every call for every other key, including hits. A loader that calls back into the cache re-enters the monitor (fine with a Java monitor, deadlocking with some other locking designs) and a loader that waits on another thread which needs the cache deadlocks outright. The real cache pays a little more bookkeeping, the in-flight table, to hold the lock only for map operations, never for a call into foreign code. The same principle applies to the event callbacks: they are foreign code too.

### Failure and cleanup

The leader catches `Throwable` from the loader, records it, and always reaches the commit phase. In the commit phase `inFlight.remove(key, flight)` runs under the lock on every path, so the key cannot stay registered after a crash. The comment in the code says it directly: the in-flight entry is removed on every path, including errors, so the key can never stay stuck. A null result is converted to a failure, because caching "nothing" would make a miss look like a hit.

Ordering matters at the end. The leader completes the future *after* it has released the lock and updated the map, then fires events, then returns or throws. A follower that wakes up therefore finds the entry already in the map if the load succeeded.

### Invalidate during a load

`invalidate` and `put` both remove the in-flight entry for the key. When the leader finishes, `inFlight.remove(key, flight)` returns false, which the code reads as "I was detached", and it skips the insert. The waiting followers still receive the value they waited for through the future, but the possibly stale result is not stored. That is the cheap version of a version check: the identity of the `Flight` object is the version.

## S5. Concurrency and failure

**Visibility.** Everything mutable is accessed under the one lock, so whatever one thread wrote before releasing it is visible to the next thread that acquires it.[^conc] The loaded value reaches followers through the future rather than through shared fields.

**What is not covered.** Followers wait on the future with *no timeout*. A loader that never returns blocks its followers forever. The Javadoc says to bound the loader, not the cache, and the honest consequence is that a production loader should carry its own deadline; the [interruption, cancellation and timeouts lesson](/java-lld/interruption-cancellation-and-timeouts/) covers how. A follower that *is* interrupted restores its interrupt flag and throws a `CacheLoadException`, so cancellation is not swallowed.

**Callbacks.** `CacheEvents` callbacks run outside the lock after the state change they report. They are documented as needing to be quick and not to throw; if one throws, the exception propagates to the calling thread after the cache is already consistent.

**Deterministic coordination.** Every concurrent test in this studio coordinates with latches and the observer, not with sleeps. A leader's loader blocks on a latch that counts *follower arrivals*; the `followerJoined` event counts that latch down, so the leader finishes only after the followers have really joined. See the [testing concurrent code honestly lesson](/java-lld/testing-concurrent-code-honestly/).

## S6. Tests

All in `BoundedCacheTest`, with a fake ticker:

- **LRU order.** `evictsTheLeastRecentlyUsedEntryOnOverflow`: put a, b, c; read a; put d; b is gone and the order is `c, a, d`.
- **TTL boundary.** `entryExpiresExactlyAtTheTtlBoundaryAndReadsDoNotExtendIt`: live one tick before, gone at the deadline. `rewritingRestartsTheClockAndPurgeRemovesOnlyExpired`: rewrite resets age; purge removes only expired entries.
- **Seeded model comparison.** `seededModelComparisonAgainstAReferenceImplementation` runs 3 000 random steps (put, read, invalidate, advance time) against a plain list-based model, comparing every read result and the *exact key order* after every step, with the seed and step in each message.
- **Single flight, forced.** `concurrentCallersForOneKeyShareASingleLoad`: six callers for one key; the loader blocks on a latch that opens when five followers have joined; exactly one load, six identical results, no in-flight entry left.
- **Isolation.** `aSlowLoaderForOneKeyDoesNotBlockOtherKeys`: while one loader is held on a latch, another key can be put, read and loaded. `loaderMayCallBackIntoTheCacheBecauseNoLockIsHeld`.
- **Failure.** `aFailedLoadIsSharedByFollowersNotCachedAndRetriedNextTime`: the same cause object reaches the leader and the follower, nothing is cached, and the next call retries. `anErrorFromTheLoaderPropagatesAndStillCleansUpTheInFlightEntry` and `aNullLoadResultIsAFailureAndIsNotCached` cover the other two paths.
- **Stale result.** `invalidateDuringALoadStopsTheStaleResultFromBeingInserted`.
- **Interrupt.** `aFollowerInterruptedWhileWaitingRestoresTheFlagAndFails`.
- **The flaw, made visible.** `loadingUnderTheCacheMonitorBlocksUnrelatedKeysWhichIsTheFlawTheRealCacheAvoids` starts a slow load on the demo cache, starts a second thread on an unrelated key, and polls until that thread's state is `BLOCKED` on the monitor. The same scenario passes against the real cache in the isolation test.
- **Two races.** Both `@RepeatedTest(50)` with `@Timeout(30)`. `racingCallersNeverRunTheLoaderTwiceAndNeverExceedTheBound`: eight threads released by a barrier, 30 calls each over three keys, capacity four, a counter per key that must end at exactly one load, and the size bound checked after every call. `concurrentPutsAndReadsKeepSizeWithinCapacity` mixes puts and reads against the bound.

The repeated tests are fifty invocations inside one Maven run.[^junit] They make a broken lock likely to be caught and prove nothing alone; the forced single-flight test and the reasoning above carry the guarantee.

## A concrete failure trace

Suppose the leader did *not* clean up on failure, and the code removed the in-flight entry only on success.

1. Caller one becomes the leader for key K and registers a flight.
2. The loader throws. The success path, which removes the flight, is skipped.
3. Caller two arrives, finds the old flight in the table, becomes a follower, and waits on a future that was already completed exceptionally. It sees the failure immediately, even though the backend may have recovered.
4. Every later caller does the same, for ever. The key is stuck failing until something clears the table. Counters show failures climbing while the loader is never called again.

The test `anErrorFromTheLoaderPropagatesAndStillCleansUpTheInFlightEntry` is the guard: after a failing load it asserts `inFlightCount()` is zero and that a retry calls the loader and succeeds. It uses an `Error` subtype specifically, because `catch (Exception e)` would have missed it.

## Trade-offs, with the answers hidden

| Decision | Chosen here | Alternative | The deciding fact |
| --- | --- | --- | --- |
| Locking | One lock, reads included | Read-write lock or sharded locks | An access-ordered get mutates the list |
| Expiry | Lazy, plus optional purge | Background sweeper | No lifecycle; memory lingers until touched |
| Failure | Share and do not cache | Cache the failure briefly | Retries hammer a down backend |
| Eviction | Strict LRU | Frequency-aware admission | Simple and predictable; weaker on scans |

**Prompt 1.** Why not use a read-write lock so hits proceed in parallel?

<details class="tradeoff-answer">
<summary>Answer</summary>

Because in an access-ordered map a hit *writes*: it moves the entry to the end of the recency list, which the JDK documentation calls a structural modification. Two threads doing "reads" under a shared read lock would race on the linked list. You can decouple the two jobs: serve the read from a concurrent map and record the access in a buffer that is replayed later under a lock, which is what high-throughput libraries do. That buys read scalability and costs a weaker, approximate recency order. With one lock and critical sections that are a few map operations long, contention is small until profiling shows otherwise.

</details>

**Prompt 2.** Should a failed load be cached for a short time (negative caching)?

<details class="tradeoff-answer">
<summary>Answer</summary>

It depends on who suffers from a retry. If the backend is down, a cache that forgets failures sends every caller to the loader as soon as the current flight ends, which is the stampede you built single flight to avoid, one flight at a time. A short negative entry, or a retry budget with backoff, protects the backend. The cost is that a recovered backend still looks down until the negative entry ages out, and that you have introduced a second kind of entry with its own TTL. This studio shares the failure among the callers *already waiting* and does not remember it, because that rule is easy to state and test; the HLD lesson on [stampedes and concurrent fills](/system/learn/stampedes-and-concurrent-fills/) discusses the broader options.

</details>

**Prompt 3.** Expire-after-write or expire-after-access?

<details class="tradeoff-answer">
<summary>Answer</summary>

Expire-after-write bounds *staleness*: no value is served older than the TTL however popular it is, which is the right promise when the source can change. Expire-after-access bounds *idleness*: popular entries live indefinitely, which suits data that never changes but would pin a stale value for ever if the source does. Mature caches support both, and the Caffeine documentation distinguishes a write-ordered queue used for time-to-live from an access-ordered queue used for time-to-idle.[^caffeine] This cache chose staleness because a cached copy of changing data is the usual case and "never older than N seconds" is a promise a caller can reason about.

</details>

**Prompt 4.** What does single flight cost, and when would you skip it?

<details class="tradeoff-answer">
<summary>Answer</summary>

It costs an in-flight table, a future per load, and a new failure mode: all callers for a key share the fate of one loader, including its latency, and without a timeout a hung loader hangs everyone. It also couples callers' cancellation, since interrupting a follower must not cancel the leader. Skip it when loads are cheap and idempotent, when the key space is so wide that two simultaneous misses on the same key are rare, or when a downstream already collapses duplicate requests. Keep it when a miss triggers an expensive or rate-limited call, which is the common reason people build a cache at all.

</details>

## S7. Extensions

1. **Per-entry TTL or jitter.** Store a deadline in the entry instead of a write tick, and add random jitter so a batch of entries written together does not expire together and send a synchronised wave of loads to the backend.
2. **Background expiry.** A scheduled task calling `purgeExpired` reclaims memory promptly. It adds a thread and a shutdown story; see the [executors lesson](/java-lld/executors-bounded-queues-and-rejection/). Its cost is linear in size per sweep, which is why a production design keeps entries in a write-ordered queue so only the head needs checking.
3. **Refresh ahead.** Serve a slightly stale value while one flight refreshes it asynchronously. This trades the strict expiry guarantee for latency, and the guarantee in I2 must be restated honestly if you do it.
4. **Sharding.** Split into several independent caches by key hash to reduce lock contention. Capacity and LRU then apply per shard, not globally.

## S8. Production boundary

Inside one JVM and one `BoundedCache` the tests show a size bound, strict expiry on a fake clock, single flight, and a loader that never holds the lock. They show nothing about:

- **Several application instances.** Each has its own cache and its own idea of fresh. Invalidation on one does not reach the others, and a cold start sends every instance's misses to the backend. The [cache-aside and write patterns](/system/learn/cache-aside-and-write-patterns/) and [TTL and eviction](/system/learn/ttl-and-eviction/) lessons cover shared caches, and [stampedes and concurrent fills](/system/learn/stampedes-and-concurrent-fills/) covers what single flight cannot do across processes.
- **Memory.** The bound counts entries, not bytes. A hundred large values can exhaust the heap that a thousand small ones would not.
- **Hit rate.** Strict LRU performs poorly on a large one-pass scan, which pushes out the hot set. The Caffeine documentation says LRU is simple with a good hit rate in common scenarios but is not optimal in typical workloads and can do poorly on full scans, and describes a frequency-aware admission policy as its answer.[^caffeineeff] This studio does not attempt that.
- **Consistency with the source.** A cache is a copy. Between a write at the source and the TTL, readers may see the old value; a database commit does not invalidate this map.
- **The loader's own timeout and retry budget.** See [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

The OS-level view of the lock that guards the map is in [mutexes, spinlocks and futexes](/os/mutexes-spinlocks-and-futexes/).

## Exercise: timed cold rerun

Set a 45-minute timer, close this page and the source, and rebuild a bounded cache with TTL and single-flight loading.

Acceptance criteria:

- Strict LRU with a size bound, a table or model test for eviction order, and an injected ticker.
- Expiry at exactly the TTL, tested one tick either side, with a test that a read does not extend an entry.
- `getOrCompute` with the loader outside the lock; a test proving a slow loader for one key does not block another key.
- One forced test (latches, no `sleep`) in which several callers share exactly one load.
- Failures shared, not cached, with the in-flight entry removed on every path including `Error`.
- One `@RepeatedTest(50)` race test with a `@Timeout` and finite joins.
- A written sentence on what a hung loader does to its followers.

<details class="knowledge-check">
<summary>Why does a cache hit take the exclusive lock, and what two things go wrong if the loader runs while it is held?</summary>

In an access-ordered linked hash map a successful `get` rewires the recency list, which the JDK documents as a structural modification, so a hit is a write and needs exclusive access; a shared read lock would let two hits corrupt the list. If the loader runs under that lock, then first, a slow or hung load for one key blocks every other key, including pure hits, so one bad dependency stalls the whole cache. Second, any loader that waits for something which itself needs the cache, or that is called while another lock is held in a different order, can deadlock, because the cache has handed its lock to foreign code it does not control. The fix is structural: hold the lock only to decide and to commit, record the load in an in-flight table, run the loader outside the lock, and make every exit path remove the in-flight entry so a failure cannot leave the key stuck.

</details>

**Takeaway:** treat the cache lock as a guard for map bookkeeping only. Decide and commit under it, load and call back outside it, share one load per key, remove the in-flight record on every path, and measure expiry as a difference on a monotonic clock so the boundary is exact and testable.

Evidence: source in [BoundedCache.java](/examples/java-lld/src/main/java/lld/cases/cache/BoundedCache.java), [Ticker.java](/examples/java-lld/src/main/java/lld/cases/cache/Ticker.java) and the deliberately flawed [LoaderUnderLockCache.java](/examples/java-lld/src/main/java/lld/cases/cache/demo/LoaderUnderLockCache.java); tests in [BoundedCacheTest.java](/examples/java-lld/src/test/java/lld/cases/cache/BoundedCacheTest.java). Run `mvn -Dtest='lld.cases.cache.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 113 invocations, 0 failures, including two `@RepeatedTest(50)` races. This is the author's own run, not an independent review.

## References

[^nano]: Oracle, Java SE 21 API, [`System.nanoTime`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime()): the method can only be used to measure elapsed time and is "not related to any other notion of system or wall-clock time"; the value is nanoseconds since some fixed but arbitrary origin and may be negative; differences spanning more than about 292 years do not compute correctly because of numerical overflow.
[^lhm]: Oracle, Java SE 21 API, [`LinkedHashMap`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/LinkedHashMap.html): access-order mode orders entries from least to most recently accessed and is well suited to building LRU caches; `removeEldestEntry` may be overridden to enforce a policy; "this implementation is not synchronized"; in access-ordered maps "merely querying the map with get is a structural modification".
[^cf]: Oracle, Java SE 21 API, [`CompletableFuture`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletableFuture.html): `completeExceptionally` completes the future with an exception, and `get()` then throws an `ExecutionException` carrying it as the cause.
[^conc]: Oracle, Java SE 21 API, [`java.util.concurrent` package summary, Memory Consistency Properties](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/package-summary.html): actions in a thread prior to releasing a `Lock` happen-before actions following a successful lock acquisition in another thread.
[^caffeine]: Caffeine, [Design of a Modern Cache](https://github.com/ben-manes/caffeine/wiki/Design): the access-ordered queue (least recently used at the head) supports size-based eviction and time-to-idle expiration, and the write-ordered queue supports time-to-live expiration (`expireAfterWrite`); the project batches reordering work rather than locking on each operation.
[^caffeineeff]: Caffeine, [Efficiency](https://github.com/ben-manes/caffeine/wiki/Efficiency): LRU is popular for its simplicity and good hit rate in common scenarios, but in typical workloads it is not optimal and may have a poor hit rate in cases like full scans; Caffeine uses the Window TinyLfu policy for a higher hit rate.
[^junit]: JUnit User Guide, [Repeated Tests](https://docs.junit.org/current/user-guide/#writing-tests-repeated-tests) and [Timeouts](https://docs.junit.org/current/user-guide/#writing-tests-declarative-timeouts): `@RepeatedTest` declares a fixed number of repetitions, each run as its own invocation; `@Timeout` fails a test that exceeds the declared duration.
