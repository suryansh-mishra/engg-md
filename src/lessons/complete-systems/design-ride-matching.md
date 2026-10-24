---
title: "Design ride matching"
subtitle: "Matching a rider to a driver is a conditional state change on two rows, taken in a fixed lock order, and everything around it only suggests who to try."
description: "A bounded ride-matching design: candidate search and routed ETA ranking, offers that are not claims, one transaction that locks ride, driver and offer in a global order and then claims all three with a fresh clock, races between accept, cancel and expiry, lost acknowledgments, completion guards, and cancellation as compensation."
readingTime: "14 min"
---

Matching looks like a geometry problem: find the closest driver. The correctness problem is different and smaller: make sure that when two things try to claim the same driver, or the same ride, exactly one wins. Geometry decides who to ask first. A database transition decides who gets the ride.

## Scope and invariants

Assume one city or region, one database primary for ride and driver state, and a dispatcher that offers a ride to one driver at a time, who accepts or declines. Pricing, pooled rides, batch optimization, and maps are out of scope. Finding nearby drivers is the subject of [Design nearby search](/system/learn/design-nearby-search/), and [Candidate generation, matching, and ranking](/system/learn/candidate-generation-matching-and-ranking/) covers the funnel; this lesson starts from a candidate list.

Invariants:

1. **A ride has at most one driver,** and **a driver has at most one active ride.**
2. **Both are claimed in the same atomic step,** and every transition takes its row locks in one global order.
3. **Identity comes from stored state.** The ride and driver of an accept are those stored on the offer, and the offer must belong to the authenticated driver. The client does not supply them.
4. **An expired offer cannot be accepted,** judged by a clock read *after* all the contended locks are held.
5. **Retries are harmless and honest.** A repeated accept returns the historical result and the current state, and never resurrects a cancelled trip.
6. **Every release and completion names the ride it expects,** so a late message cannot free a driver who has moved on.
7. **Availability is stored state,** not something inferred from location or silence.

| Access | Pattern | Rule |
|---|---|---|
| Find candidates | nearby drivers, fresh location | a suggestion only |
| Rank candidates | routed travel time for the few nearest | an estimate |
| Offer | lock ride, expire a stale offer, insert one open offer | not a claim |
| Accept | lock ride, driver, offer; then claim all three | conditional, atomic |
| Cancel, complete, expire | same lock order, guarded by current ride and state | not fully reversible |

## Minimal topology

A rider service writes the ride. A dispatcher finds candidates, ranks them with a routing service, and creates offers. The driver app receives the offer and sends accept or decline. All state transitions run in one relational database, and each transaction that changes state also writes its outbox row, so notifications are published from committed state; see [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/). State lives in three tables:

- `rides(id, status, driver_id)`, with status `requested`, `assigned`, `en_route`, `on_trip`, `completed`, or `cancelled`. A partial unique index on `driver_id` for the active statuses is a backstop.
- `drivers(id, status, current_ride_id, location, located_at)`, with status `available`, `busy`, or `offline`.
- `offers(id, ride_id, driver_id, status, expires_at, accepted_at)`, with status `open`, `accepted`, `declined`, or `expired`. `ride_id` and `driver_id` never change after insert. A partial unique index allows one `open` offer per ride.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-connected-ride-claim-both-rows.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-connected-ride-claim-both-rows.svg" width="960" height="540" loading="lazy" alt="Two accept requests for the same driver each run one transaction. Each reads its offer for the authenticated driver, locks ride, driver and offer in that order, and then in a later statement checks expiry with a fresh clock and runs three conditional updates plus an outbox insert. The first commit wins; the second waits, then finds the driver busy, rolls back and reports no longer available. A lower row separates authority, the stored rows, from non-authority such as location age, a hold, or a worker's timer." />
  </a>
  <figcaption>Figure 1. Two accepts race for one driver. Each locks ride, driver and offer in the same order, then checks the clock in a later statement and claims all three rows in one transaction.</figcaption>
</figure>

## Candidates are suggestions

The nearby query returns drivers with a fresh `located_at` inside a radius, with the cover and exact-distance steps described in the nearby lesson. Then the dispatcher ranks the nearest few by travel time. Straight-line distance can be badly wrong across a river or a one-way system. OSRM's table service, for example, returns durations of the fastest routes between points, and it says its distances are the distances of those routes, not the shortest distance between the coordinates; if no route is found, an option falls back to straight-line distance and an assumed speed.[^osrm] Label any such fallback as an estimate and never present it as an ETA you computed from roads.

Location and availability are different facts. A driver with a fresh GPS fix can be busy. A driver whose last fix is 15 minutes old may be anywhere, so exclude them from candidates, but do not read the silence as "still available" or as "offline" either. A location or heartbeat timeout is a guess about failure, not a measurement of it.[^vit-fd] A driver's stored status changes only through explicit locked transitions: going online or offline, accepting, completing, or a release.

## An offer is not a claim

An offer says "driver d may take ride r until time T." It reserves nothing. A partial unique index allows at most one open offer per ride, because a unique index can be restricted to the rows that satisfy a predicate.[^pg-partial] A driver may hold offers for two rides at once, and whichever accept commits first wins. This keeps a stuck app from stranding a driver, at the cost of an occasional "no longer available" message.

### Creating an offer

The index has a trap. An offer whose `expires_at` has passed still has status `open` until something changes it, and the index still counts it, so a new offer for the same ride fails. The dispatcher therefore expires stale offers in the same transaction that creates the new one:

1. Lock the ride row, and check it is still `requested`.
2. `UPDATE offers SET status = 'expired' WHERE ride_id = r AND status = 'open' AND expires_at <= clock_timestamp()`.
3. Insert the new offer. If an unexpired open offer remains, the insert violates the index; treat that as "an offer is still outstanding" and wait.

A background sweeper may also mark offers `expired`, for tidiness and for telling the rider. Accept safety does not depend on it, because accept compares `expires_at` itself. Dispatch does not depend on it either, because dispatch expires stale offers under the lock. What still needs a trigger is re-dispatching a ride whose offer lapsed: a retry timer on `requested` rides.

## The claim transaction

When the authenticated driver `D` accepts offer `o`:

1. **Derive, don't trust.** Read the offer `WHERE id = o AND driver_id = D`. No row means this is not your offer. The ride `r` is the offer's stored `ride_id`, which never changes after insert. Never take `r` or `d` from the request body.
2. **Lock in one global order:** ride `r`, then driver `D`, then offer `o`, each `SELECT ... FOR UPDATE`. Every path that touches these tables uses the same order: accept, cancel, expiry, completion.
3. **Check expiry now, from one fresh time sample.** In a statement after the locks, run `SELECT clock_timestamp()` and keep the result as `t`. Then `UPDATE offers SET status = 'accepted', accepted_at = $t WHERE id = o AND status = 'open' AND expires_at > $t`. Using the same `t` for the predicate and for `accepted_at` means the recorded time can never fall after the expiry that admitted it. Zero rows means expired or already decided.
4. `UPDATE drivers SET status = 'busy', current_ride_id = r WHERE id = D AND status = 'available'`. Zero rows: roll back, "no longer available."
5. `UPDATE rides SET status = 'assigned', driver_id = D WHERE id = r AND status = 'requested'`. Zero rows: roll back; the ride was cancelled or taken.
6. Insert the outbox row announcing the assignment, and commit. All of it is one transaction, so state change and event succeed or fail together; see [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/).

The two races in steps 4 and 5 are conditional writes: a write that takes effect only if the state it relied on is still true, which DDIA presents as the alternative to a read-modify-write cycle.[^ddia] In PostgreSQL's default isolation level, a concurrent `UPDATE` waits for the first updater and then re-evaluates its `WHERE` clause on the new row version.[^pg-iso]

### Why the clock check is a separate statement

`now()` is the transaction's start time, so it is wrong for expiry. It can be many seconds earlier than the moment the locks were granted. The tempting fix is `... WHERE expires_at > clock_timestamp() ... FOR UPDATE` in one statement. In a test against PostgreSQL 16, a statement like that waited on a lock held by another transaction that left the row unchanged, then returned the row although the offer had expired during the wait. The condition had been evaluated before the wait.[^own] So acquire every contended lock first, and read the clock in a statement that runs after them. An accept that waited behind a cancel or another accept is then judged by a time taken after the wait, not before it. That time is an admission cutoff: the offer was still unexpired at `t`. It is not a promise that the transaction commits before `expires_at`, since the remaining statements and the commit take a little longer; if that gap matters, shorten the offer's `expires_at` by a margin rather than claiming the commit lands inside it. The clock is the database primary's, the same one that wrote `expires_at`. The phone's clock is never consulted.

### Order, deadlocks, and the backstop

Locks are held implicitly by every `UPDATE`, so "no locks are needed" is false. Row locks are the mechanism. A fixed order is what keeps them safe. In the test, one path locked ride then driver while another locked driver then ride, and PostgreSQL aborted one with a deadlock error.[^own] With one order everywhere, those two paths queue instead. Cancel reads `rides.driver_id` after locking the ride, and then locks that driver, which fits ride-then-driver. See [Locks and deadlocks](/system/learn/locks-and-deadlocks/). Still wrap each transaction in a bounded retry (say three attempts with jitter) for deadlock and serialization errors that a missed path or an index lock could produce, and surface a failure after that.

In step 4 the conditional update goes before the ride update. In the test, putting the ride update first let a second accept for a busy driver reach the partial unique index `one_active_ride_per_driver` on `rides(driver_id)` and fail with a unique violation. The index did its backstop job, but a constraint error is a poor control flow. The race itself is a lost update on the driver row, or a constraint violation, depending on which write loses. It is not "SQL write skew," which DDIA describes as two transactions reading the same rows and then updating different objects; its remedies include explicitly locking the rows the decision depends on, and a uniqueness constraint where the rule is one.[^ddia] Locking the rows up front is exactly that.

### No lock service

There is no leased lock on a driver, no Redis key, and no time limit on a hold. A worker that holds a lease and pauses can wake after the lease expired and act anyway, which needs a fencing token checked by the resource; see [Leases and fencing tokens](/system/learn/leases-and-fencing-tokens/). Here the resource is the database, and it enforces the rule itself with row locks and conditional updates. Anything that sounds like a hold, such as a dispatcher's "driver reserved" flag, a cache entry, or a worker's timer, is a hint for ranking and never an authority.

## Races around accept

**Cancel and accept.** Both lock the ride first, so one goes first. Cancel moves the ride to `cancelled` and closes any open offer for it in the same transaction. If cancel commits first, the waiting accept finds its offer no longer open (or, failing that, the ride no longer `requested`) and rolls back, with the driver still available. In the test, that is what happened.[^own] If accept commits first, cancel then runs against an `assigned` ride, which is cancellable: the ride becomes `cancelled` and the driver is released. Both orders are valid outcomes, and both leave consistent rows. In the second, the offer stays `accepted` as history, and `rides.driver_id` stays as the record of who was assigned.

**Lost acknowledgment.** The phone retries an accept whose reply was lost. Step 1 finds the offer, step 3 changes zero rows, and the handler reads it: `accepted` by this driver means the earlier accept committed. Return that historical result together with the ride's current state. If the ride has since been cancelled, the response says "accepted earlier; ride now cancelled." It must not re-run the claim, and it must not resurrect the trip. In the test, this retry returned the accepted offer and a `cancelled` ride.[^own]

**Release and completion.** Every release names the ride it expects: `UPDATE drivers SET status = 'available', current_ride_id = NULL WHERE id = d AND current_ride_id = r`. Completion likewise requires `rides.driver_id = d` and an active status. A late cancel for `r1`, delivered after the driver was assigned `r2`, finds `current_ride_id = r2` and changes nothing. Without the guard it would free a driver who is mid-trip on another ride.

## Cancellation is compensation

Cancelling is a locked, conditional transition: `cancelled` where status is in (`requested`, `assigned`, `en_route`), then release the driver as above. It cannot undo everything. The driver may have driven for four minutes, a push notification was sent, and a payment authorization may exist. Those are side effects handled by compensating actions, such as a cancellation fee or releasing a hold, with idempotency keys; see [Sagas and compensation](/system/learn/sagas-and-compensation/). DDIA describes a compensating transaction as a change that corrects an earlier action when you cannot simply take it back.[^ddia] Here the database transition is atomic, but the real-world effects are not reversible, so the money side needs its own protocol.

Reconciliation is a detector, not the correctness mechanism. A periodic job finds a driver whose `current_ride_id` points to a terminal ride, or an active ride whose driver does not point back. It raises an alert, because the transactional paths above should not create them.

## Worked trace, with a failure

Ride `r1` is requested. Drivers `d1` (across a river), `d2`, and `d3` (stale location, 15 minutes old) are near.

| Step | What happens | Result |
|---|---|---|
| 1 | Candidates: `d3` has a 15-minute-old fix and is excluded; `d1` is nearer in a straight line | `d1`, `d2` remain |
| 2 | Routed ETA: `d1` is across a river, so `d2` is faster; offer `o1` goes to `d2`, expiring in 15 s | `o1` open |
| 3 | Another dispatcher offers `d2` a different ride `r2`: `o2` | `d2` holds two offers |
| 4 | `d2` accepts `o1`. The handler reads `o1` for driver `d2`, gets `r1`, locks `r1`, `d2`, `o1`, checks the clock, claims all three, writes the outbox row | commit; `r1` assigned |
| 5 | The server crashes before replying; the phone retries | `o1` is `accepted` by `d2`; reply "accepted", with the current ride state |
| 6 | `d2` taps accept on `o2` | locks `r2`, `d2`; offer check passes, driver update changes 0 rows; rollback, "no longer available" |
| 7 | A request names `o1` but is sent by `d1` | the offer lookup by authenticated driver finds nothing; rejected |
| 8 | The rider cancels `r1`; at the same moment a late "trip finished" for `r0`, an old ride of `d2`, arrives | cancel locks `r1`, `d2`, cancels, releases `d2` where `current_ride_id = r1`. The `r0` completion finds `current_ride_id` is not `r0` and does nothing |
| 9 | The phone retries the accept for `o1` once more | reply: "accepted earlier; ride cancelled." No new claim |

Step 6 is the competing claim, and step 5 a lost reply. Step 8 shows why guards name the ride: without `current_ride_id = r0`, the old completion could free `d2` right after a new assignment. None of it uses a timer or an external lock.

## Alternatives and tradeoffs

The simplest start has no offers: auto-assign. The dispatcher picks the nearest fresh candidate and runs the same claim, with ride and driver locked in order and the driver update conditional. If the driver update changes zero rows, it tries the next candidate. This removes offer expiry, the open-offer index, and accept races, at the price of drivers who cannot decline, and it fits a small fleet or a trial.

At larger scale, ride and driver rows must share a partition, usually by city, or the claim stops being one transaction. A cross-partition handoff needs a coordination protocol such as a saga with explicit compensation, which this lesson deliberately leaves out. Batching riders and drivers together, or better pricing, changes which candidate you ask, never how the claim works.

<details class="knowledge-check">
<summary>Knowledge check: an accept runs `UPDATE offers ... WHERE expires_at > clock_timestamp() ... ` in the same statement that waits for the offer's row lock, held 3 s by a transaction that leaves the row unchanged. The offer expired during the wait. Why can the accept still succeed, and what is the fix?</summary>

The condition was evaluated before the wait on the row lock, and because the other transaction left the row unchanged, the statement can proceed without re-checking it. Take the ride, driver and offer locks first with plain `SELECT ... FOR UPDATE`, then run the expiry check as a later statement, so the clock is read after all waiting is over. `now()` would be worse, since it is the transaction's start time.

</details>

**Takeaway:** ranking only chooses whom to ask. Accept derives ride and driver from the stored offer, locks ride, driver and offer in one global order, reads the clock afterwards, claims all three rows and writes the outbox in one transaction, and every release names the ride it expects.

## References

[^osrm]: Project OSRM, ["HTTP API,"](https://project-osrm.org/docs/v5.24.0/api/) Table service, OSRM documentation v5.24.0, retrieved 2026-10-23. Durations are those of the fastest routes between all pairs of coordinates; returned distances are those of the fastest routes, not the shortest distance between coordinates; `fallback_speed` estimates a duration from as-the-crow-flies distance when no route is found.
[^vit-fd]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4 (Feb 2021, not a 2nd edition), ch. 7, failure detection, PDF pp. 59–60. A perfect failure detector is impossible; pings, heartbeats and timeouts are guesses.
[^pg-partial]: PostgreSQL Global Development Group, ["11.8. Partial Indexes,"](https://www.postgresql.org/docs/current/indexes-partial.html) PostgreSQL documentation (current), retrieved 2026-10-23. A unique index over a subset of a table enforces uniqueness among the rows satisfying the predicate.
[^pg-iso]: PostgreSQL documentation, ["13.2. Transaction Isolation,"](https://www.postgresql.org/docs/current/transaction-iso.html) Read Committed, retrieved 2026-10-23. A concurrent `UPDATE` waits for the first updater, then re-evaluates the `WHERE` clause on the updated row.
[^ddia]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026): ch. 8, conditional writes (compare-and-set), printed p. 302 (PDF p. 326); write skew defined as updating different objects based on a shared read, and `SELECT ... FOR UPDATE` on the rows the decision depends on, printed pp. 304–305 (PDF pp. 328–329); ch. 13, compensating transactions, printed pp. 573–574 (PDF pp. 597–598). PDF = printed + 24.
[^own]: Author's experiments on PostgreSQL 16.14 with a three-table model (rides, drivers, offers) plus an outbox, run on 2026-10-23: a one-statement `clock_timestamp()` check with `FOR UPDATE` returned an already-expired offer after a lock wait; the accept flow above rejected it; inconsistent lock order raised a deadlock error; a stale `open` offer blocked a new offer until it was expired under the ride lock; cancel-first and accept-first outcomes and the lost-ack retry behaved as described. These are small illustrative tests, not benchmarks or proofs.
