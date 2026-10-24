---
title: "Locks and deadlocks"
subtitle: "Locks make concurrent writers take turns. Waiting in a cycle never ends unless the database breaks it."
description: "How PostgreSQL table and row locks work, what blocks what, how a deadlock forms and is resolved, and how consistent lock ordering and timeouts keep waits bounded."
readingTime: "6 min"
---

When two transactions want to change the same row, one must wait for the other. A lock is how the database makes that happen. Locks protect correctness, but waiting costs time, and waiting in a circle never finishes.

This lesson uses PostgreSQL's behavior. Other databases use different lock names and defaults.

## Row locks and table locks

Every statement takes locks. An `UPDATE` or `DELETE` locks the rows it changes. Those row locks conflict with other writers and lockers of the same rows, but do not block plain `SELECT` reads. Row locks are held until the transaction ends, or until a savepoint rollback releases them.[^pg-locking]

Table-level locks also exist, in several modes. Ordinary reads take a weak mode, ordinary writes a stronger one, and some commands, such as many `ALTER TABLE` forms, take `ACCESS EXCLUSIVE`, which conflicts with everything, including reads.[^pg-locking] Which mode a schema change takes decides whether it blocks your traffic, as the lesson on evolving a relational model explains.

You can also lock rows deliberately, to protect a read-then-write decision:

```sql
BEGIN;
SELECT seats_taken, capacity FROM workshops WHERE id = 42 FOR UPDATE;
-- decide in application code
UPDATE workshops SET seats_taken = seats_taken + 1 WHERE id = 42;
COMMIT;
```

`FOR UPDATE` makes a concurrent transaction that wants to lock the same row wait, so the decision is based on a value no one else can change underneath it. It only works on rows that exist. It cannot lock "no row for this key yet." Isolation levels and unique constraints handle that case, as the isolation lesson explains.[^ddia-locking]

## A deadlock is a cycle

Suppose two transfers touch the same two accounts in opposite orders. Transaction 1 updates account A, then account B. Transaction 2 updates B, then A. Each holds one lock and waits for the other's.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/relational-data/deadlock-cycle.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/relational-data/deadlock-cycle.svg" width="960" height="540" loading="lazy" alt="Transaction 1 holds row A and waits for row B. Transaction 2 holds row B and waits for row A. The holds are solid arrows and the waits are dashed arrows, forming a cycle." />
  </a>
  <figcaption>Holds and waits form a cycle. Neither transaction can proceed without outside intervention.</figcaption>
</figure>

A lock manager can model this as a waits-for graph, with an edge from each waiting transaction to the one it waits on. A cycle in that graph is a deadlock.[^petrov-locks] PostgreSQL detects deadlocks automatically and resolves them by aborting one transaction, and you cannot predict which. The aborted one receives SQLSTATE `40P01`, `deadlock_detected`.[^pg-locking][^pg-config] The check is not instant. It runs only after a transaction has waited for `deadlock_timeout`, which defaults to one second.[^pg-config]

## Preventing and surviving deadlocks

The documentation's main defense is a consistent lock order. If every transaction touches rows in the same order, such as ascending `id`, no cycle can form:

```sql
-- every transfer locks the lower id first
UPDATE accounts SET balance = balance - 10 WHERE id = 3;
UPDATE accounts SET balance = balance + 10 WHERE id = 9;
```

Two further habits help. Request the most restrictive lock mode you will need at the start, rather than upgrading mid-transaction. And since you cannot fully rule out deadlocks, retry the **whole** aborted transaction. A deadlock is a transient error, so retry is appropriate; other failures need classifying, as [Transaction boundaries](/system/learn/transaction-boundaries/) explains.[^pg-locking][^pg-retry]

## Bound the waiting

Without limits, a lock wait can last as long as the holder keeps its transaction open. Several controls exist:

- `lock_timeout` aborts a statement that waits too long for any lock. It is off by default.[^pg-client]
- `SELECT ... FOR UPDATE NOWAIT` errors immediately instead of waiting, and `SKIP LOCKED` skips locked rows. Skipping gives an inconsistent view of the table, so it suits queue-like tables where any available row will do, not general reads.[^pg-client]
- `idle_in_transaction_session_timeout` ends sessions that hold locks while doing nothing.[^pg-client]

Beyond these settings, the best fix is a short transaction, since one waiting on a user or a remote call holds its locks the whole time.

## Locks are not latches

These locks are not the short internal latches that protect structures such as pages. Latches guard physical structures briefly. Locks protect logical objects for the whole transaction, as the storage-engine section covers. Two-phase locking is also a lock protocol, unrelated to two-phase commit across systems.[^petrov-locks]

<details class="knowledge-check">
<summary>Two requests deadlock, and PostgreSQL aborts one with <code>40P01</code>. The handler returns an error to the user. What is better?</summary>

Retry the whole transaction a limited number of times, with backoff. A deadlock is transient and the retry will often succeed. Separately, fix the cause by making code paths take locks in a consistent order.

</details>

## Take it with you

Locks make writers wait; a cycle of waits is a deadlock. Take locks in a consistent order, keep transactions short, bound waits, and retry the whole transaction after a deadlock abort.

## References

[^pg-locking]: PostgreSQL documentation (current docs, version 18), "13.3. Explicit Locking": table lock modes, row lock modes and what they block, release at transaction end or savepoint rollback, automatic deadlock detection, consistent lock order as the main defense. https://www.postgresql.org/docs/current/explicit-locking.html
[^pg-config]: PostgreSQL documentation (current docs, version 18), "19.12. Lock Management": `deadlock_timeout`, https://www.postgresql.org/docs/current/runtime-config-locks.html; and "Appendix A. PostgreSQL Error Codes": `40P01` `deadlock_detected`, https://www.postgresql.org/docs/current/errcodes-appendix.html
[^pg-client]: PostgreSQL documentation (current docs, version 18), "19.11. Client Connection Defaults": `lock_timeout` and `idle_in_transaction_session_timeout`, https://www.postgresql.org/docs/current/runtime-config-client.html; and the `SELECT` reference, locking clause (`NOWAIT`, `SKIP LOCKED`), https://www.postgresql.org/docs/current/sql-select.html
[^petrov-locks]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, printed pp. 100–102 (PDF pp. 120–122). Supports waits-for graph deadlock detection, locks versus latches, and two-phase locking being distinct from two-phase commit.
[^ddia-locking]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 8, printed pp. 305–308 (PDF pp. 329–332). Supports explicit locking of rows a decision depends on, and the limit that a check for absence has no row to lock.
[^pg-retry]: PostgreSQL documentation (current docs, version 18), "13.5. Serialization Failure Handling": it may be advisable to retry deadlock failures (`40P01`) and serialization failures (`40001`), retrying the complete transaction. https://www.postgresql.org/docs/current/mvcc-serialization-failure-handling.html
