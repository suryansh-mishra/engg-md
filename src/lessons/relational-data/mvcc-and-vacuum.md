---
title: "MVCC and vacuum"
subtitle: "PostgreSQL keeps old row versions so readers need not block writers, and vacuum reclaims them later."
description: "How multiversion concurrency control works in PostgreSQL, why it is not lock-free, why long transactions hold back cleanup, and what vacuum does and does not return."
readingTime: "6 min"
---

Multiversion concurrency control, MVCC, lets a database serve a consistent view to readers while writers change data. It does this by keeping more than one version of a row. The versions that no one needs any longer must eventually be cleaned up, and in PostgreSQL that job belongs to vacuum.

MVCC is a technique, not an isolation level. It keeps versions and uses transaction identifiers or timestamps to decide which version a transaction sees, and it can be used to provide snapshot isolation.[^petrov-mvcc]

## Readers and writers

In PostgreSQL, each statement or transaction, depending on the isolation level, sees a snapshot of the data. A reader works from its snapshot, so reading does not block writing and writing does not block reading at the row level.[^pg-mvcc] A long report query therefore does not stall inserts into the tables it reads.

That does **not** make the system lock-free. Writers still conflict with other writers on the same row, as shown in the lesson on locks and deadlocks. Table-level locks exist and some commands take strong ones, and the database has plenty of internal coordination besides.[^pg-mvcc]

## An update makes a new version

An `UPDATE` creates a new version of the row and leaves the old version for transactions whose snapshots still need it. The old version is "dead" only once no transaction could still see it. Until then it stays.[^pg-routine]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/relational-data/row-versions-and-vacuum.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/relational-data/row-versions-and-vacuum.svg" width="960" height="540" loading="lazy" alt="A timeline for one row: an insert, an update that creates version 2 and leaves version 1, a long-running reader that still needs version 1, then vacuum. Below, a table file with free space left by version 1 marked reusable and the file size unchanged." />
  </a>
  <figcaption>A snapshot that predates the update keeps version 1 alive. After it ends, vacuum can reuse the space, but the file normally keeps its size.</figcaption>
</figure>

A single row updated many times therefore leaves many versions, and a table that is mostly updated carries dead versions until cleanup. How versions are laid out on pages belongs to the storage-engine lessons on files, pages, and record layouts.

## What vacuum does

Standard `VACUUM` removes dead row versions from the table and its indexes and marks the space reusable. It also updates the visibility map, which lets index-only scans skip visiting table rows, and it guards against transaction-ID wraparound.[^pg-routine] It runs alongside ordinary reads and writes, though it cannot run inside a transaction block.[^pg-routine]

Autovacuum starts vacuum, and also `ANALYZE`, in the background. `ANALYZE` refreshes the statistics the planner uses, which ties back to [reading a query plan](/system/learn/read-a-query-plan/). It is a separate step that `VACUUM (ANALYZE)` can also perform.[^pg-routine]

**Reuse is not shrinkage.** Ordinary `VACUUM` does not return space to the operating system, except that it can truncate entirely free pages at the end of a table when it can easily take the needed exclusive lock. Freed space is used by later inserts and updates. `VACUUM FULL` and `CLUSTER` rewrite the table to compact it, but they take `ACCESS EXCLUSIVE` locks and need roughly the table's size in extra disk, and autovacuum never runs `VACUUM FULL`. Treat it as exceptional maintenance rather than routine.[^pg-routine]

## Long transactions hold cleanup back

Vacuum cannot remove a version that any open transaction's snapshot might still see. So one long-running transaction, or one session left idle inside a transaction, can make dead versions pile up behind it across many tables. The documentation's advice for wraparound risks includes ending long-running transactions, and checking old prepared transactions and replication slots too.[^pg-routine][^pg-client] To find the oldest snapshots:

```sql
SELECT pid, state, xact_start, backend_xmin
FROM pg_stat_activity
WHERE backend_xmin IS NOT NULL
ORDER BY age(backend_xmin) DESC;
```

The `idle_in_transaction_session_timeout` setting can end sessions that sit idle in a transaction, because they hold locks and also keep recently dead versions from being removed.[^pg-client] That is another reason to keep [transaction boundaries](/system/learn/transaction-boundaries/) tight.

## MVCC has exceptions

The documentation notes that `TRUNCATE` violates strict MVCC semantics.[^pg-routine] Do not assume every operation follows snapshot rules.

## Reading the symptoms

Table growth, slow scans, or index-only scans that still visit table rows can point to cleanup falling behind. Confirm with the system's statistics and look for old snapshots before changing settings. The right thresholds depend on workload, so this course gives none.

<details class="knowledge-check">
<summary>After a large batch of deletes and a vacuum, the table file is the same size on disk. Did vacuum fail?</summary>

Not necessarily. Ordinary vacuum marks the freed space reusable inside the file, and it only shortens the file when whole pages at the end are empty and easy to lock. The reuse still benefits later writes. Shrinking the file means a heavier rewrite such as `VACUUM FULL`, which takes a strong lock.

</details>

## Take it with you

MVCC lets readers and writers avoid blocking each other, but it keeps old versions. Vacuum reclaims them for reuse once no snapshot needs them, so long-open transactions are the main thing to avoid.

## References

[^petrov-mvcc]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, printed p. 99 (PDF p. 119). Supports MVCC as keeping multiple versions with transaction identifiers or timestamps, able to provide snapshot isolation, and not itself an isolation level.
[^pg-mvcc]: PostgreSQL documentation (current docs, version 18), "13.1. Introduction" to concurrency control: snapshots, reading and writing not blocking each other at row level, and writer conflicts and table-level locks remaining. https://www.postgresql.org/docs/current/mvcc-intro.html
[^pg-routine]: PostgreSQL documentation (current docs, version 18), "24.1. Routine Vacuuming": dead versions kept while visible, what `VACUUM` removes and marks reusable, no return of space to the operating system except trailing free pages, visibility map, wraparound, `ANALYZE`, `VACUUM FULL` and `CLUSTER` costs, autovacuum never issuing `VACUUM FULL`, `TRUNCATE`, and ending long-running transactions, https://www.postgresql.org/docs/current/routine-vacuuming.html; and the `VACUUM` reference (cannot run inside a transaction block), https://www.postgresql.org/docs/current/sql-vacuum.html
[^pg-client]: PostgreSQL documentation (current docs, version 18), "19.11. Client Connection Defaults": `idle_in_transaction_session_timeout`, and the doc's note that idle sessions hold locks and prevent vacuuming of recently dead tuples. https://www.postgresql.org/docs/current/runtime-config-client.html
