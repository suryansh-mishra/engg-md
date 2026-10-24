---
title: "Transactional outbox and CDC"
subtitle: "Commit the event with the data, then relay it at least once and let consumers absorb the repeats."
description: "Fix the database-plus-broker dual write by committing an outbox row in the same transaction as the business change, then publishing it with a polling relay or change data capture, and deduplicating on the consumer side."
readingTime: "8 min"
---

An order service saves the order and then publishes `OrderPlaced`. If it crashes between the two, a paid order has no event, and nothing downstream hears about it.

## The dual-write gap

The database and the broker are two systems with no shared transaction. Whichever you write first, a crash can leave them disagreeing:

- Write the database, then publish: the row exists and the event is missing.
- Publish, then write the database: the event exists for an order that may have rolled back.

## The outbox: one transaction, one source of truth

In a **transactional outbox**, the service writes its business row and an **outbox row** describing the event in a *single database transaction*. The commit makes both durable or neither. The service never talks to the broker.

```sql
CREATE TABLE outbox (
  id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  aggregatetype text NOT NULL,
  aggregateid   text NOT NULL,
  type          text NOT NULL,
  payload       jsonb NOT NULL,
  created_at    timestamptz NOT NULL DEFAULT now(),
  published_at  timestamptz,   -- polling relay only
  claimed_until timestamptz    -- polling relay only
);

BEGIN;
INSERT INTO orders (id, customer_id, total_cents) VALUES (1001, 42, 5900);
INSERT INTO outbox (aggregatetype, aggregateid, type, payload)
VALUES ('order', '1001', 'OrderPlaced', '{"orderId":1001,"totalCents":5900}');
COMMIT;
```

The first five columns are the layout Debezium's outbox router expects. The last three belong to a custom polling relay; with the router the table is insert-only, so omit them.[^dbzout] The database assigns `id` once, inside the transaction. Every retry and republish reuses it, which lets consumers deduplicate.

A separate **relay** then moves outbox rows to the broker, so events lag the commit. Two designs are common:

- **Polling relay.** Claim rows with a short lease, publish each with its `id`, wait for the broker's confirmation, then set `published_at`:

  ```sql
  UPDATE outbox SET claimed_until = now() + interval '30 seconds'
  WHERE id IN (
    SELECT id FROM outbox
    WHERE published_at IS NULL
      AND (claimed_until IS NULL OR claimed_until < now())
    ORDER BY created_at LIMIT 50
    FOR UPDATE SKIP LOCKED)
  RETURNING id, aggregateid, type, payload;
  ```

  If a relay dies after publishing but before the mark, the lease expires and another relay claims the same row and republishes the same `id` (tested on PostgreSQL 17: the same id came back). Holding `FOR UPDATE SKIP LOCKED` in one transaction across the broker call is simpler, but it keeps a database connection and row locks open for the length of the broker I/O.[^pgsel] Parallel relays do not preserve commit order, and `created_at` is the transaction's start time. If order matters, send one aggregate's rows through one relay.
- **Change data capture (CDC).** A connector such as Debezium reads the database's transaction log and emits a change event per committed row, in the order that source database committed them.[^ddia] That order holds for one source log. Downstream it survives only per key: `aggregateid` is the message key, so one aggregate's events stay in order within a Kafka partition if the consumer processes that partition in order. There is no global order across partitions, shards, or parallel consumers.[^dbzout]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/async-work/outbox-flow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/async-work/outbox-flow.svg" width="960" height="540" loading="lazy" alt="A service writes a business row and an outbox row in one database transaction. A relay or change-data-capture reader publishes to a broker over an asynchronous link that can repeat, and the consumer deduplicates by event id." />
  </a>
  <figcaption>The transaction is the only atomic step. Everything after the commit is asynchronous and can repeat.</figcaption>
</figure>

## What the outbox guarantees, and what it does not

**It guarantees an atomic, durable intent**, given the database's own durability: if the transaction commits, the event row exists, and if it rolls back, neither does. That is not a promise of delivery. Eventual publication also needs a relay or connector that restarts after failures, broker retries, outbox rows or log files kept until published, and consumers whose progress advances.

**It does not guarantee once.** Debezium states it delivers each change record exactly once in normal operation and at least once after faults, so duplicates can appear after recovery.[^dbzpg] A polling relay can repeat events after a crash between publish and mark. Consumers must therefore deduplicate on the event ID, as in [Idempotent consumers](/system/learn/idempotent-consumers/).

**It does not commit external effects.** A consumer that reads the event and sends an email performs two separate actions. Its committed offset records that it read the event, not that the email was sent. Even exactly-once inside a stream framework does not cover emails or writes to other databases; those need atomic commit or idempotence.[^ddia2]

## Operating it

- **Monitor lag.** CDC is asynchronous, so downstream systems can fall behind and readers can see stale data. Track the delay from commit to publish.[^ddia]
- **A CDC replication slot holds log files.** With PostgreSQL, the slot retains the write-ahead log the connector has not confirmed, even through outages, so a stalled slot grows disk use.[^dbzpg] Capping retention with `max_slot_wal_keep_size` (default unlimited) trades disk for a different risk: a slot that falls too far behind can become `lost`, meaning no longer usable.[^pgslot] Missed changes are not delivered automatically; an operator must recover, for example with a new slot and snapshot.
- **Prune only after verified progress.** For polling, delete rows once `published_at` is set, ideally after a retention period. For CDC, free log only after the connector has confirmed its position. Pruning earlier loses events.

<details class="knowledge-check">
<summary>Knowledge check: a service commits an order and its outbox row, a relay publishes the event, and a consumer commits its Kafka offset and then crashes before sending the receipt email. Which guarantees held, and which did not?</summary>

The outbox guaranteed the event existed because the order committed, and the broker delivered it. The offset commit shows the consumer read the event, not that the email was sent, so the email is lost on restart. Commit the offset after the effect, send with an idempotency key, and expect repeats.

</details>

**Takeaway:** write the business row and an outbox row, with a stable event ID, in one database transaction, then publish with a polling relay or CDC. The outbox makes the intent atomic and durable. Delivery still needs a recovering relay and retained rows or log, and at-least-once delivery means consumers must be idempotent. It does not make external effects atomic.

## References

[^pgsel]: PostgreSQL documentation, [SELECT](https://www.postgresql.org/docs/current/sql-select.html), "The Locking Clause." `SKIP LOCKED` skips rows that cannot be locked immediately; the result is "an inconsistent view of the data," not suitable for general-purpose work but usable to avoid lock contention among consumers of a queue-like table.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Stream Processing," printed pp. 503-504 (PDF pp. 527-528). Change data capture lets derived systems consume changes in the order the database decided; it is asynchronous, so replication lag problems apply; Debezium is an example; an initial snapshot is needed to start.
[^dbzout]: Debezium documentation, ["Outbox Event Router"](https://debezium.io/documentation/reference/stable/transformations/outbox-event-router.html) (stable). Expected outbox table columns `id` (uuid), `aggregatetype`, `aggregateid`, `type`, `payload` (jsonb); the event ID is a message header; `aggregateid` is the message key, which the page says is important for maintaining correct order in Kafka partitions; "All changes in an outbox table are expected to be INSERT operations... updates to records in an outbox table are not allowed," and DELETE operations are filtered out. The page does not say consumers must read a partition in order. That point and the polling-relay columns, claim query, and ordering caveats are this lesson's own design, tested locally on PostgreSQL 17.10, not Debezium behavior.
[^dbzpg]: Debezium documentation, ["Debezium connector for PostgreSQL"](https://debezium.io/documentation/reference/stable/connectors/postgresql.html), "Behavior when things go wrong" and the replication-slot sections. Exactly-once delivery when operating normally, at-least-once in abnormal situations; the connector restarts from its last recorded position; replication slots retain required WAL even during Debezium outages and need monitoring to avoid excess disk use.
[^pgslot]: PostgreSQL documentation, [Replication Configuration](https://www.postgresql.org/docs/17/runtime-config-replication.html) (`max_slot_wal_keep_size`: -1 default lets slots retain unlimited WAL; otherwise a slot that falls behind by more than the limit may be unable to continue) and [pg_replication_slots](https://www.postgresql.org/docs/17/view-pg-replication-slots.html) (`wal_status` `lost` means the slot is no longer usable).
[^ddia2]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 527-528 (PDF pp. 551-552). Exactly-once inside a stream-processing framework does not cover emails or writes to external databases; options are atomic commit across outputs, state, and acknowledgments, or idempotence.
