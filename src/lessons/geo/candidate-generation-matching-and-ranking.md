---
title: "Candidate generation, matching, and ranking"
subtitle: "Retrieving plausible candidates, ordering them, assigning them across requests, and making the assignment exclusive are four separate jobs."
description: "How the candidate-generation and ranking funnel works, how eligible, available, fresh, and claimed drivers differ, why greedy and joint assignment can disagree, and how an atomic conditional write with expiring offers prevents double booking."
readingTime: "10 min"
---

"Find the nearest driver" hides at least four decisions. Who is worth considering, in what order, in combination with which other requests, and who actually gets the job? Systems that merge these into one query are simple until two riders want the same driver, or until the nearest driver by straight line turns out to be across a river.

## A funnel, not a sort

Covington and colleagues describe YouTube's recommender as two stages: candidate generation narrows millions of videos to hundreds, and ranking scores those hundreds with richer features and shows dozens.[^cov] The same shape fits geo-matching, with invented counts below. The point is to spend cheap work on many items and expensive work on few. Candidate generation is judged on recall: anything it drops is lost, and ranking cannot recover it.

<figure class="lesson-figure" tabindex="0"><a href="/images/lessons/geo/matching-funnel.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/lessons/geo/matching-funnel.svg" width="960" height="540" loading="lazy" alt="Five boxes narrowing from all online drivers (100,000) to spatial candidates (120), eligible fresh available drivers (40), top 5 by ETA, and one claimed driver, with a note beside each stage." /></a><figcaption>An invented funnel. Each stage answers a different question.</figcaption></figure>

| Stage | Question | Typical data | If it is wrong |
|---|---|---|---|
| Candidate retrieval | Who could be close? | Spatial index, exact distance ([Spatial indexes and bounding boxes](/system/learn/spatial-indexes-and-bounding-boxes/)) | A good driver is never considered |
| Eligibility | Who may serve this request? | Vehicle type, region, account status | A forbidden match is offered |
| Availability and freshness | Who is free and recently located? | Volatile status hint with a TTL | An offer goes to a busy or absent driver |
| Ranking | Who is best? | Route ETA, price, acceptance odds | Slow pickups, extra latency |
| Matching | Who goes with whom across requests? | Cost matrix and constraints | A locally good, globally poor assignment |
| Claim | Who now owns this driver? | Atomic conditional write | Double booking |

**Eligible, available, and claimed are different facts.** Eligibility changes slowly. Availability and location change every few seconds, so keep the discovery copy as TTL state, as discussed in [TTL and eviction](/system/learn/ttl-and-eviction/) and [Freshness and invalidation](/system/learn/freshness-and-invalidation/). That copy is a hint for finding candidates. The authoritative status lives in the claim row, and a cache entry expiring must never turn a driver who is busy there into an available one. A missing hint can drop a candidate, and the claim write still decides.

## Stale locations

A driver's last position is old by the time you use it. The safe widening of the candidate radius is `r + d_max + e_gps`, where `d_max` is an upper bound on how far the driver could have moved and `e_gps` is the position error. That bound holds only if its inputs are true bounds: the age must run from when the sample was taken, so it includes batching delay and the uncertainty of the device clock, not just the server receipt time, and the speed must be a real maximum for that vehicle and road type. With an invented 50 km/h (13.9 m/s) speed bound, a sample 15 s old gives 208 m, and a sample taken 15 s before a 15 s batch arrives is 30 s old, or 417 m, even if it arrived a moment ago. If you cannot bound those terms, the widened radius is a heuristic, so treat the result as best-effort. Then recheck distance or ETA with the freshest position before offering. The distance rules from [Coordinates, distance, and nearby queries](/system/learn/coordinates-distance-and-nearby-queries/) still apply, and straight-line distance is a filter, not an ETA.

## Ranking is not matching

Ranking orders candidates for one request. Matching assigns across requests, and a rule that is best for each request in turn can be worse overall. Costs below are pickup ETAs in minutes:

| | D1 | D2 |
|---|---|---|
| R1 | 2 | 3 |
| R2 | 3 | 9 |

Handling R1 first or taking the cheapest pair first sends D1 to R1, leaving R2 with D2 for 2 + 9 = 11. Assigning R1→D2 and R2→D1 costs 3 + 3 = 6. A brute-force check over both permutations confirms 6 is the minimum. This is an assignment problem, a minimum-weight matching in a bipartite graph, with polynomial-time solvers such as SciPy's `linear_sum_assignment`.[^scipy] Joint matching needs a short batching window to see several requests, which adds delay, and "total ETA" is a product choice that ignores fairness among drivers and riders.

Contrast the exchange order book in Xu and Lam: it matches buyers and sellers, but by a fixed rule, price level then arrival order, so a queue per price level and a map from order ID suffice. The book's O(1) claims are for placing, matching, and canceling at those queues, not for matching problems in general.[^xu10] Driver matching has continuous costs and constraints, so a simple queue is not enough.

## Making a claim exclusive

Two matchers can both read driver D as available, so the write must carry the condition. A conditional `UPDATE` on the driver row protects the driver only. Nothing stops the same rider's request from being matched to two different drivers by two matchers or by a retry, and then both drivers are told to go. A complete assignment claims both sides, the request and the driver, in one transaction, under stable IDs. Every path that touches both rows (claim, accept, release, and the expiry reaper) must lock them in the same order, here request first and then driver, so two paths cannot wait on each other in a cycle.

The application, not the SQL alone, decides whether to commit. The guards below enforce exclusivity (the statuses) and the eligibility predicates that are stored on the driver row, so the check and the claim happen in one decision. In this sketch, `tx.execute(...)` returns the affected-row count:

```python
tx = db.begin()
req = tx.execute("""UPDATE ride_requests
    SET status = 'offered', offer_id = %s, driver_id = %s
    WHERE id = %s AND status = 'searching'""", (offer, driver, request))
if req != 1:                       # cancelled, or already holds an offer
    tx.rollback(); return "stop"
drv = tx.execute("""UPDATE drivers
    SET status = 'offered', offer_id = %s,
        offer_expires_at = clock_timestamp() + interval '15 seconds'
    WHERE id = %s AND status = 'available'
      AND account_status = 'active' AND vehicle_type = %s""", (offer, driver, vehicle_type))
if drv != 1:                       # missing, busy, or failing the predicates: undo the request claim
    tx.rollback(); return "try next candidate"
tx.commit()                        # reached only when both counts were 1
```

A driver that is missing or busy therefore never leaves a request-only claim behind: the rollback releases the request, and the matcher moves on.

Unique partial indexes on active offers per request and per driver let the database reject a second active offer that the application logic missed. `offer_id` is chosen before the first attempt, for example from the request ID and attempt number. If the connection drops and the outcome is unknown, retry by reading the rows by that offer ID. A retry then finds its own earlier claim instead of creating a second offer.

Zero rows from the driver update does not mean another matcher won. The driver may be missing, busy, failing an eligibility predicate, or already offered something else, and the code should treat those as "this candidate is not usable now". In PostgreSQL's Read Committed mode, a concurrent `UPDATE` waits for the first transaction, then re-evaluates the `WHERE` clause against the updated row version, so only one claimant sees a row count of 1 for that driver.[^pgiso] Other databases need an equivalent compare-and-set. See [Scheduling and work claims](/system/learn/scheduling-and-work-claims/) and [Isolation and anomalies](/system/learn/isolation-and-anomalies/).

<figure class="lesson-figure" tabindex="0"><a href="/images/lessons/geo/claim-race-sequence.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/lessons/geo/claim-race-sequence.svg" width="960" height="540" loading="lazy" alt="Sequence diagram. Matchers A and B both read driver D as available. A's conditional update returns one row. B's identical update waits, re-checks the condition after A commits, returns zero rows, and B offers driver D2 instead." /></a><figcaption>The driver-row race only: the condition in the write, not the earlier read, decides the winner. The request-side claim is a second conditional write in the same transaction.</figcaption></figure>

An offer is a claim with a lifetime, and expiry is where SQL time semantics bite. In PostgreSQL, `now()` is the start time of the transaction, not the current time.[^pgtime] An accept statement with `offer_expires_at > now()` that waited on a row lock compares against a time from before the wait, so it can accept an offer that expired while it was waiting. A time condition inside the same statement that waits for the lock is evaluated against the row version found first, and is not guaranteed to be re-evaluated if the row is unchanged. If you promise a strict cutoff, lock the row first, then check fresh time in a later statement:

```sql
-- accept: exclusivity and expiry only; eligibility is not re-checked here
BEGIN;
SELECT 1 FROM ride_requests WHERE id = :request FOR UPDATE;   -- same order as claim:
SELECT 1 FROM drivers       WHERE id = :driver  FOR UPDATE;   -- request, then driver
-- both contended locks are held, so the cutoff is checked only now
UPDATE drivers SET status = 'accepted'
WHERE id = :driver AND offer_id = :offer AND status = 'offered'
  AND offer_expires_at > clock_timestamp();                   -- application requires 1 row
UPDATE ride_requests SET status = 'accepted'
WHERE id = :request AND offer_id = :offer AND status = 'offered';  -- application requires 1 row
-- the application commits only if both counts are 1, otherwise it rolls back
```

Both locks come before the time check, so no later wait can make the cutoff stale. If eligibility can change between offer and accept, add the same predicates to the driver update. A complete release or reaper step uses the same lock order and moves the request and the driver together under the same `offer_id`, each guarded by its current state: accept takes both from `offered` to `accepted`, and release or expiry returns the request to `searching` and the driver to `available`. If either guarded update affects 0 rows, roll back and inspect, so an accepted driver is never left attached to a request that has been freed, and a freed request never keeps pointing at a driver who has moved on.

Otherwise define a weaker rule, such as a grace period on accept, or make expiry only a reclaim rule: the offer stays valid until a reaper clears both rows with the same `offer_id` compare-and-set. A stale release then cannot free a driver who has taken another offer.

Timeouts do not prove the driver's phone has not seen the offer, so a late accept can still arrive and the server must decide by the row, not the message. A tap on "accept" is an acknowledgment, not the start of the trip, and a push notification is not part of the database transaction, so it can be lost or delayed. [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) and [Leases and fencing tokens](/system/learn/leases-and-fencing-tokens/) cover the general patterns. A token or lease by itself protects nothing. Protection comes when the storage layer enforces a conditional guard, such as an `offer_id` or fencing-token comparison on the write, and it still does not make external effects transactional.

<details class="knowledge-check">
<summary>Knowledge check: matcher B read D as available, then A claimed D. Why is a plain <code>UPDATE drivers SET status = 'offered' WHERE id = D</code> unsafe, and what does the conditional version return for B?</summary>

Without `AND status = 'available'`, B's update succeeds anyway and overwrites A's offer, so two riders both think they own D. With the condition, B's update affects 0 rows after A's claim, and B moves to its next candidate. The zero could also mean D went offline, so the code treats it as "unusable", not proof of a rival. The driver guard alone also leaves one rider free to hold two drivers, so the request is claimed in the same transaction.

</details>

**Takeaway:** Retrieve broadly and cheaply, filter for eligibility and freshness, rank the survivors, match across requests when the objective needs it, and make ownership of both request and driver exclusive with atomic conditional writes under stable offer IDs. Expiry needs care, because `now()` is the transaction start time.

## References

[^cov]: Covington, P., Adams, J., and Sargin, E., ["Deep Neural Networks for YouTube Recommendations"](https://doi.org/10.1145/2959100.2959190), RecSys '16, §2 System Overview and Figure 2. Candidate generation and ranking, "millions", "hundreds", "dozens". The geo mapping and the stage counts in the figure are illustrative.
[^scipy]: SciPy, ["scipy.optimize.linear_sum_assignment"](https://docs.scipy.org/doc/scipy/reference/generated/scipy.optimize.linear_sum_assignment.html). Linear sum assignment is minimum-weight matching in a bipartite graph. The 2×2 ETA example, the 11 versus 6 totals, the brute-force check, the 208 m figure, and the SQL are the lesson's own.
[^xu10]: Xu, A. and Lam, S., *System Design Interview – An Insider's Guide (Volume 2)*, ByteByteGo imprint / © Byte Code LLC, 2022, Ch. 13 "Stock Exchange", printed pp. 395–396 (PDF pp. 396–397). Order book by price level, doubly-linked list per level, and a map from order ID for O(1) cancel. Only these pages were read.
[^pgtime]: PostgreSQL, ["Date/Time Functions and Operators"](https://www.postgresql.org/docs/current/functions-datetime.html). `now()` is the start of the current transaction, `statement_timestamp()` the start of the current statement, and `clock_timestamp()` changes during statement execution. The SQL and outcomes here are the lesson's own and were run on PostgreSQL 16.14: with a lock held for 4 s on an unchanged row and an offer expiring after 2 s, a waiting accept using `now()` or `clock_timestamp()` in the same statement still succeeded, and the lock-first version rejected it. Two matchers with a driver-only guard each offered a different driver to the same request, and the two-sided claim let only one succeed.
[^pgiso]: PostgreSQL, ["Transaction Isolation"](https://www.postgresql.org/docs/current/transaction-iso.html), §13.2.1 Read Committed. A concurrent UPDATE waits for the first transaction and then re-evaluates the WHERE clause on the updated row version.
