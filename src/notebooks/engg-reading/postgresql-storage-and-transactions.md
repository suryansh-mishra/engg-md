---
title: "Transactional databases and storage engines"
subtitle: "PostgreSQL shows how pages, row versions, locks, and a write-ahead log combine so that many sessions can read and write one database and still commit durably."
description: "Why a transactional database exists, how PostgreSQL stores row versions in pages, how MVCC snapshots, isolation levels and locks interact, what WAL and replication promise, how to read a plan, and which migrations take heavy locks, with traces run on a local PostgreSQL 16 server."
readingTime: "12 min"
---

A transactional database exists so that many programs can change shared data at once and still get four things: changes that become visible together, constraints that hold, durability after a reported commit, and declarative queries over the result. **PostgreSQL** is a good engine to study because its documentation is specific about each mechanism. This study does not repeat the core primers. It ties them together on one engine and marks what comes from the documentation and what is this study's own reading.

Version note: the documentation cited is the PostgreSQL 18 manual as retrieved on 2026-10-23. The traces were run by the author on a local PostgreSQL 16.14 instance on loopback, which behaves the same for these cases but is not the documented version.

## The pieces in one picture

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/domain-postgresql-pages-wal.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/domain-postgresql-pages-wal.svg" width="960" height="540" loading="lazy" alt="A heap page with a header, line pointers and two versions of one row, a B-tree index entry pointing at the old version's page and slot, a snapshot choosing which version is visible, and a write-ahead log flushed before the data page is written." />
  </a>
  <figcaption>A row update adds a version to a page and a record to the log; with default settings the commit waits for the log, not the page, and a snapshot decides which version a reader sees.</figcaption>
</figure>

| Term | Meaning in PostgreSQL |
| --- | --- |
| Page | A fixed-size unit of table or index storage, usually 8 kB (a compile-time choice). The header carries the LSN of the last change.[^pg-page] |
| Tuple version | One stored version of a row. Its header holds `t_xmin` (creating transaction), `t_xmax` (deleting or locking transaction) and `t_ctid`, which is the version's own location while it is the latest and the link to the next version after an update.[^pg-page] |
| TID and `ctid` | A tuple identifier is page number plus item index. Index entries store one. The SQL system column `ctid` shows a row version's current physical location, which is not the same field as the header's `t_ctid` link.[^pg-page] |
| Snapshot | The set of transactions whose effects a statement or transaction may see. |
| WAL | A log of changes, flushed before the changed data pages are written.[^pg-wal] |
| Checkpoint | A point where all earlier changes are on disk; recovery restarts from the redo location the latest checkpoint record names.[^pg-walcfg] |

## Pages, versions, and where B-trees fit

Table rows live in heap pages, usually 8 kB. Each page has a header, an array of 4-byte item pointers, and tuples packed from the other end. An index entry points at a row version by TID, the page number plus item index.[^pg-page] The standard index is a B-tree.[^pg-btree] For how B-tree pages split and how that contrasts with LSM trees, which buffer writes in memory and merge sorted runs, read [B-tree pages and splits](/system/learn/b-tree-pages-and-splits/), [LSM writes, memtables, and SSTables](/system/learn/lsm-writes-memtables-and-sstables/) and [compaction and amplification](/system/learn/compaction-and-amplification/). The short comparison, which is this study's synthesis, is that a B-tree dirties existing pages in place and pays random page writes plus log volume, while an LSM defers and batches that cost into background merges and pays read and space amplification. PostgreSQL's heap is neither: an update does not overwrite the row.

## MVCC: updates create versions

Multiversion concurrency control keeps old versions so that a reader's snapshot does not block, and is not blocked by, writers.[^pg-mvcc] Here is a trace run on PostgreSQL 16.14 in a disposable database, using `pageinspect` to read the raw page after three statements. `pageinspect` is a contrib extension that only superusers may use, so run `create extension pageinspect;` first, and not on a production database:[^pg-pageinspect]

```sql
create extension pageinspect;
create table acct(id int primary key, bal int not null, note text);
insert into acct select g, 100, 'x' from generate_series(1,3) g;
update acct set bal = bal - 10 where id = 1;
begin; update acct set bal = bal + 1 where id = 2; rollback;
select lp, t_xmin, t_xmax, t_ctid from heap_page_items(get_raw_page('acct',0));
```

| Slot | t_xmin | t_xmax | t_ctid | What happened |
| --- | --- | --- | --- | --- |
| 1 | 744 | 745 | (0,4) | Row 1 original, deleted by the update; `t_ctid` links to its new version |
| 2 | 744 | 746 | (0,5) | Row 2 original, "deleted" by a transaction that rolled back |
| 3 | 744 | 0 | (0,3) | Row 3, untouched; `t_ctid` is its own location |
| 4 | 745 | 0 | (0,4) | Row 1 after the update, `bal = 90` |
| 5 | 746 | 0 | (0,5) | The rolled-back new version of row 2, still on the page and invisible |

Two lessons follow, and the second is this study's inference from the trace. An update writes a new version, so the old one must be cleaned up later. A rolled-back update still consumed page space, which is why write-heavy workloads depend on cleanup.[^pg-vacuum] Plain `VACUUM` marks dead versions reusable and rarely returns space to the operating system except at the end of a file, while `VACUUM FULL` rewrites the table under a heavy lock.[^pg-vacuum] What blocks cleanup is an old **xmin horizon**: a transaction that holds a snapshot or an xid for a long time (not every `BEGIN` does), or a replication slot whose recorded `xmin` or `catalog_xmin` is old, such as a logical slot or a standby using feedback through a slot. A physical slot mainly makes the primary keep WAL.[^pg-vacuum][^pg-standby] A **heap-only tuple** (HOT) update can avoid new index entries when no indexed column changes and the page has room, which is why `fillfactor` matters.[^pg-hot] Read [MVCC and vacuum](/system/learn/mvcc-and-vacuum/) for the core model.

## Isolation: what a snapshot does and does not prevent

In **Read Committed**, each statement sees a fresh snapshot. In **Repeatable Read**, the whole transaction sees one snapshot, and an update that collides with a concurrent committed update fails with a serialization error. **Serializable** adds predicate tracking that can abort a transaction when reads and writes form a dangerous pattern. In both cases the application must retry the **whole transaction**, and the error can arrive on any statement as well as at `COMMIT`.[^pg-iso] Here is a **write skew** trace, run twice, once at each level. Two on-call doctors each check that at least two are on call, then each takes themselves off:

| Step | Repeatable Read | Serializable |
| --- | --- | --- |
| A and B each `select count(*) ... where on_call` | both see 2 | both see 2 |
| A and B each update a different row, then A commits | commits | commits |
| B commits | commits, final state `ana=false, ben=false` | `ERROR: could not serialize access due to read/write dependencies among transactions` (surfaced at B's commit in this run), final `ana=false, ben=true` |

The first outcome violates the intended rule "at least one on call" even though each transaction ran correctly against its own snapshot. The documentation shows the same pattern in its Serializable section, with the same SQLSTATE `40001` and the same instruction to retry.[^pg-iso] See [isolation and anomalies](/system/learn/isolation-and-anomalies/) for the full anomaly list.

**Row locks are narrower than people expect.** A row-level lock blocks other writers and lockers of that row, not plain reads.[^pg-locks] In a second trace, session A ran `select ... where doctor='ana' for update` inside an open transaction and session B's plain `select` of that row returned immediately with the old value. Table-level lock mode names such as `ROW EXCLUSIVE` are historical and do not mean row locks.[^pg-locks] Read [locks and deadlocks](/system/learn/locks-and-deadlocks/) before assuming a "locked row" is unreadable.

## WAL, checkpoints, and what commit promises

With the default settings (`fsync` on and `synchronous_commit = on`), a change is logged first, the log is flushed to local disk before commit returns, and data pages are written later. After a crash, recovery replays the log starting at the redo location named by the latest checkpoint record, which can precede that record itself.[^pg-wal][^pg-walcfg] The promise changes with the settings: with `synchronous_commit = off` the server reports success before the flush, so a crash can lose the most recent commits (the documentation says this does not risk corruption), and `fsync = off` removes the crash-safety guarantee altogether.[^pg-synccommit] One flush can cover many concurrent commits. A checkpoint writes the dirty pages so WAL older than the redo location can be recycled, but WAL archiving, backups, and replicas that have not yet received it can still require older segments; `checkpoint_timeout` defaults to 5 minutes and `max_wal_size` to 1 GB.[^pg-walcfg] See [WAL and crash recovery](/system/learn/wal-and-crash-recovery/).

Replication ships that log. A standby applies it, and the documentation says log shipping is asynchronous, so a primary failure can lose the most recent commits. **Synchronous** replication needs both a configured list of synchronous standbys (`synchronous_standby_names`) and a `synchronous_commit` level that waits for them (`remote_write`, `on`, or `remote_apply`); `synchronous_commit` alone does nothing remote, and with an empty list those levels behave like local `on`.[^pg-synccommit] Hot-standby reads can conflict with cleanup on the primary. `hot_standby_feedback` can eliminate query cancels caused by cleanup records, but not every kind of standby cancellation, and it can cause bloat on the primary, which is a trade between read stability on the replica and space on the writer.[^pg-repl] Read [replication and the log](/system/learn/replication-and-the-log/) and [replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/).

## Reading a plan, and when not to run it

`EXPLAIN` shows the plan and estimates. `EXPLAIN ANALYZE` actually **executes** the statement, so for `INSERT`, `UPDATE`, `DELETE` or `MERGE` the documentation suggests wrapping it in `BEGIN ... ROLLBACK`.[^pg-explain] That undoes the row changes but not everything: this study's reading is that sequence advances, side effects of triggers or functions that reach outside the database, and the load and locks taken while it ran are not undone. Run it on a disposable copy or a safe statement, not as arbitrary production-safe inspection. The trace above did that, and the plan was an index scan on the primary key with the update on top.

Compare estimated rows to actual rows first. A large gap is a lead, not a verdict: stale or missing statistics can be the cause, but so can correlated columns, parameter values, functions the planner cannot estimate, the query's shape, available indexes, and cost settings, and the access path can matter even when estimates are accurate. See [read a query plan](/system/learn/read-a-query-plan/) and [indexes and write cost](/system/learn/indexes-and-write-cost/).

## Migrations and locks

`ALTER TABLE` takes `ACCESS EXCLUSIVE` by default, which blocks reads and writes. Adding a column with a non-volatile default is a metadata change, while a volatile default or many type changes rewrite the table. `ADD CONSTRAINT ... NOT VALID` for the eligible constraint types (principally `CHECK` and foreign keys, not arbitrary constraints) followed by `VALIDATE CONSTRAINT` splits a heavy check, and `SET NOT NULL` scans unless a valid check constraint proves it.[^pg-alter] `CREATE INDEX CONCURRENTLY` avoids blocking writes by scanning the table twice and waiting for older snapshots, and a failure leaves an invalid index to drop.[^pg-index] The operational recipes are in [safe schema migrations and backfills](/system/learn/safe-schema-migrations-and-backfills/) and [online indexing and read drains](/system/learn/online-indexing-and-read-drains/).

## Limits and tradeoffs

- Snapshot isolation is not serializability. Choose Serializable and write retry loops, or encode invariants as constraints or explicit locks.
- Versioning trades write space and cleanup work for non-blocking reads.
- Async replicas give read scale and cheap commits at the cost of a lag and data-loss window; sync waits move that cost to commit latency.
- Plans depend on statistics, cost settings, available indexes, parameter values and query shape, so a plan can regress when any of them changes.

## What to inspect

Use `pg_stat_activity` and `pg_locks` for waits, `pg_stat_all_tables` for dead tuples and HOT updates, `EXPLAIN (ANALYZE, BUFFERS)` in a rolled-back transaction on a disposable copy for plans, and `pageinspect` (superuser, extension) in a test database to see versions. These view names are standard catalog and statistics views; check their columns in your version.

<details class="knowledge-check">
<summary>Two Repeatable Read transactions each read "two doctors on call", then each updates a different doctor's row. Both commit. Why is that allowed, and what changes at Serializable?</summary>

Repeatable Read gives each transaction a stable snapshot and only checks write-write conflicts on the same row, and these two wrote different rows. The invariant spans rows both read, so neither writer conflicted. At Serializable, PostgreSQL tracks the read-write dependencies and aborts one transaction with SQLSTATE 40001 (at commit in the trace above, but possibly earlier), so the application must retry the whole transaction.

</details>

## Reading sequence

1. PostgreSQL manual, [13.1 Introduction](https://www.postgresql.org/docs/current/mvcc-intro.html) and [13.2 Transaction Isolation](https://www.postgresql.org/docs/current/transaction-iso.html). Read the Repeatable Read and Serializable subsections and the write-skew example.
2. [13.3 Explicit Locking](https://www.postgresql.org/docs/current/explicit-locking.html), the row-level locks subsection.
3. [66.6 Database Page Layout](https://www.postgresql.org/docs/current/storage-page-layout.html) and [66.7 Heap-Only Tuples](https://www.postgresql.org/docs/current/storage-hot.html).
4. [24.1 Routine Vacuuming](https://www.postgresql.org/docs/current/routine-vacuuming.html).
5. [28.3 Write-Ahead Logging](https://www.postgresql.org/docs/current/wal-intro.html) and [28.5 WAL Configuration](https://www.postgresql.org/docs/current/wal-configuration.html).
6. [26.2 Log-Shipping Standby Servers](https://www.postgresql.org/docs/current/warm-standby.html).
7. [14.1 Using EXPLAIN](https://www.postgresql.org/docs/current/using-explain.html), then the `ALTER TABLE` and `CREATE INDEX` reference pages.

Case studies and papers that apply these ideas live in the [reading notebook](/system/reading/#engineering-cases).

## Take it with you

With default settings a PostgreSQL commit waits for the log, a reader sees a snapshot of row versions, and an update leaves a version behind that cleanup must remove. Snapshots prevent many anomalies but not write skew, and every locking, replication, and migration choice moves cost between writers, readers, and operators.

## References

[^pg-page]: PostgreSQL documentation (18, retrieved 2026-10-23), "66.6. Database Page Layout": pages usually 8 kB (compile-time selectable), page header with LSN, 4-byte item identifiers, `ctid` as page plus index, and the `t_xmin`, `t_xmax`, `t_ctid` fields of the tuple header. The separation of the SQL `ctid` column, TID and `t_ctid` is this study's reading of that page. https://www.postgresql.org/docs/current/storage-page-layout.html
[^pg-pageinspect]: PostgreSQL documentation (18), "F.23. pageinspect": functions such as `get_raw_page` and `heap_page_items`, usable only by superusers. The `create extension` step is standard extension usage. https://www.postgresql.org/docs/current/pageinspect.html
[^pg-wal]: PostgreSQL documentation (18), "28.3. Write-Ahead Logging (WAL)": log flushed before data pages, redo after a crash, one flush can commit many transactions. https://www.postgresql.org/docs/current/wal-intro.html
[^pg-walcfg]: PostgreSQL documentation (18), "28.5. WAL Configuration": checkpoints, recovery starting from the redo record named by the latest checkpoint record, archiving before recycling, `checkpoint_timeout` (5 min) and `max_wal_size` (1 GB) defaults, full-page writes. https://www.postgresql.org/docs/current/wal-configuration.html
[^pg-synccommit]: PostgreSQL documentation (18), "19.5. Write Ahead Log": `synchronous_commit` values and the delayed-flush behaviour of `off`, and `fsync`; and "19.6. Replication": `synchronous_standby_names`. https://www.postgresql.org/docs/current/runtime-config-wal.html and https://www.postgresql.org/docs/current/runtime-config-replication.html
[^pg-btree]: PostgreSQL documentation (18), "65.1. B-Tree Indexes": the standard index type. https://www.postgresql.org/docs/current/btree.html
[^pg-mvcc]: PostgreSQL documentation (18), "13.1. Introduction": readers do not block writers and writers do not block readers under MVCC. https://www.postgresql.org/docs/current/mvcc-intro.html
[^pg-vacuum]: PostgreSQL documentation (18), "24.1. Routine Vacuuming": dead versions removed by `VACUUM`, space returned to the OS mainly at the file end, `VACUUM FULL` rewrites, and old transactions (`backend_xid`, `backend_xmin`) and replication slots with old `xmin` or `catalog_xmin` hold back cleanup. The inference that a rolled-back update consumed page space is this study's reading of the local trace. https://www.postgresql.org/docs/current/routine-vacuuming.html
[^pg-hot]: PostgreSQL documentation (18), "66.7. Heap-Only Tuples (HOT)": conditions for HOT updates and the role of `fillfactor`. https://www.postgresql.org/docs/current/storage-hot.html
[^pg-iso]: PostgreSQL documentation (18), "13.2. Transaction Isolation": Read Committed and Repeatable Read snapshots, serialization failures and retry, Serializable with SIReadLock predicate tracking, and the write-skew example with SQLSTATE 40001. The two-doctor trace is this study's own, run on PostgreSQL 16.14. https://www.postgresql.org/docs/current/transaction-iso.html
[^pg-locks]: PostgreSQL documentation (18), "13.3. Explicit Locking": row-level locks block only writers and lockers of the same row, and table-level mode names are historical. The `FOR UPDATE` versus plain `SELECT` result is this study's own trace on PostgreSQL 16.14. https://www.postgresql.org/docs/current/explicit-locking.html
[^pg-standby]: PostgreSQL documentation (18), "26.2. Log-Shipping Standby Servers": asynchronous shipping with a data-loss window, hot standby, and replication slots, which keep WAL until standbys receive it and can prevent removal of rows that would cause recovery conflicts. https://www.postgresql.org/docs/current/warm-standby.html
[^pg-repl]: PostgreSQL documentation (18), "19.6. Replication": `hot_standby_feedback` ("eliminate query cancels caused by cleanup records") and the bloat it can cause, and `max_standby_streaming_delay`. https://www.postgresql.org/docs/current/runtime-config-replication.html
[^pg-explain]: PostgreSQL documentation (18), "14.1. Using EXPLAIN": `EXPLAIN ANALYZE` executes the statement, so the example wraps data-changing statements in a transaction and rolls back; compare estimated and actual rows; `BUFFERS`. The list of effects a rollback does not undo, and the other causes of estimate gaps, are this study's synthesis. https://www.postgresql.org/docs/current/using-explain.html
[^pg-alter]: PostgreSQL documentation (18), "ALTER TABLE": default `ACCESS EXCLUSIVE`, metadata-only `ADD COLUMN` with a non-volatile default, rewrites, `NOT VALID` for eligible constraints and `VALIDATE CONSTRAINT`, and `SET NOT NULL` scans. https://www.postgresql.org/docs/current/sql-altertable.html
[^pg-index]: PostgreSQL documentation (18), "CREATE INDEX", the `CONCURRENTLY` section: two table scans, waiting for older snapshots, and invalid indexes after failure. https://www.postgresql.org/docs/current/sql-createindex.html
