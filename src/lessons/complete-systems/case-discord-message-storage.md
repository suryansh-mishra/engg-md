---
title: "Case study: Discord message storage"
subtitle: "Replacing a database engine fixed part of a hot-partition problem; request coalescing and a checkpointed migration did the rest."
description: "A dated reading of Discord's March 2023 report on moving trillions of messages from Cassandra to ScyllaDB: partition hot spots, data services that coalesce identical reads, a dual-write migration, and what the reported numbers can and cannot show."
readingTime: "9 min"
---

A busy chat channel concentrates reads on one partition, and a faster database does not change that. Discord's March 2023 report describes pairing a new storage engine with a service layer that limits concurrent identical reads, then moving the data with checkpointed dual writes.

## What was reported, and when

The article was published March 6, 2023 by Discord engineer Bo Ingram. It says messages ran on Cassandra: 12 nodes holding billions of messages in 2017, and 177 nodes holding trillions at the start of 2022. The team called that cluster high-toil: frequent pages, unpredictable latency, and maintenance operations that had become too expensive to run.[^context]

The primary switch to the new cluster is reported as May 2022, about ten months before the article. The "after" numbers therefore come from several months of operation, and everything here is one team's account, not a controlled comparison of databases.[^results]

## Why one channel could slow a cluster

Messages were partitioned by channel plus a *bucket*, a static time window, with time-sortable IDs. All messages for one channel and bucket live together and replicate to three nodes. A server with a few friends sends far fewer messages than one with hundreds of thousands of members, so partitions differ enormously in traffic.[^hot]

In Cassandra, the article says, a read is more expensive than a write: a write goes to a commit log and an in-memory table, while a read may check that table and several on-disk files. Many concurrent reads on one partition made a *hot partition*. Because reads and writes used quorum consistency, every query to the nodes serving it slowed down, and a node falling behind made things worse.[^hot] Compaction backlogs added cost, which led to taking nodes out of rotation to catch up, and garbage-collection pauses caused latency spikes.[^hot] For the underlying idea, see [Partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/) and [Range, hash, and consistent hashing](/system/learn/range-hash-and-consistent-hashing/).

## Three changes, not one

**A different engine.** The team moved to ScyllaDB, which is Cassandra-compatible and written in C++, so it has no garbage collector. The article says they tested it, observed improvements, and had the vendor improve reverse-order queries before migrating the last cluster. It also says the team expected that a new database alone would not fix hot partitions.[^engine]

**Data services between the API and the database.** These are intermediary services with roughly one gRPC endpoint per database query and no business logic. Their main feature is *request coalescing*: the first request for a row starts a worker task, and later identical requests that arrive while it runs subscribe to its result, so the database sees one query. Requests are routed by consistent hashing on a routing key, which for messages is the channel ID, so reads for the same channel reach the same instance and can meet.[^services]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/case-discord-coalescing-and-migration.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/case-discord-coalescing-and-migration.svg" width="960" height="540" loading="lazy" alt="Two panels. Panel A: an API monolith sends three reads of the same row to one data service instance chosen by channel ID; the first read starts a worker task, the others subscribe, and the message database receives one query. Panel B: writers send new data to an old and a new cluster, a range migrator copies token ranges from old to new with local checkpoints, a sample of reads is compared, and the new cluster becomes primary." />
  </a>
  <figcaption>Figure 1. Coalescing shares identical reads; the migration path copies history while new writes go to both clusters.</figcaption>
</figure>

**A restartable migration.** The team began dual-writing new data to both clusters. Their first plan used a Spark-based migrator estimated at three months. They instead extended their own data-service library into a migrator that reads token ranges, saves progress locally in SQLite, and writes to the new cluster, which gave an estimate of nine days. Because that was fast enough, they dropped the plan to cut over by time and flipped everything at once.[^migration]

Late in the copy, the migrator stalled at 99.9999% complete. The last token ranges held large amounts of tombstones that had never been compacted away in Cassandra, and reading them timed out. Compacting those ranges let the migration finish. Validation sent a small percentage of reads to both databases and compared the results, and then the team switched the primary.[^migration]

## What the numbers do and do not show

The article reports these values for its own deployment:[^results]

| Measure | Cassandra, as reported | ScyllaDB, as reported |
| --- | --- | --- |
| Nodes | 177 | 72 |
| Disk per node | about 4 TB on average | 9 TB |
| p99, fetch historical messages | 40–125 ms | 15 ms |
| p99, insert message | 5–70 ms | 5 ms |

These compare two production systems that also differed in the storage topology, the data-services layer, and cluster age and tombstone history. The article credits the combination. Do not read the table as "this engine is N times faster", and do not apply the figures to another workload.

## Our analysis: limits of coalescing

Coalescing is useful, and its boundaries matter. This analysis is ours, not the article's.

- **Only identical concurrent reads merge.** Different rows in the same hot partition still arrive. The article itself says hot partitions still appeared on Cassandra with this layer, just less often.[^services]
- **Writes are not coalesced.** A hot write path is untouched.
- **Routing concentrates load.** Sending a channel to one instance helps reads meet, but that instance becomes the place where a very busy channel concentrates. It also shares fate: if the instance stalls, every subscriber waits on the same task.
- **A late joiner can receive an older answer.** A reader that subscribes to a query already in flight gets a result that started before it arrived. Whether that matters depends on the read-after-write expectations of the feature, which the article does not discuss.

The same shape appears in cache fills; see [Stampedes and concurrent fills](/system/learn/stampedes-and-concurrent-fills/). The migration leaves its own open questions: what happens when a dual write succeeds on one side and fails on the other is not described, and a sampled read comparison finds only the differences it happens to sample.

A credible alternative would have been to change the partition design, such as the bucket size, or to cache hot reads. The article does not report evaluating either. A bucket choice trades partition size against the number of partitions a range read must visit, but that trade is our reasoning, not a reported result. For the general partition-key trade-off, see Xu.[^xu]

<details class="knowledge-check">
<summary>The data services route requests by channel ID. What does this routing improve, and what problem does it not remove?</summary>

It makes identical concurrent reads for one channel land on the same instance, so they can share one database query. It does not reduce writes, does not merge reads of different rows in the same hot partition, and concentrates a busy channel's traffic on one instance.

</details>

**Takeaway:** the report does not credit one engine for the improvement. It combines a different engine, a layer that limits concurrent identical reads, and a migration that could be resumed range by range. Copy the structure of that reasoning, not the numbers.

## References

[^context]: Bo Ingram, ["How Discord Stores Trillions of Messages,"](https://discord.com/blog/how-discord-stores-trillions-of-messages) Discord Engineering, March 6, 2023; read in full on retrieval, 2026-10-24. Section "Our Cassandra Troubles": 12 nodes with billions of messages in 2017, 177 nodes with trillions at the start of 2022, and the high-toil description.
[^hot]: Same article, "Our Cassandra Troubles": the channel-plus-bucket partitioning with time-sortable IDs, the read-versus-write cost description, hot partitions under quorum reads and writes, compaction backlog, the node-rotation procedure, and garbage-collection tuning and pauses.
[^engine]: Same article, "Changing Our Architecture": the ScyllaDB rationale and testing, the vendor's reverse-query improvement, and the team's suspicion that a new database alone would not remove hot partitions.
[^services]: Same article, "Data Services Serving Data": intermediary services with about one gRPC endpoint per query and no business logic, request coalescing by worker tasks and subscription, consistent-hash routing by channel ID, and the statement that hot partitions remained on Cassandra but less often.
[^migration]: Same article, "A Very Big Migration": dual writes of new data, the three-month Spark estimate, the Rust range migrator with SQLite checkpoints and a nine-day estimate, the decision to cut over everything at once, the stall at the last token ranges caused by uncompacted tombstones, and sampled read comparison before the switch.
[^results]: Same article, "Several Months Later…": the primary switch in May 2022, 177 Cassandra nodes versus 72 ScyllaDB nodes, 9 TB versus about 4 TB per node, and the p99 values for fetch and insert. These are the team's reported observations for its own production workload.
[^xu]: Alex Xu, *System Design Interview: An Insider's Guide*, second edition, ch. 1, sharding key, resharding, hotspot and join discussion, supplied PDF pp. 29–30 (no printed folio verified). Supports the general partition-key trade-off, not Discord's design.
