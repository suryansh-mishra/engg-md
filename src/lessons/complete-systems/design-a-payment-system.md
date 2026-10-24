---
title: "Design a payment system"
subtitle: "Store the intent before calling the provider, treat a timeout as unknown, and post each provider charge to a balanced ledger exactly once."
description: "A bounded payment system design: a payment-operations table with an idempotency key and persisted intent, unknown PSP outcomes and key retention, reconciliation before a fresh key, and a ledger of integer minor-unit entries that balance per currency and post idempotently."
readingTime: "15 min"
---

A payment system is mostly a promise about what happens when something goes wrong halfway: the provider charged the card but your server never heard back, a webhook arrives twice, a retry shows up a day later. The design below keeps one record of what you intended, one record of what money moved, and a rule for each failure between them.

## Scope and invariants

Assume a checkout service that charges a customer through an external payment service provider (PSP) and records the result in its own database. The numbers are illustrative: single-currency payments, a few per second on average, webhooks from the PSP, and refunds that are rare but must be right.

Invariants:

1. **One durable intent, one provider payment.** Each business intent has one operation record. Retries, crashes, and duplicate requests reuse that record's key and, once known, the same provider payment object, so they do not create another. This relies on the provider's idempotency guarantee and on our persisted identity. It does not cover a deliberately new key, which is why that step is guarded below.
2. **Unknown is not failed.** If the PSP's outcome is not known, the operation says so and is resolved by asking the provider, never by guessing.
3. **Same key, same intent.** Reusing an operation key with a different amount, currency, or order is rejected.
4. **Integer money.** Amounts are integers in a currency's minor unit, with the currency stored beside them.
5. **Balanced, once.** Every ledger transaction is non-empty and balances within each currency, and one PSP charge is posted to the ledger at most once.
6. **Nothing stays unknown forever.** Every operation reaches a terminal state or lands in a review queue, and an unresolved one defaults to the review queue.

## Minimal topology

Checkout service, one relational database (payment operations and the ledger), the PSP, a queue or scheduler for retries, and a reconciliation job that compares the PSP's reports with the ledger. Components in the reference design include a payment service, a payment executor that calls the PSP, a ledger, and a wallet.[^xu2-payment] We use the same split with one change: money is an integer count of minor units, so there is no floating point and no parsing. The reference stores amounts as strings for the same reason, to avoid doubles.[^xu2-payment]

## The payment-operations table

The caller supplies an operation key, ideally derived from something it already stores, such as the order ID. Stripe's documentation for its PaymentIntents API recommends creating the payment object early, storing its ID against the cart or session, and deriving the idempotency key from it.[^stripe-intents]

```sql
CREATE TABLE payment_operations (
  operation_id   text PRIMARY KEY,
  fingerprint    text   NOT NULL,   -- hash of order_id, amount_minor, currency
  order_id       text   NOT NULL,
  amount_minor   bigint NOT NULL CHECK (amount_minor > 0),
  currency       char(3) NOT NULL,
  state          text   NOT NULL DEFAULT 'submitting',
  psp_payment_id text UNIQUE,
  refunded_minor bigint NOT NULL DEFAULT 0,
  updated_at     timestamptz NOT NULL DEFAULT now(),
  CHECK (refunded_minor >= 0 AND refunded_minor <= amount_minor)
);
```

States: `submitting`, `requires_action` (the customer must complete a step such as extra verification), `processing` (the PSP is working on it and will report later), `succeeded`, `failed`, `unknown`, and `needs_review`. The reference design's payment-order states are not-started, executing, success, and failed;[^xu2-payment] `unknown` and `needs_review` are our additions, and they are the important ones.

Transitions are guarded in SQL, so a late message cannot overwrite a later result. A worker that timed out writes `UPDATE … SET state = 'unknown' WHERE operation_id = :op AND state = 'submitting'`. If a webhook already moved the row to `succeeded`, that update changes zero rows and the stale timeout is dropped. A success write uses `WHERE state IN ('submitting', 'unknown', 'requires_action', 'processing')`. `succeeded` and `failed` change only through the reviewed paths below, never through a timeout.

The first request inserts the row and sees whether it won:

```sql
INSERT INTO payment_operations (operation_id, fingerprint, order_id, amount_minor, currency)
VALUES (:op, :fp, :order, :amount, :cur)
ON CONFLICT (operation_id) DO NOTHING
RETURNING operation_id;
```

If a row comes back, this request owns the first attempt. If nothing comes back, read the stored row. A different `fingerprint` is a conflict: reject it, do not call the PSP. The same fingerprint returns the stored state, so a replayed request gets a replayed answer. A row still `submitting` means another attempt is in flight; wait or answer "in progress." The unique key arbitrates concurrent callers, not an application check. Stripe's behavior is the same shape: saved results for retried keys, an error when parameters differ, and a conflict response when another request with the key is still executing.[^stripe-idem][^stripe-errors] The reference design also relies on a database unique key for its idempotency check, and returns an error to concurrent duplicates.[^xu2-payment]

See [Case study: Stripe idempotency](/system/learn/case-stripe-idempotency/) for the provider's contract.

## Calling the PSP without holding a lock

The row is committed before the PSP is called, so the intent survives a crash. The call itself passes the operation key to the PSP as its idempotency key and goes out with no database transaction open. The first call creates the provider's payment object (for Stripe, a PaymentIntent). As soon as its ID is known, store it in `psp_payment_id`; from then on, retries and recovery retrieve and confirm that same object and never create another.

Why not `SELECT … FOR UPDATE` on the row during the call? It does give simple mutual exclusion, but it ties a pooled connection and a row lock to the PSP's latency. A slow PSP then exhausts the connection pool and blocks everything touching that row; see [Connection pools and database limits](/system/learn/connection-pools-and-database-limits/). The cost of the alternative is that the committed `submitting` row is the claim, and a crashed worker leaves it behind, so a reconciler must sweep stale `submitting` rows. We accept that, because the PSP key makes the retry safe. If your volume is tiny and you accept the coupling, holding the lock is a legitimate, simpler choice, provided you say so.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-core-payment-unknown-outcome.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-core-payment-unknown-outcome.svg" width="960" height="540" loading="lazy" alt="Sequence between checkout service, database, and PSP: insert the operation with its key, call the PSP with the key, the call times out, record unknown only if the row is still submitting, retry with the same key, the PSP reports success, and one transaction records success and ledger entries. A box says different parameters with the same key are rejected, key retention is a minimum, an empty search is not proof of no charge so the default is needs review, and a new key needs a definitive provider answer." />
  </a>
  <figcaption>Figure 1. The intent is stored first. A timeout becomes `unknown`, and the retry reuses the same key and parameters while the key is honored; past that, an empty search is not enough to start over.</figcaption>
</figure>

## Unknown outcomes and key retention

A timeout, a dropped connection, or a `5xx` after the request left your server says nothing about whether the charge happened. Stripe's error guidance for API v1 says a network error should be retried with the same key and the same parameters within the first 24 hours; a `500` is indeterminate, and you should not use a new key until the original outcome is resolved, reconciling through the object itself, the dashboard, or webhooks. It suggests storing a local identifier in the PSP object's metadata and keeping the key across process restarts.[^stripe-errors] Stripe's v1 page also says keys can be removed once they are at least 24 hours old, and a reused key then produces a new request.[^stripe-idem] That is a minimum retention, not an exact expiry. Stripe notes API v2 behaves differently, so check the version you use.

This yields the resolution rule for `unknown` and stale `submitting` rows:

1. **Known PSP payment ID: use it.** Retrieve that object and act on what it says. Never create another payment for an operation that already has one.
2. **No ID yet, key still honored:** within the window where the PSP certainly still honors the key, retry the create with the same key and parameters. The PSP either replays the original result or runs the request once.
3. **No ID, past that window or any doubt:** you may search by the operation ID you placed in metadata, but a search that finds nothing proves nothing. Stripe says its search data is not immediately available after a write, is normally searchable in under a minute, and can be delayed longer during an outage.[^stripe-errors] The original request could also still be in flight, or a paused old worker could still send it. So the default is `needs_review`.
4. **A new key needs definitive resolution.** Create a payment under a new key only when the provider has definitively resolved the old attempt and the old attempt can no longer execute. For example, the PaymentIntent we hold the ID for was canceled, and Stripe says cancellation cannot be undone.[^stripe-intents] If neither can be shown, a person resolves it. Record the new key, and the stage the attempt reached, in an attempts row before using it, so the history of provider keys is never lost.

Keep your own `payment_operations` rows far longer than the PSP keeps keys. Financial records are kept for audit anyway, and your row is what tells you the intent behind an old key.

Some payments are not synchronous. Stripe's lifecycle includes `requires_action` and `processing`, and some payment methods can take days; so the PSP's webhook or a poll must be able to move an operation to `succeeded` long after the request returned.[^stripe-intents] Duplicates and reordering of webhooks are normal for at-least-once delivery, and the guarded transitions and posting rule below make them harmless. Treat a webhook as a prompt to read the current state at the PSP, not as an ordered log.

## The ledger

The ledger records what money moved. It is append-only: corrections are new transactions, never edits.

```sql
CREATE TABLE ledger_transactions (
  txn_id      bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  source_type text    NOT NULL,       -- 'psp_charge', 'psp_refund', ...
  source_id   text    NOT NULL,       -- the PSP's charge or refund ID
  currency    char(3) NOT NULL,
  posted_at   timestamptz NOT NULL DEFAULT now(),
  UNIQUE (source_type, source_id),
  UNIQUE (txn_id, currency)
);

CREATE TABLE ledger_entries (
  txn_id       bigint  NOT NULL,
  line         int     NOT NULL,
  account      text    NOT NULL,
  direction    char(1) NOT NULL CHECK (direction IN ('D', 'C')),
  amount_minor bigint  NOT NULL CHECK (amount_minor > 0),
  currency     char(3) NOT NULL,
  PRIMARY KEY (txn_id, line),
  FOREIGN KEY (txn_id, currency) REFERENCES ledger_transactions (txn_id, currency)
);
```

The composite foreign key forces every entry to carry its transaction's currency. A foreign key must reference columns that form a unique constraint, which is why `ledger_transactions` has `UNIQUE (txn_id, currency)`.[^pg-constraints] A USD 49.99 charge is `amount_minor = 4999`; a currency with no minor unit, such as the yen, uses a scale of zero, so keep the scale per currency.

Double-entry means every transaction's entries sum to zero: debits equal credits.[^xu2-payment] Do not pretend that sentence is a constraint the database already enforces. A `CHECK` sees only its own row, and PostgreSQL does not support check constraints that read other rows.[^pg-constraints] Three ways to enforce a balance:

- **A single posting function** that takes the whole transaction, validates the sum per currency and that it is non-empty, and inserts, with direct `INSERT` rights on the tables revoked. Simple, but only as strong as the discipline of using it.
- **A deferred constraint trigger** on `ledger_entries` and on the header that, at commit, requires at least one entry and checks that the entries sum to zero per currency, raising an exception otherwise. Checking the header too catches a transaction with no entries. PostgreSQL's constraint triggers can be deferred to the end of the transaction.[^pg-constraints]
- **Balanced transfer rows**: a single row with a debit account, a credit account, and one amount cannot be unbalanced. Fees can be built from such rows too: a charge with a fee is two or three transfer rows inserted under one header in one transaction, each balanced, and the group is atomic. You still need the non-empty rule from the first two options.

Whichever you pick, the ledger is append-only in the database, not only by convention: the application role has no `UPDATE` or `DELETE` privilege on the ledger tables, and a trigger can reject them for other roles. A correction is a new reversing transaction.

### Posting once

Both the synchronous PSP response and the webhook may report the same charge. Before posting, the service must hold an authentic PSP result: the charge or payment object retrieved from the PSP with our credentials, or a webhook verified as the provider documents. The operation row is locked first, and the ledger's unique source then decides which report posts:

```sql
BEGIN;
SELECT state, psp_payment_id, amount_minor, currency
  FROM payment_operations WHERE operation_id = :op FOR UPDATE;
-- application branches on the row and the PSP result:
--   no row, or the result's operation ID, payment ID, amount, or currency
--   differs from the row: ROLLBACK, mark needs_review, post nothing.
--   state is 'failed': ROLLBACK, needs_review (the PSP contradicts us).

UPDATE payment_operations
   SET state = 'succeeded', psp_payment_id = :psp_id, updated_at = now()
 WHERE operation_id = :op
   AND state IN ('submitting', 'unknown', 'requires_action', 'processing')
   AND (psp_payment_id IS NULL OR psp_payment_id = :psp_id);
-- 0 rows and state <> 'succeeded': ROLLBACK, needs_review.
-- 0 rows and state = 'succeeded': continue, only to check the posting.

INSERT INTO ledger_transactions (source_type, source_id, currency)
VALUES ('psp_charge', :charge_id, :cur)
ON CONFLICT (source_type, source_id) DO NOTHING
RETURNING txn_id;
-- txn_id returned: INSERT the entries (for example
--   Dr receivable_from_psp 4999, Cr sales_payable 4999), then COMMIT.
-- nothing returned: read the existing posting. If its currency and
--   total match this charge, COMMIT with nothing written. If not,
--   ROLLBACK and alert: the same charge ID carries different data.
```

The status change, the ledger transaction, and its entries commit together or not at all. A zero-row status update never falls through to posting an unknown charge: it either means the operation was already `succeeded`, so only the existing posting is compared, or it is an error. This is the pattern in *Designing Data-Intensive Applications*, where a unique request ID is inserted in the same transaction as the balance updates so a retry hits a constraint instead of applying twice.[^ddia-request-id] A second operation cannot claim the same PSP charge either, because `psp_payment_id` is unique.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-core-payment-ledger-posting.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-core-payment-ledger-posting.svg" width="960" height="540" loading="lazy" alt="An API response and a webhook both report charge ch_1. One database transaction locks the operation, verifies the PSP result, inserts a ledger transaction keyed by the charge and its entries, and marks the payment succeeded; a second report conflicts on the unique source, writes nothing, and compares the existing posting. A table shows a debit and a credit of 4999 USD. A note shows a refund as a new transaction with opposite sides. A box explains that balance and non-empty are enforced by a posting function or deferred constraint trigger, fees can be balanced transfer rows in one atomic group, and the ledger is append-only." />
  </a>
  <figcaption>Figure 2. Two reports of one charge, one posting. The unique source prevents the duplicate; the PSP result is verified first, and the balance check runs where all entries are written.</figcaption>
</figure>

## Reconciliation and refunds

Even with all of this, your records and the PSP's can diverge. The reference design compares the PSP's settlement file with the ledger and sorts mismatches into three classes: classifiable and automatically fixable, classifiable but needing manual adjustment, and unclassifiable and needing investigation.[^xu2-payment] The same shape works here: a charge at the PSP with no ledger transaction means a missed posting; a ledger transaction with no PSP charge means something was posted that should not have been; and an amount difference needs a person.

A refund is its own operation with its own key, and its intent and its reservation of money must be one atomic, idempotent step. `payment_operations.refunded_minor` counts the amount reserved by pending and succeeded refunds together:

```sql
CREATE TABLE refunds (
  refund_key     text PRIMARY KEY,
  operation_id   text   NOT NULL REFERENCES payment_operations,
  fingerprint    text   NOT NULL,  -- hash of operation_id, amount_minor
  amount_minor   bigint NOT NULL CHECK (amount_minor > 0),
  state          text   NOT NULL DEFAULT 'pending',  -- pending, unknown, succeeded, failed
  psp_refund_id  text UNIQUE
);
```

```sql
BEGIN;
INSERT INTO refunds (refund_key, operation_id, fingerprint, amount_minor)
VALUES (:rk, :op, :fp, :r)
ON CONFLICT (refund_key) DO NOTHING
RETURNING refund_key;
-- nothing returned: read the stored refund. Same fingerprint: return
--   it and reserve nothing, so a retry never reserves twice. Different
--   fingerprint: ROLLBACK and reject.

UPDATE payment_operations SET refunded_minor = refunded_minor + :r
 WHERE operation_id = :op AND state = 'succeeded'
   AND refunded_minor + :r <= amount_minor;
-- 1 row: COMMIT. 0 rows: ROLLBACK, which also discards the refund row.
```

Then call the PSP with `refund_key` as its idempotency key, and post the refund by its own PSP refund ID as a new ledger transaction with the opposite sides. Stripe's lifecycle documentation uses the separate Refunds API after a payment succeeds.[^stripe-intents] The reservation is released once, and only on a definitive provider failure: `UPDATE refunds SET state = 'failed' WHERE refund_key = :rk AND state IN ('pending', 'unknown')` and, only if it changed a row, subtract the amount from `refunded_minor` in the same transaction. A replayed failure notice changes zero rows and releases nothing. A timeout moves the refund to `unknown` and keeps the reservation, because the refund may have happened.

What a refund cannot do is undo everything. Whether the PSP's processing fee comes back depends on that provider's terms, so the ledger records what the PSP's reports say and nothing is assumed in advance. Notifications already sent stay sent, and a refund notice is a new message. A refund can itself time out or be rejected, so it goes through the same unknown-outcome and reconciliation path.

## Worked trace

1. Checkout sends operation `op-81`: order 5521, 4999 USD. The service inserts the row (`submitting`) and commits.
2. It calls the PSP with key `op-81`. The call times out before any payment ID is stored. A guarded update moves the row `submitting` to `unknown`.
3. A client retries the whole request. The insert conflicts; the fingerprint matches; the service sees `unknown` and does not start a second call itself. The reconciler is still inside the PSP's key window, so it retries the create with the same key and parameters.
4. The PSP replays the first result: payment `pi_1` and charge `ch_1`. The service runs the posting transaction: it locks the row, checks the result's operation, amount, and currency, and sets `succeeded`. The ledger gets one transaction.
5. The webhook for `ch_1` arrives. It locks the row, finds `succeeded`, and its posting attempt finds the existing ledger transaction with matching data and writes nothing. A stale timeout notice from the first worker arriving now changes zero rows.
6. Another client sends `op-81` with 5999 USD. The fingerprint differs: rejected before any PSP call.
7. Suppose instead the worker crashed after step 2, no payment ID was stored, and the row stayed `submitting` for two days. The reconciler is past the key window. A metadata search finds nothing, which proves nothing. The row goes to `needs_review`. A person or a provider-confirmed resolution decides next steps, and a new key is used only after that and a record of the attempt.

## Alternatives

- **Synchronous call in the request path** is simpler for the user, but a slow PSP holds web threads. Queueing the payment and returning "pending" decouples them at the cost of a status API; see [Workflow state and orchestration](/system/learn/workflow-state-and-orchestration/) and [Retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/).
- **Stored balances versus derived.** A balance column updated in the same transaction is fast to read but makes a hot account a lock point; summing entries is always consistent but slower. See [Transaction boundaries](/system/learn/transaction-boundaries/).
- **A saga around bookings and payments.** When payment is one step of a larger business flow, as in [Design a ticket booking system](/system/learn/design-a-ticket-booking-system/), the compensation steps are separate operations that can fail; see [Sagas and compensation](/system/learn/sagas-and-compensation/).

<details class="knowledge-check">
<summary>A payment call times out, and the next morning your reconciler wants to retry. What must it do before creating a new payment under a fresh key, and why?</summary>

If it stored the PSP payment ID, it retrieves that object and uses it. Otherwise it must not treat "a metadata search found nothing" as proof, because search data lags and the old request may still be in flight or retried by a paused worker. The timeout left the outcome unknown, and the PSP's key retention is only a minimum. Unless the provider has definitively resolved the old attempt, for example by a canceled payment object, the operation goes to `needs_review`. A fresh key tells the PSP this is a different operation, which can produce a second charge.

</details>

**Takeaway:** persist the intent and its key before calling the PSP, treat timeouts as unknown and resolve them by asking the provider rather than by a search that came back empty, guard every state transition so late messages cannot overwrite results, and post each PSP charge, after verifying it, to an append-only, balanced, integer-minor-unit ledger under a unique source so duplicates change nothing.

## References

[^stripe-idem]: Stripe, ["Idempotent requests,"](https://docs.stripe.com/api/idempotent_requests) API reference, retrieved 2026-10-23. API v1: saved status and body of the first execution, error on parameter mismatch, keys may be removed once at least 24 hours old, and nothing saved for validation failures or concurrent conflicts. The page notes that API v2 differs.
[^stripe-errors]: Stripe, ["Advanced error handling,"](https://docs.stripe.com/error-low-level) and ["Search,"](https://docs.stripe.com/search) retrieved 2026-10-23. API v1 error guidance: retry network errors with the same key and parameters within the first 24 hours; treat `500` as indeterminate and avoid a new key until resolved; reconcile via object retrieval, the Dashboard, and webhooks; store a local identifier in metadata; persist the key across restarts; `409` means another request with the key is still executing. Search: do not use it for read-after-write flows; data is normally searchable in under a minute, and propagation can be delayed during an outage.
[^stripe-intents]: Stripe, ["The Payment Intents API"](https://docs.stripe.com/payments/payment-intents) and ["How PaymentIntents and SetupIntents work,"](https://docs.stripe.com/payments/paymentintents/lifecycle), retrieved 2026-10-23. Create the payment object early, store its ID with the cart or session, derive the idempotency key from it, monitor webhooks; states include `requires_action` and `processing`; cancellation is possible before `processing` or `succeeded` and cannot be undone; asynchronous methods can take days; refunds use the Refunds API after success.
[^xu2-payment]: Alex Xu and Sahn Lam, *System Design Interview – An Insider's Guide (Volume 2)*, ByteByteGo, 2022, ch. 11, "Payment System," printed pp. 315–340 (PDF = printed + 1 in this chapter). Components and the payment-order ID as dedupe key and string amounts (printed p. 320); payment-order states (printed pp. 321–322); double-entry with entries summing to zero (printed p. 322); reconciliation against settlement files and the three mismatch classes (printed pp. 326–328); idempotency via a database unique key and the response to concurrent duplicates (printed p. 334). An interview-style design, not evidence about any production system.
[^ddia-request-id]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 13, request ID inserted in the same transaction as the balance updates (Example 13-2) and the end-to-end argument, printed pp. 563–564 (PDF pp. 587–588; PDF = printed + 24).
[^pg-constraints]: PostgreSQL documentation, ["Constraints,"](https://www.postgresql.org/docs/current/ddl-constraints.html) sections 5.5.1 (a `CHECK` referencing other rows is unsupported; use `UNIQUE`, `EXCLUDE`, or `FOREIGN KEY` for cross-row rules) and 5.5.5 (a foreign key must reference a primary key or unique constraint), and ["CREATE TRIGGER,"](https://www.postgresql.org/docs/current/sql-createtrigger.html) constraint triggers (`AFTER ROW`, may be deferred to the end of the transaction and are expected to raise an exception on violation). Retrieved 2026-10-23.
