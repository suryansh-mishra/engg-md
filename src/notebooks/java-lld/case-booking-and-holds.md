---
title: "Case: booking and holds"
subtitle: "Reserving a time slot is an interval problem first and a locking problem second. Half-open intervals, a sorted index for the overlap query, and a hold that blocks rivals until a strict deadline."
description: "Build an in-process booking calendar with half-open intervals, hold-then-confirm with a strict deadline, a TreeMap overlap query, a deterministic forced-interleaving test, and an honest statement of what a wall clock jump and a missing database constraint do to it."
readingTime: "22 min"
---

A meeting room, a delivery slot, a seat for a time window. All are *resources that can be reserved for an interval*, and all share one rule: two reservations for the same resource must not overlap. Booking flows add a second feature that makes the problem interesting. People do not decide instantly, so the system lets a caller **hold** a slot for a few minutes before **confirming** it. While held, nobody else may take the slot; if the hold lapses, the slot comes back.

That gives two things to get right. The first is the geometry: what "overlap" means exactly, and how to detect it quickly. The second is time: when does a hold stop blocking, and what is that deadline measured against? This studio builds a bounded Java 21 calendar and then pushes on both questions with tests. As with every studio in this section, the guarantee is **in-process**: it holds for threads that share one `BookingService` object, and the last section states where a database has to take over.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-booking-and-holds.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-booking-and-holds.svg" width="960" height="540" loading="lazy" alt="A timeline in minutes with an existing hold on the half-open interval from 10 to 20. Candidates ending at 10 or starting at 20 are accepted; candidates 5 to 11 and 15 to 25 are refused. Below, the overlap query uses a floor entry and a sub-map of a sorted tree, and a second panel shows the hold deadline where confirm succeeds one nanosecond before and fails at the deadline." /></a>
  <figcaption>Figure 1. Touching intervals are legal, overlapping ones are not; and a hold stops blocking at exactly its deadline, never a nanosecond later.</figcaption>
</figure>

## S0. Scope

Six requirements:

1. `hold(resource, interval, owner, ttl)` blocks an interval on a resource for `ttl`.
2. A hold can be confirmed into a booking, released, or left to lapse.
3. A confirmed booking can be cancelled, which frees its interval.
4. No two blocking entries for one resource overlap. Blocking means HELD and not past its deadline, or CONFIRMED.
5. A hold stops blocking at its deadline, on an injected clock.
6. Different resources never contend with each other.

Non-goals:

- No recurring bookings, time zones, business hours or buffers between bookings. An interval is two `Instant` values.
- No persistence and no cross-process coordination.
- No user model beyond an owner string, and no authorisation.
- No waiting list: a caller who loses gets an exception, not a queue position.

The deadline question deserves its own sentence in the scope, because it is easy to skip and expensive to retrofit: *the deadline is measured on the wall clock, and the design accepts the consequences of that*. Section S5 spells them out.

## S1. Model

The vocabulary is small. `Interval` is a record of two instants. `Hold` and `Booking` are immutable value records returned to callers. `BookingStatus` has five values: HELD, CONFIRMED, CANCELLED, RELEASED and EXPIRED, and a `blocks()` method that is true only for HELD and CONFIRMED.

The important design choice is the **half-open interval**: `[start, end)` contains its start and does not contain its end. The Javadoc on `Interval` states it, and the compact constructor enforces that every interval is non-empty:

```java
public record Interval(Instant start, Instant end) {
    public Interval {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (!start.isBefore(end)) {
            throw new IllegalArgumentException("interval must have start < end: [" + start + ", " + end + ")");
        }
    }

    public boolean overlaps(Interval other) {
        return start.isBefore(other.end) && other.start.isBefore(end);
    }
```

Why half-open and not closed? With closed intervals, back-to-back bookings (a meeting ending at ten, the next beginning at ten) would overlap at the single instant ten, and you would have to invent a "one minute gap" or an exception for touching endpoints. With half-open intervals the boundary instant belongs to exactly one booking, and adjacency just works. PostgreSQL makes the same choice for its built-in discrete range types: they use a canonical form that includes the lower bound and excludes the upper bound, written `[)`.[^pgrange] The overlap test is also the shortest correct one: two half-open intervals overlap exactly when each starts before the other ends, which is the single line above. An empty interval would overlap nothing and could never be held meaningfully, so it is rejected up front. This is the *illegal states unrepresentable* idea from the [invariants lesson](/java-lld/invariants-and-illegal-states/), applied to a value type.

Inside the service, each resource has a `ReentrantLock` and a `TreeMap<Instant, Entry>` of its live entries keyed by start. An `Entry` carries the interval, the owner, a hold deadline and a status. Callers never see an `Entry`.

## S2. API

```java
public Hold hold(String resourceId, Interval interval, String owner, Duration ttl)
public Booking confirm(BookingId id)
public boolean releaseHold(BookingId id)
public boolean cancel(BookingId id)
public boolean isFree(String resourceId, Interval interval)
public List<Interval> blocked(String resourceId)
public Optional<BookingStatus> status(BookingId id)
public int expireDue()
```

Eight operations, with `forgetTerminal()` as a memory-bounding helper. The contract decisions:

- `hold` throws `SlotUnavailableException` naming the first conflicting interval. It never returns a "failed" hold.
- `confirm` throws `HoldExpiredException` at or after the deadline, and `BookingStateException` for a hold that is released, cancelled or already confirmed. Expiry is a different failure from a misuse, so callers can handle "too slow" separately from "bug".
- `releaseHold` and `cancel` return `false` on the repeated call, which makes a retried request harmless.
- `isFree` is documented as a **hint**: the answer can be stale the moment it is returned. The only authoritative operation is `hold`, which decides and acts under one lock. This distinction is worth teaching, because "check `isFree`, then `hold`" is exactly the check-then-act shape from the [race-conditions lesson](/java-lld/race-conditions-check-then-act-and-read-modify-write/).

## S3. State and invariants

The state machine is `HELD -> CONFIRMED -> CANCELLED`, `HELD -> RELEASED`, `HELD -> EXPIRED`. Terminal states stay terminal.

The central invariant: **for each resource, the entries held in the map never overlap one another**. The tree stores entries keyed by their start instant, and the invariant gives the whole design its leverage. If map entries never overlap, then for any new interval at most one existing entry that starts at or before the new start can reach it, namely the last such entry; every other candidate must start strictly inside the new interval. So the overlap query is two lookups, not a scan:

```java
Map.Entry<Instant, Entry> floor = resource.liveByStart.floorEntry(wanted.start());
if (floor != null && floor.getValue().interval.overlaps(wanted)) {
    found.add(floor.getValue());
}
NavigableMap<Instant, Entry> inside = resource.liveByStart.subMap(wanted.start(), false, wanted.end(), false);
found.addAll(inside.values());
```

`TreeMap` documents `floorEntry` as returning the greatest key less than or equal to the given key, and guarantees log(n) cost for the basic operations.[^treemap] Using `subMap` with an exclusive lower bound (the `false`) matters: an entry that starts exactly at `wanted.start()` was already found by `floorEntry`, so the sub-map must not report it a second time.

The invariant is only as good as its maintenance. A new entry is inserted only after every overlapping entry has been found to be expired and removed, so the map stays pairwise non-overlapping, including entries that are past their deadline but not yet purged. The second invariant is on status: only HELD and CONFIRMED entries block, and a HELD entry past its deadline counts as not blocking *even if it has not been removed yet*. The `Entry.pastDeadline` method encodes that:

```java
boolean pastDeadline(Instant now) {
    return status == BookingStatus.HELD && !now.isBefore(holdDeadline);
}
```

So the test for "does this hold still block" is evaluated from the clock at the moment of the question, not from whether a cleanup ran. Cleanup is an optimisation of memory; correctness does not depend on it.

## S4. Core mechanism

**One lock per resource.** `hold` locks the resource, computes `now` once, looks for a live conflict, and either throws or inserts. Everything between the conflict query and the `put` is one critical section, so the decision and the action cannot be separated. A different resource has a different lock, which is requirement 6. There is exactly one lock held at a time by any operation, so lock ordering never arises here, unlike the [inventory studio](/java-lld/case-inventory-reservations/) where one request spans several SKUs.

```java
Resource resource = resources.computeIfAbsent(resourceId, Resource::new);
resource.lock.lock();
try {
    Instant now = clock.instant();
    Interval conflict = firstLiveConflict(resource, interval, now);
    if (conflict != null) {
        throw new SlotUnavailableException(resourceId, interval, conflict);
    }
    Entry entry = new Entry(new BookingId(ids.incrementAndGet()), resource, interval, owner, now.plus(ttl));
    resource.liveByStart.put(interval.start(), entry);
    entries.put(entry.id, entry);
    return new Hold(entry.id, resourceId, interval, owner, entry.holdDeadline);
} finally {
    resource.lock.unlock();
}
```

`computeIfAbsent` on a `ConcurrentHashMap` is documented as performed atomically, with the mapping function invoked only if the key is absent,[^chm] so two first-time callers for the same new resource end up with the same lock object rather than two.

**Holds block competition.** Because `firstLiveConflict` treats a HELD entry as blocking until its deadline, a second caller asking for any overlapping interval gets `SlotUnavailableException`. This is the product behaviour: "someone is in the middle of booking this".

**Expiry is strict and lazy.** The deadline check is `!now.isBefore(holdDeadline)`, so a hold with a ten-minute lifetime blocks at nine minutes fifty-nine seconds and is gone at exactly ten minutes. When a competitor arrives and finds an overlapping stale hold, `firstLiveConflict` retires it first and then re-queries. `confirm` checks its own deadline under the lock, retires the entry and throws `HoldExpiredException` if late. There is no thread that sweeps; `expireDue()` and `blocked()` purge on demand. As in the inventory studio, the trade is freshness of counters for the absence of a lifecycle.

**Why `status()` can differ from the stored status.** `status(id)` reports EXPIRED for a HELD entry that is past its deadline even if no purge has run. Reads agree with the clock, which means a caller who checks status cannot be told "HELD" about a hold that `confirm` would reject.

## S5. Concurrency and failure

**Atomic decision, forced deterministically.** The claim to test is "a competitor that arrives while the first holder is inside the critical section waits, then sees the first hold and loses". The service has no observer hook, so the test uses the one seam it does have: the injected clock. `hold` calls `clock.instant()` *inside* the lock. A scripted `Clock` can therefore pause the first caller at exactly that point:

```java
@Override
public Instant instant() {
    if (Thread.currentThread().getName().equals("first-holder")) {
        firstInsideLock.countDown();
        awaitLatch(letFirstFinish);
    }
    return clock.instant();
}
```

The test then starts a rival, polls `Thread.getState()` until the rival is `WAITING` (parked on the lock), releases the first caller and asserts both outcomes: the first hold exists, the rival got `SlotUnavailableException`, and `blocked("room")` has exactly one interval. `ReentrantLock` parks waiting threads, which is why `WAITING` is the observable state. The poll is a bounded spin with a ten-second ceiling, so a broken implementation fails instead of hanging, and no `Thread.sleep` is used anywhere. It is the same technique as the hook in the inventory studio, adapted to a class that was not built with a hook: look for the seam you already inject.

**Contended races, labelled as evidence.** Two `@RepeatedTest(50)` tests drive the service from several threads behind a `CyclicBarrier`. `exactlyOneOfManyCompetingHoldsWins` launches eight threads for the same interval and asserts exactly one winner and one blocked interval. `concurrentRandomHoldsNeverProduceOverlappingLiveEntries` has six seeded threads issue 40 random holds each and then asserts that the sorted live intervals are pairwise non-overlapping. Both use `@Timeout(30)` and finite `get` timeouts; JUnit documents `@Timeout` as failing a test that exceeds the duration, and `@RepeatedTest` as running the method a fixed number of times, each as a separate invocation.[^junit] The barrier makes contention likely, not certain; these tests *sample* schedules. The deterministic test above is what pins the single most important interleaving.

**The wall clock jumps.** The service uses a `Clock` for deadlines because holds must be comparable across threads and must survive being logged and displayed as instants. The JDK documentation for `System.nanoTime` explains the alternative: it is for measuring elapsed time, its origin is arbitrary and "not related to any other notion of system or wall-clock time".[^nano] So a monotonic source is good for *durations in one process* and cannot be turned into a calendar date. For a calendar's holds you could store a monotonic deadline and convert only for display, but then holds cannot be compared with, or restored from, wall-clock timestamps. This design keeps wall time and states the consequence: **a clock stepped backwards extends every outstanding hold, and one stepped forwards shortens them**. A test is not the right tool here, because the fake clock *is* the thing that moves; the right tool is a sentence in the contract. The [clocks lesson](/java-lld/clocks-as-dependencies-and-monotonic-time/) develops the monotonic alternative, and the [HLD lesson on clocks and causality](/system/learn/clocks-and-causality/) explains why independent machines cannot agree on one anyway.

**Failure inside an operation.** Each operation is a `try`/`finally` over one lock. The decision path throws before mutating, so a refused hold leaves nothing behind. `retire` is the only place that removes from the map and sets a terminal status, so the two cannot drift: it is called with the lock held and does both.

## S6. Tests

The class has 123 invocations. The kinds of test, and why each exists:

| Kind | Test | What it protects |
| --- | --- | --- |
| Table-driven geometry | `halfOpenBoundaries`, 12 CSV rows | Touching at either end, containment, symmetry |
| Value validation | `intervalContainsStartButNotEndAndRejectsEmptyOrReversed` | No empty or reversed intervals exist |
| Lifecycle | `holdBlocksCompetitorsAndConfirmKeepsTheSlotTaken`, `releaseCancelAndTransitionsFollowTheStateMachine` | Legal and illegal transitions |
| Time boundary | `holdExpiresExactlyAtDeadline`, `confirmOneNanoBeforeDeadlineSucceeds` | The strict deadline, both sides |
| Lazy purge | `expiredHoldIsPurgedWhenACompetitorArrives` | Correctness without a sweeper |
| Isolation | `sameIntervalOnAnotherResourceIsIndependent` | Requirement 6 |
| Differential | `seededRandomOperationsMatchABruteForceModel` | The tree query agrees with a naive model |
| Forced schedule | `competitorWaitsOutsideTheCriticalSectionAndThenLoses` | The atomic decision |
| Races | two `@RepeatedTest(50)` tests | Sampling of real contention |

The **differential test** is the one that earns the sorted-map design its trust. A tree with `floorEntry` and `subMap` is easy to get subtly wrong at boundaries: an off-by-one in the exclusive bound reports a phantom conflict or misses a real one. The test keeps a plain list model in which "free" is defined by brute force (`noneMatch(live and overlaps)`), applies 3,000 seeded random operations to both, and after every step compares `blocked("r")` to the model's sorted live intervals. The seed and step number go into every assertion message so a failure replays exactly. This is the technique from the [model-based testing lesson](/java-lld/model-based-and-differential-testing/): write the slow, obviously correct version and make the fast one prove it agrees.

## A concrete failure trace

Suppose the sub-map bound were inclusive on the lower end, and a hold already exists at `[10, 20)` on a room. A caller asks for `[10, 15)`.

1. `floorEntry(10)` returns the existing entry, since its key equals the requested start. It overlaps, so it is added to the conflict list.
2. An inclusive `subMap(10, true, 15, false)` returns the *same* entry again.
3. The conflict list now has two copies. The code picks `get(0)` so a refusal still happens, and the bug hides.

Now take the reverse failure, where the bound is exclusive on the wrong end, so that `subMap(start, false, end, true)` includes an entry *starting exactly at* `end`. A caller asks for `[0, 10)` against an existing `[10, 20)`. That entry starts at 10, the requested `end`, and would be reported as a conflict even though the intervals only touch. The half-open table test (`"0,10,false"`) fails immediately.

The lesson of the trace is that the boundary cases are where the data structure and the interval semantics meet, and that only a table of explicit boundary rows plus a brute-force model catches them. The code and tests for `[0,10)` against `[10,20)`, `[9,11)`, and `[19,20)` are in the CSV table for exactly this reason.

## Trade-offs, with the answers hidden

| Decision | Chosen here | Alternative | The deciding fact |
| --- | --- | --- | --- |
| Overlap lookup | Sorted map, two lookups | Linear scan of entries | Needs the non-overlap invariant to hold |
| Locking | One lock per resource | One global lock | Unrelated resources should not wait |
| Hold clock | Wall clock | Monotonic ticks | Instants are comparable and displayable |
| Expiry | Lazy, evaluated at question time | Background sweeper | No lifecycle; correct without cleanup |

**Prompt 1.** When is a linear scan better than the sorted map?

<details class="tradeoff-answer">
<summary>Answer</summary>

When the number of live entries per resource is small, a scan over a list is shorter, easier to read and has no invariant to maintain: a room with a dozen bookings a day does not need a tree. The sorted map pays off when entries are numerous and queries frequent, and it relies on a precondition (live entries never overlap) that the rest of the code must keep true. The differential test in this studio is how you would justify the more complex structure: it proves the fast path agrees with the scan.

</details>

**Prompt 2.** Per-resource lock or a global lock?

<details class="tradeoff-answer">
<summary>Answer</summary>

Per-resource locks give parallelism between unrelated resources at almost no complexity cost here, because no operation touches two resources, so there is no lock ordering to manage. A global lock is still correct and slightly simpler, and may be right for a tiny deployment. The moment an operation spans two resources (a booking of a room plus a projector, say), per-resource locks need a consistent acquisition order like the one in the inventory studio, and the simplicity advantage reverses.

</details>

**Prompt 3.** What happens if the system clock jumps?

<details class="tradeoff-answer">
<summary>Answer</summary>

With a wall clock, a backward step extends every outstanding hold by the size of the step, and a forward step shortens them, possibly expiring holds immediately. Neither breaks the non-overlap invariant, because overlap is about the intervals, not the deadlines; what breaks is the *promise* made to the caller about how long the slot is held. Options: accept and document it (this studio), use a monotonic source for hold deadlines and keep wall time only for intervals, or move deadlines to a store with a single trusted clock. The right choice depends on how costly a surprised customer is compared with the cost of two time bases.

</details>

**Prompt 4.** Why does a hold block competitors at all? Why not let the first confirm win?

<details class="tradeoff-answer">
<summary>Answer</summary>

Without blocking, two people can both spend several minutes entering payment details for the same slot and one of them discovers at the final step that it is gone. Holding trades availability for a better experience and makes the collision visible early. The cost is that abandoned holds make capacity look lower than it is until they expire, which is why the deadline, its length and what happens at expiry are part of the product contract and not an implementation detail. Many systems use short holds and let the hold be extended once.

</details>

## S7. Extensions

1. **Buffers around bookings.** A cleaning gap of fifteen minutes after each booking can be modelled by storing a padded interval for blocking while returning the unpadded one to the caller. The sorted-map query is unchanged; what changes is which interval goes into `overlaps`. The extension is cheap precisely because overlap was one method on one type.
2. **Multi-resource bookings.** Booking a room *and* equipment as one decision requires holding two resource locks at once. That brings the lock-ordering rule from the inventory studio back in, with resource ids as the sort key, and the all-or-nothing check-then-apply structure.

## S8. Production boundary

Within one JVM and one `BookingService` the tests show that live intervals never overlap and holds expire at a strict deadline. They show nothing about:

- **Several application instances.** Each would have its own tree. Preventing double booking across processes needs a shared arbiter; in a relational database that is a constraint on the data itself. PostgreSQL documents exclusion constraints for exactly this: an exclusion constraint on a range column expresses "non-overlapping", where a plain `UNIQUE` is usually unsuitable for ranges.[^pgrange] The `[)` convention in this studio maps directly to that model.
- **Process restarts.** A restart forgets every hold and booking. Confirmed bookings are exactly the data that must be durable.
- **The payment step.** If confirmation involves charging a card, the slot and the charge need their own consistency story; see the [payments studio](/java-lld/case-payments-and-ledger/) and the HLD lesson on [sagas and compensation](/system/learn/sagas-and-compensation/).
- **Time.** The system's clock is one clock among many. See [clocks and causality](/system/learn/clocks-and-causality/).

For the full system-design treatment of seats, holds and double booking see [design a ticket booking system](/system/learn/design-a-ticket-booking-system/), and for the key and constraint view see [keys, constraints and invariants](/system/learn/keys-constraints-and-invariants/). The in-process version taught here is what you write inside the aggregate; the database constraint is what makes it true across processes. The OS-level view of the lock itself is in [mutexes, spinlocks and futexes](/os/mutexes-spinlocks-and-futexes/).

## Exercise: timed cold rerun

Set a 45-minute timer, close this page and the source, and rebuild a hold-then-confirm calendar for one resource with a fake clock.

Acceptance criteria:

- Half-open `Interval` with a table test covering touching at both ends, containment, symmetry and rejection of empty or reversed intervals.
- `hold`, `confirm` and `releaseHold` with a strict deadline tested one nanosecond either side.
- An overlap query that is not a full scan, plus a brute-force differential test with a seeded random sequence and the seed in the assertion message.
- One deterministic forced-interleaving test with latches and no `sleep`.
- One `@RepeatedTest(50)` race test with a `@Timeout` and finite joins.
- A written sentence stating what happens when the clock steps backwards.

<details class="knowledge-check">
<summary>Why do half-open intervals avoid a special case for back-to-back bookings, and what is the weakest assumption in the sorted-map overlap query?</summary>

With `[start, end)` the boundary instant belongs to exactly one interval, so a booking ending at ten and one starting at ten share no instant; overlap reduces to "each starts before the other ends" with no adjacency exception, and the CSV table with `0,10,false` and `20,30,false` pins it. The sorted-map query assumes that **live entries never overlap each other**. That assumption is what lets one `floorEntry` lookup plus one `subMap` replace a scan; if an insertion ever skips the conflict check, or a stale entry survives overlapping a new one, the query can silently miss a conflict. Keep the assumption true by inserting only inside the lock after the conflict query, make `retire` the single place that removes entries and sets the terminal status, and keep the differential test that compares against a brute-force model after every operation.

</details>

**Takeaway:** model the interval precisely first, as `[start, end)`. Let the data structure exploit the invariant that live entries never overlap. Make the decision and the insertion one critical section, evaluate deadlines from the clock at the moment of the question, and write down what a clock jump does instead of pretending it cannot happen.

Evidence: source in [BookingService.java](/examples/java-lld/src/main/java/lld/cases/booking/BookingService.java) and [Interval.java](/examples/java-lld/src/main/java/lld/cases/booking/Interval.java); tests in [BookingServiceTest.java](/examples/java-lld/src/test/java/lld/cases/booking/BookingServiceTest.java). Run `mvn -Dtest='lld.cases.booking.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 123 invocations, 0 failures, including two `@RepeatedTest(50)` races and one forced-interleaving test. This is the author's own run, not an independent review.

## References

[^pgrange]: PostgreSQL documentation, [8.17 Range Types](https://www.postgresql.org/docs/current/rangetypes.html): the built-in `int4range`, `int8range` and `daterange` types use a canonical form that includes the lower bound and excludes the upper bound, that is `[)`; and "While UNIQUE is a natural constraint for scalar values, it is usually unsuitable for range types. Instead, an exclusion constraint is often more appropriate."
[^treemap]: Oracle, Java SE 21 API, [`TreeMap`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/TreeMap.html): `floorEntry` returns the entry with the greatest key less than or equal to the given key; the implementation guarantees log(n) time cost for the basic operations; `subMap` takes explicit inclusive/exclusive flags for both bounds.
[^chm]: Oracle, Java SE 21 API, [`ConcurrentHashMap.computeIfAbsent`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html): "The entire method invocation is performed atomically. The supplied function is invoked exactly once per invocation of this method if the key is absent, else not at all." The documentation also warns that other updates may block while the computation runs, so it should be short.
[^junit]: JUnit User Guide, [Repeated Tests](https://docs.junit.org/current/user-guide/#writing-tests-repeated-tests) and [Timeouts](https://docs.junit.org/current/user-guide/#writing-tests-declarative-timeouts): `@RepeatedTest` declares a fixed number of repetitions, each run as its own invocation; `@Timeout` fails a test that exceeds the declared duration.
[^nano]: Oracle, Java SE 21 API, [`System.nanoTime`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime()): the value is meant for measuring elapsed time; its origin is arbitrary and it is "not related to any other notion of system or wall-clock time".
