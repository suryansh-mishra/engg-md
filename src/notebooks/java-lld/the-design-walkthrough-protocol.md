---
title: "The eight-stage design walkthrough"
subtitle: "A fixed order of eight stages, each ending in a concrete artifact, turns an open prompt into a small design you can code, guard and test in about forty-five minutes."
description: "Walk a bike-dock station through scope, model, invariants, states, API, main flow, concurrency and failure, and tests, then fill the same template for a coat-check desk and compare it against a model answer."
readingTime: "17 min"
---

The hardest part of a design question is not any one decision. It is knowing which decision to make next, so that nothing important is skipped and nothing is argued twice. This lesson fixes an order of eight stages. Each stage produces something you can point to, so at any moment you and the interviewer can see how far you are. We apply the order to a worked example, a bike-dock station, and then you apply it to a different prompt on your own.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/the-design-walkthrough-protocol.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/the-design-walkthrough-protocol.svg" width="960" height="540" loading="lazy" alt="Eight stages in a row from scope to tests and extensions, each with its artifact below, grouped under four time bands. Beneath, the bike-dock station example shows its capacity invariant, its three dock results, and the single monitor that guards the queue and the set together." /></a>
  <figcaption>Figure 1. Eight stages, eight artifacts. The concurrency stage is not a separate design; it is an overlay on the main-flow sequence that marks shared state, the guard and the failure point.</figcaption>
</figure>

## The eight stages

| # | Stage | Artifact | Spoken claim | Course time |
| --- | --- | --- | --- | --- |
| 1 | Scope | Up to six requirements, at least three non-goals, assumptions | "This is in; this is out; I assume X." | 0 to 5 min |
| 2 | Model | Entities and value types, who owns what | "This class owns this rule." | 5 to 12 |
| 3 | Invariants | A short list of facts that always hold, each with an owner | "Each of these is enforced here." | 5 to 12 |
| 4 | States | A state list and legal transitions for each lifecycle entity | "Illegal transitions fail like this." | 12 to 17 |
| 5 | API | At most eight signatures with result types and preconditions | "Callers get this; failures look like this." | 12 to 17 |
| 6 | Main flow | One sequence for the happy path, then the distinctive algorithm in code | "Here is what happens, step by step." | 17 to 35 |
| 7 | Concurrency and failure | Shared state, the guard, what a failure leaves behind | "Two callers can interleave here; this prevents it." | 35 to 41 |
| 8 | Tests and extensions | One test per invariant, two extensions and what each breaks | "These tests prove the rules; extension X changes Y." | 35 to 45 |

The order is a dependency chain, not a ritual. You cannot list invariants before you know the entities that own them. You cannot define legal transitions before you know the facts the states must preserve. You cannot write an API before the states say which calls are meaningful when. And you cannot say where two callers collide before you know the main flow they both run. Skipping a stage does not save time; it moves the work to a later stage where it is more expensive. The failure in [the previous overview lesson](/java-lld/lld-scope-and-the-interview-loop/), where code started at minute two, is exactly an attempt to jump from stage 0 to stage 6.

## Worked example: a bike-dock station

The prompt: "Design a bike-dock station." Here are the stages, compressed.

**1. Scope.** In: dock a bike, check out a bike, report how many are docked. Out: payments, rider accounts, maintenance, multiple stations. Assumption: a station has a fixed number of docks; a check-out takes the bike that has been docked longest, so wear spreads out. In the code, a `ScopeSheet` record makes the bound a rule you cannot forget: it rejects more than six requirements or fewer than three non-goals, and it copies its lists with `List.copyOf` so a caller cannot change the sheet after construction. A test confirms the three boundaries.

**2 and 3. Model and invariants.** Two things exist: a `BikeId`, a value type that refuses a blank id, and the `DockStation` that owns the docked bikes. The invariants, each with an owner:

1. The number of docked bikes never exceeds the capacity. Owner: `DockStation.dock`.
2. A bike id is docked at most once. Owner: `DockStation.dock`, through a set of ids.
3. `checkOut` releases the bike that has been docked longest. Owner: the queue order.

**4. States.** A station has no lifecycle worth drawing. A bike does, though only from the station's viewpoint: not-docked, then docked, then not-docked again. The transition "dock while already docked" is illegal and must fail visibly. The lesson here is that not every entity needs a state diagram; draw one when a lifecycle exists.

**5. API.** Three methods carry the contract:

```java
public synchronized DockResult dock(BikeId bike)
public synchronized Optional<BikeId> checkOut()
public synchronized int dockedCount()
```

`dock` returns one of three results, and they are values, not exceptions, because "full" and "already docked" are expected outcomes, not programming errors:

```java
public sealed interface DockResult permits Docked, StationFull, AlreadyDocked {}
public record Docked(int dockedCountAfter) implements DockResult {}
public record StationFull() implements DockResult {}
public record AlreadyDocked() implements DockResult {}
```

A `sealed` interface lists every permitted implementation, so the compiler knows the result set is closed; [records, enums and sealed types](/java-lld/records-enums-and-sealed-types/) shows what that buys a caller. `checkOut` returns `Optional<BikeId>`, which is an object that holds either one value or nothing, so "no bike to release" is part of the type instead of a `null` a caller might forget to test.

**6. Main flow.** The distinctive code is the body of `dock`, and its order of checks is a decision worth saying aloud:

```java
public synchronized DockResult dock(BikeId bike) {
    if (bike == null) { throw new NullPointerException("bike"); }
    if (dockedIds.contains(bike)) { return new AlreadyDocked(); }
    if (docked.size() == capacity) { return new StationFull(); }
    docked.addLast(bike);
    dockedIds.add(bike);
    return new Docked(docked.size());
}
```

Duplicate is checked before full, so a bike that is already docked is told "already docked" even when the station is full; a different order would report "full" for it. Neither is wrong, but the choice must be deliberate and tested. The null check is a precondition: a `null` is a caller bug and fails fast with an exception, while the two expected outcomes are results.

**7. Concurrency and failure.** Two pieces of state have to agree: the queue `docked` and the set `dockedIds`. If one thread were between `docked.addLast` and `dockedIds.add` when another ran `dock` for the same bike, the second thread could pass the duplicate check and add the same bike twice. Every method is `synchronized`, so each call runs while holding the monitor of the station object. The Java Language Specification says only one thread at a time may hold the lock on a monitor, that a synchronized instance method locks the monitor of `this`, and that the lock is released when the method completes normally or abruptly.[^jls-sync] The same section's memory-model rule, that an unlock of a monitor synchronizes-with later locks of the same monitor, is what makes one caller's changes visible to the next.[^jls-hb] Even `dockedCount` takes the lock, because reading the queue's size while another thread modifies it is a data race. [Data races and happens-before](/os/data-races-and-happens-before/) explains why. Failure leaves nothing behind: every rejection returns before any write. The guard is in-process only. Two station servers sharing one physical station would each hold their own monitor, so a production answer needs a store with a uniqueness constraint; saying that sentence is part of stage 7.

**8. Tests and extensions.** One test per invariant, plus one that exercises the guard:

- docking into an empty station succeeds and returns the new count;
- docking past capacity returns `StationFull` and changes nothing;
- docking the same id twice returns `AlreadyDocked`;
- `checkOut` returns bikes in docking order;
- a checked-out bike can be docked again, which proves the set and queue are updated together;
- null and blank inputs are rejected at the boundary;
- a concurrent test: sixteen threads released by a latch each dock a different bike into a five-dock station, and exactly five succeed.

The concurrent test is bounded, and the bounds matter. It uses `@Timeout(20)` for the whole method, waits for each result with `get(10, TimeUnit.SECONDS)`, and ends in a `finally` that calls `shutdownNow` and awaits termination, so a bug produces a failing test and not a hung build. A passing run does not prove there is no race, because thread timing is not controllable; it only fails if the guard is broken and the schedule happens to expose it. A stronger discipline for forcing interleavings arrives with the concurrency lessons later in the course. Two extensions to name: a reservation expiring after a time (needs an injected clock and a new state), and multiple stations (needs a registry and a rule for which station owns a bike).

## Trade-offs in the guard

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| `synchronized` on every method | One obvious rule; invariants hold across both collections | All callers serialise | State is small and calls are short, as here |
| `ConcurrentHashMap` plus a queue, no common lock | Reads do not block each other | Two structures can disagree between steps | Never for a rule that spans both |
| Immutable snapshot swapped atomically | Reads never block | Every write copies; races between writers need a loop | Read-heavy, small state |
| No guard, document confinement | Simplest | Unsafe if ever shared | A single-threaded component with that stated |

## Edge cases to rehearse

- The prompt has no lifecycle: say so and skip stage 4 with a sentence, not silently.
- The prompt has an obvious extra feature: list it as a non-goal in stage 1, not as a surprise in stage 6.
- The interviewer changes a requirement at minute 20: return to stages 2 and 3, update the invariant list, then adjust the code. Changing code first creates a silent mismatch.
- You are behind schedule: cut stage 4 and the extensions before you cut stage 7 or the tests. [Timed mock protocol and time budgets](/java-lld/timed-mock-protocol-and-time-budgets/) turns that into an explicit list.

## Exercise: a coat-check desk

A coat-check desk accepts a coat from a guest and gives back a numbered ticket; presenting the ticket returns that coat; a ticket works once; the desk has a fixed number of hooks. Fill this template on paper or in a file, then compare with the key. Do not write code until stages 1 to 5 are filled.

```text
1 Scope:        requirements (<=6): ...
                non-goals (>=3): ...
                assumptions: ...
2 Model:        entities / values and owners: ...
3 Invariants:   (each with its owner): ...
4 States:       ticket lifecycle: ...
5 API (<=8):    signatures, result types, failures: ...
6 Main flow:    check-in and claim in sequence; the distinctive rule: ...
7 Concurrency:  shared state, guard, failure leaves: ...  production boundary: ...
8 Tests:        one per invariant (list names); two extensions: ...
```

Acceptance criteria: at least three non-goals; at least three invariants each with a named owner; the ticket lifecycle names its illegal transition; the API has no more than eight signatures and the "hooks full" and "unknown ticket" outcomes are distinguishable results; stage 7 names which state is shared, what guards it, and one sentence on where the guard stops being enough; stage 8 lists at least one test per invariant.

<details class="knowledge-check">
<summary>Model answer for the coat-check desk</summary>

1. **Scope.** In: check in a coat, claim a coat, report free hooks. Out: payment, guest identity, lost-ticket recovery. Assumptions: one desk, fixed hook count, tickets are not reused.
2. **Model.** `Ticket` (value, opaque id) and `CoatCheck` (owns hooks and the ticket-to-coat map). `Coat` is just a value the desk stores.
3. **Invariants.** (a) Occupied hooks never exceed the hook count: owner `CoatCheck.checkIn`. (b) A ticket claims at most one coat, once: owner `CoatCheck.claim`. (c) Two live tickets never share an id: owner the ticket generator inside `CoatCheck`.
4. **States.** Ticket: issued, claimed. Illegal: claiming an already claimed ticket returns an `AlreadyClaimed` result.
5. **API.** `CheckInResult checkIn(Coat)` returning `Issued(ticket)` or `HooksFull`; `ClaimResult claim(Ticket)` returning `Returned(coat)`, `UnknownTicket` or `AlreadyClaimed`; `int freeHooks()`.
6. **Main flow.** Check-in: validate, check capacity, allocate a unique id, store, return `Issued`. Claim: look up, check state, release the hook, return `Returned`. The distinctive rule is deciding whether a claimed ticket id is remembered (to say `AlreadyClaimed`) or forgotten (to say `UnknownTicket`); state the choice.
7. **Concurrency.** Shared: the map and the hook count. Guard: one lock for the desk, so check-capacity-then-store is one step. Failure leaves nothing stored. Boundary: a second desk process needs a database-generated ticket id and a uniqueness constraint.
8. **Tests.** hooks full returns `HooksFull` and stores nothing; a claimed ticket returns the right coat; claiming twice returns `AlreadyClaimed`; a fabricated ticket returns `UnknownTicket`; a bounded concurrent test that checks in more coats than hooks and counts exactly `hooks` issued tickets. Extensions: a ticket that expires (needs a clock), and a desk with several rooms (needs a routing rule).

Mark yourself on whether each stage has an artifact, not on whether your wording matches. A different but consistent answer, for example a lock-free design, is acceptable if it still states the same invariants and the same boundary.

</details>

**Takeaway:** Eight stages in a fixed order, each with one artifact and one spoken claim, make a design visible and checkable. Cut late stages when you must, never early ones, and always say where an in-process guard stops being enough.

Evidence: [DockStation.java](/examples/java-lld/src/main/java/lld/m01/walkthrough/DockStation.java), [ScopeSheet.java](/examples/java-lld/src/main/java/lld/m01/walkthrough/ScopeSheet.java), [DockStationTest.java](/examples/java-lld/src/test/java/lld/m01/walkthrough/DockStationTest.java). Run `mvn -Dtest='lld.m01.walkthrough.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 8 tests, 0 failures. The coat-check model answer is not code and was not compiled. Related: [requirements and invariants](/system/learn/requirements-and-invariants/), [API contracts and validation](/system/learn/api-contracts-and-validation/), and the next module's start, [from requirements to a model](/java-lld/from-requirements-to-a-model/).

## References

[^jls-sync]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html), §17.1 Synchronization, as retrieved: "Only one thread at a time may hold a lock on a monitor"; a synchronized instance method "locks the monitor associated with the instance for which it was invoked"; an unlock is performed automatically when the body completes "either normally or abruptly".
[^jls-hb]: Oracle, JLS SE 21, §17.4.4 Synchronization Order and §17.4.5 Happens-before Order: an unlock action on monitor m synchronizes-with all subsequent lock actions on m, and synchronizes-with implies happens-before, as retrieved.
