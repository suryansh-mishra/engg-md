---
title: "LinkedIn: the data integration problem behind Kafka"
subtitle: "Jay Kreps's 2013 essay argues that an ordered, replayable log can replace a tangle of point-to-point pipelines, and is careful about what the log does not solve."
description: "A guided reading of 'The Log' (LinkedIn Engineering, 2013): the data integration problem, why pairwise pipelines multiply, what a partitioned log guarantees, how consumers recover by replay, and the limits the essay itself states."
readingTime: "10 min"
---

Kafka is often introduced as "a message queue that scales." The essay that explains why LinkedIn built it starts somewhere else: a company with a dozen specialized data systems needs a reliable way to keep them all fed. This guided reading follows that argument and marks where people tend to read in more than the author wrote.

## What was published

"The Log: What every software engineer should know about real-time data's unifying abstraction" was written by Jay Kreps and posted on the LinkedIn Engineering blog, dated December 16, 2013. It is a long essay in four parts, not a research paper, and it makes design arguments from LinkedIn's experience rather than reporting controlled measurements. The page has no section anchors, so this lesson cites the part and subsection names.[^li-id]

## The hardship: many systems, no reliable plumbing

In Part Two, "At LinkedIn," Kreps lists the specialized systems the company had accumulated: search, a social graph, a key-value store, a document store, a recommendation engine, an OLAP engine, Hadoop and others. Each did one job well and needed data from the others. "Data Integration: Two complications" names two pressures: event data (records of things that happened, such as user activity and machine metrics) was exploding in volume, and the number of specialized systems was growing.[^li-two]

The first attempts at moving data were custom pipelines between particular pairs of systems. The essay's point is arithmetic: as every system needs data from every other, the pipelines head toward O(N²), a set no team could build or operate. What it wanted instead was one generic place each system could read from, so that a new data source or destination would integrate once.[^li-iso] The left half of the diagram's bottom row shows the difference with four illustrative systems.

## The mechanism: a log with positions

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-linkedin-log.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-linkedin-log.svg" width="960" height="540" loading="lazy" alt="Two partitions of a log keyed by user, three consumers with saved positions, a four-step trace of a consumer crashing before saving its position and applying a record twice, and a comparison of pairwise pipelines with a central log." />
  </a>
  <figcaption>An original diagram of the mechanism and one failure it does not remove. The records and the crash trace are invented for illustration; they are not from the essay.</figcaption>
</figure>

Part One defines a log as an append-only sequence of records in which each entry gets a sequential number and the ordering defines a notion of time. Part Two's "Log-structured data flow" applies it to integration: each logical data source gets its own log, and each subscriber reads at its own pace, applies each record to its own store and advances its position. The position is what matters. It gives each subscriber a "point in time," so you can reason about how far behind each system is and, for a cache, avoid reading from one that has not reached the log entry you just wrote. In this lesson's reading, "reached" has to mean a contiguous *applied* frontier: every record up to that position, in each partition the read depends on, has been applied to the serving store. The highest offset a consumer has merely fetched or seen does not qualify, because earlier records may still be unapplied.[^li-flow]

Because the log decouples producers from consumers, a subscriber can crash or go offline for maintenance and catch up when it returns, provided the log still retains the history it missed. A subscriber that has fallen behind retention, or that is new, needs a suitable snapshot or a compacted copy of the source's latest state to bootstrap from; the essay's log compaction discussion describes that second route. A batch system may consume hourly while a real-time system consumes continuously, and neither the source nor the log needs to know about either.[^li-flow][^li-compact] That is the replay property, and it underlies [replay and rebuild](/system/learn/replay-and-rebuild/) and [replication and the log](/system/learn/replication-and-the-log/).

"Building a Scalable Log" explains how Kafka got throughput: the log is partitioned, reads and writes are batched, and needless copies are avoided. Each partition is totally ordered, writers control which partition a record goes to (commonly by key such as a user id), and the essay says plainly that there is no global ordering between partitions. Records from one sender to one partition are delivered in the order sent. At the time of writing, LinkedIn reported more than 60 billion unique message writes per day through Kafka, and several hundred billion if cross-datacenter mirroring was counted.[^li-scale] That number is a 2013 claim by the author for LinkedIn's deployment, not a benchmark of any current version. [Partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/) covers the cost of choosing the key that creates this ordering scope.

Later parts extend the idea. "Relationship to ETL and the Data Warehouse" argues that cleanup should happen where data is produced and that transformations applied before the log should be lossless and reversible, with value-added processing done afterward on the raw feed.[^li-etl] Part Three treats a log as a stream and shows derived feeds. "Log Compaction" notes that you can keep a complete copy of the final state but give up the ability to recreate every earlier state.[^li-compact] See [raw events and derived views](/system/learn/raw-events-and-derived-views/), [batch and stream processing](/system/learn/batch-and-stream-processing/) and [change events and event schemas](/system/learn/change-events-and-event-schemas/). For where this course will treat the Kafka and Flink side directly, see the [technical domains](/system/reading/#technical-domains) section of the curriculum.

## Worked failure trace

Suppose user 7's updates are partitioned by user id, as in the diagram. A search-index consumer reads offset 2, a "likes + 1" record, applies it, and crashes before saving position 3. After a restart it resumes from its saved position and reads offset 2 again.

- **What the log guarantees.** The consumer can resume from its saved offset, provided that history is retained. Offsets within the partition are ordered, and a forward scan from any offset visits records in that order.
- **What it does not.** Ordered offsets are not the same as ordered *effects* across a replay. The consumer applied offset 2 but had not saved its position, so on restart the sink may see offset 2 a second time and the count is off by one. A lagging saved position can likewise cause older records to be re-applied after newer ones already took effect: if the sink had applied offsets 2 to 5 but only position 3 was saved, replay writes "name = C" again after "name = D" was already stored, and the sink briefly regresses. So "name B never arrives after name C" holds for the log's order, not for what a restarted consumer does to its own store.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-linkedin-stale-replay-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-linkedin-stale-replay-trace.svg" width="960" height="540" loading="lazy" alt="An invented log partition with offsets 2 to 5 is replayed from saved position 3. An unguarded sink writes name C after D and briefly regresses; a sink that stores the offset as a version ignores the replayed records and stays at D." />
  </a>
  <figcaption>The same replay against two sinks. The version guard is this lesson's mitigation, not the essay's, and the records are invented.</figcaption>
</figure>
- **What the essay says.** Its discussion of Dynamo-like AP logs says such logs redeliver old messages and depend on subscribers to handle them, while Kafka is described there as a consistent log.[^li-ap] The crash scenarios above are this lesson's own illustration: whether they duplicate or regress effects depends on how the consumer stores its position and applies writes.
- **Mitigation, not in the essay.** Setting a value instead of incrementing is repeat-safe, but it can still overwrite newer state if stale replays or stale writers are allowed. Guard writes with a monotonic version, such as the source offset or a version number, and apply only if it is newer than what the store holds; or keep durable deduplication keys. Saving the offset in the same atomic update as the effect also works, but only with ordered or fenced ownership of the partition (one live consumer at a time) or a guarded cursor update that succeeds only if the cursor still holds the expected value. An unconditional write of a stale offset by a delayed duplicate consumer would move the cursor backwards. For the consumer-side protocol, see [idempotent consumers](/system/learn/idempotent-consumers/) and [acknowledgments and redelivery](/system/learn/acknowledgments-and-redelivery/); this lesson does not expand it.

Across partitions, no order exists. If "user 7 follows user 9" must be applied after "user 9 created account," the log gives no such guarantee unless both records share a partition. The essay calls this a limitation it has not found to be a major one at LinkedIn, because the writers are many independent processes for which a total order is not meaningful.[^li-order]

## Tradeoffs and what the essay does not establish

- **Cost of the copy.** Keeping a complete copy of data in the log can look wasteful. The essay argues the log is an efficient store compared with serving systems that need memory or SSDs, and cites more than 75 TB per datacenter on production Kafka servers.[^li-cost] It does not give a comparison against the alternatives.
- **Infrastructure, not semantics.** The essay stresses that the log is only infrastructure. Schemas, formats and the meaning of events still need agreement, and it does not claim the log solves them.
- **No cross-sink guarantee.** Nothing in the essay promises that a record is applied exactly once across several independent consumers and stores. Each subscriber's own position and write semantics decide that. Read-your-writes, in Part Four, is achieved by having the reader wait until the serving system has reached a given log position, not by a global transaction.[^li-ryw]
- **One company in 2013.** LinkedIn's data volumes, hardware and organization shaped the argument. Later Kafka features such as transactions are outside this source and must not be back-projected onto it.

## Take it with you

- Start from the integration problem: how many systems need which data, and how many pairwise pipelines does that imply?
- A log gives replay and an order inside each partition. Choose the partition key so the order you need falls inside one partition.
- Every consumer needs an explicit story for redelivery: version-guarded or deduplicated writes, and a position that only one owner can advance. Ordered offsets do not order the effects of a replay.
- A read-up-to-position check needs a contiguous applied frontier, not the highest offset seen.
- Cite "log" claims with their scope and date: in the 2013 essay, ordered within a partition, durable and replayable while retained, not exactly-once everywhere.

<details class="knowledge-check">
<summary>A teammate says, "Because we publish to a log, every downstream system sees each event exactly once and in the same global order." Which parts of that does the essay support?</summary>

Neither part. The essay says each partition is a totally ordered log but there is no global ordering between partitions, though records from one sender to one partition arrive in order. It describes subscribers reading at their own pace and advancing their position, which gives replay (while history is retained) and a measurable point in time for each subscriber, not an exactly-once guarantee across independent systems. Even within one partition, ordered offsets do not order a consumer's effects after a crash and replay: a lagging saved position can re-apply older records after newer ones. Redelivery handling is the subscriber's job, as the essay's remarks on logs that redeliver old messages show. The sound claim is: the log is durable, replayable while retained and ordered within a partition, and each consumer must make its own effects safe to repeat and safe against stale replays.

</details>

## References

[^li-id]: Jay Kreps, "The Log: What every software engineer should know about real-time data's unifying abstraction" (LinkedIn Engineering blog, December 16, 2013; no section anchors), page header and Parts One to Four. Supports authorship, date and the essay's overall structure. Retrieved and read in full 2026-10-23. https://www.linkedin.com/blog/engineering/distributed-systems/log-what-every-software-engineer-should-know-about-real-time-datas-unifying

[^li-two]: Same essay, Part Two, "Data Integration: Two complications" and "At LinkedIn." Supports the event-data growth, the proliferation of specialized systems and the list of LinkedIn systems.

[^li-iso]: Same essay, Part Two, "At LinkedIn." Supports the custom pairwise pipelines, the O(N²) concern and the goal of isolating each consumer from the data source.

[^li-flow]: Same essay, Part Two, "Log-structured data flow." Supports per-source logs, subscribers advancing positions, the "point in time" per subscriber, the cache read-up-to-X example, and consumers catching up after downtime or consuming at different rates. The "contiguous applied frontier" reading and the retention caveat are this lesson's clarifications, not the essay's wording.

[^li-scale]: Same essay, Part Two, "Building a Scalable Log." Supports partitioning, batching, avoiding copies, "each partition is a totally ordered log" with no global ordering across partitions, writer-controlled partition assignment, in-order delivery from one sender to one partition, and the 60 billion unique writes per day figure.

[^li-etl]: Same essay, Part Two, "Relationship to ETL and the Data Warehouse." Supports cleanup by the producing team and the lossless, reversible constraint on pre-log processing.

[^li-compact]: Same essay, Part Three, "Log Compaction." Supports the statement that compaction preserves a full copy of the source's latest state but not all earlier states.

[^li-ap]: Same essay, Part Four, "The place of the log in system architecture." Supports the remark that Kafka and BookKeeper are consistent logs, that a Dynamo-like AP log would redeliver old messages and rely on the subscriber, and the wastefulness objection.

[^li-order]: Same essay, Part Two, "Building a Scalable Log," paragraph on the lack of a global order. Supports the "limitation, but not a major one" statement and the per-partition guarantees.

[^li-cost]: Same essay, Part Four, "The place of the log in system architecture." Supports the 75 TB per datacenter figure and the efficiency argument.

[^li-ryw]: Same essay, Part Four, "The place of the log in system architecture." Supports using log positions or timestamps to give a reader read-your-writes by waiting for the serving layer to catch up. This lesson reads that passage as relying on a log position (a contiguous applied position), not on a distributed transaction.
