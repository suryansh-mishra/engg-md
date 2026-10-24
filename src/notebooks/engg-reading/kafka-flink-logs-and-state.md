---
title: "Durable event logs and stream processing"
subtitle: "Kafka keeps ordered, replayable partition logs; Flink computes over them with event time and checkpointed state; each system's exactly-once promise has a precise scope."
description: "Why a partitioned log exists, how Kafka orders, replicates, rebalances and replays records, how Flink uses event time, watermarks and checkpoints, and where exactly-once stops at an external sink, with offset and watermark traces."
readingTime: "12 min"
---

An application that writes directly to every consumer couples their speed, availability, and history. A **durable log** breaks that coupling: producers append, consumers read at their own pace, and a record stays readable until retention deletes it. **Apache Kafka** is that log, partitioned so it can scale. **Apache Flink** is a stream processor that keeps state per key, reads from logs such as Kafka, and writes results onward. This study covers both, and it is mostly about scope: what ordering, replay, and "exactly once" do and do not cover.

Version note: Kafka documentation is the 4.3 manual and Flink documentation is the "stable" tree, which was 2.3 when retrieved on 2026-10-23. The traces are this study's own arithmetic, not runs of either system.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/domain-kafka-flink-offsets-checkpoints.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/domain-kafka-flink-offsets-checkpoints.svg" width="960" height="540" loading="lazy" alt="Two Kafka partitions with offsets feeding a Flink job; a checkpoint barrier saves source offsets and state together; after a crash the job rewinds to the checkpoint, and an external sink that is not transactional receives replayed records again." />
  </a>
  <figcaption>A checkpoint ties source offsets to operator state, so a restart replays records; the sink decides whether the replay becomes duplicate effects.</figcaption>
</figure>

## Kafka: what the log guarantees

A topic is split into **partitions**. Within a partition, records have increasing offsets and consumers read them in order. Across partitions, there is no order. A producer can choose the partition by key, so records with the same key go to the same partition and are read in the order the broker appended them.[^kf-intro][^kf-design] That is broker-log order, not necessarily your application's version order if two producers race, and it holds only while the topic's partition count and the partitioner stay stable; adding partitions can send a key to a different partition afterwards. A consumer is a puller, and its position is one offset per partition it reads. Because the position is just a number, rewinding it re-reads old records as long as retention has not deleted them, which is what makes replay possible.[^kf-design] Retention is a per-topic setting.[^kf-intro]

**Durability** is about replicas. In the Design model a record is committed when every replica in the current in-sync set (ISR) has it; the partition's high watermark marks that point. With `acks=all` the producer waits for the current ISR, which is not necessarily all replicas, and `min.insync.replicas` is the smallest ISR size at which that acknowledgment can succeed: only below that threshold do `acks=all` writes fail, and a merely shrunken ISR above it keeps working. Consumers do not see records until they are replicated to the ISR and the ISR is at least `min.insync.replicas`. Allowing an out-of-sync replica to become leader (unclean election) trades durability for availability.[^kf-design] This is the classic model. Kafka 4.x adds *eligible leader replicas* (ELR, KIP-966): enabled by default on new clusters from 4.1, it lets the controller keep track of replicas outside the ISR that are still safe to elect, because the high watermark could not advance past them while the ISR was below the minimum.[^kf-elr] Check whether ELR is enabled on your cluster before applying the simple model to failure analysis. Read [replication and the log](/system/learn/replication-and-the-log/) for the general model.

**Ordering can still break.** With retries and more than one in-flight request per connection, a failed batch can be resent after a later batch succeeds, unless the idempotent producer is enabled; the documentation names `max.in.flight.requests.per.connection` for this case.[^kf-prodcfg] The **idempotent producer** attaches a producer ID and sequence numbers so the broker can reject duplicates from retries; **transactions** extend this to write records and consumer offsets atomically. "Committed" now has two meanings: replication-committed (high watermark) and transaction-committed. The consumer default `isolation.level=read_uncommitted` returns all records, including those of aborted transactions; `read_committed` returns committed transactional records only, up to the last stable offset (LSO), so an open transaction holds back later records too.[^kf-design][^kf-consumercfg]

### A consumer trace: when the offset moves decides the guarantee

A consumer reads offset 41, then 42 on partition 0:

| Order of operations | After a crash between the steps | Delivery semantics |
| --- | --- | --- |
| Process record, then commit offset | Offset not committed, record is read again | At-least-once, so duplicates are possible |
| Commit offset, then process record | Offset committed, record never processed | At-most-once, so loss is possible |
| Process and commit in one transaction | Both or neither | Exactly-once within that system |

The documentation describes these semantics and notes that exactly-once for an external system needs cooperation, for example storing the offset with the output.[^kf-design] The "both or neither" row presumes the group has correct, ordered ownership of the partition and that a stale or zombie worker is fenced or its writes guarded; a rebalance by itself does not stop an old worker from writing to an external sink. See [idempotent consumers](/system/learn/idempotent-consumers/) and [acknowledgments and redelivery](/system/learn/acknowledgments-and-redelivery/).

**Rebalancing.** Consumers in a group split partitions. With the classic protocol, a membership change makes the group synchronize on new assignments. The new consumer protocol, KIP-848, is generally available since Kafka 4.0, is fully incremental and no longer depends on a global synchronization barrier; clients opt in with `group.protocol=consumer`.[^kf-reb] The synthesis here: a rebalance is a pause in consumption for the moved partitions, so slow processing, long pauses, or frequent restarts translate into repeated pauses and redelivery. Check which protocol your clients actually use.

## Flink: time, state, and checkpoints

Flink distinguishes **processing time** (the machine clock) from **event time** (a timestamp in the record). A **watermark** with timestamp *t* declares that no more records with timestamps at or below *t* should arrive; an operator's event time is the minimum across its inputs.[^fl-time] Watermark generation is a tradeoff you pick. `forBoundedOutOfOrderness(d)` allows event timestamps to be up to *d* behind the largest timestamp seen; it is a disorder allowance in event time, not a fixed wall-clock wait, and the watermark advances only as newer events arrive. `withIdleness` stops an idle input from holding the minimum back.[^fl-wm]

A trace with millisecond timestamps, a bound of 5 ms, tumbling windows of 10 ms and a single partition. In the generator's source the watermark is max − bound − 1 ms, and a window `[0,10)` has `maxTimestamp` 9 and fires once the watermark reaches 9 (this study's arithmetic from that code and the documentation):[^fl-time][^fl-wm]

| Event timestamp arrives | Max seen | Watermark (max − 5 − 1) | Window [0,10) |
| --- | --- | --- | --- |
| 10 | 10 | 4 | open |
| 12 | 12 | 6 | open |
| 8 (out of order) | 12 | 6 | still open, 8 is counted |
| 15 | 15 | 9 | fires, because the watermark reached `maxTimestamp` 9 |
| 7 (arrives later) | 15 | 9 | late: the window's end is behind the watermark |

A smaller bound emits results sooner and treats more events as late; a larger one delays results. With default settings late elements for a closed window are dropped. With `allowedLateness` they still update the window (and an event-time trigger can fire again) until the watermark passes window end plus that lateness, and a side output can capture the ones still dropped, so decide which policy you want.[^fl-late] With several partitions, the slowest or idle one governs the minimum, which is why idle partitions stall windows. See [event time, windows, and late data](/system/learn/event-time-windows-and-late-data/) and [batch and stream processing](/system/learn/batch-and-stream-processing/).

**Checkpoints** are consistent snapshots of operator state plus source positions. Barriers flow with the records. In aligned mode they never overtake records and an operator waits to align its inputs; in unaligned mode a barrier can overtake in-flight data, which is stored with the operator state, so checkpoints can finish under backpressure at the cost of writing more data. Recovery restores the last checkpoint and replays from the saved source positions, so the source must be rewindable. Keyed state is partitioned with the stream into key groups.[^fl-state] You can choose exactly-once or at-least-once checkpointing mode, and set timeouts and tolerated failures.[^fl-ckpt] State lives in a configured backend, for example in-memory hash maps or embedded RocksDB.[^fl-backends]

### Exactly-once has a scope

The documentation separates three claims. State updates are exactly-once only if the source participates in the checkpoint. End-to-end exactly-once needs the sink to participate too. Those guarantees belong to a documented connector in a documented mode and configuration, not to a product: the DataStream guarantees page lists the Kafka sink as exactly-once with `DeliveryGuarantee.EXACTLY_ONCE` (Kafka transactions committed on checkpoint, visible only to `read_committed` consumers), the Elasticsearch and Redis sinks as at-least-once, and the Cassandra sink as exactly-once only for idempotent updates.[^fl-guar][^fl-kafka] A transactional Kafka sink also needs `transaction.timeout.ms` larger than the maximum checkpoint plus restart time; the connector page warns that data may be lost if Kafka expires an uncommitted transaction. This study's reading of that: recovery may then be unable to commit the expired transaction and the job can fail, which is the safe outcome, whereas configuring the job to ignore that failure would silently lose the transaction's output.[^fl-kafka]

A trace for an external effect, this study's own: the job calls a payments API for each record. Checkpoint 7 completes. Records 801 to 805 are processed and the API is called for each. The job crashes before checkpoint 8. It restores checkpoint 7 and replays 801 to 805, so the API is called twice. Flink's state is consistent, but the effect happened twice. The fix is **idempotence at the effect**, for example a deterministic request key per record, or a sink that stores results transactionally with the checkpoint. See [transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/) for the database side and [replay and rebuild](/system/learn/replay-and-rebuild/) for operating a replay.

## Limits and tradeoffs

- **Order is per partition.** More partitions give parallelism and lose global order, and changing the partition count can remap keys; a hot key makes one partition hot ([partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/)).
- **Replay needs retention and compatible code.** Replaying through changed logic produces different results, and compaction keeps the latest value per key rather than the full history.[^kf-design]
- **Durability trades latency and availability.** `acks=all` with `min.insync.replicas` protects data and rejects writes once the ISR falls below that minimum.
- **Watermarks guess.** Any bound can be wrong; decide whether late data updates, goes to a side output, or is dropped before it arrives.
- **Checkpoint cost grows with state and backpressure.** Treat checkpoint duration as a metric; measure it on your own job.

## What to inspect

Per-partition consumer lag and the committed offset against the log end, in-sync replica counts, rebalance frequency, Flink checkpoint duration and failures, watermark lag per source, and the sink's idempotency key. Check names in your version's metrics reference.

<details class="knowledge-check">
<summary>A Flink job with exactly-once checkpointing writes each record to an HTTP service that does not support transactions. After a crash and restore, the service shows duplicates. Why, and what is the fix?</summary>

Checkpointing makes Flink's own state and source offsets consistent, then replays records after the last checkpoint. The HTTP calls made after that checkpoint are external effects that Flink cannot roll back, so replay repeats them. Make the effect idempotent with a deterministic key per record, or use a sink whose documented mode participates in checkpoints, such as the Kafka sink with `EXACTLY_ONCE` (read with `read_committed`).

</details>

## Reading sequence

1. Kafka 4.3, [Introduction](https://kafka.apache.org/43/getting-started/introduction/), then [Design](https://kafka.apache.org/43/design/design/): the producer, consumer, message delivery semantics, and replication sections.
2. Kafka 4.3, [Consumer rebalance protocol](https://kafka.apache.org/43/operations/consumer-rebalance-protocol/) and the [producer configs](https://kafka.apache.org/43/configuration/producer-configs/) for `enable.idempotence` and `max.in.flight.requests.per.connection`.
3. Flink, [Timely stream processing](https://nightlies.apache.org/flink/flink-docs-stable/docs/concepts/time/) and [Generating watermarks](https://nightlies.apache.org/flink/flink-docs-stable/docs/dev/datastream/event-time/generating_watermarks/).
4. Flink, [Stateful stream processing](https://nightlies.apache.org/flink/flink-docs-stable/docs/concepts/stateful-stream-processing/) and [Checkpointing](https://nightlies.apache.org/flink/flink-docs-stable/docs/dev/datastream/fault-tolerance/checkpointing/).
5. Flink, [Fault tolerance guarantees of data sources and sinks](https://nightlies.apache.org/flink/flink-docs-stable/docs/connectors/datastream/guarantees/) and the [Kafka connector](https://nightlies.apache.org/flink/flink-docs-stable/docs/connectors/datastream/kafka/), the Kafka sink fault tolerance part.

For the design argument behind a log as the integration point, see the [reading notebook's engineering cases](/system/reading/#engineering-cases).

## Take it with you

Kafka orders within a partition (in broker-log order, for a stable partitioning) and lets consumers replay; Flink makes state consistent with source positions. Neither makes an external effect happen once without a participating, fenced, or idempotent sink. Decide where offsets advance, how late data is treated, and which step is idempotent before you trust "exactly once".

## References

[^kf-intro]: Apache Kafka 4.3 documentation (retrieved 2026-10-23), "Introduction": topics and partitions, same key to the same partition, in-order reads per partition, per-topic retention. https://kafka.apache.org/43/getting-started/introduction/
[^kf-design]: Apache Kafka 4.3 documentation, "Design": producer partitioning, consumer pull and per-partition position, rewinding, delivery semantics, idempotent producer, transactions and `read_committed`, committed meaning all in-sync replicas, `acks`, `min.insync.replicas` and consumer visibility, unclean election, and log compaction. The offset-ordering table is this study's synthesis of that section. https://kafka.apache.org/43/design/design/
[^kf-prodcfg]: Apache Kafka 4.3 documentation, "Producer configs", `max.in.flight.requests.per.connection` and `enable.idempotence`: reordering on retry when idempotence is off and more than one request is in flight. https://kafka.apache.org/43/configuration/producer-configs/
[^kf-consumercfg]: Apache Kafka 4.3 documentation, "Consumer configs", `isolation.level`: default `read_uncommitted` returns aborted transactional messages; `read_committed` returns committed ones up to the last stable offset, withholding records behind an open transaction. https://kafka.apache.org/43/configuration/consumer-configs/
[^kf-elr]: Apache Kafka 4.3 documentation, "Eligible Leader Replicas": KIP-966 part 1, available from 4.0, enabled by default on new clusters from 4.1, strict min-ISR high-watermark rule, controller election order (ISR, then unfenced ELR, then last known leader), and `eligible.leader.replicas.version`. The failure analysis of ELR beyond that page was not read. https://kafka.apache.org/43/operations/eligible-leader-replicas/
[^kf-reb]: Apache Kafka 4.3 documentation, "Consumer Rebalance Protocol": KIP-848 GA in 4.0, fully incremental with no global synchronization barrier, classic versus consumer group protocols, `group.protocol=consumer` on the client. https://kafka.apache.org/43/operations/consumer-rebalance-protocol/
[^fl-time]: Apache Flink stable documentation (2.3, retrieved 2026-10-23), "Timely Stream Processing": processing versus event time, `Watermark(t)` semantics, and the minimum across inputs. https://nightlies.apache.org/flink/flink-docs-stable/docs/concepts/time/ The window trace is this study's arithmetic.
[^fl-wm]: Apache Flink stable documentation, "Generating Watermarks" and "Builtin Watermark Generators": `forBoundedOutOfOrderness` as a maximum lateness in event time, and `withIdleness`. The `- 1` in the trace is from the source of `BoundedOutOfOrdernessWatermarks` and `TimeWindow.maxTimestamp()` (`end - 1`) and `EventTimeTrigger` in the `release-2.0` branch of https://github.com/apache/flink (read, not copied); the stable tree is 2.3, so recheck the source for your version. https://nightlies.apache.org/flink/flink-docs-stable/docs/dev/datastream/event-time/generating_watermarks/
[^fl-late]: Apache Flink stable documentation, "Windows", Allowed Lateness: late elements are dropped by default (allowed lateness 0), kept and possibly re-fired within allowed lateness for `EventTimeTrigger`, plus the side-output option for late data. https://nightlies.apache.org/flink/flink-docs-stable/docs/dev/datastream/operators/windows/
[^fl-state]: Apache Flink stable documentation, "Stateful Stream Processing": checkpoints as consistent snapshots, rewindable sources, barriers, aligned and unaligned checkpoints, key groups. https://nightlies.apache.org/flink/flink-docs-stable/docs/concepts/stateful-stream-processing/
[^fl-ckpt]: Apache Flink stable documentation, "Checkpointing": exactly-once and at-least-once modes, timeouts, tolerable failures. https://nightlies.apache.org/flink/flink-docs-stable/docs/dev/datastream/fault-tolerance/checkpointing/
[^fl-backends]: Apache Flink stable documentation, "State Backends": HashMap and embedded RocksDB backends. https://nightlies.apache.org/flink/flink-docs-stable/docs/ops/state/state_backends/
[^fl-guar]: Apache Flink stable documentation, "Fault Tolerance Guarantees of Data Sources and Sinks": participating sources and sinks, Kafka sink exactly-once with transactions, Elasticsearch and Redis at-least-once, Cassandra exactly-once only for idempotent updates. https://nightlies.apache.org/flink/flink-docs-stable/docs/connectors/datastream/guarantees/
[^fl-kafka]: Apache Flink stable documentation, "Kafka" connector, the Kafka sink fault tolerance part: `DeliveryGuarantee.EXACTLY_ONCE` as a transaction committed on checkpoint, `read_committed` visibility, `transactionalIdPrefix`, and `transaction.timeout.ms` larger than maximum checkpoint plus restart duration or data loss may happen when Kafka expires an uncommitted transaction. The failure-mode reading in the lesson and the payment-API trace are this study's own. https://nightlies.apache.org/flink/flink-docs-stable/docs/connectors/datastream/kafka/
