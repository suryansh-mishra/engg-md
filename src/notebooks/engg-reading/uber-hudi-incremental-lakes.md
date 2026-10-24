---
title: "Uber Hudi: mutable, incremental data lakes"
subtitle: "Uber's 2017 article makes a data lake accept updates and deletes by logging changes, compacting later and committing atomically, and explains why it wanted to do this instead of running a second serving system."
description: "A guided reading of Uber's March 2017 Hudi (Hoodie) article: the Lambda and Kappa serving problem, file groups and the commit timeline, indexing, compaction, failure recovery, incremental pulls, and the difference between the 2017 design and later Hudi releases."
readingTime: "11 min"
---

Columnar files on a distributed file system are good at scans and bad at changing one row. Business data changes constantly: orders are amended, events arrive late, and compliance demands deletes. Uber's engineering post introducing Hudi describes how it made an HDFS dataset accept mutations within minutes while staying scan-friendly. Read it as a snapshot of the 2017 design, not as a description of Apache Hudi today.

## What was published

The article is "Hudi: Uber Engineering's Incremental Processing Framework on Apache Hadoop," by Prasanna Rajaperumal and Vinoth Chandar, dated March 11, 2017 on Uber's engineering blog; the authors mention a talk at Strata+Hadoop World on March 16, 2017. The page I retrieved carries an editor's note saying the original version called the project by its nickname, "Hoodie," and was updated to say "Hudi." The note says only that the name was updated, and I cannot diff the earlier text, so I treat the retrieved page as the source and say so. The URL in the course manifest is `uber.com/blog/hoodie/`.[^hu-id]

## The hardship: two serving systems for one dataset

The article's motivation section describes two architectures as the authors present them for their workload; these are not universal definitions. In its account of a *Lambda* architecture, a batch layer periodically computes accurate state while a streaming layer computes and serves a state that is approximate until the batch result overrides it; the same state is computed twice, so there is double compute and either two serving layers or a complex system that handles both record updates and bulk loads. (A speed layer is not inherently approximate; the article describes the setup it had in mind.) Its account of a *Kappa* architecture removes the batch layer by replaying the stream, and the article says that with good checkpointing the streaming state is no longer an approximation. It argues two different serving layers still remain in the setups it considers, because speed-serving systems are optimized for record-level updates and have trouble with analytical scans unless they hold data in memory or use aggressive indexes. Kappa itself does not require two serving layers. The authors add that such systems often retain only 30 to 90 days, or a few terabytes, with older analytics redirected to HDFS.[^hu-motive]

The article's position is that for workloads that can tolerate latencies of roughly 10 minutes, a separate speed-serving layer is unnecessary if HDFS ingestion can be made fast enough. For HDFS to be the unified layer it must support fast mutations on large datasets, columnar formats for scans, and efficient chained updates to derived tables. Mutations cannot be avoided even if you partition by event time: late-arriving data and the gap between event and processing time update old partitions, and audit or security requirements demand deletion.[^hu-motive] This is the data-lake problem that [batch and stream processing](/system/learn/batch-and-stream-processing/) and [raw events and derived views](/system/learn/raw-events-and-derived-views/) treat from the pipeline side.

## The mechanism, piece by piece

**Storage layout.** A dataset sits in a partitioned directory structure under a base path. Within a partition, each record is identified by a record key mapped to a *fileId*, and that mapping is permanent after the record's first write. Files in the same fileId group hold successive versions of the same group of records, each tagged with the commit that produced it.[^hu-storage]

**A timeline of commits.** Metadata is kept as a timeline of actions: *commits* (an atomic write of a batch, identified by a monotonically increasing timestamp marking the start of the write), *cleans* (background removal of older file versions "that will no longer be used in a running query") and *compactions* (reconciling write-optimized and scan-optimized structures).[^hu-storage] The article does not say how a clean decides a version is unused. It does not describe tracking or pinning of active queries, so read the cleaner's safety as depending on a retention rule it leaves unspecified, and the incremental-pull window as bounded by how many versions are left uncleaned. The timestamps are commit identifiers on this timeline; the article does not present them as a cursor for coordinating many concurrent writers, and nothing here should be read as a modern concurrency guarantee.

**An index.** To tell whether an incoming key is an update or an insert, Hudi consults a pluggable index. The preferred default was a Bloom filter stored in each data file's footer, which has no external dependency, and the article says data and index stay consistent with one another; HBase was the alternative for small key batches.[^hu-storage] A Bloom filter only yields candidates: a positive means "this file may hold the key." The tagging step in the ingest path maps incoming keys to existing files, which requires confirming the key in a candidate file, and the article's description does not spell that check out. See [Bloom filters and false positives](/system/learn/bloom-filters-and-false-positives/) for why a probabilistic filter is safe for this use: a false positive costs an extra file check, not a wrong answer.

**Two data formats.** Scan-optimized Parquet and write-optimized Avro log files, both pluggable defaults. Updates for a fileId are appended to its Avro log; compaction merges the log into the next Parquet version.[^hu-storage][^hu-ingest]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-hudi-timeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-hudi-timeline.svg" width="960" height="540" loading="lazy" alt="A lane diagram of one file group across five commit times: a base Parquet file, updates appended to an Avro log, a compaction that fails and leaves a partial Parquet file with no commit, and a later compaction that rolls back and commits a new base file. Panels explain the trace and the query views." />
  </a>
  <figcaption>An original diagram of one file group, with invented keys and times. The article's Figure 5 shows its own storage layout; use it alongside this one.</figcaption>
</figure>

**Ingest and commit.** Hudi runs as a Spark library, ingesting mini-batches of typically one to two minutes. It tags records as updates or inserts using the index, writes them, and records a commit by atomically renaming an inflight file to a commit file. That atomic rename is the article's HDFS context; the article does not claim other storage systems offer rename with the same atomicity, and object stores in particular may not. Compaction runs asynchronously: a scheduler produces a prioritized list, locks the log versions being compacted using ZooKeeper, and writes new updates to a new log version. Files with the most log data are compacted first because rewriting a Parquet file is only worth it when many updates amortize the cost.[^hu-ingest] The same trade appears in [compaction and amplification](/system/learn/compaction-and-amplification/): append cheaply now, pay a rewrite later.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-hudi-commit-visibility-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-hudi-commit-visibility-trace.svg" width="960" height="540" loading="lazy" alt="A four-step flow for one mini-batch, then two timelines with invented commit times: after a crash before the rename the latest commit is t2 and t3 is only inflight, and after the rename t3 is committed and visible." />
  </a>
  <figcaption>Why a crash before the rename leaves readers on the last commit. The commit times are invented, and the atomic rename is the article's HDFS context.</figcaption>
</figure>

**Two query views, and incremental pulls.** The read-optimized view picks only the latest compacted Parquet files. The real-time view also merges the log files during the scan, trading query time for freshness. Both use a custom input format so Hive, Presto and Spark SQL can read the tables.[^hu-query] Because every commit records which file versions it created, a reader can also ask for the changes between two commit times. The article says the span of time you can pull is limited by how many versions are left uncleaned, and that this lets pipelines chain: a downstream table can consume only the delta from upstream.[^hu-incr] That is the "incremental processing" in the title, and the same idea underlies [replay and rebuild](/system/learn/replay-and-rebuild/) and [change events and event schemas](/system/learn/change-events-and-event-schemas/).

## Worked failure and decision trace

Follow the diagram. Record k7 arrives late for an old partition.

1. **Tag.** Bloom filters in the Parquet footers of the involved partitions nominate candidate files for k7; the lesson assumes the key is then confirmed in the candidate file (a Bloom positive alone does not prove presence), which maps it to file group F1 and marks it as an update.
2. **Log.** The update is appended to that group's Avro log, and the batch's commit appears on the timeline when the inflight file is renamed (an atomic operation on HDFS). Until the rename, readers do not see the batch.
3. **Query.** A read-optimized query still returns the old k7 from the base file; a real-time query merges the log and returns the new one. This is the freshness-versus-scan-cost choice made explicit.
4. **Compaction fails.** The article says a failed compaction can leave partial Parquet files, which the query layer handles by filtering file versions against commit metadata so only the last completed compaction is used. The next compaction iteration rolls the failed one back and retries.[^hu-fail] A failed ingestion can likewise leave partial Avro blocks; the commit metadata stores block start offsets so readers skip them.

Neither failure exposes partial data to queries, because visibility is decided by commit metadata, not by which files happen to exist. That commit-last discipline is the essential idea, and it is also why [write-ahead logging and crash recovery](/system/learn/wal-and-crash-recovery/) is a good companion read.

## What changed later, and what the article does not establish

The article itself says most of what it describes is the *current generation*, called Merge-on-Read and still under active development, which was scheduled to replace the earlier Copy-on-Write storage generation that had run at Uber for several months. Copy-on-Write eliminated the log files and accepted worse latency.[^hu-next] It lists planned work, including an embedded global immutable index and a custom indexable log format.

Do not back-project later features onto this source. For comparison only, Apache Hudi's current documentation (retrieved 2026-10-23) presents Copy-on-Write and Merge-on-Read as its two table types and describes features such as incremental queries, automatic file sizing and table metadata tracking.[^hu-now] The 2017 article does not describe those later implementations, and what the open-source project does today may differ in many details from what Uber described then. For where this course will treat table formats and lakehouse designs more broadly, see the [technical domains](/system/reading/#technical-domains) section.

Also missing from the source:

- **Quantified results.** The article gives targets and design reasoning, such as ten-minute latencies and one-to-two-minute mini-batches, but no benchmark or capacity numbers.
- **Failure rates and operations.** It does not say how often compactions failed or how ZooKeeper locking behaved under load.
- **Alternatives.** It does not compare against other approaches such as updating records in a database and exporting, and it describes a system its authors built.

## Take it with you

- To make an immutable-file store mutable, separate *recording a change* (cheap, append) from *rewriting the optimized form* (later, batched).
- Make visibility depend on one atomic commit, so partial files from failures never appear to readers.
- Index the key-to-file mapping so an update can find its home without scanning; a Bloom filter narrows candidates, and the key still has to be confirmed.
- Cleaning bounds the history you can pull or query: the article ties the incremental window to how many versions are left uncleaned, and does not say how cleaning decides a version is unused.
- Cite versions: "Hudi" in 2017 and Apache Hudi now are the same project at very different points in its life.

<details class="knowledge-check">
<summary>A query against a Merge-on-Read dataset must be both fast to scan and fresh. In the 2017 design, how does a reader choose, and what keeps a failed compaction from corrupting results?</summary>

The reader chooses a view. The read-optimized view reads only the latest compacted Parquet files, so scans are fast but may miss the most recent updates still in the Avro log. The real-time view also merges the log files while scanning, so it is fresher but costs more at query time. A failed compaction can leave a partial Parquet file, but visibility is controlled by commit metadata: the query layer only picks file versions from the last completed compaction, and the next compaction iteration rolls the failed one back and tries again. So correctness comes from committing last, not from the absence of partial files. (The atomic commit relies on the HDFS rename the article describes, not on a guarantee every storage system provides.)

</details>

## References

[^hu-id]: Prasanna Rajaperumal and Vinoth Chandar, "Hudi: Uber Engineering's Incremental Processing Framework on Apache Hadoop" (Uber Engineering blog, March 11, 2017 per page metadata; the page carries an editor's note that the original used the name "Hoodie"), byline, editor's note and closing paragraph. The page returned HTTP 406 to a plain request and was retrieved with a browser user agent; the original unedited text could not be compared. Retrieved and read in full 2026-10-23. https://www.uber.com/blog/hoodie/

[^hu-motive]: Same article, "Motivation" (Figures 1 and 2). Supports the article's own Lambda and Kappa descriptions (approximate speed state until overridden; Kappa streaming state no longer approximate; serving-layer duplication remaining), the retention limits of speed-serving systems, the roughly 10-minute latency threshold, the three required features and the reasons mutations are unavoidable.

[^hu-storage]: Same article, "Storage" (Figure 5). Supports the partition, fileId and record-key layout, the permanent key-to-fileId mapping, the commit, clean and compaction timeline (commit timestamps denote the start of the write; the clean definition says versions "no longer be used in a running query" without describing how that is determined), the pluggable index with a Bloom filter default and an HBase option, and the Parquet and Avro defaults.

[^hu-ingest]: Same article, "Optimization" and "Ingest Path." Supports Spark mini-batches of one to two minutes, index tagging, appends to log files, asynchronous prioritized compaction with ZooKeeper locks, and the atomic rename of an inflight file to commit.

[^hu-query]: Same article, "Query Path" (Figure 6). Supports the read-optimized and real-time views and the custom input formats for Hive, Presto and Spark SQL.

[^hu-incr]: Same article, "Incremental Processing" (Figure 7). Supports pulling changesets between a start and an end commit time, the limit set by uncleaned file versions, and chained computation of modeled tables.

[^hu-fail]: Same article, "Failure Recovery." Supports retry behavior, partial Avro blocks skipped via commit-metadata offsets, partial Parquet files from failed compactions filtered by the query layer, and rollback by the next compaction.

[^hu-next]: Same article, "What's in Store Next?" Supports Merge-on-Read as the current generation under active development, the Copy-on-Write predecessor in use for several months, and the planned global index and log format.

[^hu-now]: Apache Hudi documentation, "Table & Query Types" (Apache Software Foundation; current version retrieved 2026-10-23; later than the 2017 article and used only to mark a distinction). Supports the statement that the current documentation presents Copy-on-Write and Merge-on-Read as table types and lists incremental queries, file sizing and metadata tracking as features. It is not evidence for the 2017 design. https://hudi.apache.org/docs/table_types
