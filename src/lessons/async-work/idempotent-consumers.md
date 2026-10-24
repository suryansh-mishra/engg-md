---
title: "Idempotent consumers"
subtitle: "At-least-once delivery is safe only if a second run of the same message changes nothing."
description: "Make message handlers safe to run twice: use naturally idempotent writes, a dedup record committed in the same transaction as the effect, and provider idempotency keys for external calls. Know where each approach stops working."
readingTime: "8 min"
---

A refund event arrives twice because an ack was lost. If the handler subtracts 25.00 from the ledger each time, the customer is refunded 50.00.

## What idempotent means for a consumer

A handler is **idempotent** if running it twice for the same message leaves the same final state as running it once. Brokers cannot promise that for you. Kafka's documentation says to expect at-least-once delivery by default, and RabbitMQ and SQS tell consumers to be ready for repeats.[^kafka] Most queues provide at-least-once delivery, and exactly-once is simulated by making messages idempotent.[^vit]

There are three main techniques.

**1. Write absolute state.** `SET status = 'shipped'` is safe to repeat. `balance = balance - 2500` is not. Absolute writes can also let an old message overwrite a newer one after reordering, so add a version or timestamp check when order matters.

**2. Record the message ID with the effect.** Keep a table of messages already handled, and update it in the same transaction as the effect:

```sql
BEGIN;
WITH first_seen AS (
  INSERT INTO processed_messages (source, consumer, message_id, payload_hash)
  VALUES ('payments', 'ledger', 'evt-7f3a', 'h1')
  ON CONFLICT DO NOTHING
  RETURNING 1
), applied AS (
  UPDATE accounts SET balance_cents = balance_cents - 2500
  WHERE id = 42 AND EXISTS (SELECT 1 FROM first_seen)
  RETURNING 1
)
SELECT (SELECT count(*) FROM first_seen) AS new_message,
       (SELECT count(*) FROM applied)    AS applied;
-- the transaction stays open: the application decides how it ends
```

```text
-- application control flow (pseudocode); it owns the transaction and the ack
(new_message, applied) = result of the statement above
if new_message = 1 and applied = 1:
    COMMIT; ack                          -- first delivery
elif new_message = 0:
    stored = SELECT payload_hash FROM processed_messages
             WHERE source = ... AND consumer = ... AND message_id = ...
    if stored = hash of this payload:
        COMMIT; ack                      -- duplicate, nothing changed
    else:                                -- same ID, different payload
        ROLLBACK
        hand off to a dead-letter queue (or store a quarantine record
          idempotently), confirm the handoff, then ack; alert
else:                                    -- new message, effect not applied
    ROLLBACK
    retry within the retry budget; when it is spent, do the same handoff
```

The primary key is `(source, consumer, message_id)`. The `UPDATE` runs only if the insert returned a row: `RETURNING` is how one `WITH` statement passes results to another, since they share a snapshot and cannot see each other's table changes.[^pgwith] The result row tells the application what happened. `1, 1` is a first delivery, applied. `0, 0` is a duplicate. `1, 0` means a new message but a missing account, which must **roll back**: committing would leave a dedup row for an effect that never happened. The SQL deliberately stops before `COMMIT`, because the outcome depends on that inspection. Always roll back the database first. Acknowledge the original message only after a success commit, or after a confirmed terminal handoff to a dead-letter queue or an idempotent quarantine record. Leaving it unacknowledged forever means endless redelivery, and acking before the handoff is confirmed risks losing it. Transient failures follow the bounded retry contract in [Retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/).

On PostgreSQL 17, the first delivery changed the balance once, a repeat changed nothing, and a missing account left no dedup row after rollback. With two concurrent transactions on one ID, the second waited for the first. If the first committed, the second reported `0, 0`; if it rolled back, the second applied the effect.[^pg] The ack follows the commit, so a crash between them just redelivers a duplicate that reports `0, 0`. This is the idempotency-key pattern from [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/), applied inside a consumer.

**3. Store the offset with the output.** If the output goes to a database, write the consumed offset in the same transaction as the value. After a crash, resume from that stored offset. This assumes replay in the same order, deterministic processing, and no concurrent writer; the book notes fencing may be needed otherwise.[^ddia]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/async-work/dedup-transaction.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/async-work/dedup-transaction.svg" width="960" height="540" loading="lazy" alt="A message with an id enters one database transaction that inserts a dedup row and applies the effect, then commits, then acknowledges the broker. An email provider sits outside the transaction and needs an idempotency key." />
  </a>
  <figcaption>The dedup row and the effect commit together; the ack comes after. External systems sit outside that boundary.</figcaption>
</figure>

## External effects stay outside the transaction

A database commit cannot include an email or another service's API call. Suppose the handler sends the email, then crashes before the dedup row commits. The redelivered message sends a second email. Reordering only moves the failure: record first and a crash loses the email; send first and a crash repeats it.

Exactly-once effects on an external system need that system's cooperation.[^kafka] Pass a stable idempotency key, such as the event ID, and rely on the provider's dedup. That protection holds only while the provider keeps the key and only if it supports one. Without it, accept a possible duplicate, or write an *intent* row first and have a sender reconcile it against the provider's records.

## Choose keys and retention carefully

- **Use a stable, globally unique event ID, or scope it.** The producer assigns it once, and it must stay the same across every redelivery and republish. A broker delivery tag or a fresh UUID per attempt defeats dedup. IDs that are unique only per source or tenant need that scope in the key, as `source` is above.
- **Retain the dedup rows longer than any redelivery or replay window.** If you can replay seven days of a log, a one-day dedup table lets duplicates through.
- **Treat the same ID with a different payload as a bug.** `DO NOTHING` skips the row whatever its payload, so the pseudocode above compares the stored `payload_hash` (a fingerprint of the intended effect) with the incoming one before it commits or acks. On a mismatch it rolls back, hands the message off for quarantine, and alerts instead of treating it as a success.
- **Broker-side dedup is not enough.** Kafka's idempotent producer stops producer resends from duplicating log entries, but it does not make your consumer's effects idempotent.[^kafka]

<details class="knowledge-check">
<summary>Knowledge check: a handler sends a receipt email, then inserts a dedup row and commits. The process crashes just after sending. What happens on redelivery, and what would reduce the risk?</summary>

The dedup row does not exist, so the handler sends the email again. The commit never covered the email. Reduce the risk by sending the event ID as the provider's idempotency key, if it supports one. Otherwise, treat a duplicate email as an accepted cost, or use an intent row and reconcile against the provider's records.

</details>

**Takeaway:** make the handler safe to run twice. Write absolute state, or commit a dedup row in the same transaction as the effect, and ack after the commit. For effects outside the database, rely on the provider's idempotency key, not on your own commit.

## References

[^kafka]: Apache Kafka documentation, "Design," "Message Delivery Semantics" (read from the apache/kafka repository documentation source, trunk). Kafka guarantees at-least-once by default; the idempotent producer deduplicates resends using a producer ID and sequence number; exactly-once for other destination systems generally requires cooperation with such systems; storing the consumer position with the output is described as a way to get exactly-once effects for systems that allow it. RabbitMQ's [consumer acknowledgements guide](https://www.rabbitmq.com/docs/confirms) and the SQS [at-least-once delivery page](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/standard-queues-at-least-once-delivery.html) both tell consumers to expect repeats.
[^vit]: Vitillo, Understanding Distributed Systems, version 1.0.4 (February 2021), printed p. 123 (PDF p. 125). Most queues provide at-least-once delivery; exactly-once delivery is not available, and idempotent messages simulate it.
[^pg]: PostgreSQL documentation, [INSERT](https://www.postgresql.org/docs/current/sql-insert.html), "ON CONFLICT Clause." `ON CONFLICT DO NOTHING` skips a conflicting row, an omitted conflict target covers all usable unique constraints, and `RETURNING` yields only rows actually inserted. The test results above, including the second transaction waiting for the first, come from a local PostgreSQL 17.10 run of this lesson's tables, not from this page.
[^pgwith]: PostgreSQL documentation, [WITH Queries](https://www.postgresql.org/docs/17/queries-with.html), "Data-Modifying Statements in WITH." They execute exactly once and to completion whether or not the primary query reads their output; sub-statements run concurrently on the same snapshot and cannot see one another's table changes, so `RETURNING` is the way to pass results between them.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 527-528 (PDF pp. 551-552). Exactly-once inside a stream framework does not cover external effects such as email or writes to other databases; the options are atomic commit of outputs, state, and acknowledgments, or idempotence, including storing the offset with the value, which assumes same-order replay, determinism, no concurrent writer, and possibly fencing.
