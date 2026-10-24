---
title: "Isolation and anomalies"
subtitle: "Concurrent transactions can interleave in ways no one-at-a-time order would produce."
description: "The common concurrency anomalies, what PostgreSQL's three effective isolation levels prevent, and how to fix lost updates and write skew with atomic updates, locks, constraints, or serializable retries."
readingTime: "7 min"
---

Run two transactions one after the other and the result is easy to reason about. Run them at the same time and each may see a mix of old and new data. Isolation is the database's promise about how much of that mixing you can observe. This lesson describes PostgreSQL; level names are shared across vendors but guarantees differ.

## Anomalies by name

- **Dirty read:** reading another transaction's uncommitted change.
- **Nonrepeatable read:** rereading a row in one transaction and getting a value another transaction committed in between.
- **Phantom read:** rerunning a query and getting a different set of rows because another transaction inserted, deleted, or updated rows so they enter or leave the search condition.
- **Lost update:** two transactions read a value and each writes a new one computed from it, so the later write erases the earlier.
- **Write skew:** two transactions read overlapping data, decide, and write different rows, so each decision was valid alone and the combination is not.[^petrov-anom]

## What PostgreSQL provides

Under **Read Committed**, the default, each statement sees data committed before that statement began, so two successive `SELECT`s in one transaction can differ. PostgreSQL treats Read Uncommitted as Read Committed, so dirty reads never occur.[^pg-iso]

Under **Repeatable Read**, a transaction sees one snapshot, taken at its first non-transaction-control statement, for its whole life. This is snapshot isolation, and PostgreSQL's version also prevents phantoms. If the transaction tries to change a row that a concurrent transaction already changed and committed, it fails with SQLSTATE `40001`, "could not serialize access due to concurrent update", and the application must retry the whole transaction.[^pg-iso]

**Serializable** adds monitoring of read-write dependencies. It aborts a transaction, also with `40001`, when it finds a pattern that could not match any one-at-a-time order. Its tracking does not block or deadlock, but the application must retry, and data read is not final until commit succeeds.[^pg-iso]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/relational-data/isolation-matrix.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/relational-data/isolation-matrix.svg" width="960" height="540" loading="lazy" alt="A table of anomalies against Read Committed, Repeatable Read, and Serializable in PostgreSQL. Dirty read is never possible. Nonrepeatable and phantom reads are possible only in Read Committed. Lost update is possible in Read Committed and aborts with error 40001 in the other two. Write skew is possible in Read Committed and Repeatable Read and aborts with 40001 in Serializable." />
  </a>
  <figcaption>Shaded cells are possible. Higher levels prevent more by aborting some transactions, so retries are part of the design.</figcaption>
</figure>

## Fixing a lost update

Suppose the application reads `stock`, subtracts one, and writes the result. Two requests can both read 5 and both write 4. Choose a fix that matches the structure:

```sql
UPDATE items SET stock = stock - 1 WHERE id = 9 AND stock > 0;
```

- **Atomic update:** the statement above never reads in the application; check the affected-row count.
- **Compare-and-set:** read a `version`, then run `UPDATE items SET stock = 4, version = version + 1 WHERE id = 9 AND version = 3`. Guard and increment sit in one statement; zero affected rows means someone else won, so re-read and retry. This is often called optimistic locking.[^ddia-update]
- **Higher isolation:** Repeatable Read or Serializable abort the loser with `40001`, and you retry.[^pg-iso]

## Write skew: the capacity check

Say a workshop allows three registrations. Two requests each count two, and each inserts a different row, so the total is four. Atomic single-row updates do not help, because no one row is written by both. Repeatable Read does not detect it, and locking only the counted rows does not help, because the conflicting row does not exist yet.[^ddia-skew] Fixes depend on the level:

- **Serializable:** run every registration write, and every read that needs a trustworthy count, at Serializable, and retry on `40001`.[^pg-iso]
- **A parent lock at Read Committed:** order matters.

```sql
BEGIN;  -- Read Committed
SELECT id FROM workshops WHERE id = 42 FOR UPDATE;  -- 1. lock first
SELECT count(*) FROM registrations
  WHERE workshop_id = 42 AND status = 'active';     -- 2. count afterward
INSERT INTO registrations (workshop_id, person_id)
  VALUES (42, 7);                                   -- 3. if under capacity
COMMIT;                                             -- lock held until here
```

Every writer of the counted rows, including cancellations, must follow this sequence. The second request waits at step 1, and Read Committed's fresh per-statement snapshot lets its later count see the first request's row. This does **not** work at Repeatable Read: the snapshot predates the wait, and a lock holder that commits without updating the row does not abort the waiter, so it counts stale rows. At Repeatable Read, update a shared row, such as a counter on the workshop, so the loser fails with `40001` and retries.[^pg-iso]

**A constraint:** a direct `count(*) <= capacity` rule cannot be declared in this schema, since `CHECK` cannot read other rows.[^pg-constraints] But pre-created seat rows, claimed through a foreign key and `UNIQUE (workshop_id, seat_no)`, let the database enforce capacity. A race for one seat raises `23505`, which may be retried with another seat.

## Choosing a level

Read Committed suits single-statement reads and atomic updates, but PostgreSQL's documentation calls it unsuitable for complex search conditions.[^pg-iso] Higher levels cost whole-transaction retries; see [Transaction boundaries](/system/learn/transaction-boundaries/) and [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

<details class="knowledge-check">
<summary>Two Repeatable Read transactions each run <code>SELECT ... FOR UPDATE</code> on the workshop row, count registrations, and insert one. Does the lock prevent write skew?</summary>

No. The second transaction's snapshot predates the first one's commit, and the first only locked the workshop row without updating it, so the second proceeds after the wait and counts stale rows. Take the lock at Read Committed before counting in a later statement, update a shared row so the loser fails and retries, or use Serializable with retries.

</details>

## Take it with you

Name the anomaly before choosing a fix, and state the isolation level the fix assumes. Use guarded atomic updates for lost updates. For write skew, use Serializable with retries, a correctly ordered lock, or a constraint the model can express.

## References

[^petrov-anom]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, printed pp. 95–96 (PDF pp. 115–116). Supports the read anomalies (dirty, nonrepeatable, phantom) and write anomalies (lost update, write skew) and isolation levels. The page's definition of dirty write is ambiguous and is not relied on here.
[^pg-iso]: PostgreSQL documentation (current docs, version 18), "13.2. Transaction Isolation": Read Committed, Repeatable Read, and Serializable behavior, snapshots, `40001` errors and retry, how a Repeatable Read transaction waiting on a row lock proceeds if the lock holder did not update the row, and the guidance on complex search conditions. https://www.postgresql.org/docs/current/transaction-iso.html
[^ddia-update]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 8, printed p. 302 (PDF p. 326). Supports compare-and-set with a version column ("optimistic locking") for lost updates.
[^ddia-skew]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 8, printed pp. 303–308 (PDF pp. 327–332). Supports write skew under snapshot isolation, why atomic single-object operations and lost-update detection do not prevent it, and the remedies of serializable isolation, locking rows the decision depends on, and unique constraints, including the phantom limit on locking absent rows.
[^pg-constraints]: PostgreSQL documentation (current docs, version 18), "5.5. Constraints": unique and exclusion constraints, and the absence of cross-row CHECK. https://www.postgresql.org/docs/current/ddl-constraints.html
