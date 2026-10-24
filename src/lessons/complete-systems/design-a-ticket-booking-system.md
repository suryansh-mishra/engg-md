---
title: "Design a ticket booking system"
subtitle: "A seat has one owner because one conditional write on the seat row says so; payment, expiry, and refunds are states around that write, not a transaction across it."
description: "A bounded ticket booking design: scarce seats claimed by a conditional update or unique claim, why a TTL cache lock is not ownership, deciding the hold-expiry versus payment race with a database condition, and a refund-aware booking state machine."
readingTime: "14 min"
---

Two people click the same seat at the same moment. One must win and the other must be told. The hard part is not the click. It is what happens when payment takes longer than the hold, because money lives in a system your database cannot commit with. A customer can therefore be charged for a seat that someone else now owns. The design cannot make that impossible. It makes it tracked: the charge ends in a confirmed booking or a refund that is followed to a conclusion.

## Scope and invariants

Assume one event with 500 reserved seats, sold in a burst when sales open. These numbers are illustrative: thousands of users compete for the best seats in the first minute, a hold lasts five minutes, and payment goes through an external payment service provider (PSP).

Invariants:

1. A seat has at most one owner: one unexpired hold, or one sold booking.
2. A booking is `confirmed` only if its payment succeeded and its seats are still held under that booking's hold.
3. An expired hold can be taken by someone else without a background job running.
4. Every successful payment ends either in a confirmed booking or in a refund path that is tracked to a conclusion. This is eventual, tracked compensation. There is no atomic "charged only if seated" guarantee.
5. Expiry is judged by one clock, the database's, not by each web server's, and at one defined point: the decision statement that runs after the seat rows are locked.
6. A booking's terminal decision is made once. Duplicate, late, or reordered payment notices cannot change a `confirmed` booking into a refund, or a `refund_pending` booking into `confirmed`.

See [Requirements and invariants](/system/learn/requirements-and-invariants/) for writing such rules before the design.

## Minimal topology

Web servers, one relational database that owns seats and bookings, a PSP, and a payment webhook endpoint. A cache may sit in front of seat-map reads. The seat map shown to users is a convenience, and the claim write is what counts, so a stale map only causes a failed claim; see [Design a product catalog](/system/learn/design-a-product-catalog/) for the same split.

```sql
CREATE TABLE seats (
  event_id        bigint NOT NULL,
  seat_id         text   NOT NULL,
  status          text   NOT NULL DEFAULT 'available',  -- available, held, sold
  hold_id         uuid,
  hold_expires_at timestamptz,
  booking_id      uuid,
  PRIMARY KEY (event_id, seat_id)
);

CREATE TABLE bookings (
  booking_id uuid   PRIMARY KEY,
  event_id   bigint NOT NULL,
  hold_id    uuid   NOT NULL,
  seat_ids   text[] NOT NULL CHECK (cardinality(seat_ids) > 0),
  amount_minor bigint NOT NULL CHECK (amount_minor > 0),  -- server-derived
  currency   char(3) NOT NULL,
  status     text   NOT NULL DEFAULT 'payment_pending',
  payment_id text   -- the PSP's payment identity, stored once known
);
```

## Claiming a seat

A check-then-insert flow, "count the bookings for this seat, then insert one," is the classic booking bug. Under snapshot-style isolation two transactions can both see no booking and both insert, which is write skew. The meeting-room booking example in *Designing Data-Intensive Applications* shows this pattern failing under snapshot isolation and lists locks or constraints as the fixes.[^ddia-skew]

Make the check and the write one conditional statement, and take the clock reading only after the rows are locked. Validate the request first: seat IDs are non-empty, de-duplicated, and sorted into one canonical order.

```sql
BEGIN;
SELECT seat_id FROM seats
 WHERE event_id = :event AND seat_id = ANY(:seats)
 ORDER BY seat_id FOR UPDATE;
-- application: fewer rows than requested seats means an unknown seat.
-- Reject the request as invalid. That is not the same as "busy".

UPDATE seats
   SET status = 'held', hold_id = :hold,
       hold_expires_at = clock_timestamp() + interval '5 minutes'
 WHERE event_id = :event AND seat_id = ANY(:seats)
   AND (status = 'available'
        OR (status = 'held' AND hold_expires_at <= clock_timestamp()));
-- application: if rows changed = number of seats, COMMIT.
-- Otherwise ROLLBACK and report "seat taken".
```

The application branches explicitly: it commits only when every requested seat changed, and rolls back otherwise, so an order claims all its seats or none. If the rows changed, the seats are yours. If any seat did not change, someone else has it. Acquiring the locks in sorted order is PostgreSQL's recommended defence against deadlocks.[^pg-concurrency] The same statement lets an expired hold be re-claimed, which is why invariant 3 needs no sweeper. The hotel-reservation chapter in *System Design Interview – Volume 2* compares pessimistic row locks, optimistic version checks, and a database constraint, noting that row locks can deadlock and scale poorly while a constraint is simple but harder to version-control and not supported by every database.[^xu2-hotel]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-core-ticket-booking-seat-claim.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-core-ticket-booking-seat-claim.svg" width="960" height="540" loading="lazy" alt="Left: seat row states available, held with hold identifier and expiry, and sold, with the lock-then-decide claim and the confirm update. Right: a timeline where user A holds a seat until 12:05:00, A's payment succeeds at 12:04:59, user B claims the expired seat at 12:05:10, and A's late payment notice changes zero rows so the booking needs a refund. A box says a cache lock never owns the seat and that a duplicate success for a confirmed booking is not a refund." />
  </a>
  <figcaption>Figure 1. Seat states and the conditional writes. The race on the right is settled by the seat row, not by whichever message arrived first.</figcaption>
</figure>

### Which clock reading counts

In PostgreSQL, `now()` is the transaction's start time, not the current time, and `clock_timestamp()` is the actual current time.[^pg-concurrency] That matters when a transaction waits for a lock. A single statement such as `UPDATE … WHERE hold_expires_at > clock_timestamp()` can evaluate its `WHERE` clause before it waits on a row another transaction has locked. If that other transaction commits without changing the row, Read Committed does not re-evaluate the condition, so the update can succeed after the deadline had already passed. A local PostgreSQL 17 test did exactly this. With `now()` the stale time is older than the real time, so a wait makes a takeover more cautious but makes the new hold shorter than five minutes.

So the design locks all the seat rows first, and a later statement in the same transaction takes the reading with `clock_timestamp()` and decides. Because those rows are already locked, that statement cannot be delayed by one of them. The same locked test returned zero rows after the deadline. "Expired" therefore means expired at that post-lock decision, not at the physical instant the commit lands.

### Not a cache lock

It is tempting to take `SET seat:12C token NX EX 300` in a cache and call that the hold. A TTL lock is a lease, and a lease can expire while its holder is paused; a second client then takes it and both believe they own it. The fix described in *Designing Data-Intensive Applications* is a fencing token that the protected resource checks, so a stale holder's write is rejected.[^ddia-fence] In our design the seat row with its `hold_id` is that resource, and the conditional update is the check. A cache lock can still reduce contention on one hot seat by throttling retries, but only the database write decides ownership. The cache can also be lost, evicted, or fail over. See [Leases and fencing tokens](/system/learn/leases-and-fencing-tokens/).

### The alternative: unique claim rows

Instead of pre-creating seat rows with a status, claim a seat by inserting into `seat_claims (event_id, seat_id, hold_id, status, expires_at, booking_id)` with a primary key on `(event_id, seat_id)` and a check that `expires_at` is set exactly when `status = 'held'`. A fresh claim is an insert. Taking over an expired hold is an upsert, and it must exclude sold rows, or it would steal a sold seat:

```sql
INSERT INTO seat_claims (event_id, seat_id, hold_id, status, expires_at)
VALUES (:event, :seat, :hold, 'held', :decided_at + interval '5 minutes')
ON CONFLICT (event_id, seat_id) DO UPDATE
   SET hold_id = EXCLUDED.hold_id, expires_at = EXCLUDED.expires_at
 WHERE seat_claims.status = 'held'
   AND seat_claims.expires_at <= :decided_at
RETURNING seat_id;
```

`DO UPDATE … WHERE` changes the conflicting row only if the condition holds, and locks it either way.[^pg-concurrency] A sold row has `status = 'sold'` and no expiry, so it never matches. A local test over a sold, an expired, a live, and a new seat took over only the expired and the new one. Here `:decided_at` is a clock reading sampled before the statement, so a lock wait can only make it older, which makes a takeover more cautious, never early. The uniqueness is the guard, which is easy to reason about and needs no seed data. The cost is that status transitions to `sold` and queries like "free seats" need more care. For general admission with a counter rather than named seats, the counter version is `UPDATE … SET reserved = reserved + :n WHERE total - reserved >= :n` with a `CHECK` backstop, and holds then need an explicit expiry release because a counter has no per-seat row to expire.[^xu2-hotel]

## Hold expiry versus payment

A user who pays near the deadline creates a race with the claim of the seat. Decide it with a database condition, not a timestamp comparison in application code. The confirm step below runs inside the payment handler described in the next section, after the booking row is locked.

```sql
UPDATE seats SET status = 'sold', booking_id = :booking
 WHERE event_id = :event AND seat_id = ANY(:seats)
   AND hold_id = :hold AND status = 'held';
```

The handler requires that the number of rows changed equals the number of seats. This statement and a competing claim both write the seat row, so one commits first and the other sees the result. If the hold has timed out but nobody has claimed the seat, the update still succeeds. If someone claimed it, `hold_id` no longer matches, and zero rows change. That is a deliberate rule: **expiry means "claimable by others," not "revoked at that instant."** A stricter variant adds `AND hold_expires_at > clock_timestamp()`, but only after the seat rows are locked, as in the claim above. Then the deadline is sharp at that decision statement, not at the payment's real time or at the commit, and every payment landing just after it becomes a refund. A condition written as `AND hold_expires_at > now()` is weaker still, because `now()` is the transaction start. Pick one rule on purpose. Extending the hold when checkout begins narrows the window but cannot close it, since the PSP call can still straddle any deadline.

## Booking and payment are a state machine

The PSP is not a participant in your database's transaction. A two-phase commit would need it to prepare and then wait for a coordinator, and a prepared participant blocks while it waits.[^2pc] The chapter on a hotel reservation system makes a related point: once inventory and reservations are separate services, one transaction no longer covers them, and options are two-phase commit or a saga with compensation, so the book keeps both in one relational database.[^2pc] Here that means the booking carries explicit states:

`held → payment_pending → confirmed`, or `payment_pending → refund_pending → refunded`, or `payment_pending → failed` when the PaymentIntent is definitively canceled, with `needs_review` for outcomes that need a person.

- **Starting checkout** creates the booking and a PSP payment, with the PSP's idempotency key derived from the booking ID so a retry cannot create a second payment. The details are in [Design a payment system](/system/learn/design-a-payment-system/).
- **If the hold lapses before payment starts processing**, cancel the pending payment. Stripe's documentation says a payment intent can be canceled before it is processing or succeeded and that cancellation cannot be undone.[^stripe-lifecycle] A customer may confirm just as you cancel, so the PSP's answer, not your intent to cancel, is what you record.
- **If payment succeeds but the seat is gone,** the booking becomes `refund_pending`. Issue the refund as its own idempotent operation, retry on unknown outcomes, and reconcile. A refund can fail or be rejected, so automatic compensation is not guaranteed, and `needs_review` is a real state. A refund also does not unsend messages, and whether the PSP's own fees come back depends on its terms, so the design must not promise it. See [Sagas and compensation](/system/learn/sagas-and-compensation/).
- **If the process crashes after the PSP charged** but before the database update, the webhook or a reconciler scanning `payment_pending` bookings older than a threshold finds the PSP's result and resumes from the table.

### Deciding a payment result once

Webhooks are delivered more than once and can arrive late or out of order, so the handler must make one terminal decision per booking and ignore the rest. A notice is only a prompt. First authenticate it as the provider documents, then retrieve the current payment object from the PSP, as the [payment lesson](/system/learn/design-a-payment-system/) does. The confirm path below runs only on a **verified success**: the retrieved object is `succeeded`, its provider payment ID is the one stored on the booking, and its amount and currency equal the booking's server-derived `amount_minor` and `currency`. Matching a booking ID in the notice is not enough. Then the handler locks the booking row, which serializes every payment notice for that booking:

```sql
BEGIN;
SELECT status, payment_id, hold_id, event_id, seat_ids
  FROM bookings WHERE booking_id = :booking FOR UPDATE;
```

Then the application branches on what it read:

- **No row, or `payment_id` differs from the notice's payment:** change nothing, ROLLBACK, and record the notice for review. A charge we cannot tie to this booking is never turned into a confirmation.
- **`confirmed` with the same payment:** a duplicate success. End the transaction with no changes and return success. The seats are already sold, and a duplicate must not trigger a refund.
- **`refund_pending`, `refunded`, `needs_review`, or a terminal failed booking:** the decision was already made. A late success cannot turn it into a confirmation. Record the charge and make sure a refund or review exists for it, so an unexpected charge is never silently dropped.
- **`payment_pending`:** lock the seat rows in sorted order, run the confirm `UPDATE` above, and branch again. If rows changed equal the seat count, `UPDATE bookings SET status = 'confirmed' WHERE booking_id = :booking AND status = 'payment_pending'`, insert a `booking_confirmed` outbox row, and COMMIT. The booking, every seat, and the outbox row commit together. If any seat did not change, ROLLBACK so no partial `sold` survives. Then, in a second short transaction that locks the booking again, set `refund_pending` only if the status is still `payment_pending`, and record the refund intent.

The same booking lock guards the other notices, and a failure notice is not a verdict. After a failed attempt, such as a decline, Stripe's PaymentIntent returns to `requires_payment_method` so the customer can retry, and it can still succeed later.[^stripe-lifecycle] So a `payment_failed` notice, after the same authenticate-and-retrieve step, leaves the booking `payment_pending` while the retrieved status is retryable (`requires_payment_method`, `requires_action`, `processing`). Only a definitive end closes it: the PaymentIntent is `canceled`, or the hold has lapsed and we cancelled it, which moves `payment_pending` to a terminal failed state and releases the seats. Even then, a charge that later turns up for that booking is not ignored: the handler sees a terminal booking, records the success, and routes it to `refund_pending` or `needs_review`. A stale notice arriving after `confirmed` changes nothing. Locks are held for these database statements only, never across a PSP call.

Send the "you're booked" email only from that outbox row, after the `confirmed` commit; see [Design a notification system](/system/learn/design-a-notification-system/).

## Worked trace

1. Users A and B claim seat 12C together. A locks the row, decides after the lock, and its update changes one row. B's `FOR UPDATE` waits, then B's later decision statement sees a live hold, changes zero rows, and B sees "seat just taken."
2. A starts checkout. The booking becomes `payment_pending`, a payment is created with a key derived from the booking ID, and its payment ID is stored on the booking. A's bank asks for extra verification.
3. The hold expires at 12:05:00. A's payment succeeds at 12:04:59, but the confirmation reaches us late. At 12:05:10, B claims 12C: its post-lock decision sees the hold expired, and the seat now carries hold H2.
4. At 12:05:30 A's success notice arrives. The handler locks the booking (`payment_pending`, payment ID matches), locks the seat, and the confirm update on `hold_id = H1` changes zero rows. It rolls back, and a second short transaction moves the booking to `refund_pending` and records the refund intent.
5. The refund is requested with a key derived from the booking. The PSP times out. The retry reuses the key, and eventually the refund is recorded. If it never resolves, the booking stays visible as `needs_review`.
6. The PSP redelivers A's success notice. The booking is `refund_pending`, so the handler does not confirm it, and the refund intent already exists. In another run, where A's hold had survived, the same redelivery finds `confirmed` with the same payment and simply returns success, with no refund.

## Tradeoffs

- **Pessimistic locks versus a conditional update.** Locks are straightforward for multi-seat orders but hold rows during the transaction; keep them short and never hold a lock across the PSP call.
- **Sharp versus soft deadline.** Sharp deadlines are predictable but refund more customers; soft ones are kinder but let a seat stay unavailable until someone claims it. Even a sharp deadline is defined at the post-lock decision statement.
- **Virtual waiting room for the burst.** Admitting users gradually reduces contention, but it is a throttle in front of the seat claim, not a substitute for it.

<details class="knowledge-check">
<summary>A user's payment succeeds, but by the time the notice arrives, another user holds the seat. What decides the outcome, and what happens to the first user's money? What if the same notice arrives again?</summary>

The conditional update on the seat row, requiring the original `hold_id` and `status = 'held'`, decides it: it changes zero rows because the seat now carries a different hold. The booking moves to `refund_pending`, and a tracked, idempotent refund is issued. The system cannot promise the refund succeeds automatically, so it keeps retrying and surfaces `needs_review` if it cannot resolve. A duplicate notice is ignored, because the booking row, locked first, already holds the terminal decision. It never turns a refund into a confirmation, and a duplicate success for a `confirmed` booking is not a refund.

</details>

**Takeaway:** the seat row's conditional write is the only owner of a seat; a cache lock or a timestamp comparison is not. Take the clock reading after the rows are locked, decide each booking's payment result once under its booking lock, and track every successful charge to a confirmed booking or a refund. The charge and the seat can disagree for a while, and the refund path is what closes that gap.

## References

[^ddia-skew]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 8, "Write Skew and Phantoms," meeting-room booking example and remedies, printed pp. 303–306 (PDF pp. 327–330; PDF = printed + 24).
[^pg-concurrency]: PostgreSQL documentation, ["Transaction Isolation,"](https://www.postgresql.org/docs/current/transaction-iso.html) section 13.2.1 (Read Committed re-evaluates `WHERE` after waiting on a concurrent updater); ["Explicit Locking,"](https://www.postgresql.org/docs/current/explicit-locking.html) sections 13.3.2 (`FOR UPDATE`) and 13.3.4 (acquire locks in a consistent order); and ["INSERT,"](https://www.postgresql.org/docs/current/sql-insert.html) `ON CONFLICT DO UPDATE … WHERE` (only rows meeting the condition are updated, though all conflicting rows are locked); ["Date/Time Functions,"](https://www.postgresql.org/docs/current/functions-datetime.html) section 9.9.5 (`now()` is the transaction start time; `clock_timestamp()` is the actual current time). The claim that a `WHERE` clause using `clock_timestamp()` is not re-checked after a lock wait on an unchanged row comes from a local PostgreSQL 17.10 test, not from the documentation. Retrieved 2026-10-23.
[^xu2-hotel]: Alex Xu and Sahn Lam, *System Design Interview – An Insider's Guide (Volume 2)*, ByteByteGo, 2022, ch. 7, "Hotel Reservation System," race conditions and the pessimistic, optimistic, and constraint options, printed pp. 210–215 (PDF pp. 214–219; offset 4 in this chapter, verified against folios). This chapter does not describe a hold-with-timeout mechanism, so the hold design in this lesson is our own analysis.
[^ddia-fence]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., ch. 9, "Fencing Tokens" and lease expiry, printed pp. 375–376 (PDF pp. 399–400).
[^stripe-lifecycle]: Stripe, ["How PaymentIntents and SetupIntents work,"](https://docs.stripe.com/payments/paymentintents/lifecycle) retrieved 2026-10-23. States include `requires_payment_method`, `requires_action`, `processing`, `succeeded`, and `canceled`; a PaymentIntent can be canceled before `processing` or `succeeded`, and cancellation cannot be undone; after a failed payment attempt such as a decline the status returns to `requires_payment_method` so the payment can be retried; refunds use the Refunds API after success.
[^2pc]: Alex Petrov, *Database Internals* (O'Reilly, 2019), ch. 13, two-phase commit, printed pp. 261–262 (PDF pp. 281–282; PDF = printed + 20), for the blocking of prepared participants; and Xu and Lam, *Volume 2*, ch. 7, printed pp. 219–221 (PDF pp. 223–225), for two-phase commit, sagas, and keeping inventory and reservations in one database.
