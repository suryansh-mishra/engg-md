---
title: "Online indexing and read drains"
subtitle: "Build an index without blocking writes, and move readers away from something before you change it."
description: "Learn how PostgreSQL's CREATE INDEX CONCURRENTLY works and fails, and how to drain readers from an index, replica, or old structure by knowing who reads, what snapshots they hold, and how long they run."
readingTime: "7 min"
---

An index speeds up reads and slows down writes, so adding one to a busy table is a change to the live write path. PostgreSQL offers a way to build an index without blocking writes, but it is not free: it replaces a table lock with waiting, extra work, and failure modes you must watch. A second, related skill is the **read drain**: moving readers off a structure before you change or remove it. Both depend on knowing who is currently using the table. See [indexes and write cost](/system/learn/indexes-and-write-cost/) for why you add one at all.

## A normal build blocks writers

A plain `CREATE INDEX` takes a lock that lets other transactions read the table but blocks inserts, updates, and deletes until the build finishes. On a large table that can be hours.[^createindex] The lock is `SHARE`, which conflicts with the `ROW EXCLUSIVE` lock that writes take.[^locking]

## What CONCURRENTLY does

`CREATE INDEX CONCURRENTLY` avoids blocking writers by doing more work in more steps:[^createindex]

1. In one transaction, it enters the index in the catalog as **invalid**.
2. Before each of two table scans, it waits for existing transactions that have modified the table to finish. Then it scans, in two further transactions.
3. After the second scan it waits for transactions holding a snapshot older than that scan, including transactions from concurrent builds on other tables when the indexes are partial or use expressions.
4. Only then does it mark the index valid and finish. Even then, in the worst case, transactions that began before the build cannot use the index until they end.

It takes a weaker `SHARE UPDATE EXCLUSIVE` lock, which still conflicts with itself and with `SHARE` and stronger modes.[^locking] The result is a build that takes much longer and uses more CPU and I/O.

<figure class="lesson-figure" tabindex="0" aria-label="Phases of a concurrent index build">
  <a href="/images/lessons/operations/concurrent-index-phases.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/concurrent-index-phases.svg" width="960" height="540" loading="lazy" alt="Five stages: register the index as invalid, wait then scan once, wait then scan again, wait for old snapshots, mark valid. A note says reads and writes continue, long transactions can stall the waits, and a failed build leaves an invalid index that queries ignore but writes still maintain." />
  </a>
  <figcaption>Figure 1. The build waits at several points; a long transaction at any of them stalls it.</figcaption>
</figure>

## Rules and failure modes

The documented behavior to plan around:[^createindex]

| Behavior | What the PostgreSQL documentation says | What to do |
|---|---|---|
| Transaction block | `CREATE INDEX CONCURRENTLY` cannot run inside one | Run it as its own statement, not in a migration tool's wrapping transaction |
| One at a time | Only one concurrent build per table | Queue builds instead of launching in parallel |
| Schema changes | Not allowed on the table during the build | Do not schedule other DDL alongside |
| Failure | A deadlock or uniqueness violation leaves an `INVALID` index, ignored by queries but still paying update overhead | Drop it and retry, or use `REINDEX INDEX CONCURRENTLY` |
| Unique index | Uniqueness is enforced from the start of the second scan | Expect violations to surface in other queries even if the build later fails |
| Partitioned table | Not supported directly | Build on each partition, then create the parent index |

Treat an `INVALID` index as a failed deploy step. Check for one after every migration, because it looks like a completed index in the schema but gives no query benefit and still slows writes. A migration should also set a short `lock_timeout` for its own brief lock requests and be willing to retry; see [safe schema migrations and backfills](/system/learn/safe-schema-migrations-and-backfills/) and [locks and deadlocks](/system/learn/locks-and-deadlocks/).

The snapshot waits connect indexing to [MVCC and vacuum](/system/learn/mvcc-and-vacuum/): a long-running report or an idle-in-transaction session is a reader that the build must outwait.

## Read drains

A **read drain** stops sending new reads to something, lets the in-flight ones finish, and only then changes it. Targets include a replica taken out for maintenance, an old index or table before it is dropped, and an old read path before a column is removed. A drain is only as good as your knowledge of three things:

- **Reader ownership.** Which services, jobs, dashboards, and ad hoc users read it? A reader you cannot name cannot be moved or told. Check actual usage, not just the code you know about.
- **Snapshots.** A reader that opened a snapshot or transaction earlier may keep using the old structure after you stop new traffic. Drain means waiting for it, or ending it deliberately.
- **Transactions and timeouts.** Set a deadline. Stragglers beyond it are cancelled or the change waits, and either choice is a decision, not an accident.

For a replica, the load balancer is one part of the mechanism: a failing or draining health check removes the instance from rotation for new requests, though if too many instances report unhealthy a balancer may fail open and ignore health checks to avoid removing everything.[^vitillo] A health check alone does not stop traffic that already exists. Long-lived database connections and connection pools keep sending queries to their instance after it leaves the balancer's rotation, because the pool chose the connection earlier. A real drain therefore has four parts. First, stop new admission or routing: remove the instance from the balancer, the pool's host list, or the DNS name clients use. Second, let existing sessions and queries finish under a deadline, and end the stragglers, for example by cancelling queries or closing connections, rather than waiting forever. Third, confirm from the instance itself that sessions and queries are gone, for example by checking its active connections. Fourth, make that confirmation a real gate before any destructive removal, such as shutting the replica down or dropping the old index. See [load balancing and health checks](/system/learn/load-balancing-and-health-checks/) and [replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/).

A drain reduces risk but does not prove nothing will break. A cron job that runs weekly, or a client that reconnects later, may appear after you thought you were done. Watching one usage cycle shows only the consumers that happened to run in it; it cannot prove that no hidden future consumer exists. Keep the old structure, and the statement to rebuild it, for a stated period, and prefer a reversible step first, such as making an index unusable or renaming a table, before the destructive one.

<details class="knowledge-check">
<summary>A <code>CREATE INDEX CONCURRENTLY</code> has run for hours at the same step and the table is otherwise healthy. What do you check first?</summary>

Look for old transactions: one that modified the table, or one holding a snapshot older than the second scan, can keep the build waiting. Find the long-running or idle-in-transaction session, decide whether to end it, and afterwards check that no `INVALID` index remains.

</details>

**Takeaway:** a concurrent build keeps writes flowing by waiting on old transactions and doing two scans, and a failure leaves an invalid index to clean up. Drain readers by stopping new admission, ending or outwaiting existing sessions under a deadline, and gating the destructive step on confirmation, after identifying who the readers are and what snapshots they hold. A health check alone does not do it, and one quiet cycle does not prove nobody will read again.

## References

[^createindex]: PostgreSQL Global Development Group, ["CREATE INDEX"](https://www.postgresql.org/docs/current/sql-createindex.html), "Building Indexes Concurrently," PostgreSQL current documentation, read as fetched. Normal build blocks writes but allows reads; the concurrent build's invalid catalog entry, two scans, waits for modifying transactions and for older snapshots; possible delay until older transactions end; invalid index after failure; unique-index enforcement during the second scan; one concurrent build per table; no schema modification during the build; not permitted in a transaction block; partitioned tables not supported directly. The page banner also showed a release-candidate notice for the next version.
[^locking]: PostgreSQL, ["Explicit Locking"](https://www.postgresql.org/docs/current/explicit-locking.html), table-level lock modes, read as fetched. `SHARE` taken by plain `CREATE INDEX` and conflicting with `ROW EXCLUSIVE`; `SHARE UPDATE EXCLUSIVE` taken by `CREATE INDEX CONCURRENTLY` and conflicting with itself, `SHARE`, and stronger modes.
[^vitillo]: Roberto Vitillo, Understanding Distributed Systems, v1.0.4 (February 2021; not a verified numbered edition), ch. 17, health endpoint, printed pp. 187-188 (PDF pp. 189-190). Load balancers remove processes whose health check fails or times out, and a smart balancer ignores health checks when a large fraction of instances report unhealthy. The point that existing pooled connections outlive a health-check removal, the four-part drain, the one-usage-cycle limit, and the reader-ownership, snapshot, and deadline guidance in this lesson are its own reasoning, not quotations.
