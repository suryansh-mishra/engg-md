---
title: "Distributed analytics and lakehouses"
subtitle: "PySpark is a Python interface to Spark's engine; its lazy plans, shuffles, and Parquet files are what you tune, and table formats add the commit protocol that bare files lack."
description: "Why Spark and columnar files exist, how lazy DataFrame plans become jobs, stages, and shuffles, what skew, spill, small files and pruning do, and how Iceberg and Hudi metadata give snapshot commits, concurrent writers, and deletes over object files, with an original PySpark example that was not executed."
readingTime: "13 min"
---

Analytics over terabytes does not fit one machine's memory or one machine's time. **Apache Spark** splits a job across a cluster; **Parquet** stores columns so a query reads only what it needs; and **table formats** such as **Apache Iceberg** and **Apache Hudi** put a transactional metadata layer over files in object storage, which has no transactions of its own. These three layers fail in different ways, and most tuning confusion comes from mixing them up.

Version note: Spark documentation is `latest` (4.2.0) and the Iceberg specification and documentation were retrieved on 2026-10-23, along with Hudi 1.2.1 documentation. The Parquet format details are from the `parquet-format` README on its default branch as retrieved the same day, because the project site pages read were partial. **No PySpark code was run for this study; PySpark was not installed and nothing was installed to run it.** Plan descriptions below come from the documentation, not from output.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/domain-spark-plan-and-table-commit.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/domain-spark-plan-and-table-commit.svg" width="960" height="540" loading="lazy" alt="Left: a lazy plan with a filter, a join through a shuffle exchange and an aggregate, split into two stages at the exchange when an action runs. Right: a table metadata pointer to snapshot 5, a writer building snapshot 6 and swapping the pointer with a check, and a second writer whose swap fails and retries against the new snapshot." />
  </a>
  <figcaption>Left: transformations build a plan, and an action runs it as stages split at shuffles. Right: a table commit is a checked swap of a metadata pointer, not a file rename.</figcaption>
</figure>

## PySpark is an interface, not another engine

The Spark documentation describes PySpark as the Python API for Spark, and says that whether you use Python or SQL the same underlying execution engine runs the work.[^sp-pyspark] A driver builds the plan and schedules **tasks** onto **executors**; an action spawns a **job**, which is divided into **stages**.[^sp-cluster] Two consequences follow. First, a DataFrame or SQL query that uses built-in expressions is optimized by the same planner as in any language. Second, Python-specific work, such as a Python UDF whose values are pickled by default, runs in Python worker processes and moves data between the engine and Python, though the Arrow-based path can reduce that cost.[^sp-arrow] Spark Connect changes where the client runs: it sends unresolved logical plans to a server over gRPC and returns results as Arrow batches, and the RDD API is not available through it.[^sp-connect]

## Lazy plans, actions, and stages

Transformations such as `filter`, `join`, and `groupBy` are lazy; they build a plan. An action such as `show`, `count`, or a write runs it, and the SQL tab's execution detail page lists the jobs and stages associated with each query, so count them there rather than assuming one action is one job.[^sp-rdd][^sp-ui] The author's example below, **not executed**, has one filter, one join, and one aggregate:

```python
revenue = (orders.filter(F.col("order_date") >= "2026-01-01")
    .join(customers, "customer_id")
    .groupBy("region")
    .agg(F.sum("amount").alias("revenue")))
revenue.explain("formatted")   # prints plans; no job yet
revenue.show()                 # action: now jobs run
```

The full file is [domain-spark-explain.py](/examples/engg-reading/domain-spark-explain.py). `EXPLAIN` has several modes, and a physical-plan `Exchange` with hash partitioning is a shuffle boundary.[^sp-explain] Not every exchange node is a shuffle of that kind: the web UI's SQL-metrics table lists `BroadcastExchange` (broadcast data size and time to collect) separately from `ShuffleExchange` (shuffle bytes and records written), and a broadcast ships a small side to executors without repartitioning the large side, which is this study's reading of those metrics.[^sp-ui] When you run it, read for three things: which join strategy was chosen, which exchanges are shuffles and which are broadcasts, and whether the filter was pushed to the scan. Which strategy appears depends on statistics, configuration, and version, so this study does not predict the output.

## Shuffles, joins, skew, and spill

A **shuffle** redistributes data by key across the cluster. The programming guide calls it costly because it involves disk I/O, data serialization, and network I/O, and lists `repartition`, `ByKey` operations, and joins among the operations that cause one.[^sp-rdd] Shuffle data that exceeds memory spills to disk.[^sp-rdd] The SQL tuning guide documents the main controls:[^sp-tune]

| Setting or feature | Documented default | What it does |
| --- | --- | --- |
| `spark.sql.shuffle.partitions` | 200 | Number of partitions after a shuffle |
| `spark.sql.autoBroadcastJoinThreshold` | 10 MB | Tables smaller than this can be broadcast, avoiding a shuffle of the big side |
| Adaptive query execution (AQE) | On since 3.2.0 | Coalesces shuffle partitions, switches join strategy at runtime, splits skewed partitions |
| `skewedPartitionFactor` | 5.0 | A partition this many times the median (and above a size threshold) is treated as skewed |
| `spark.sql.files.maxPartitionBytes` | 128 MB | Target bytes per partition when reading files |

A **broadcast join** sends the small side to every executor, so the large side is not shuffled; it fails to help when the small side is not actually small. **Skew** means one key has far more rows than others, so one task does most of the work; AQE can split such tasks in sort-merge joins, but a hot key is still a design problem you should look for before relying on it.[^sp-tune] The synthesis here: when a stage's slowest task is much slower than its median, suspect skew, spill, or a slow node, and distinguish them using the task metrics, which include spilled bytes, rather than guessing.[^sp-monitoring]

## Parquet: why columns and footers matter

A Parquet file holds **row groups**. Each has one **column chunk** per column, divided into **pages**, the unit of encoding and compression. The footer holds file metadata, so a reader finds it first from the end of the file, using a four-byte length and the `PAR1` magic number. Writers may record min and max statistics: per column chunk in the footer metadata and per page in page headers; and an optional page index (column and offset indexes) lets a reader skip pages. All of these are optional, so what is skippable depends on the writer.[^pq-readme][^pq-pageindex] Two kinds of pruning are easy to confuse:

- **Partition pruning** uses directory names such as `country=US`, which Spark discovers from the path, so whole directories are skipped.[^sp-parquet]
- **Row-group and page skipping** uses min/max statistics where the writer recorded them, so it works best when the data is clustered and ranges are narrow; randomly ordered data has overlapping ranges, which makes pruning less effective but not impossible.

The last clause is this study's inference from how min/max statistics work. **Small files** hurt because each file costs an open and a footer read; Spark packs several small files into one read partition, using an estimated per-file open cost in `spark.sql.files.openCostInBytes` when it does, so files do not map one-to-one to tasks, and Iceberg's maintenance guide says small data files cause unnecessary metadata and less efficient queries.[^sp-tune][^ice-maint]

## Table formats: from files to commits

Object stores typically offer atomic single-object writes and often conditional puts, but not a multi-file transaction, so a directory of Parquet files has no atomic "add these ten files and remove those two". The Iceberg documentation says its design came from correctness problems of Hive-style tables on S3, where state was split across a metastore and a file listing so atomic changes were impossible.[^ice-reliability] Iceberg's answer is metadata: a table metadata file points to snapshots, each snapshot to manifest lists and manifests, and manifests to data files, and manifests are reused across snapshots. Readers use one snapshot without locks.[^ice-spec]

**Commits are a checked swap.** A writer builds new metadata from the current version and then swaps the table's pointer with an atomic check-and-put in a catalog, which fails if another writer committed first. A failed writer rebuilds against the new state and validates its assumptions before retrying.[^ice-spec][^ice-reliability] The older filesystem-rename scheme is described as deprecated and unsafe on object stores.[^ice-spec] A trace from the documentation's compaction example, adapted:

| Step | Table state | Result |
| --- | --- | --- |
| Compaction plans to replace `file_a` and `file_b` with `merged` | Snapshot 5 | Reads snapshot 5 |
| Another writer commits a change that replaces or removes `file_a` | Snapshot 6 | Pointer moves |
| Compaction tries to commit on snapshot 5 | Check fails | Retry validation finds `file_a` gone |
| Retry validation | Assumption broken | The compaction must fail, not commit |

This example is a copy-on-write style change: the concurrent writer rewrites or removes the file the compaction is rewriting. A row-level delete in a merge-on-read style may instead add a delete file and leave `file_a` in place, so "is the file still there" is not enough; a real compaction must also validate that concurrent deletes are still applicable to what it rewrote, or carry them into `merged`. What each engine checks depends on its isolation level and configuration.

The same document says appends retry cheaply because a new manifest can be reused without rewriting.[^ice-reliability] Isolation is what the writer validates; the specification says a writer decides what it checks.[^ice-spec]

**Deletes are not file removals.** Iceberg tracks row-level deletes with delete files, position or equality deletes in format version 2, and deletion vectors in version 3, applied to older data files when scanned.[^ice-spec] Physically removing deleted rows is therefore more than one step: a rewrite that applies the deletes, then expiring the snapshots that still reference the old files, then removing unreferenced files. The maintenance guide says data files are kept until no snapshot that may be used for time travel or rollback references them; expiry alone does not purge a current file that still contains deleted rows, and it does not know which readers are still active, so retention must cover your longest-running readers and writers.[^ice-maint] Orphan files from failed jobs need their own cleanup, and the guide warns that a retention interval shorter than the time a write may take can delete in-progress files and corrupt the table; the default is three days. Treat that as a minimum to check against real writer and reader lifetimes, or coordinate maintenance with writers explicitly. Compaction, expiry, and orphan cleanup are part of operating a table, not extras.

**Hudi's shape differs.** Hudi records every change as an action on a **timeline** with requested, inflight, and completed states, and distinguishes commits, delta commits for merge-on-read, compaction, clustering, and cleaning.[^hudi-timeline] Its concurrency control documentation lists MVCC between writers and table services (and between table services), optimistic concurrency control between writers, and non-blocking concurrency control (NBCC) between writers, where conflicts in a file group are resolved by readers and the compactor. Whether you need a lock provider depends on the mode: a single process doing both writes and table services can use an in-process lock provider, and the multi-writer modes use a distributed lock provider for short critical sections such as just before commit or scheduling a table service.[^hudi-cc] Check the exact requirements for your writer, table type, index, and mode. Do not assume Iceberg's commit semantics hold for Hudi, or the reverse.

## Limits and tradeoffs

- Metadata is more work: every commit writes metadata, so very frequent tiny commits need compaction and expiry.
- Optimistic concurrency wastes work under heavy conflict; the loser redoes planning.
- A table format makes a lake transactional for files it manages, not for external writers that bypass it.
- Reading a snapshot gives a consistent view, but it may be stale relative to the latest commit.

## What to inspect

The `explain` output and Spark UI stage task times for skew and spill, the file size distribution (Iceberg exposes a `files` metadata table), the snapshot list and commit retries, and orphan file counts.

<details class="knowledge-check">
<summary>A nightly Spark job compacts a table while another job deletes some rows. Why can the compaction fail instead of silently losing the delete, and why is expiring snapshots a separate step?</summary>

The compaction commit is a checked swap of the table's metadata pointer against the snapshot it started from. If the delete commits first, the check fails and the retry must validate that the rewrite is still correct: if the delete removed or replaced a file being compacted, the compaction fails; if it only added a delete file, the compaction must account for it or fail rather than resurrect the deleted rows. Data files are removed only after no retained snapshot references them, so expiring snapshots is what frees storage (after a rewrite applied the deletes) and ends time travel to the old files.

</details>

## Reading sequence

1. Spark, [Cluster Mode Overview](https://spark.apache.org/docs/latest/cluster-overview.html), then the transformations and shuffle sections of the [RDD Programming Guide](https://spark.apache.org/docs/latest/rdd-programming-guide.html).
2. [PySpark overview](https://spark.apache.org/docs/latest/api/python/index.html) and [Spark Connect overview](https://spark.apache.org/docs/latest/spark-connect-overview.html).
3. [Performance Tuning](https://spark.apache.org/docs/latest/sql-performance-tuning.html): join strategies, hints, and adaptive query execution; then [EXPLAIN](https://spark.apache.org/docs/latest/sql-ref-syntax-qry-explain.html).
4. Parquet, the [format README](https://github.com/apache/parquet-format/blob/master/README.md) and [PageIndex.md](https://github.com/apache/parquet-format/blob/master/PageIndex.md).
5. Iceberg, [Reliability](https://iceberg.apache.org/docs/latest/reliability/), then the optimistic concurrency, metastore tables, and delete files parts of the [spec](https://iceberg.apache.org/spec/), then [Maintenance](https://iceberg.apache.org/docs/latest/maintenance/).
6. Hudi, [Timeline](https://hudi.apache.org/docs/timeline) and [Concurrency Control](https://hudi.apache.org/docs/concurrency_control).

For object storage as the substrate, see [object storage, data, and metadata](/system/learn/object-storage-data-and-metadata/) and [partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/).

## Take it with you

Spark runs a lazy plan as stages split at shuffle exchanges, and the costly parts are shuffle, skew, spill, and small files. A table format adds snapshots and a checked pointer swap, which makes concurrent writes and deletes safe for files it manages, and it needs ongoing compaction and expiry.

## References

[^sp-pyspark]: Apache Spark documentation (latest, 4.2.0, retrieved 2026-10-23), "PySpark Overview": PySpark as the Python API for Spark and the same underlying execution engine for Python or SQL. https://spark.apache.org/docs/latest/api/python/index.html
[^sp-cluster]: Apache Spark documentation, "Cluster Mode Overview": driver, executors, tasks, and jobs divided into stages. https://spark.apache.org/docs/latest/cluster-overview.html
[^sp-arrow]: Apache Spark documentation, "Apache Arrow in PySpark": Python UDFs and Arrow optimization. https://spark.apache.org/docs/latest/api/python/tutorial/sql/arrow_pandas.html
[^sp-connect]: Apache Spark documentation, "Spark Connect Overview": unresolved logical plans over gRPC, Arrow batches, and RDD API unsupported. https://spark.apache.org/docs/latest/spark-connect-overview.html
[^sp-rdd]: Apache Spark documentation, "RDD Programming Guide": lazy transformations, shuffle cost, operations that shuffle, and spilling. https://spark.apache.org/docs/latest/rdd-programming-guide.html
[^sp-ui]: Apache Spark documentation, "Web UI", SQL tab: the execution detail page header lists the jobs and stages associated with a query, and the SQL-metrics table lists `BroadcastExchange` and `ShuffleExchange` as separate operators with different metrics. https://spark.apache.org/docs/latest/web-ui.html#sql-tab
[^sp-explain]: Apache Spark documentation, "EXPLAIN": explain modes and physical plans, where hash-partitioning `Exchange` nodes appear. https://spark.apache.org/docs/latest/sql-ref-syntax-qry-explain.html The example file is this study's own, not executed: PySpark was not installed and nothing was installed for it.
[^sp-tune]: Apache Spark documentation, "Performance Tuning": shuffle partitions, broadcast threshold, AQE, skew join handling, file partition settings, and `openCostInBytes`. https://spark.apache.org/docs/latest/sql-performance-tuning.html
[^sp-monitoring]: Apache Spark documentation, "Monitoring and Instrumentation": per-task metrics including `memoryBytesSpilled` and `diskBytesSpilled`. https://spark.apache.org/docs/latest/monitoring.html Using those metrics and task durations to tell skew, spill, and a slow node apart is this study's inference.
[^sp-parquet]: Apache Spark documentation, "Parquet Files", Partition Discovery: partitioning columns encoded in directory paths and discovered automatically. https://spark.apache.org/docs/latest/sql-data-sources-parquet.html
[^pq-readme]: Apache Parquet, `parquet-format` README on the default branch (retrieved 2026-10-23): row groups, column chunks, pages, footer metadata with length and `PAR1` magic, and optional statistics in column-chunk metadata and page headers. https://github.com/apache/parquet-format/blob/master/README.md
[^pq-pageindex]: Apache Parquet, `parquet-format` PageIndex.md: optional column and offset indexes that let readers skip pages. https://github.com/apache/parquet-format/blob/master/PageIndex.md
[^ice-reliability]: Apache Iceberg documentation (latest, retrieved 2026-10-23), "Reliability": the Hive-on-S3 motivation, snapshot reads, atomic pointer replacement, optimistic concurrency, retry cost, retry validation, and the compaction example. https://iceberg.apache.org/docs/latest/reliability/ The commit table is this study's adaptation of that example.
[^ice-spec]: Apache Iceberg specification (retrieved 2026-10-23): table metadata, snapshots, manifests, optimistic concurrency, metastore tables with check-and-put, deprecated file system tables, and delete files and deletion vectors by format version. https://iceberg.apache.org/spec/
[^ice-maint]: Apache Iceberg documentation, "Maintenance": expire snapshots (data files kept while a snapshot used for time travel or rollback references them), metadata file cleanup, orphan file deletion and its retention warning (default 3 days), compaction, and manifest rewrites. Compaction-versus-delete validation beyond the Reliability example is this study's caution, not read from a specification section. https://iceberg.apache.org/docs/latest/maintenance/
[^hudi-timeline]: Apache Hudi documentation (1.2.1, retrieved 2026-10-23), "Timeline": actions with requested, inflight, and completed states and the action types. https://hudi.apache.org/docs/timeline
[^hudi-cc]: Apache Hudi documentation (1.2.1), "Concurrency Control": MVCC, OCC, NBCC, the in-process lock provider for a single writer-plus-services process, and distributed lock providers for short multi-writer critical phases. https://hudi.apache.org/docs/concurrency_control
