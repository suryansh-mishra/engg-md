---
title: "Dedupe tables, outbox and side effects"
subtitle: "Record the intent to send in the same commit as the state change, deliver it at least once, and make the receiving side absorb duplicates; the LLD stops where the external system's own guarantees begin."
description: "Show why writing a row and calling a provider cannot be made atomic, implement a transactional outbox and relay whose delivery is at-least-once, demonstrate duplicates from a crash after send and from an unknown outcome, compare three consumer dedupe orderings, and state exactly what a lock, a thread pool and a durable dedupe row do and do not guarantee."
readingTime: "17 min"
---

A command often has to do two things in two systems: change state in your database and tell someone else (a payment provider, a message broker, an email service). There is no commit that spans both. Whichever you do first, a crash between the two steps leaves exactly one of them done. The *transactional outbox* is the standard way out: write the intent to send as a row in the same database transaction as the state change, and let a separate relay deliver it. It buys you something real (the message is recorded if and only if the state change committed) and costs you something you must accept: delivery becomes **at-least-once**, so duplicates are possible and the receiver must tolerate them.

This lesson implements the pattern against simulated storage and a fake provider, tests every failure window with injected crashes, and is deliberate about where the guarantees end. `OutboxDb`, `ConsumerStore` and the provider double are simulations: they show what must be true of a durable store, but nothing here ran against a database or a real broker, and SQL shapes below are labelled illustrations.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/dedupe-outbox-and-side-effects.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/dedupe-outbox-and-side-effects.svg" width="960" height="540" loading="lazy" alt="Sequence across four lanes: the service and its database, the outbox relay, the provider or broker, and the consumer with its dedupe table. Step 1: one database transaction writes the order and the outbox row. Step 2: the relay reads unsent rows and sends with the row id as key. Step 3: the relay marks the row sent only after the call returns. A crash window between send and mark causes a resend, so the consumer must dedupe by message id in the same transaction as its effect. Bottom strip lists three consumer orderings: dedupe first loses the effect, effect first duplicates it, and atomic is exact." /></a>
  <figcaption>Figure 1. The outbox moves the dual write inside one commit; the gap that remains, between sending and marking, is why delivery is at-least-once.</figcaption>
</figure>

## Why the dual write cannot be made safe

The microservices.io outbox pattern states the problem directly: a command must update the database and send a message, but sending in the middle of a transaction is not reliable, because there is no guarantee the transaction will commit, and sending after commit gives no guarantee the service will not crash before sending.[^outbox] It also notes that a distributed transaction (2PC) is often not viable, because the database or the broker may not support it and coupling the service to both is undesirable.[^outbox] `DualWriteOrderFlow` is kept as the counter-example, and the test `dualWriteLeavesAnOrderWithoutAnEventOrAnEventWithoutAnOrder` runs both orders with a crash between the steps:

| Order of the two steps | Crash between them leaves | Consequence |
| --- | --- | --- |
| Insert order, then send event | Order exists, no event, and nothing records that it is owed | Customer never notified |
| Send event, then insert order | Event sent for an order that does not exist | Customer notified about nothing |

No amount of try/catch fixes this, because the crash is of the process itself. Both steps also carry the problem of an *unknown outcome* (the next section), so even without a crash the pair is not atomic.

## The outbox: record the intent in the commit

```java
public synchronized void placeOrder(String orderId, long amount, Crash crash) {
    OutboxRow row = new OutboxRow("evt-" + orderId, orderId, amount, false);
    crash.at("before-commit");          // a crash here leaves neither row
    orders.put(orderId, amount);
    outbox.put(row.id(), row);
}
```

In `OutboxDb`, the order and its outbox row are written as one unit, and a crash at `before-commit` leaves neither; `orderAndOutboxRowCommitTogetherOrNotAtAll` asserts both outcomes and that a duplicate order is rejected. The simulation stands for a single database transaction. The microservices.io page describes the real shape: the service stores the message in the database as part of the transaction that updates the business entities, and a separate relay process sends the messages to the broker; the result is that messages are sent if and only if the transaction commits, without 2PC.[^outbox]

```sql
-- Illustration of the protocol shape only; no SQL was executed for this lesson.
BEGIN;
INSERT INTO orders (id, amount) VALUES ('o1', 500);
INSERT INTO outbox (id, order_id, amount, sent) VALUES ('evt-o1', 'o1', 500, false);
COMMIT;      -- both rows exist, or neither does
```

The property being bought is exactly this atomic pair. It is a property of one database commit, the subject of the [previous lessons in this module](/java-lld/in-process-atomicity-versus-database-transactions/), and not of anything the relay does.

## The relay: at-least-once by construction

```java
for (OutboxDb.OutboxRow row : db.unsent()) {
    crash.at("before-send");
    provider.send(row.id(), row.amount());
    crash.at("after-send-before-mark");     // the window
    db.markSent(row.id());
}
```

The row is marked sent only *after* the provider call returns. That ordering is the only safe one (marking first would lose a message on crash), and it creates the window where the provider has acted but the row is still pending. Tests make the window concrete:

- **Crash between send and mark.** The provider has the message, the row is still unsent, and the next relay sends again: two attempts, two effects. `crashBetweenSendAndMarkMakesTheNextRelaySendAgain` asserts the duplicate. The pattern's own page lists this as an issue: the relay might crash after publishing a message but before recording that it has done so, and publish it again on restart, so a consumer must be idempotent, perhaps by tracking message IDs it has already processed.[^outbox]
- **Unknown outcome.** `FakeProvider` can accept a call and then throw `UnknownOutcomeException`, which is how a lost response looks to the caller: the relay cannot tell whether the provider acted. The only safe reaction is to retry with the same key. The test runs two providers. If the provider does *not* honour the idempotency key, two attempts produce two effects; if it does, two attempts produce one. Whether a real provider honours a key is a fact about that provider's documentation and contract; for example, Stripe documents saving the result of the first request with a given idempotency key and returning it on retries, and pruning keys after at least 24 hours.[^stripe] Nothing in the relay can supply that guarantee; it can only send the key.
- **Two relay instances.** Both read the same unsent row, both send it, and the provider records two effects, because nothing *claims* the row. The test uses a barrier to force the overlap and its message says it plainly: an in-process lock or a thread pool is not a claim on a durable row. A `synchronized` method does not help, because the two instances are separate objects (or processes) and the unsent list is read before either marks. Claiming rows durably (for instance, with the conditional update from the [previous lesson](/java-lld/conditional-updates-versioning-and-locks/)) reduces concurrent duplicates but cannot remove the crash-after-send window.

A lock is not durability and not exactly-once. A lock excludes other holders while it is held; it does not record that a message was delivered, and it vanishes with the process. "Exactly once" is not something the relay can promise about an external provider whose outcome can be unknown. What you can build is *at-least-once delivery plus an idempotent effect*, which together give an exactly-once *effect* when the receiver is correct.

## The consumer: three orderings, one correct

The receiving side must combine "remember this message id" with "perform the effect". `Consumers` implements three orderings and the test drives each through a crash:

| Mode | Steps | Crash in the gap, then redelivery | Result |
| --- | --- | --- | --- |
| `DEDUPE_FIRST` | mark seen, then apply | id recorded, effect never ran; redelivery is suppressed | total 0: **effect lost** |
| `EFFECT_FIRST` | apply, then mark seen | effect ran, id not recorded; redelivery applies again | total 20: **effect duplicated** |
| `ATOMIC` | mark seen and apply in one transaction | a crash before commit leaves neither; redelivery applies once; later redelivery is ignored | total 10: **exact** |

`ConsumerStore.markSeenAndApply` stands for one database transaction containing the dedupe insert and the business effect. In SQL the dedupe insert is a unique key plus a conflict action:

```sql
-- Illustration only; not executed here.
BEGIN;
INSERT INTO processed_message (id) VALUES ('evt-o1') ON CONFLICT DO NOTHING;
-- if one row was inserted: apply the effect in this same transaction; if zero rows: it is a duplicate, skip
COMMIT;
```

The PostgreSQL `INSERT` documentation describes `ON CONFLICT` as specifying an alternative action to raising a unique or exclusion violation,[^insert] and the in-memory `markSeen` documents itself as the analogue of an insert affecting one row. The correctness argument does not depend on the SQL spelling; it depends on the dedupe record and the effect sharing one atomic commit.

That only works when the effect is inside the same store as the dedupe table. If the "effect" is an external call, you are back to the unknown-outcome problem, one level out: the consumer needs the *provider's* idempotency key, derived from the message id. The honest summary is: dedupe within a database can be exact; across a network, you pass the key and rely on the other party's contract.

## Dedupe lifecycle: memory and retention

`dedupeThatLivesOnlyInMemoryOrExpiresTooEarlyAllowsDuplicates` closes two more holes. A dedupe set held only in a process heap is emptied by a restart: a new `VolatileDedupe` instance applies the same message again and the total is 20. A durable dedupe row survives restarts (still 10 after redelivery), but `forget`, which models a retention job, makes a later redelivery apply again (20). The rule that follows is concrete: the dedupe record must be *durable*, and retention must outlast the longest possible redelivery window, including retries by the relay, broker redelivery and manual replays. Stripe's own documentation shows the same lifecycle trade: keys are pruned after a period, and a request with a reused key after pruning is treated as new.[^stripe]

## Putting it together: where the LLD stops

`atLeastOnceRelayPlusAtomicConsumerDedupeGivesOneEffectDespiteACrashAfterSend` wires the pieces: an order is placed, the relay sends it to a "broker" that applies the effect through the atomic consumer, and the relay crashes after the send. A second relay run sends the same row again: the message crosses the wire twice (`[evt-o1, evt-o1]`), but the consumer total is 25, not 50, and the outbox ends with nothing unsent. The shape is: **atomic state-plus-intent, at-least-once delivery, idempotent atomic consumer.**

What this does *not* establish is everything beyond the simulated stores:

- real durability of the outbox and dedupe rows (a database's commit and recovery, covered by its own documentation);
- ordering across instances, which the pattern requires and which depends on how the relay reads the log;
- poison messages, backoff and dead letters ([retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/));
- the behaviour of a real broker or provider under timeouts ([timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/)).

An interview answer should say all that aloud: where the code is exact (inside one commit), where it relies on the other side's contract (provider keys), and where it is simply at-least-once.

## Trade-offs and when not to use it

| Choice | Benefit | Cost |
| --- | --- | --- |
| Outbox table plus relay | No 2PC; intent recorded iff state commits | Extra table, relay process, duplicate handling everywhere |
| Dedupe table, atomic with effect | Exact effect under redelivery | Storage; retention policy; same-store restriction |
| Provider idempotency key | Absorbs unknown-outcome retries | Only as good as the provider's contract and retention |
| Polling relay | Simple | Latency and load; claim races between instances |

Skip the outbox when the notification is genuinely best-effort and losing it is acceptable, or when the state change and the message can live in one store with one consumer that polls it. And do not call the result "exactly-once delivery": say "at-least-once delivery with an idempotent effect".

## Exercise

Add a relay `claim` step: before sending, `OutboxDb.claim(rowId, workerId)` atomically moves a row from unsent to claimed, and a stale-claim reaper returns claims older than a lease to unsent.

1. Show with the two-relay barrier test that only one relay sends in the no-crash case.
2. Show that a crash after the claim and after the send still produces a duplicate once the lease expires.
3. Make the lease an injected `Clock` value; do not sleep.
4. State why this does not remove the need for consumer dedupe.

**Acceptance criteria:** the claim is one atomic operation; the reaper is bounded and tested; the Javadoc states that delivery stays at-least-once.

<details class="knowledge-check">
<summary>Why is the outbox at-least-once, and which consumer ordering is correct?</summary>

The relay marks a row sent only after the provider call returns, so a crash after the send but before the mark, or a call whose outcome is unknown, makes the next run send the row again; and two relays can read the same row because nothing durably claims it. A lock or thread pool is not durability and does not make delivery exactly-once. The consumer must therefore absorb duplicates: dedupe-first loses the effect on a crash, effect-first duplicates it, and only recording the message id and applying the effect in one atomic commit gives an exact effect. Dedupe records must be durable and retained longer than the longest redelivery.

For the exercise: a claim reduces concurrent duplicate sends, but a crash after claim and send still duplicates once the lease expires, so consumer dedupe remains necessary.

</details>

**Takeaway:** make "state changed" and "message owed" one commit, deliver the message at least once, make the receiver record the message id atomically with its effect, and say aloud that external-provider guarantees come from the provider's contract, not from your lock.

Evidence: [OutboxDb.java](/examples/java-lld/src/main/java/lld/m11/dedupeoutboxandsideeffects/OutboxDb.java), [OutboxRelay.java](/examples/java-lld/src/main/java/lld/m11/dedupeoutboxandsideeffects/OutboxRelay.java), [DualWriteOrderFlow.java](/examples/java-lld/src/main/java/lld/m11/dedupeoutboxandsideeffects/DualWriteOrderFlow.java), [Consumers.java](/examples/java-lld/src/main/java/lld/m11/dedupeoutboxandsideeffects/Consumers.java), [ConsumerStore.java](/examples/java-lld/src/main/java/lld/m11/dedupeoutboxandsideeffects/ConsumerStore.java), [FakeProvider.java](/examples/java-lld/src/main/java/lld/m11/dedupeoutboxandsideeffects/FakeProvider.java), [OutboxAndDedupeTest.java](/examples/java-lld/src/test/java/lld/m11/dedupeoutboxandsideeffects/OutboxAndDedupeTest.java). Run `mvn -Dtest='lld.m11.dedupeoutboxandsideeffects.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 9 tests, 0 failures. No database, broker or real provider was used. Related: [idempotent commands and request ids](/java-lld/idempotent-commands-and-request-ids/), [idempotent consumers](/system/learn/idempotent-consumers/), [sagas and compensation](/system/learn/sagas-and-compensation/).

## References

[^outbox]: Chris Richardson, [Pattern: Transactional outbox](https://microservices.io/patterns/data/transactional-outbox.html), microservices.io: the dual-write problem, storing the message in the same transaction as the entity update, a separate relay, and the issue that the relay might publish a message more than once so consumers must be idempotent.
[^stripe]: Stripe, [Idempotent requests](https://docs.stripe.com/api/idempotent_requests): API v1 saves the status and body of the first request for a key and returns it on retries; keys can be pruned after at least 24 hours; reused keys after pruning generate a new request.
[^insert]: PostgreSQL 18 documentation, [INSERT](https://www.postgresql.org/docs/18/sql-insert.html): `ON CONFLICT` specifies an alternative action to raising a unique or exclusion constraint violation.
