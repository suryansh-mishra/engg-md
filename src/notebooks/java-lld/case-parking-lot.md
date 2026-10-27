---
title: "Case: a parking lot"
subtitle: "One lot, one lock, two replaceable policies and a clock you can move. The studio builds the whole thing, then asks you to rebuild it from a blank file in 45 minutes."
description: "Scope, model, implement and test a single-lot parking system: allocation and pricing as pure strategies, a ticket entity that exits once, fees computed from an injected Clock, and one lock that makes check-then-act atomic."
readingTime: "26 min"
---

A parking lot looks too simple to need design, which is why it is a good first studio. Every rule is small, and every rule can be wrong in a way that costs money or hands one space to two cars. The point is to practise the whole loop on a problem small enough to finish: decide what is in scope, name the owners, write down the invariants, implement the one interesting mechanism, break it with a forced interleaving, and test it. Later studios reuse this loop, and [the walkthrough protocol](/java-lld/the-design-walkthrough-protocol/) is the same loop in whiteboard form.

Everything here is executable. The package is `lld.cases.parking` under `public/examples/java-lld`, and the excerpts below are copied from it, not paraphrased. You need the Java 21 baseline from [the project layout lesson](/java-lld/java-21-baseline-and-project-layout/), and the test habits from [first tests with JUnit](/java-lld/first-tests-with-junit/).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-parking-lot.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-parking-lot.svg" width="960" height="540" loading="lazy" alt="Left: ParkingLot owns the free-spot book, active tickets, parked plates and next ticket id under one lock, and calls a pure allocation policy, a pure pricing policy and an injected clock. Right: sequence of enter with the lock held across policy and clock calls, and the three ticket id states unknown, active and used." /></a>
  <figcaption>Figure 1. The lot owns all mutable state behind one lock. Policies and the clock are collaborators called inside the critical section, so they must be pure and fast.</figcaption>
</figure>

## S0. Clarify and scope

Interview prompts usually say "design a parking lot" and stop. Before drawing anything, fix the boundary in writing. The first pass gets ten minutes and produces a short list, not a diagram.

**Requirements (six).**

1. The lot has fixed spots at known positions (level and number), each of size small, medium or large.
2. A vehicle of a given size enters and receives a ticket for a spot it fits in. A larger spot may hold a smaller vehicle; a smaller spot never holds a larger one.
3. Which spot is chosen is a replaceable policy.
4. On exit the lot computes a fee from how long the vehicle stayed. How the fee is computed is a replaceable policy, and the clock is injected.
5. A ticket can be used to exit exactly once.
6. A plate has at most one active ticket.

**Non-goals (stated, not forgotten).** Payments and receipts as money movement; plate recognition; reservations and pre-booking; several lots; and persistence across restarts. An interviewer who hears "reservations are out of scope, here is where they would attach" is hearing a design decision, not an omission.

**Assumptions.** One currency in whole cents; spots fixed at construction; callers are threads of one process, for example one per gate; time comes from a caller-supplied `java.time.Clock`.

## S1. Model

Ask of each noun whether it has identity or is a value, as in [entities, value objects and identity](/java-lld/entities-value-objects-and-identity/).

| Concept | Kind | Owner | Notes |
| --- | --- | --- | --- |
| `Spot` | value (record) | the lot's free-spot book | Equal by level, number and size. Natural order is distance from the entrance. |
| `VehicleSize` | enum | none | `fitsIn(spotSize)` is the only size rule. |
| `Ticket` | entity, immutable snapshot | the lot's `active` map | Identity is `TicketId`; carries plate, spot and entry `Instant`. |
| `TicketId` | value | none | A positive number issued by a counter that only grows. |
| `Receipt` | value | caller | Ticket, exit time, parked duration, fee. |
| `Money` | value (record) | none | Non-negative `long` cents; overflow-checked arithmetic. |
| `AllocationPolicy`, `PricingPolicy` | strategies | injected | Pure functions of their arguments. |
| `ParkingLot` | aggregate root | itself | Owns every mutable field and the only lock. |

The `Ticket` is a plain record because the lot, not the ticket, tracks whether it is still active. A ticket that mutated its own `closed` flag would put the "exits once" invariant in two places. Here the single `active` map is the truth, and a `Ticket` held after exit is a historical fact.

The money type is deliberately small. Amounts are `long` cents and the arithmetic uses `Math.addExact` and `multiplyExact`, which throw `ArithmeticException` on overflow instead of wrapping silently.[^math] That follows [money in minor units](/java-lld/money-minor-units-and-bigdecimal/); a `double` fee could not be compared exactly in a test.

## S2. API and contract

The studio's cap is eight public methods. The lot uses five:

| Method | Precondition | Result | Failure |
| --- | --- | --- | --- |
| `enter(plate, size)` | non-blank plate, non-null size | a new `Ticket` | `VehicleAlreadyParkedException`, `LotFullException` |
| `quote(id)` | id is active | fee if the vehicle left now; no state change | `UnknownTicketException`, `TicketAlreadyUsedException` |
| `exit(id)` | id is active | `Receipt`; spot freed | the same two exceptions |
| `freeSpotCount(size)` | none | spots a vehicle of that size could use | none |
| `activeTicketCount()` | none | tickets not yet closed | none |

**Thread-safety statement.** Every public method acquires one `ReentrantLock` and releases it in `finally`. Each call is a single atomic step as seen by other threads, so a sequence of two calls is not atomic. That last sentence is the contract that matters most: `quote` followed by `exit` can disagree, because time passes between them, and the receipt from `exit` is authoritative.

The API exposes no free set, no mutable ticket, and no way to close a spot without a ticket. The constructor takes the clock and both policies, so a lot cannot be built half-configured:

```java
    public ParkingLot(Clock clock, AllocationPolicy allocation, PricingPolicy pricing, Collection<Spot> spots) {
        if (clock == null || allocation == null || pricing == null) {
            throw new NullPointerException("clock, allocation and pricing are required");
        }
        if (spots.isEmpty()) {
            throw new IllegalArgumentException("a lot needs at least one spot");
        }
```

## S3. State and invariants

A spot is either free or held by exactly one active ticket. A ticket id is in one of three states, shown in the lower right of the figure: never issued, active, or used. There is no explicit "state" field anywhere. The state is recoverable from which collection contains the id, and that is the point: derived state cannot disagree with itself.

| # | Invariant | Enforced by |
| --- | --- | --- |
| I1 | A spot is free xor held by one active ticket | `ParkingLot.enter` removes from `freeBySize` and stores in `active` in one critical section; `exit` does the reverse |
| I2 | A plate has at most one active ticket | `parkedPlates` checked in `enter`, removed in `exit` |
| I3 | A ticket exits once | `requireActive` throws unless the id is in `active` |
| I4 | Ticket ids are unique and never reused | `nextTicketId` only increments, under the lock |
| I5 | The fee is never negative and never decreases with duration | `Money` rejects negatives; `TieredPricing.fee` structure; property test |
| I6 | A vehicle never occupies a spot smaller than itself | `VehicleSize.fitsIn`, re-checked in `enter` against whatever the policy returned |

The last row is a defence in depth worth copying. The lot does not trust the allocation policy. If a custom policy returns a spot that is not free or does not fit, `enter` throws `IllegalStateException` before mutating anything:

```java
            Spot spot = allocation.choose(size, this::nearestFree).orElseThrow(() -> new LotFullException(size));
            if (!size.fitsIn(spot.size()) || !freeBySize.get(spot.size()).contains(spot)) {
                throw new IllegalStateException("allocation policy returned an unusable spot: " + spot);
            }
            Ticket ticket = new Ticket(new TicketId(nextTicketId), plate, size, spot, clock.instant());
            freeBySize.get(spot.size()).remove(spot);
            parkedPlates.add(plate);
            active.put(ticket.id(), ticket);
            nextTicketId++;
            return ticket;
```

Read the order. Everything that can throw (the policy, the check, the clock read, the `Ticket` constructor) comes before the first mutation. After the `remove` there is no step that can fail, so a failure can never leave a spot removed without a ticket. This is the pattern from [failure atomicity](/java-lld/failure-atomicity-and-exception-guarantees/): compute first, then commit with steps that cannot fail.

The counter also separates the two failure modes exactly. An id below it that is not active must have exited; an id at or above it was never issued:

```java
        // Ids are issued 1, 2, 3... so an id below the counter that is not active has exited already.
        if (id.value() < nextTicketId) {
            throw new TicketAlreadyUsedException(id);
        }
        throw new UnknownTicketException(id);
```

A real gate cares about the difference: "already used" suggests a double scan, "never issued" a misread barcode.

## S4. Core mechanism: two policies and a clock

### Allocation

`AllocationPolicy` has one method, `Optional<Spot> choose(VehicleSize vehicle, FreeSpots free)`. The lot passes a transient view that answers one question: what is the free spot of exactly this size closest to the entrance? Two implementations show why it is a policy and not an `if`:

```java
public final class BestFitPolicy implements AllocationPolicy {
    @Override
    public Optional<Spot> choose(VehicleSize vehicle, FreeSpots free) {
        for (VehicleSize size : VehicleSize.values()) {
            if (!vehicle.fitsIn(size)) {
                continue;
            }
            Optional<Spot> candidate = free.nearest(size);
            if (candidate.isPresent()) {
                return candidate;
            }
        }
        return Optional.empty();
    }
}
```

`BestFitPolicy` walks sizes from smallest to largest and takes the nearest free spot of the first size that has one. A small car never uses a large spot while a smaller one is free. `NearestSpotPolicy` instead compares the nearest candidate across all fitting sizes and takes the closest, even if that is a large spot. The tests pin the difference with the same layout: a large spot at the entrance and two small ones further in. Nearest gives the small car the large spot; best fit gives it the small spot and keeps the large one for a truck.

Both are stateless, so they are trivially thread-safe and may be shared. The contract on the interface says what an implementor must not do, because the lot calls the policy while holding its lock: no side effects, no blocking, and no keeping the `FreeSpots` view, which is only valid for the duration of the call. This is the strategy pattern in the sense of [composition, delegation and strategy](/java-lld/composition-delegation-and-strategy/), with the extra constraint that a strategy invoked under a lock is part of the critical section.

### Pricing

The fee has four regions: a grace period that costs nothing, a first-hour price, an extra price for each further started hour, and a cap per started day. Each full 24 hours costs the daily cap. The code has to be exact about boundaries, so it is worth reading slowly:

```java
        if (parked.compareTo(grace) <= 0) {
            return Money.ZERO;
        }
        Rate rate = rates.get(vehicle);
        long fullDays = parked.toDays();
        Money fee = rate.dailyCap().times(fullDays);
        Duration remainder = parked.minus(Duration.ofDays(fullDays));
        if (!remainder.isZero()) {
            long startedHours = remainder.toHours();
            if (!remainder.equals(Duration.ofHours(startedHours))) {
                startedHours++;
            }
            Money partialDay = rate.firstHour().plus(rate.extraHour().times(startedHours - 1));
            fee = fee.plus(partialDay.min(rate.dailyCap()));
        }
        return fee;
```

`Duration.toDays()` is the number of standard 24-hour days in the duration, so the day boundary is exactly 86,400 seconds, with no calendar or daylight-saving involved.[^duration] That is a modelling choice: a parked vehicle is charged elapsed time, not calendar days. If the product rule were "per calendar day in the lot's time zone", the duration would be the wrong input, and [instants, durations, dates and zones](/java-lld/instants-durations-dates-and-zones/) explains why.

With rates of 5.00 first hour, 3.00 per extra started hour and a 20.00 cap, the parameterized test pins the interesting seconds. These are real rows from `TieredPricingTest`:

| Seconds parked | Fee (cents) | Why |
| --- | --- | --- |
| 900 | 0 | exactly the grace period is free |
| 901 | 500 | one second over starts the first hour |
| 3601 | 800 | the second hour has started |
| 21600 | 2000 | first hour plus five extra hours is 5.00 + 15.00, which meets the 20.00 cap |
| 86400 | 2000 | one full day costs exactly the cap |
| 86401 | 2500 | a second day has started: cap plus first hour |
| 90001 | 2800 | cap plus first hour plus one extra hour |

The monotonicity invariant is also checked as a property rather than by example: 5,000 seeded random pairs of durations, asserting the fee is non-negative and the later stay never costs less. The seed is printed in the assertion message, so a failure is reproducible. See [table-driven tests](/java-lld/table-driven-and-state-machine-tests/) for when to prefer each.

### The clock

`ParkingLot` never calls `Instant.now()`. It asks the injected `Clock`. The JDK documents this as the intended use: pass a `Clock` into any method that needs the current instant and time zone.[^clock] In tests a small `TestClock` that you advance by hand makes a 150-minute stay a single method call, and the expected fee of 11.00 is a plain assertion. In production you pass `Clock.systemUTC()`.

There is one honest edge. Wall clocks can step backwards (an NTP correction, a manual change). The lot does not hide that, and it does not charge a negative fee either: `stay` clamps a negative elapsed time to zero, and a test asserts that a three-hour backwards step produces a zero-duration receipt and a zero fee. Whether silently charging nothing is acceptable is a business question; the point is that the behaviour is chosen and tested, not accidental. For elapsed time inside one process, [monotonic time](/java-lld/clocks-as-dependencies-and-monotonic-time/) is the better source; a ticket that must survive a restart needs a wall-clock instant, so the studio uses `Clock`.

## S5. Concurrency and failure

**What is shared.** Four fields: the free-spot book (`EnumMap<VehicleSize, TreeSet<Spot>>`), the `active` map, the `parkedPlates` set, and `nextTicketId`. None of these collections is thread-safe, and `TreeSet` says so explicitly: concurrent modification needs external synchronization.[^treeset] All four are guarded by the one `ReentrantLock`, and a comment at the declaration says so.

**Which guard.** The lock and `unlock` pair follows the idiom in the `ReentrantLock` documentation: acquire, then `try`, then release in `finally`.[^lock] The Java memory model gives the lock its visibility meaning: an unlock of a monitor synchronizes-with every later lock of the same monitor, so what one gate thread wrote inside the critical section is visible to the next thread that enters.[^jls17] The class documentation gives `ReentrantLock` the same basic behavior and semantics as the implicit monitor lock, so using it instead of `synchronized` is a style choice here, not a safety one; the explicit shape is the one later studios reuse for `Condition` or timed attempts.

**Why one lock is enough.** The invariants span the free-spot book, the `active` map and the plate set: I1 couples the first two and I2 couples the last two. Any finer split (a lock per level, a lock per size) would need a rule about which locks to take and in what order for `enter` and `exit`, or it would let I1 break between two partial updates. The critical sections are short and the policies are pure, so finer locks are an optimization to add after measuring, at the price of the ordering rules in [locks, conditions and lock ordering](/java-lld/locks-conditions-and-lock-ordering/).

**What happens when a step fails.** Three failures are tested, each asserting that nothing changed:

- A buggy allocation policy returns a spot that does not exist. `enter` throws `IllegalStateException`; `activeTicketCount()` is still 0 and the real spot is still free.
- The pricing policy throws `ArithmeticException` during `exit`. The ticket stays active, the spot stays occupied, and a second attempt fails the same way instead of reporting "already used". The throwing call is before the first mutation in `exit`.
- A duplicate spot position is rejected at construction, so the book can never contain two spots at one position.

**The forced interleaving.** The studio requires one test that forces the bad ordering, not one that hopes to hit it. The idea is that the lock matters because *check* and *act* must be one step. To show that, the test builds a deliberately unsafe reference, `UncheckedSpotBook`, whose `take` method reads the free set in one synchronized block, calls a hook, and then removes in a second block:

```java
        Optional<Spot> take(Runnable betweenCheckAndAct) {
            Optional<Spot> candidate;
            synchronized (this) {
                candidate = free.stream().findFirst();
            }
            betweenCheckAndAct.run();
            synchronized (this) {
                candidate.ifPresent(spot -> {
                    free.remove(spot);
                    handedOut.add(spot);
                });
            }
            return candidate;
        }
```

Every individual access is synchronized, so there is no data race in the memory-model sense. The test uses a `CountDownLatch(2)` as the hook so both threads finish their *check* before either performs its *act*, then asserts that both were given the same single spot and that `handedOutCount()` is 2. That is a race condition on logic with no data race, the distinction from [race conditions, check-then-act and read-modify-write](/java-lld/race-conditions-check-then-act-and-read-modify-write/). The latch awaits with a ten-second timeout, so a broken test fails instead of hanging.

The real lot then gets the opposite test. For fifty rounds, eight threads released by a `CyclicBarrier` call `enter` on a lot with one spot. Each round must yield exactly one ticket and seven `LotFullException`s. A second test makes 160 concurrent entries across four levels and asserts all ticket ids and all spots are distinct. A third runs 300 enter/exit cycles on each of six threads over three spots and asserts at the end that no tickets are active and all three spots are free again, a conservation check for I1.

**A concrete failure trace.** Take the naive "check, then take" design, a `Set<Spot> free` and a `Map` with no shared critical section, and one free spot `L0-0`:

| Step | Thread A | Thread B | Free set |
| --- | --- | --- | --- |
| 1 | reads free, sees `L0-0` | | `{L0-0}` |
| 2 | | reads free, sees `L0-0` | `{L0-0}` |
| 3 | removes `L0-0`, issues ticket 1 | | `{}` |
| 4 | | removes `L0-0` (no-op), issues ticket 2 | `{}` |

Two active tickets now point at one spot, and invariant I1 is broken in a way no later check will notice. The fix is not a smarter data structure. It is making steps 1 and 3 one critical section, which is what `ParkingLot.enter` does by holding the lock from the plate check through `active.put`.

## S6. Tests

The package has 32 test methods in three classes. They are bounded, use no sleeps, and share a `TestClock`. The four methods in the concurrency class carry `@RepeatedTest(50)`, so one run executes 28 + 200 = 228 test cases.

| Class | Tests | Covers |
| --- | --- | --- |
| `ParkingLotTest` | 11 | policies, exit and id reuse, exception types, plate rule, injected clock, backwards clock, failure atomicity, construction |
| `TieredPricingTest` | 17 | 14 table rows, the monotonic property, negative duration, rate validation |
| `ParkingLotConcurrencyTest` | 4 | last-spot race, unique ids and spots, churn conservation, forced interleaving |

Three choices are worth copying. Test names state behaviours (`aTicketExitsOnceAndUnknownIdsAreDistinguished`). The pricing table is a `@ParameterizedTest` with `@CsvSource`, which runs one body over rows of arguments, each reported separately.[^junit-param] The concurrency tests carry `@Timeout`, which fails a test that exceeds its limit;[^junit-timeout] without it a lock bug becomes a hung build, which is worse than a red one.

**Evidence from the run that produced this lesson.** JDK 21.0.13 (`java -version` in the author's shell), JUnit 6.1.3 through the Maven Surefire plugin, command run from `public/examples/java-lld`:

```bash
mvn -Dtest='lld.cases.parking.*Test' test
```

Result: 228 test executions from 32 methods, 0 failures, 0 errors, 0 skipped; the concurrency class (200 executions) takes about one second of test time and the other two classes a few milliseconds. Each of the four concurrency methods was repeated 50 times with a fresh lot each time and no failure. That shows no flake in 50 tries each, not that no interleaving breaks the lot; the argument for correctness is the single lock, not the loop.

## S7. Extensions and what they break

1. **Reserved spots (pre-booking).** A reservation is a spot that is neither free nor held by an active ticket, so I1 becomes "free, reserved, or occupied", the free book needs a third state, and a reservation needs an expiry that uses the clock. The allocation policy must now also know which reservations are about to start. The later booking studio takes this on directly.
2. **Several lots, or levels with separate gates.** If gates are different processes, the in-memory lock stops being a lock. The same invariant now needs a database constraint or a single owner. Within one process you could route between per-level lots, but "full" can then be stale and I2 (one plate, one ticket) becomes cross-level.

## S8. Production boundary

With a database, the ticket and spot rows become a conditional insert or update, and "exactly one wins" moves from a lock into a constraint or a version check; see [in-process atomicity versus database transactions](/java-lld/in-process-atomicity-versus-database-transactions/) and the system-design lessons on [transaction boundaries](/system/learn/transaction-boundaries/) and [locks and deadlocks](/system/learn/locks-and-deadlocks/). With several nodes, a gate that times out after sending `enter` cannot know whether the ticket was issued, which is the unknown-outcome problem in [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/); the design question becomes a request id the gate repeats, as in [idempotent commands](/java-lld/idempotent-commands-and-request-ids/).

## Trade-off prompts

Answer each in a few sentences before opening the hidden answers. The answers are in the single check block at the end.

1. **Nearest spot or best fit.** Which metric or invariant should decide which policy the lot ships with? Give a situation where each is right.
2. **Size as an enum or as a set of capabilities.** The code uses three sizes with `fitsIn`. What would force you to model a spot as a set of capabilities (electric charger, covered, accessible)? What does that cost in the allocation policy?
3. **One global lock or one per level.** What does each cost in correctness argument and in throughput? Which invariants cross levels?
4. **Who reads the clock.** `exit(id)` reads the time inside the lot. What breaks if the caller passes the exit time instead, and when would you accept that?

| Decision | Chosen here | Alternative | What the alternative costs |
| --- | --- | --- | --- |
| Locking | One `ReentrantLock` per lot | Per-level locks | Ordering rules, cross-level plate invariant, harder proof |
| Spot book | `TreeSet` per size, nearest = `first()` | `PriorityQueue` or a sorted list | Removal of an arbitrary spot is O(log n) on a tree set; a priority queue's arbitrary removal is O(n) |
| Policies | Pure strategies, called under the lock | Policies that query external systems | Blocking inside the critical section, so every gate waits |
| Ticket state | Derived from which collection holds the id | A `closed` flag on the ticket | Two places that must agree |
| Fee input | `Duration` of elapsed time | Calendar days in a zone | Needs a zone and daylight-saving handling, but matches "per calendar day" wording |

## Exercise: rerun it from a blank file in 45 minutes

Close this page and the source. Open an empty `ParkingLot.java`. Set a 45-minute timer. The studio is finished when all acceptance criteria below pass in your own copy.

**Acceptance criteria.**

1. Six requirements and at least three non-goals written as comments or notes before any code.
2. `enter`, `exit` and `quote` exist with the preconditions in S2, and the constructor rejects null collaborators.
3. Both allocation policies exist and a test shows they choose differently on the same layout.
4. The fee for 0, 900, 901, 3600, 3601 and 86401 seconds under your own rates is asserted in a table test, and one property or random test shows the fee never decreases.
5. A fixed `Clock` or a hand-advanced test clock drives every time-dependent assertion.
6. A ticket exits once, and an unknown id and a used id throw different exceptions.
7. A concurrent test with a barrier shows exactly one winner for the last spot, with a timeout.
8. One forced-interleaving test, using a latch, shows what breaks if check and act are separated.
9. A policy that returns an unusable spot, and a pricing policy that throws, both leave the lot's counts unchanged.

If you miss the time, note which stage consumed it (usually S4 pricing boundaries or S5) and repeat only that stage next day. The first pass normally takes about three hours, the sum of the stage times in the studio template.

<details class="knowledge-check">
<summary>Answers to the four trade-off prompts, and a self-check for the rerun</summary>

**1. Nearest or best fit.** Nearest minimizes walking distance and is simple, but it can fill large spots with small cars, so a truck is later refused while the lot still has free (small) spots. Best fit preserves the large spots and is right when large vehicles are common or spots are scarce. The deciding metric is what you optimize: customer walking time (nearest) or the rate of refusing a vehicle that would otherwise fit (best fit). A fine product answer is to start with best fit and switch only when walking distance is measured as a complaint, because both are one-class swaps.

**2. Enum or capabilities.** An enum with `fitsIn` works while size is a total order: any vehicle fits any larger spot. Capabilities (charger, covered, accessible) are not ordered, so `fitsIn` stops being a single comparison and a spot is better modelled as a set of features. The allocation policy then has to match a required set against many spots and rank partial matches, and the free book can no longer be indexed by one enum key. Keep the enum until a requirement breaks the total order.

**3. One lock or one per level.** One lock is a one-sentence proof: every invariant is checked and changed inside it. It limits throughput to one operation at a time, which is acceptable because each operation is short and a lot has a bounded number of gates. Per-level locks add concurrency but force an ordering rule for any operation that touches two levels, and I2 (one active ticket per plate) crosses levels, so the plate set still needs a global guard. Choose per-level only after measuring contention.

**4. Who reads the clock.** If the caller passes the exit time, the lot becomes a pure function of its inputs, which is easier to test but lets a buggy or hostile caller choose its own fee. Reading the injected clock inside the lot keeps entry and exit times from the same source and makes the receipt authoritative. Accept caller-supplied time only at a trusted batch boundary, such as replaying recorded events, and then validate that it is not earlier than the entry time.

**Self-check for the rerun.** A correct run has these properties. Every state change after the first mutation is infallible. The plate set, free book and active map change together under one lock. Ticket ids come from one counter that only grows. The fee table has the boundary rows 900, 901, 86400 and 86401. The interleaving test fails if you replace the single critical section with two separate ones. Policies are pure, and the lot re-validates what a policy returns.

</details>

**Takeaway:** the parking lot is a lesson in where a rule lives. Allocation and pricing are replaceable because they are pure. The invariants stay safe because one lock covers every field they couple and every throwing step runs before the first mutation. Time is a dependency, so a two-day stay is one method call in a test.

Source: [`ParkingLot.java`](/examples/java-lld/src/main/java/lld/cases/parking/ParkingLot.java), [`TieredPricing.java`](/examples/java-lld/src/main/java/lld/cases/parking/TieredPricing.java), [`BestFitPolicy.java`](/examples/java-lld/src/main/java/lld/cases/parking/BestFitPolicy.java), [`ParkingLotConcurrencyTest.java`](/examples/java-lld/src/test/java/lld/cases/parking/ParkingLotConcurrencyTest.java). Run `mvn -Dtest='lld.cases.parking.*Test' test` from `public/examples/java-lld`. Next studio: [a vending machine](/java-lld/case-vending-machine/), where the state machine has money in it.

## References

[^math]: Oracle, [`java.lang.Math` (Java SE 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html), `addExact` and `multiplyExact`: throw `ArithmeticException` if the result overflows the type, as read for this lesson.
[^duration]: Oracle, [`java.time.Duration` (Java SE 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/Duration.html), `toDays()`: the number of days in the duration, where a day is 24 hours.
[^clock]: Oracle, [`java.time.Clock` (Java SE 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/Clock.html), class description: "Best practice for applications is to pass a Clock into any method that requires the current instant and time-zone."
[^treeset]: Oracle, [`java.util.TreeSet` (Java SE 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/TreeSet.html), "Note that this implementation is not synchronized": concurrent modification requires external synchronization.
[^lock]: Oracle, [`java.util.concurrent.locks.ReentrantLock` (Java SE 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/ReentrantLock.html), class description and its example of `lock()` followed by `try` and `unlock()` in `finally`.
[^jls17]: Oracle, [The Java Language Specification, Java SE 21, chapter 17, section 17.4.5 "Happens-before Order"](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html): an unlock action on monitor m synchronizes-with all subsequent lock actions on m.
[^junit-param]: JUnit, [User Guide 6.1.3, "Parameterized Classes and Tests"](https://docs.junit.org/6.1.3/writing-tests/parameterized-classes-and-tests.html), `@ParameterizedTest`, `@ValueSource` and `@CsvSource`, each invocation reported separately.
[^junit-timeout]: JUnit, [User Guide 6.1.3, "Timeouts"](https://docs.junit.org/6.1.3/writing-tests/timeouts.html): `@Timeout` fails a test, test factory, template or lifecycle method that exceeds a given duration.
