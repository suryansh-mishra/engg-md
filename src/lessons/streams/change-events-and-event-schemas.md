---
title: "Change events and event schemas"
subtitle: "A change event is a database change made portable, and its order and shape are promises you must state."
description: "Read a change data capture event field by field, see where ordering is and is not guaranteed, how snapshots connect to the log, and why event schemas behave like public APIs."
readingTime: "8 min"
---

Change data capture (CDC) turns each committed row change into a message that other systems can read. The mechanism is simple. The promises around it need care: which order, which fields, and which schema.

## What a change event contains

The database already writes every change to its log. A CDC tool reads that log and acts as a follower, so consumers apply changes in the order the database decided.[^ddia1] Debezium, a widely used tool, wraps each change in an envelope. This one is illustrative, for a PostgreSQL table whose replica identity is `FULL`:

```json
{
  "op": "u",
  "before": { "id": 7, "status": "paid" },
  "after":  { "id": 7, "status": "shipped" },
  "source": { "lsn": 40251, "ts_ms": 1700000000000 },
  "ts_ms": 1700000000450
}
```

| Field | Meaning | Caution |
| --- | --- | --- |
| `op` | `c` create, `u` update, `d` delete, `r` snapshot read, `t` truncate | Handle all of them |
| `before`, `after` | Row state around the change | `before` depends on PostgreSQL's replica identity. With the default, it carries at most primary-key columns: for an update only those whose values changed, for a delete the old key. A table with no primary key emits only creates. `FULL` gives every column |
| `source.ts_ms` | When the change was made in the database | Taken from the database side |
| `ts_ms` | When the connector processed it, by the clock of the Kafka Connect JVM | A different machine's clock |
| position (`lsn`) | Place in the database log | The offset the connector resumes from |

Debezium says that comparing the two timestamps shows the lag between the database update and Debezium. The two values come from different clocks, so the gap also includes any clock difference between machines (an inference from the documented clock source). Treat it as an approximate lag signal, not an exact one.[^dbz1]

## Where order holds

The database log is ordered. After it is split into Kafka partitions, order holds only inside a partition, and not across them.[^ddia2] Events with the same key go to the same partition, and one consumer reads a partition in the order written.[^kafka] So partition by the row's primary key and one row's changes stay in order.

Two limits matter:

- **Consumers can break order.** If an application hands events from one partition to a pool of workers and updates a table from each, two changes to the same key can finish in the wrong order. Process each key sequentially, for instance by routing a key to one worker. This follows from the partition guarantee and is not itself a documented Debezium rule.
- **A version check needs a cursor that really orders one key's changes.** To skip a stale write, compare against a value that increases with each change to that key. Two choices fit: the Kafka partition offset, since one partition is read in written order and a key stays in one partition while the topic's partition count is unchanged (that last condition is the lesson's inference), or a version column the application maintains. Do not use a wall-clock timestamp, because timestamps come from different clocks. Debezium calls the LSN the position the connector resumes from. It does not state that every change to a key has its own distinct, increasing LSN, so do not use the LSN alone as a per-key version before checking your database and connector.[^dbz1]
- **Some events have no key.** A truncate event covers a whole table and has no message key. With several partitions, a consumer can read an update from one partition after a truncate from another, and Debezium guarantees ordering only for single-partition topics.[^dbz2] Changing a primary key produces a delete, a tombstone, then a create under the new key.[^dbz2]

Nothing here gives a global order. [Clocks and causality](/system/learn/clocks-and-causality/) explains why a timestamp does not recover one.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/streams/change-events-and-event-schemas.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/streams/change-events-and-event-schemas.svg" width="960" height="540" loading="lazy" alt="A database log with numbered positions feeds a connector, which writes change events for keys A and B into two partitions. Order is kept within each partition. A snapshot is taken at a marked log position, and streaming resumes after it." />
  </a>
  <figcaption>Order is kept inside a partition. A snapshot is only usable together with the log position it matches.</figcaption>
</figure>

## Starting from a snapshot

A log is often truncated, so a new consumer cannot rebuild the table from the log alone. The consumer first loads a **snapshot**, and that snapshot must match a known log position, so streaming can start exactly after it.[^ddia3] Debezium's incremental snapshots follow the DBLog watermarking approach.[^ddia3] While a chunk is being read, they deduplicate snapshot reads against streamed events with the same primary key, and they do not support schema changes while running. An interrupted initial snapshot restarts, whereas an interrupted incremental one can resume.[^dbz3]

A compacted Kafka topic keeps at least the latest value per key. A tombstone marks a deleted key and is itself removed after `delete.retention.ms` (24 hours by default), so a consumer that lags more than that can miss the delete.[^kafka]

## Schemas are APIs

Change events expose the table's columns, so a column rename in the database can break every consumer. Data contracts and the outbox pattern place a deliberate event shape between the table and its readers.[^ddia4] See [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/) and [Encoding, versioning, and compatibility](/system/learn/encoding-versioning-and-compatibility/). Also, PostgreSQL logical decoding does not emit DDL change events, so schema changes need a separate plan.[^dbz3]

<details class="knowledge-check">
<summary>Knowledge check: a consumer reads one partition of order changes and updates a search copy with 8 parallel threads. Orders sometimes show an older status. Why, and what is the fix?</summary>

Two changes to the same order were handed to different threads, which can finish out of order, so the older write lands last. The partition kept the order, but the application discarded it. Route each key to one worker, or store a per-key cursor with each write, such as the topic partition offset or an application version, and ignore a write that is not newer. Wall-clock timestamps are not a safe cursor.

</details>

**Takeaway:** a change event carries an operation, row images, a log position, and two different timestamps. Order is per source and partition, and your consumer must keep it per key. Pair snapshots with a log position, and treat the event shape as a public API.

## References

[^ddia1]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Stream Processing," printed pp. 503-504 (PDF pp. 527-528). CDC makes the database the leader and consumers followers, applying changes in the database's order; it is asynchronous, so replication lag applies.
[^dbz1]: Debezium documentation, ["Debezium connector for PostgreSQL"](https://debezium.io/documentation/reference/stable/connectors/postgresql.html) (stable). Event envelope with `before`, `after`, `source`, `op`, `ts_ms`; `source.ts_ms` is the database change time and `ts_ms` the connector time; the `ts_ms` field is based on the system clock of the JVM running the Kafka Connect task, and comparing it with `source.ts_ms` shows the lag between the database update and Debezium; the PostgreSQL offset is the LSN. "Replica identity" section: DEFAULT gives previous values of primary-key columns, and for an UPDATE only the key columns with changed values; no primary key means only create events; FULL gives all columns. The docs' sample update event shows `before` with `id`, so this lesson promises no full previous row by default. The example event's values are invented.
[^ddia2]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 498 (PDF p. 522). A partition key such as user ID gives per-key order; order is total within a partition and absent across partitions (see also printed pp. 496-497, PDF pp. 520-521).
[^kafka]: Apache Kafka documentation sources, read from the `apache/kafka` repository (`trunk` branch) on 23 Oct 2026: ["Introduction"](https://github.com/apache/kafka/blob/trunk/docs/getting-started/introduction.md), where events with the same key are written to the same partition and a consumer reads a partition in written order; and ["Design"](https://github.com/apache/kafka/blob/trunk/docs/design/design.md), "Log Compaction," where compaction keeps at least the last value per key and delete markers can be missed by a consumer that lags more than `delete.retention.ms` (default 24 hours).
[^dbz2]: Debezium documentation, ["Debezium connector for PostgreSQL"](https://debezium.io/documentation/reference/stable/connectors/postgresql.html), truncate events and primary-key-change sections. Truncate events have no key, so with several partitions there is "no ordering guarantee" between them and a table's other events, which are ordered only in single-partition topics; a primary key change emits a delete, a tombstone, and a create.
[^ddia3]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 505-506 (PDF pp. 529-530). A snapshot must match a known log position; Debezium uses DBLog-style watermarking for incremental snapshots; truncated history needs an initial snapshot (printed pp. 503-504).
[^dbz3]: Debezium documentation, ["Debezium connector for PostgreSQL"](https://debezium.io/documentation/reference/stable/connectors/postgresql.html), snapshot and schema-change sections. Incremental snapshots deduplicate READ events against streamed events with the same primary key during a chunk's snapshot window, do not support schema changes while running, and can resume if interrupted; if the connector stops during an initial snapshot it starts a new snapshot on restart; logical decoding does not support DDL change events.
[^ddia4]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 507-508 (PDF pp. 531-532). CDC schemas become public APIs; data contracts and the outbox pattern decouple them.
