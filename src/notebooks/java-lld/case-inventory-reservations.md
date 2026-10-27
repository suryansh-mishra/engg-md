---
title: "Case: inventory reservations"
subtitle: "A multi-SKU hold is one decision over several counters. Sorted per-SKU locks, a check pass before an apply pass, and a strict deadline keep that decision all-or-nothing inside one JVM."
description: "Design, build and test an in-process stock reservation service: all-or-nothing multi-SKU holds, ascending lock order, strict expiry on an injected clock, forced-interleaving tests, and a clear line where a database transaction has to take over."
readingTime: "22 min"
---

A shop sells a bundle of two items. A customer adds it to a cart, and for the next ten minutes the stock for both items must be set aside, so that checkout does not discover at the last step that someone else took the final unit. Setting stock aside is a *reservation*. It is a small idea, and it is a good first concurrent case study because the three hard parts of in-process design all show up in it: a decision that spans several pieces of state, a time limit, and a boundary beyond which the guarantee stops.

This studio builds that service end to end. The code is a bounded Java 21 package you can run, and every claim below is tied to a test that you can run too. The guarantee is deliberately narrow: it holds for threads inside one JVM that share one `InventoryService` object. The last section says exactly where it ends.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-inventory-reservations.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-inventory-reservations.svg" width="960" height="540" loading="lazy" alt="Left: two callers name the same two SKUs in opposite order, both are sorted to apple then pear, so the second waits on apple while holding nothing and no cycle can form; below it a two-pass check-then-apply flow. Right: a reservation state machine from ACTIVE to COMMITTED, RELEASED or EXPIRED, with a timeline showing that commit succeeds one nanosecond before the deadline and fails at the deadline." /></a>
  <figcaption>Figure 1. Two ideas carry the whole design: one global lock order for every multi-SKU operation, and a strict deadline that decides ACTIVE versus EXPIRED.</figcaption>
</figure>

## S0. Scope: what is and is not being built

Six requirements, each testable:

1. `adjust(sku, delta)` changes on-hand stock for a SKU.
2. `reserve(lines, ttl)` sets aside every line of a request, or none of them.
3. A reservation can be committed (stock is consumed), released (stock returns), or left to expire.
4. A reservation expires at its deadline, measured on an injected `Clock`.
5. Stock is never oversold: for every SKU, `reserved` is never negative and never exceeds `onHand`.
6. Concurrent callers never deadlock and never see a half-applied reservation.

Non-goals, so the exercise stays finishable in forty-five minutes:

- No persistence. A restart forgets everything. That is the boundary in the last section, not a defect to patch here.
- No multi-warehouse, backorder, or price logic. A SKU is just a string with a counter.
- No background sweeper thread. Expiry is applied lazily, which section S4 justifies.
- No fairness promise between competing callers. If two want the last unit, one wins and one gets a clear refusal.

Stating non-goals first matters because each one removes a class of design questions. A sweeper thread would bring lifecycle, shutdown and its own races; leaving it out is a decision, and a trade-off prompt later asks you to defend it.

## S1. Model

Four small types carry the model. `ReservationLine` is a SKU and a positive quantity; its constructor rejects anything else, so an invalid line cannot exist. `Reservation` is an immutable snapshot of an id, the lines, a deadline and a status. `StockLevel` is an immutable pair of `onHand` and `reserved` with a derived `available`. `ReservationStatus` is an enum with four values and an `isTerminal()` method; `ACTIVE` is the only non-terminal one.

The mutable state lives in two private classes inside `InventoryService`. A `SkuStock` owns one lock and two `int` counters. A `Hold` owns the immutable lines, the deadline and a `volatile` status. Callers never see either class. They receive `Reservation` snapshots, which is a defensive-copy decision: handing out the live `Hold` would let a caller read a status that changes under it with no lock held.

Notice what is *not* in the model: a counter for "committed". A committed reservation simply reduces `onHand` and `reserved` together. Fewer derived fields means fewer invariants to keep in sync. The only number you track is the reserved quantity, and it has a checkable definition, which is the next section.

## S2. API

Seven public operations, within the eight-method budget:

```java
public void adjust(String sku, int delta)
public StockLevel stockLevel(String sku)
public Reservation reserve(List<ReservationLine> request, Duration ttl)
public Reservation commit(ReservationId id)
public boolean release(ReservationId id)
public int expireDue()
public Optional<Reservation> reservation(ReservationId id)
```

(The class also has `forgetTerminal()` to bound memory and `assertInvariants()` as a test oracle, which is why the budget is stated as the *public contract* and the last two are named for what they are.)

Contract decisions worth writing down because callers will lean on them:

- `reserve` throws `InsufficientStockException` with the SKU, the requested and the available quantity. A refused reserve changes nothing.
- `reserve` rejects an empty request, a null or non-positive `ttl`, and a **duplicate SKU** in one request. Merging duplicates silently would hide a caller bug, so the API refuses instead.
- `commit` on an expired reservation throws `ReservationExpiredException`; on a released or already committed one it throws `ReservationStateException`.
- `release` is idempotent for released and expired reservations (it returns `false` the second time) but an error for committed ones, because committed stock is gone and cannot be handed back by a release.

The `boolean` from `release` is a small piece of API design: the caller can tell "I freed it" from "someone else already had", which makes a retry after a timeout harmless. The [idempotent commands lesson](/java-lld/idempotent-commands-and-request-ids/) explains why that property matters.

## S3. State and invariants

The invariants, written as statements a test can check while no thread is inside the service:

- For every SKU, `reserved` is never negative and never exceeds `onHand`.
- For every SKU, `reserved` equals the sum of the quantities of ACTIVE reservations that include it.
- A reservation's status only moves ACTIVE to one of COMMITTED, RELEASED or EXPIRED, and never again.
- The lines of a reservation never change after creation.

The second invariant is the strong one: it ties the counters to the reservation table, so a counter that drifts, even by one in a corner case, is detected. `assertInvariants()` checks all of this while holding every SKU lock:

```java
for (SkuStock s : all) {
    if (s.reserved < 0 || s.reserved > s.onHand) {
        throw new IllegalStateException("broken bounds for " + s.sku + ": " + s.reserved + "/" + s.onHand);
    }
    int active = activeBySku.getOrDefault(s.sku, 0);
    if (active != s.reserved) {
        throw new IllegalStateException(
                "reserved " + s.reserved + " != active reservations " + active + " for " + s.sku);
    }
}
```

Because it takes locks in ascending SKU order too, the oracle itself cannot deadlock against the code it checks. That detail is easy to miss and it is the kind of thing that turns a test helper into a flaky test.

## S4. Core mechanism

Three mechanisms, each answering one question.

### Where does the multi-SKU decision happen atomically?

Each SKU has a `ReentrantLock`. A `reserve` over several SKUs has to hold all of them across *check and apply*; holding each only for its own line would let another caller slip between two lines and break all-or-nothing. The JDK documents the lock's contract: a `ReentrantLock` is owned by the thread that last locked it and not yet unlocked, and the documented idiom is to call `unlock()` in a `finally` block.[^lock] Every critical section here follows that shape:

```java
lockAll(stocks);
try {
    for (int i = 0; i < lines.size(); i++) {
        SkuStock s = stocks.get(i);
        int available = s.onHand - s.reserved;
        if (available < lines.get(i).quantity()) {
            throw new InsufficientStockException(s.sku, lines.get(i).quantity(), available);
        }
    }
    for (int i = 0; i < lines.size(); i++) {
        stocks.get(i).reserved += lines.get(i).quantity();
    }
    Hold hold = new Hold(new ReservationId(ids.incrementAndGet()), lines, expiresAt);
    reservations.put(hold.id, hold);
    return hold.snapshot();
} finally {
    unlockAll(stocks);
}
```

Two passes, one lock scope. The first pass only reads; if any line is short it throws, and since nothing has been written, **there is nothing to roll back**. That is why this version is simpler and safer than "reserve line by line and undo on failure": an undo path is code that runs only in failure, usually with the least testing, and in a concurrent setting another thread could observe the half-reserved intermediate state anyway. Checking everything first makes atomicity structural instead of procedural.

### How are deadlocks ruled out?

Two callers that need `apple` and `pear` but name them in opposite order would, with naive locking, each take one lock and wait for the other. The cure is the classic one, and the PostgreSQL documentation states it for row and table locks: the best defense against deadlocks is generally to avoid them by being certain that all applications acquire locks on multiple objects in a consistent order.[^pglock] The same reasoning holds for in-process locks, and here the order is cheap to enforce at one place. `normalize` copies the request into a `TreeMap`, which both sorts by SKU and rejects duplicates:

```java
Set<String> seen = new HashSet<>();
TreeMap<String, ReservationLine> sorted = new TreeMap<>();
for (ReservationLine line : request) {
    Objects.requireNonNull(line, "line");
    if (!seen.add(line.sku())) {
        throw new IllegalArgumentException("duplicate sku in request: " + line.sku());
    }
    sorted.put(line.sku(), line);
}
return List.copyOf(sorted.values());
```

Because the sorted list is stored in the `Hold`, `commit`, `release` and the sweep reuse the same ascending order with no extra sorting. The caller's ordering is irrelevant, which is what the figure's left panel shows: the waiting caller holds nothing, so it cannot be part of a cycle.

One more detail: `lockAll` is exception-safe. If a hook or an interrupt throws part-way through acquiring the locks, it releases the ones already held, in reverse, before rethrowing. A helper that acquires several resources is itself a small atomic operation and needs the same all-or-nothing treatment.

### How does time work without a background thread?

A reservation has a deadline: `clock.instant().plus(ttl)`. Expiry is strict: the check is `!now.isBefore(hold.expiresAt)`, so at the exact deadline the reservation is already expired. Strictness gives a testable boundary: one nanosecond before the deadline `commit` succeeds, at the deadline it fails. Choosing "inclusive deadline" would be a legitimate alternative; what matters is that the code and the test pick one and that it is the same one in `commit`, `release` and the sweep. The `Clock` is injected, so tests use a mutable fake and never call `Thread.sleep`. The JDK's own documentation for `Clock` says its primary purpose is to allow alternate clocks to be plugged in, and that using it instead of the static `now()` methods can simplify testing.[^clock]

Expired holds only hurt when they keep stock from someone who wants it. So expiry is *lazy*: `commit` and `release` check their own deadline, and `reserve` reclaims on demand. When a request is short of stock, it sweeps expired holds once and retries once:

```java
try {
    return tryReserve(lines, stocks, ttl);
} catch (InsufficientStockException shortage) {
    if (expireDue() == 0) {
        throw shortage;
    }
    return tryReserve(lines, stocks, ttl);
}
```

The sweep runs *after* the failed attempt released its locks, so `expireDue` can take locks in its own ascending order without nesting inside the first attempt. A sweep that found nothing means the shortage is real and the original exception goes out unchanged. This costs nothing when stock is plentiful, and it needs no thread, no shutdown and no scheduler. The price is that `stockLevel` can show reserved stock that has technically expired until something touches it; that is a deliberate staleness, and the test `shortageTriggersOneReclaimOfExpiredHoldsBeforeFailing` pins down the behaviour that matters.

## S5. Concurrency and failure

There are three failure families to reason about.

**Check-then-act.** The distinct risk is that the availability check and the decrement are two steps. The repository contains a deliberately broken sibling, `demo.UnguardedInventory`, in which every access is individually atomic (an `AtomicInteger` in a `ConcurrentHashMap`) and the pair is not. Its `reserve` calls a hook between the check and the act, so a test can pause one caller exactly there. This is the same shape the [check-then-act lesson](/java-lld/race-conditions-check-then-act-and-read-modify-write/) develops; the test uses it as a negative control, proving that the test technique can actually *detect* an oversell before it is trusted to show the real service has none:

```java
Future<Boolean> a = pool.submit(() -> broken.reserve("last", 1, () -> {
    aChecked.countDown();
    await(bFinished);
}));
await(aChecked);
Future<Boolean> b = pool.submit(() -> broken.reserve("last", 1, () -> { }));
assertTrue(b.get(5, TimeUnit.SECONDS));
bFinished.countDown();
assertTrue(a.get(5, TimeUnit.SECONDS));

assertEquals(-1, broken.available("last"), "both callers passed the check: documented oversell");
```

**A forced interleaving on the real service.** The real `InventoryService` accepts an `InventoryObserver` with `beforeLock` and `afterLock` hooks. `afterLock` runs while the lock is held, so a test can park caller A *inside* its critical section, start caller B, wait until B signals it is about to contend, and only then release A. No sleep appears anywhere: every wait is a latch, so the schedule is a fact and not a hope. The assertions are exact: A succeeds, B gets `InsufficientStockException`, available is zero, and `assertInvariants()` passes. Locks also give the ordering the memory model needs: an unlock on a monitor happens-before every later lock of the same monitor,[^jls] and the `java.util.concurrent` package documents the equivalent memory-consistency property for its lock classes,[^conc] so B sees A's counter update when it finally acquires.

**Repeated stress, honestly labelled.** `concurrentMultiSkuReservesNeverOversellOrDeadlock` is a `@RepeatedTest(50)`. Each repetition starts sixteen threads behind a `CyclicBarrier`, half of them naming `a` then `b` and half `b` then `a`, against ten units of each SKU, and asserts exactly ten successes, ten reserved of each SKU, and passing invariants. A `@Timeout(30)` annotation turns a deadlock into a failure within a bounded time instead of a hung build.[^junit] Be clear about what this does and does not prove. Fifty repetitions is *evidence*, not proof; if the lock ordering were broken, this test would likely, but not certainly, hang. The deterministic evidence for ordering is the separate test `locksAreTakenInAscendingSkuOrderRegardlessOfRequestOrder`, which records the order of `beforeLock` calls and asserts it is ascending for a request given in reverse. Use stress tests to catch what you did not think of, and use scripted tests to pin what you did.

**Failure inside an operation.** Every critical section is a `try`/`finally`, and the only state change before the `finally` is in the apply pass, which runs after every check has passed and only does integer additions and a map `put`. A refused request, an unknown SKU, a duplicate SKU and an invalid TTL all throw before any counter is touched; `invalidRequestsAreRejectedBeforeAnyStateChanges` asserts the stock levels afterwards. One acknowledged limit: `int` quantities. `adjust` uses `Math.addExact` so an overflowing adjustment throws instead of wrapping.

## S6. Tests

The test class has 67 invocations from a deliberately small number of ideas:

| Idea | Representative test | Why it earns its place |
| --- | --- | --- |
| Basic accounting | `reserveReducesAvailableButNotOnHand` | Pins the vocabulary: on-hand versus reserved |
| All-or-nothing | `multiSkuReserveIsAllOrNothing` | The headline guarantee, with a failing second line |
| Input validation | `duplicateSkuInOneRequestIsRejectedNotMerged`, parameterised `nonPositiveQuantityIsRejected` | Refusals happen before state changes |
| Transitions | `illegalTransitionsAreRejectedAndReleaseIsIdempotent` | Terminal states stay terminal |
| Time boundary | `deadlineIsStrictCommitOneNanoBeforeSucceedsAtDeadlineFails` | Strict deadline, exact nanosecond |
| Lazy reclaim | `shortageTriggersOneReclaimOfExpiredHoldsBeforeFailing` | Expiry without a thread |
| Forced schedule | `forcedInterleavingCannotOversellLastUnit` | Deterministic, latch-driven |
| Negative control | `unguardedDemoOversellsWhenInterleavingIsForced` | Proves the technique detects the bug |
| Randomised model | `seededRandomOperationsKeepInvariants` | 2,000 seeded operations, invariants checked every step |
| Stress | `concurrentMultiSkuReservesNeverOversellOrDeadlock` (50 repetitions) | Catches what scripts miss |

Three conventions keep these tests trustworthy. Time is a fake clock advanced by the test, never `Thread.sleep`. Threads are named so the hook can recognise them, and every thread wait has a finite timeout (`get(5, TimeUnit.SECONDS)`), with pools shut down in `finally`. And the randomised test prints its seed and step in the assertion message, so a failure is reproducible instead of mysterious. JUnit documents `@RepeatedTest` as running a test a fixed number of times, each as its own test invocation, which is why the reports show 50 invocations for one method.[^junit]

## A concrete failure trace

Take stock `apple = 1`, `pear = 1`, and no ordering discipline: each caller locks lines in the order it was given.

1. Caller 1 asks for `[pear, apple]`; caller 2 asks for `[apple, pear]`.
2. Caller 1 locks `pear`. Caller 2 locks `apple`.
3. Caller 1 tries to lock `apple` and waits. Caller 2 tries to lock `pear` and waits.
4. Neither can proceed. The process does not crash and does not log anything; two threads are parked forever and a request thread pool slowly empties.

With the sorted order, step 2 changes: both callers target `apple` first, so one of them waits *holding nothing*. The deadlock requires a cycle in the wait-for graph, and a global order makes a cycle impossible: every edge goes from a lower-ranked SKU to a higher-ranked one.

Now the second trace, the oversell. Stock `last = 1`. Caller A reads available 1 and is descheduled before it decrements. Caller B reads available 1, decrements to 0 and returns success. Caller A resumes and decrements to -1 and also returns success. Two customers hold the same unit. In the real service the check and the apply share one lock scope, so B's read cannot happen between A's check and A's apply.

## Trade-offs, with the answers hidden

| Decision | Chosen here | Alternative | The deciding fact |
| --- | --- | --- | --- |
| Lock granularity | One lock per SKU | One global lock | Disjoint SKUs should not queue behind each other |
| Multi-SKU failure | Check all, then apply | Apply line by line, undo on failure | An undo path races and is rarely tested |
| Expiry | Lazy, on demand | Sweeper thread | No lifecycle to manage; stale until touched |
| Contention | Pessimistic locks | Optimistic versioning | Short critical sections, no retry loop |

Try each prompt before opening the answer.

**Prompt 1.** Pessimistic locks or an optimistic version number for the counters?

<details class="tradeoff-answer">
<summary>Answer</summary>

Pessimistic here, because each critical section is a few integer operations and in-memory, so the lock is held for nanoseconds and there is no retry loop to bound. An optimistic scheme (read a version, compute, compare-and-set) shines when the work between read and write is long or when the lock would span a network call; it needs a retry bound and a plan for starvation. Optimistic versioning becomes the natural choice at the database boundary, where "hold a lock across a round trip" is the expensive thing, as covered in the [conditional updates lesson](/java-lld/conditional-updates-versioning-and-locks/).

</details>

**Prompt 2.** Reclaim expired holds lazily, or run a sweeper?

<details class="tradeoff-answer">
<summary>Answer</summary>

Lazy reclaim has no thread to start, stop or test, and the clock is a plain parameter. The cost is that reported reserved counts can include expired holds until a `reserve`, `commit`, `release` or explicit `expireDue()` touches them, and memory for terminal reservations needs `forgetTerminal()`. A sweeper makes counts fresher but adds a lifecycle, a shutdown path and a new concurrent actor to reason about. Choose the sweeper only when something other than reservation traffic must observe fresh counts, and then keep the lazy path as a safety net.

</details>

**Prompt 3.** Should a request that is short on one line reserve the lines it can, partially?

<details class="tradeoff-answer">
<summary>Answer</summary>

Not by default. A partial reservation pushes a decision onto the caller (keep two of three items?) and, worse, makes a retry ambiguous. All-or-nothing gives a simple contract: either the whole bundle is held or nothing changed. Partial fulfilment is a legitimate *product* feature, but it should be a separate, explicit operation with its own result type that reports what was reserved, not a surprising behaviour of `reserve`.

</details>

**Prompt 4.** Is a global lock acceptable?

<details class="tradeoff-answer">
<summary>Answer</summary>

For a small catalogue with low traffic it is simpler and removes the deadlock question entirely, because there is only one lock. It serialises unrelated SKUs, so throughput is bounded by the critical section length times total request rate. Per-SKU locks with a global order buy parallelism at the price of the ordering rule and the `lockAll` helper. Measure before choosing: the right answer depends on request rate and bundle size, not on taste.

</details>

## S7. Extensions

Two extensions that change the design in ways worth discussing, without changing the core:

1. **Per-customer hold limits.** A customer may hold at most N active reservations. The limit is a second invariant over a different key, so it needs its own lock or a lock-ordering rule that places it consistently relative to the SKU locks. This is where "one more invariant" becomes "one more place to deadlock".
2. **Reservation extension.** `extend(id, additionalTtl)` moves a deadline. It must refuse once the reservation is expired, and it creates a decision about whether extending may exceed a maximum lifetime. The state machine does not change, but the deadline stops being immutable, which affects `snapshot()` and every test of strictness.

A third direction, reservations against *time-bucketed* stock, belongs in the [booking and holds studio](/java-lld/case-booking-and-holds/), where the interval is the key instead of a SKU.

## S8. Production boundary

State what the guarantee covers and what it does not. Inside one JVM and one `InventoryService`, the tests establish that the counters never oversell and multi-SKU requests never deadlock. They establish nothing about:

- **A second process.** Two service instances each have their own counters and locks. The in-process guarantee is silent about both.
- **A crash.** A restart loses every reservation. Customers who were told "held for ten minutes" lose the hold, and stock counters need to be rebuilt from somewhere.
- **A partial commit with an external effect.** If `commit` is followed by charging a card, the two do not share an atomic boundary. The [payments studio](/java-lld/case-payments-and-ledger/) takes up that unknown-outcome problem.

In production the stock counters and reservations are rows, and the same all-or-nothing rule is expressed as a transaction with constraints, for example a check that `reserved` never exceeds `on_hand` enforced by the database. PostgreSQL's documentation notes that at the serializable isolation level applications must be prepared to retry transactions due to serialization failures,[^pgiso] so the in-process "refuse and report" behaviour becomes "retry the whole transaction" there. The design questions carry over, including consistent lock order, but the mechanism and its failure modes change. The system-level treatment is in the HLD lessons on [transaction boundaries](/system/learn/transaction-boundaries/), [locks and deadlocks](/system/learn/locks-and-deadlocks/) and [requirements and invariants](/system/learn/requirements-and-invariants/), and the course bridge is [in-process atomicity versus database transactions](/java-lld/in-process-atomicity-versus-database-transactions/). For the OS-level view of why a blocked thread holds nothing runnable, see [mutexes, spinlocks and futexes](/os/mutexes-spinlocks-and-futexes/).

## Exercise: timed cold rerun

Set a 45-minute timer. Close this page and the source. From a blank class, rebuild a `reserve`/`commit`/`release` service for **two SKUs** with a fake clock.

Acceptance criteria:

- All-or-nothing across two SKUs, and a refused request leaves the counters untouched.
- A duplicate SKU in one request is rejected, and a non-positive quantity is rejected.
- Expiry is strict at the deadline, tested one nanosecond either side.
- A forced-interleaving test with latches (no `sleep`) in which a second caller contends for the last unit while the first holds the lock.
- One `@RepeatedTest(50)` stress test with a `@Timeout`, in which half of the callers name the SKUs in the opposite order.
- An `assertInvariants()` oracle that is itself deadlock-free.

Then compare with the reference, and list every difference as either a defect in your version or a conscious alternative.

<details class="knowledge-check">
<summary>What goes wrong if you drop the SKU sort, if you reserve line by line, and if the deadline check is inclusive on one path only?</summary>

Without the sort, two callers naming the same SKUs in opposite order can each hold one lock and wait for the other, a deadlock that leaves no exception and no log line; a bounded `@Timeout` converts it into a failing test. If you reserve line by line and undo on failure, there is a window in which other threads observe half a reservation and the undo path runs only in failure, where it is least tested; checking every line first, then applying, makes a refusal change nothing by construction. If the deadline is strict in `commit` but inclusive in the sweep, a reservation at exactly the deadline can be committed by one path and expired by the other, so stock is consumed and also returned: the invariant `reserved` equals the sum of active holds breaks. Prevent all three by writing the sorted-lock helper once, structuring `reserve` as check pass then apply pass, and routing every deadline comparison through one `isExpired` method, then proving each with a test: an order-recording hook, a refused request followed by a stock check, and a nanosecond-either-side clock test.

</details>

**Takeaway:** a multi-SKU hold is one decision. Make it atomic by holding every needed lock in one global order and by checking everything before changing anything. Make time a parameter. And say out loud that the guarantee stops at the JVM boundary.

Evidence: source in [InventoryService.java](/examples/java-lld/src/main/java/lld/cases/inventory/InventoryService.java), [InventoryObserver.java](/examples/java-lld/src/main/java/lld/cases/inventory/InventoryObserver.java), the negative control [UnguardedInventory.java](/examples/java-lld/src/main/java/lld/cases/inventory/demo/UnguardedInventory.java), and tests in [InventoryServiceTest.java](/examples/java-lld/src/test/java/lld/cases/inventory/InventoryServiceTest.java). Run `mvn -Dtest='lld.cases.inventory.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 67 invocations, 0 failures, 0 errors, 0 skipped, one method running as `@RepeatedTest(50)`. This is the author's own run, not an independent review.

## References

[^lock]: Oracle, Java SE 21 API, [`ReentrantLock`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/ReentrantLock.html): a lock is owned by the thread that last successfully locked it and has not yet unlocked it; the documented usage pattern calls `lock()` and then `unlock()` in a `finally` block.
[^pglock]: PostgreSQL documentation, [13.3.4 Deadlocks](https://www.postgresql.org/docs/current/explicit-locking.html#LOCKING-DEADLOCKS): the best defense against deadlocks is generally to avoid them by being certain that all applications using a database acquire locks on multiple objects in a consistent order.
[^clock]: Oracle, Java SE 21 API, [`java.time.Clock`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/Clock.html): the primary purpose of the abstraction is to allow alternate clocks to be plugged in as required; using it instead of static `now()` methods can simplify testing.
[^jls]: Java Language Specification, Java SE 21, [§17.4.5 Happens-before Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5): an unlock on a monitor happens-before every subsequent lock on that monitor.
[^junit]: JUnit User Guide, [Repeated Tests](https://docs.junit.org/current/user-guide/#writing-tests-repeated-tests) and [Timeouts](https://docs.junit.org/current/user-guide/#writing-tests-declarative-timeouts): `@RepeatedTest` declares a fixed number of repetitions, each executed as its own test invocation; `@Timeout` fails a test that runs longer than the declared duration.
[^conc]: Oracle, Java SE 21 API, [`java.util.concurrent` package summary, Memory Consistency Properties](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/package-summary.html): actions in a thread prior to releasing a `Lock` happen-before actions following a successful lock acquisition in another thread.
[^pgiso]: PostgreSQL documentation, [13.2 Transaction Isolation](https://www.postgresql.org/docs/current/transaction-iso.html): applications using the serializable level must be prepared to retry transactions due to serialization failures; the whole transaction is retried from the beginning.
