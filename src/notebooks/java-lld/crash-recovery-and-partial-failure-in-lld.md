---
title: "Crash recovery and partial failure in LLD"
subtitle: "Order the steps of a payment so every crash leaves a state that recovery can finish, treat an unknown outcome as unknown, and compensate with a new fact instead of pretending to roll back."
description: "A payment flow tested at six failure windows (before and after the intent, a provider timeout, after the provider, after the record, after publish) with a recovery rule for each, a restart-safe recovery routine that reconciles by key, a naive flow that double-charges, and compensation as an appended refund. Storage and provider are simulations; no database ran."
readingTime: "18 min"
---

Every multi-step operation has crash windows: moments between two steps where the process can die, the network can drop, or a response can be lost. A design is robust when, for each window, you can answer two questions in a sentence: *what is true now* (in durable storage and at the outside party) and *what will bring the system to the correct end state*. This lesson builds a payment flow, injects a failure at every window, and writes the answers down as a table that the tests then verify.

Be exact about what the tests are. `PaymentDb`, the event bus and `FakeChargeProvider` are in-memory simulations. "Durable" means the object outlives any flow or recovery instance the test discards to imitate a crash; no disk, database or real provider was involved, and nothing here demonstrates real commit or recovery protocols. What the tests *do* demonstrate is that the *ordering and idempotency design* is sound against the failure windows I injected; the unlisted windows (concurrent recovery and flow, partial writes inside one commit, clock skew) are limits, stated below.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/crash-recovery-and-partial-failure-in-lld.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/crash-recovery-and-partial-failure-in-lld.svg" width="960" height="540" loading="lazy" alt="A horizontal timeline of the pay flow with six numbered crash windows between its steps: before the intent is recorded, after the intent, a provider timeout with the charge accepted, after the provider and before the record, after the record and before publish, and after publish before mark. Under each window is the durable state and the recovery rule. A lower band contrasts the naive flow, which writes nothing before the provider call and uses a new key per attempt and therefore charges twice, with compensation, which appends a refund line and keeps the charge line." /></a>
  <figcaption>Figure 1. Intent first, provider call with a stable key, result recorded after, events published from a stored queue: each step boundary is a window with a written recovery rule.</figcaption>
</figure>

## The flow: the order of steps is the design

```java
public void pay(String paymentId, long amount, Crash crash) {
    crash.at("before-intent");
    db.recordIntent(paymentId, amount);              // durable, idempotent, stable key
    crash.at("after-intent");
    provider.charge(paymentId, amount);              // same key on every attempt
    crash.at("after-provider-before-record");
    db.markCaptured(paymentId);                      // payment, event row and ledger line at once
    crash.at("after-record-before-publish");
    flushEvents(db, bus, crash);                     // publish from a stored queue
}
```

Four decisions are embedded in the order:

1. **Record the intent before touching the provider.** If the process dies after the provider acts, durable state already says "a payment was being attempted for id `p1` and amount 100", so recovery has something to find. `recordIntent` is idempotent: a repeated id returns the stored row, and a different amount under the same id is rejected with `IllegalStateException`, tested as `aSamePaymentIdWithADifferentAmountIsRejectedRatherThanSilentlyReused` (the conflict rule from the [idempotency lesson](/java-lld/idempotent-commands-and-request-ids/)).
2. **Use a stable key.** The payment id is the provider key on every attempt, so a retry is the *same* request and the provider can absorb it, provided it honours keys (the fake does; a real provider's behaviour is its documented contract, for example Stripe's description of saving the first result for a key and returning it on retries).[^stripe]
3. **Record the result after the provider returns.** `markCaptured` changes the payment, queues its event and adds the ledger line as one unit, the way a single database transaction would, and is idempotent.
4. **Publish from a stored queue**, not inline: the event row is part of the commit that captured the payment, which is the transactional-outbox idea from the [previous lesson](/java-lld/dedupe-outbox-and-side-effects/).[^outbox]

An **unknown provider outcome** is neither success nor failure. If the provider accepts the charge and the response is lost, recording "failed" would be a lie that invites a second charge. The code leaves the payment `PENDING` and lets recovery find out; `anUnknownProviderOutcomeIsLeftPendingNotRecordedAsAFailure` asserts the provider charged once while the payment stays pending.

## The crash-window table

| # | Window (test constant) | Durable state at the crash | Provider state | Recovery rule |
| --- | --- | --- | --- | --- |
| 1 | `BEFORE_INTENT` | nothing | no charge | Nothing to recover. The caller's retry starts from scratch. |
| 2 | `AFTER_INTENT` | payment `PENDING` | no charge | Recovery finds the pending row, looks up the key, finds nothing, charges with the **same key**. |
| 3 | `PROVIDER_ACCEPTS_THEN_TIMES_OUT` | payment `PENDING` | charged | Recovery looks up the key, finds the charge, calls nothing, marks captured. |
| 4 | `AFTER_PROVIDER_BEFORE_RECORD` | payment `PENDING` | charged | Same as 3: the lookup shows the effect, so recovery records it. |
| 5 | `AFTER_RECORD_BEFORE_PUBLISH` | `CAPTURED`, event queued, unpublished | charged | Publish the queued event. |
| 6 | `AFTER_PUBLISH_BEFORE_MARK` | `CAPTURED`, event still marked unpublished | charged | Publish again: a duplicate event, which consumers must dedupe. |

`everyCrashPointRecoversToExactlyOneChargeOneCapturedPaymentAndAtLeastOneEvent` is a parameterized test over these six constants. For each: run `pay` with the injected failure, assert it throws, build *new* flow and recovery objects over the same durable state, run `Recovery.runOnce`, let the caller retry `pay`, and then assert exactly one real charge, a captured payment, a ledger of exactly `["charge p1 +100"]`, no unpublished events, and that the bus saw `evt-p1` at least once and nothing else. The assertion on events is deliberately "at least once": window 6 produces a duplicate, which is correct under at-least-once delivery, while a *lost* event would be a bug.

Two notes on honesty. First, the test runs recovery *and then* the caller's retry, which is the realistic combination (a startup recovery sweep plus a client that retries). Window 1 is recovered only by the retry. Second, windows 3 and 4 differ in cause (a lost response versus a crash) but converge on the same rule, which is the point of designing for the *state* rather than for the cause.

## Recovery: read durable state, reconcile by key, stay idempotent

```java
for (PaymentDb.Payment p : db.pending()) {
    if (provider.lookup(p.id()).isEmpty()) {
        provider.charge(p.id(), p.amount());     // same key as the original attempt
    }
    crash.at("recovery-after-provider-before-record");
    db.markCaptured(p.id());
}
PaymentFlow.flushEvents(db, bus, crash);
```

`Recovery` reads only durable state: it has no memory of what the crashed process was doing. For every `PENDING` payment it asks the provider whether it has an effect for the key; only if not does it charge, and always with the *same* key. `recoveryChargesWithTheSameKeyOnlyWhenTheProviderHasNoRecord` shows both branches: with no provider record, one call and one charge; with a record already present (the response was lost), the provider sees one charge *call*, because the lookup avoided a second. The lookup is a read that avoids needless writes; the correctness rests on the stable key.

Recovery must itself be safe to crash and rerun: `recoveryIsRepeatableAndSurvivesItsOwnCrash` crashes recovery between the provider call and the record, runs it twice more, and ends with one charge, one charge call and one event. That follows from every step being idempotent: the key makes the charge idempotent, `markCaptured` returns early when already captured, and `flushEvents` publishes only unpublished rows. If a recovery step were not idempotent, the recovery routine would be a new source of the double effect it exists to prevent.

## The naive flow, for contrast

```java
provider.charge(orderId + "-attempt-" + (++attempt), amount);   // new key every attempt
crash.at("after-provider-before-record");
recorded.add(orderId);                                          // in memory only
```

`NaiveFlow` writes nothing durable before the provider call and invents a fresh key per attempt. After a crash, nothing says a charge happened, and the retry uses a new key, so the provider cannot recognise it. `theNaiveFlowChargesTwiceBecauseNothingDurableSaysACrashedAttemptAlreadyCharged` asserts two charges. Each of the three decisions in the good flow (durable intent, stable key, result recorded after) fixes one ingredient of this failure.

## Compensation is a new fact, not a rollback

A transaction's `ROLLBACK` cancels the updates made so far, and none of them ever become visible.[^tx] That is available only *before* commit and only within one database. After a payment is captured and the customer has been charged, the world has moved on: the charge happened, the event may have been consumed, and the customer may have seen it. Undoing it is a *new business action*.

```java
String key = "refund-" + paymentId;
provider.refund(key, p.amount());
String line = "refund " + paymentId + " -" + p.amount();
if (!db.ledger().contains(line)) db.appendLedger(line);
```

`Compensation` allows a refund only for a `CAPTURED` payment (a pending or unknown one is rejected), calls the provider with a stable `refund-<id>` key, and appends a ledger line only *after* the provider call returns. History is never rewritten: `compensationAppendsARefundLineAndKeepsTheChargeInHistory` ends with `["charge p1 +100", "refund p1 -100"]` after calling `refund` twice, and the provider saw one refund. When the refund call has an unknown outcome, `aRefundWithAnUnknownOutcomeIsRetriedWithTheSameKeyAndRefundsOnce` shows the ledger has no refund line until the provider returns, and the retry with the same key refunds once. The same unknown-outcome discipline applies to the undo as to the original. Sagas generalize this: each step has a compensating step, and the systems-track lesson on [sagas and compensation](/system/learn/sagas-and-compensation/) covers the orchestration trade-offs; compensation is not always possible (an email cannot be unsent) and is itself a step that can fail.

## What to say aloud

In an interview or design review, narrate the windows instead of claiming "it's transactional": "I record the intent durably first, so a crash after the provider call leaves a pending row. The provider call carries a stable key, so retrying is safe if the provider honours keys. If the outcome is unknown I leave it pending and reconcile by lookup. Capture, the event row and the ledger line commit together. Events are delivered at least once, so consumers dedupe. A refund is a new, keyed step with its own failure windows." Then name the limits: this depends on the provider's idempotency contract and retention, and on a real database providing the single commit that `markCaptured` assumes.

## Limits of what was tested

- **Simulated storage and provider.** Nothing validates real durability, commit atomicity or a provider's actual key semantics.
- **Single-threaded windows.** Recovery running *while* the original flow is still in flight, or two recovery instances at once, is not tested. The stable key keeps the provider effect single, but the local state updates would need the conditional-update techniques from the earlier lessons.
- **One failure at a time.** Compound failures (a crash inside recovery after a different crash) are covered only for recovery itself.
- **Time.** There is no lease, timeout or retention policy here; provider key retention and recovery cadence are real design parameters.
- **The test passes on a fixed set of windows.** A new step in `pay` means a new row in the table and a new constant in the test; the enum is the checklist.

## Trade-offs

| Choice | Benefit | Cost |
| --- | --- | --- |
| Durable intent before the external call | Recovery has something to find | An extra write and a `PENDING` state to manage |
| Stable key per logical attempt | Retries are absorbed | Depends on the provider's contract and retention |
| Leave unknown outcomes pending | No false failure | Needs a recovery sweep and a reconciliation path |
| Events from a stored queue | No lost events | Duplicates; consumers must dedupe |
| Compensation | Works after commit | A new failure surface; not always possible |

Do not over-build this for operations that are cheap to repeat and have no external effect: a purely in-process, idempotent update needs none of it. The cost is justified when a step has an effect you cannot take back.

## Exercise

Add a sixth step to `pay`: after capture, call a `Receipts` service that sends a receipt email.

1. Extend the window table: what durable state records "receipt owed", and what is the recovery rule if the crash is after the send and before the mark?
2. Add the new constants to the parameterized test and make recovery handle them.
3. State whether the email can be compensated, and what you would do if it cannot.
4. Add a test where the receipt service has an unknown outcome and show the result is at-least-once.

**Acceptance criteria:** the new window has a row in your table and an assertion; recovery stays idempotent and repeatable; no test claims exactly-once delivery of the email.

<details class="knowledge-check">
<summary>Why record the intent first, and why is a refund not a rollback?</summary>

A crash after the provider acts but before the result is recorded leaves no trace unless the intent was already durable; with the intent and a stable key stored, recovery finds the pending payment, looks the key up at the provider, and either records the existing charge or charges once with the same key. An unknown provider outcome is therefore left pending, not recorded as a failure. Rollback exists only inside one uncommitted transaction; once a charge is captured, undoing it is a new keyed business step (a refund) that appends a ledger line and keeps the charge in the history, with its own unknown-outcome handling.

For the exercise: a receipt-owed row stored with the capture commit gives recovery something to resend, a crash after send and before mark yields a duplicate email by design, and an email cannot be unsent, so the honest answer is at-least-once plus a tolerable duplicate.

</details>

**Takeaway:** list the crash windows, make each step idempotent and keyed, record intent before and results after external effects, treat unknown outcomes as unknown, and undo with new compensating facts, then verify every row of the table with an injected failure.

Evidence: [PaymentFlow.java](/examples/java-lld/src/main/java/lld/m11/crashrecoveryandpartialfailureinlld/PaymentFlow.java), [Recovery.java](/examples/java-lld/src/main/java/lld/m11/crashrecoveryandpartialfailureinlld/Recovery.java), [Compensation.java](/examples/java-lld/src/main/java/lld/m11/crashrecoveryandpartialfailureinlld/Compensation.java), [PaymentDb.java](/examples/java-lld/src/main/java/lld/m11/crashrecoveryandpartialfailureinlld/PaymentDb.java), [FakeChargeProvider.java](/examples/java-lld/src/main/java/lld/m11/crashrecoveryandpartialfailureinlld/FakeChargeProvider.java), [NaiveFlow.java](/examples/java-lld/src/main/java/lld/m11/crashrecoveryandpartialfailureinlld/demo/NaiveFlow.java), [CrashRecoveryTest.java](/examples/java-lld/src/test/java/lld/m11/crashrecoveryandpartialfailureinlld/CrashRecoveryTest.java). Run `mvn -Dtest='lld.m11.crashrecoveryandpartialfailureinlld.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 15 tests (the parameterized test counts as six), 0 failures. No database or real provider was used. Related: [failure atomicity and exception guarantees](/java-lld/failure-atomicity-and-exception-guarantees/), [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/), [design a payment system](/system/learn/design-a-payment-system/).

## References

[^stripe]: Stripe, [Idempotent requests](https://docs.stripe.com/api/idempotent_requests): the first result for a key is saved and returned on retries (API v1); keys can be pruned after at least 24 hours; the provider's contract defines what a repeated key means.
[^outbox]: Chris Richardson, [Pattern: Transactional outbox](https://microservices.io/patterns/data/transactional-outbox.html), microservices.io: store the message in the same transaction as the entity update; the relay may publish more than once, so consumers must be idempotent.
[^tx]: PostgreSQL 18 documentation, [3.4. Transactions](https://www.postgresql.org/docs/18/tutorial-transactions.html): `ROLLBACK` instead of `COMMIT` cancels the updates made so far; a transaction is all-or-nothing.
