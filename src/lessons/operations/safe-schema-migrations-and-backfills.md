---
title: "Safe schema migrations and backfills"
subtitle: "Change a live table in steps that old and new code can both survive, and that can stop at any point."
description: "Learn the expand and contract pattern for live databases: lock-aware DDL, atomic dual writes, draining old writers, guarded reconciliation of every mismatch, rollback floors, and retiring old versions before dropping anything."
readingTime: "8 min"
---

A schema change on a live system is two changes at once: one to the database and one to every program that reads it. During a deploy, old and new code run together against the same rows, and a rollback may bring old code back after new data exists. A safe migration is a sequence of small steps where each step works with both versions and can be paused or reversed. See [evolving a relational model](/system/learn/evolve-a-relational-model/) for the modeling side.

## Know what each statement locks

Most `ALTER TABLE` forms take an `ACCESS EXCLUSIVE` lock unless the documentation says otherwise, and that lock conflicts with every other lock, including a plain `SELECT`.[^altertable][^locking] A lock request waits until it gets the lock, and the wait has no limit by default.[^locking] While it waits, other statements that need conflicting locks queue behind it, so a migration stuck behind one long transaction can stall the whole table. Set a short `lock_timeout` in the migration session so it fails and can retry instead of waiting.[^lockto] See [locks and deadlocks](/system/learn/locks-and-deadlocks/).

Cost also depends on the form of change:

| Change | PostgreSQL behavior | Safer approach |
|---|---|---|
| Add column with a constant default | Stored in metadata, no table rewrite | Fine, with a short lock |
| Add column with a volatile default, or a stored generated or identity column | Rewrites the whole table and indexes | Add it nullable, then backfill in batches |
| Change a column type | Usually rewrites, unless binary-coercible | Add a new column and migrate to it |
| Add a `CHECK` or `NOT NULL` | Scans the table, blocking updates | Add `CHECK ... NOT VALID`, then `VALIDATE CONSTRAINT` |
| Add a foreign key | `SHARE ROW EXCLUSIVE` lock | Add `NOT VALID`, validate later |
| Drop a column | Hides it; its space is reclaimed only as rows are later updated, or immediately by a rewriting `ALTER TABLE` | Drop only after no code uses it; do not expect space back from time alone |

`NOT VALID` takes a brief lock and skips the scan, but new inserts and updates are checked from that point. `VALIDATE CONSTRAINT` then scans with a weaker `SHARE UPDATE EXCLUSIVE` lock. After a valid `CHECK` proves no nulls, `SET NOT NULL` can skip its own scan.[^altertable] Statements that must rewrite also need extra disk space, up to roughly twice the table.[^altertable]

## Expand, move, contract

The safe pattern, shown below, avoids a flag day.

1. **Expand.** Add the new column or table, nullable and unused. Old code does not notice it.
2. **Dual write, atomically.** Deploy code that writes both representations on every change and still reads the old one. Both columns must change in the same statement or the same database transaction, so no committed row has only one of them updated. Keep dual writing through the whole rollback window, so going back to a version that reads the old form still finds it correct.
3. **Drain old-only writers.** Confirm that no process writing only the old form remains: old application versions, background workers, cron jobs, and queued messages produced by them. This must happen **before the final reconciliation**.
4. **Reconcile and backfill** every existing row, guarded as described below.
5. **Switch reads** to the new form, then **retire old versions**, and only then **contract** by dropping the old form.

<figure class="lesson-figure" tabindex="0" aria-label="Expand and contract sequence in five steps">
  <a href="/images/lessons/operations/expand-contract-sequence.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/expand-contract-sequence.svg" width="960" height="540" loading="lazy" alt="Five steps: expand with a nullable column, atomic dual write from new code, drain old-only writers, reconcile every row where the new value is missing or differs from the old, then switch reads, retire old versions, and drop the old form. A bracket shows both representations stay current through the rollback window, with a note that rolling back to an old-only writer makes the new column untrustworthy again." />
  </a>
  <figcaption>Figure 1. Every step works with both versions; the drop comes last.</figcaption>
</figure>

Why drain first? An old-only writer updates the old column and never the new one. Draining stops that source of divergence, but it does not by itself repair what already happened. Suppose new code dual-writes `A` into both columns of a row. A still-running old writer then changes the old column to `B`, leaving old `B` and new `A`. You drain the old writers. A backfill that only touches rows where the new column `IS NULL` skips this row, because the new column holds `A`, a non-null but stale value, and the later read switch would serve `A`. The drain is necessary, and it is not sufficient: the final pass must find every row where the two forms disagree, not just the empty ones. This reasoning is the lesson's own, though it follows from the compatibility rule that old and new code must coexist during a rolling upgrade.[^ddia]

## Reconcile without overwriting

A reconciliation pass is a long-running writer competing with live traffic. Write it so it is safe to stop, restart, and run twice:

- **Compare, don't just fill.** Select rows where the new form is missing *or* differs from what the old form implies, for example `new_col IS DISTINCT FROM f(old_col)`, and fix them all. `NULL` is not always a reliable "not migrated" marker: if the new field can legitimately be null, a null may mean no value rather than not yet copied, so use the comparison, or a separate migration-state column.
- **Compute from a checked source.** Do the update in one statement that derives the new value from the current row, such as `UPDATE t SET new_col = f(old_col) WHERE id = $1 AND new_col IS DISTINCT FROM f(old_col)`. In PostgreSQL's Read Committed mode, an update that had to wait for a concurrent writer re-evaluates its `WHERE` clause against the newer row version before it applies.[^isolation] If the application computes the value instead, make the write a compare-and-set on the exact source it read, either the old value itself or a row version that every writer increments on each change. A timestamp can tie or move backwards, and a reused or ambiguous version cannot prove the source is unchanged, so neither is a safe guard on its own. Never blindly assign a value read earlier over a row that live code may have updated since.
- **Batch by key range**, with a short transaction per batch. One giant `UPDATE` holds locks and a long snapshot, which delays cleanup of dead rows. See [MVCC and vacuum](/system/learn/mvcc-and-vacuum/).
- **Throttle** on replica lag and lock waits, and keep progress in a table so a restart resumes.
- **Verify** by counting rows where the old and new forms disagree, before switching reads, and again after.

An alternative to a one-time pass is a **database trigger** on the table: when a write changes the old column without changing the new one, the trigger sets the new column from it. Old-only writers then keep the new representation current for as long as the trigger exists, which also covers writers you cannot find. The costs are work on every write and one more object to test and remove.

Rolling back after the read switch needs the same care. A rollback to a version that writes only the old form makes the new column untrustworthy again, with non-null stale values. Decide in advance: set a **rollback floor**, the oldest application version allowed to run, which is the oldest one that still dual-writes; or keep the trigger bridge in place until contract; or, if an old-only writer did run, drain it again and rerun the full reconciliation before the next switch.

Keep every step, including columns, triggers, and `NOT VALID` constraints, in the versioned migration files that remain the source of truth for the schema, so production does not drift from what the repository says. Switch reads gradually, for example by tenant, with a way back. Retire old code versions before contracting: a worker still running old code will fail the moment its column disappears. Dropping is the one step you cannot roll back, so it deserves its own review and a waiting period.

<details class="knowledge-check">
<summary>Your backfill copies <code>full_name</code> into <code>first_name</code> and <code>last_name</code> with a plain update, an old worker is still running, and you plan to backfill only rows where <code>first_name IS NULL</code>. Name two problems, and one more that appears after the switch.</summary>

The plain update can overwrite newer values written by live code since the row was read. The old worker can change `full_name` after new code wrote the new columns, leaving non-null but stale `first_name` and `last_name` that a `NULL`-only backfill never visits. Drain the old writer, then reconcile every row whose forms disagree, with a guard computed from the current row. After the switch, rolling back to an old-only writer makes the new columns stale again, so set a rollback floor or keep a bridge, and reconcile before switching again.

</details>

**Takeaway:** make every step compatible with old and new code, dual-write both columns atomically through the rollback window, drain old-only writers and then reconcile every mismatch with a guarded, same-source write, not just the nulls, treat rollback to an old-only writer as invalidating the new form, and drop the old form only after its last user is gone.

## References

[^altertable]: PostgreSQL Global Development Group, ["ALTER TABLE"](https://www.postgresql.org/docs/current/sql-altertable.html), PostgreSQL current documentation, read as fetched. `ACCESS EXCLUSIVE` as the default lock; metadata-only `ADD COLUMN` with a non-volatile default and rewrites for volatile defaults, stored generated or identity columns, and most type changes; `NOT VALID` and `VALIDATE CONSTRAINT` lock levels; `SET NOT NULL` skipping the scan with a valid `CHECK`; `DROP COLUMN` hiding the column and reclaiming its space only as rows are later updated, or at once by a table-rewriting form of `ALTER TABLE`; extra disk for rewrites. The page banner also showed a release-candidate notice for the next version.
[^locking]: PostgreSQL, ["Explicit Locking"](https://www.postgresql.org/docs/current/explicit-locking.html), read as fetched. Lock modes and conflicts, `ACCESS EXCLUSIVE` blocking plain `SELECT`, and lock requests waiting indefinitely unless a deadlock is detected. That later statements queue behind a waiting request is standard lock-queue behavior stated here as this lesson's own explanation.
[^lockto]: PostgreSQL, ["Client Connection Defaults"](https://www.postgresql.org/docs/current/runtime-config-client.html), `lock_timeout`, read as fetched. A statement waiting longer than the limit for a lock is aborted; the limit applies to each lock acquisition; zero disables it; setting it globally in `postgresql.conf` is not recommended.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (O'Reilly, 2026), compatibility and rolling upgrades, printed pp. 162 and 192 (PDF pp. 186 and 216). Old and new code coexist during rolling upgrades, and code that rewrites records may drop fields it does not know about. DDIA PDF offset is printed plus 24. The stale-non-null scenario, trigger bridge, rollback floor, and compare-and-set guidance are this lesson's own reasoning.
[^isolation]: PostgreSQL, ["Transaction Isolation"](https://www.postgresql.org/docs/current/transaction-iso.html), Read Committed isolation level, read as fetched. An updater that waits for a concurrent update to commit applies its operation to the updated row version after re-evaluating the `WHERE` clause against it.
