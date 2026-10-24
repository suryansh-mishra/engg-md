---
title: "Transaction boundaries"
subtitle: "Decide which statements must commit together, and what must stay outside."
description: "Where a transaction begins and ends, what atomicity guarantees, why external side effects and waiting do not belong inside, and how to retry a failed transaction correctly."
readingTime: "6 min"
---

A transaction is a group of statements that commit together or not at all. The application chooses where it starts and ends. Setting that boundary is a design decision about which changes must never be seen half-done.

## Atomicity means all or nothing

Atomicity in ACID is about abortability: if any part of the group fails, the database undoes the rest, so the application can treat the group as one step. It says nothing about concurrency, which is a separate property called isolation.[^ddia-multi]

When you register someone for a workshop and increment a stored seat count, the two writes belong in one transaction. If the second fails, the first must not remain. Without a boundary, a crash between them leaves the count and the rows in disagreement.[^ddia-multi]

```sql
BEGIN;
INSERT INTO registrations (workshop_id, person_id) VALUES (42, 7);
UPDATE workshops SET seats_taken = seats_taken + 1 WHERE id = 42;
COMMIT;
```

## Boundaries are often implicit

In PostgreSQL, a statement sent outside a `BEGIN` block runs in its own implicit transaction. Client libraries and ORMs may issue `BEGIN` and `COMMIT` for you, so read what yours does rather than assuming.[^pg-tutorial] The database groups statements by connection, so a transaction lives on one connection. If a request borrows a different connection for the second statement, those statements are not in the same transaction.[^ddia-multi]

After a statement fails inside a PostgreSQL transaction block, the block is aborted and later statements are rejected until it ends. A savepoint lets you roll back part of the work with `ROLLBACK TO` and continue.[^pg-tutorial]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/relational-data/transaction-boundary.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/relational-data/transaction-boundary.svg" width="960" height="540" loading="lazy" alt="A timeline inside a solid bracket: BEGIN, insert registration, update seats taken, COMMIT. An error branch leads to ROLLBACK, undoing both writes. After commit, drawn dashed outside the bracket, are sending an email and calling another service, which a rollback cannot undo." />
  </a>
  <figcaption>Writes that share an invariant go inside the boundary. Side effects in other systems stay outside it.</figcaption>
</figure>

## What COMMIT promises

A successful `COMMIT` means the transaction's changes are now visible to other transactions and, under the database's documented durability assumptions, will survive a crash. In PostgreSQL that normally means the write-ahead log was flushed through the commit record, not that every changed data page was written. The promise depends on configuration and hardware. With `synchronous_commit = off`, `COMMIT` can return before the log is flushed, so a crash can lose a transaction the application was told had succeeded. Disabling `fsync`, or storage that ignores flush requests, weakens it further.[^petrov-wal] [Reads, writes, and commit](/system/learn/reads-writes-and-commit/) states those assumptions.

## What to keep out

Keep a transaction short and limited to database work:

- **Do not wait on a person or a slow remote service while it is open.** Locks taken by a transaction last until it ends, and lock waits have no limit by default. PostgreSQL provides `idle_in_transaction_session_timeout` to end a session that sits idle inside a transaction, because such sessions hold locks and also hold back cleanup.[^pg-locking]
- **Do not rely on rollback to undo effects elsewhere.** An email, a payment API call, or a message sent inside the transaction survives the abort. Either perform it after commit and tolerate failure, or record the intent in a table in the same transaction and let a separate process deliver it. The transactional outbox pattern, covered in the async-work section, does the second.[^ddia-retry]

The rule of thumb is to read what you need, decide, write, and commit. Do the slow work before beginning or after committing.

## Retrying a failed transaction

A transaction can fail for transient reasons, such as a serialization failure or a deadlock, and re-running it from the start can succeed. Follow these rules:

- Retry the **whole** transaction, including the reads that fed its decisions.
- Classify the failure by what it means for the operation, not by its type alone. A deadlock (`40P01`) or serialization failure (`40001`) is a candidate for retry. A violation of a rule on unchanged invalid input, such as a malformed value or a duplicate the caller deliberately sent, will fail again, so surface it. Some unique or exclusion violations come from concurrent decisions, such as two requests choosing the same new key, and PostgreSQL's documentation says retrying those is sometimes appropriate. Take more care with them, because they can also signal a persistent problem.[^pg-retry][^ddia-retry]
- Use a retry limit and backoff, since retrying under overload adds load, and a retry does not guarantee success.[^ddia-retry][^pg-retry]
- Beware the lost acknowledgment. If a connection drops after you sent `COMMIT`, you do not know whether it committed. A blind retry may run it twice unless the operation is made idempotent, a problem treated in [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) and [Errors and retry contracts](/system/learn/errors-and-retry-contracts/).[^ddia-retry]

For the basic commit and acknowledgment sequence, see [Reads, writes, and commit](/system/learn/reads-writes-and-commit/).

<details class="knowledge-check">
<summary>A handler opens a transaction, inserts an order, calls a payment API, then inserts the payment row and commits. The second insert fails. What is the state of the world?</summary>

The order insert is rolled back, but the payment API call already happened and is not undone. The boundary cannot cover another system. Restructure so the external call is made after commit, or records intent that a reliable process delivers, and make the call idempotent.

</details>

## Take it with you

Put writes that must succeed together in one short transaction. Keep external effects and waiting outside, and retry whole transactions only when the failure came from concurrency, not from invalid input.

## References

[^ddia-multi]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 8, "The Meaning of ACID" and "Single-Object and Multi-Object Operations," printed pp. 280–287 (PDF pp. 304–311). Supports atomicity as abortability and its separation from isolation, multi-object transactions keeping related rows, derived data, and indexes in step, and grouping statements into a transaction by client connection with `BEGIN` and `COMMIT`.
[^ddia-retry]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 8, printed pp. 287–288 (PDF pp. 311–312). Supports retrying transient errors but not permanent ones, limits and backoff, lost commit acknowledgments, and external side effects that survive an abort.
[^petrov-wal]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5 "Transaction Processing and Recovery," printed p. 90 (PDF p. 110): a transaction is committed once the log is forced through its commit record, not every data page. PostgreSQL documentation (current docs, version 18), "19.5. Write Ahead Log": with `synchronous_commit = off`, success can be reported before the WAL is flushed; `fsync` also matters. https://www.postgresql.org/docs/current/runtime-config-wal.html
[^pg-retry]: PostgreSQL documentation (current docs, version 18), "13.5. Serialization Failure Handling": retry the complete transaction on `40001`, consider `40P01`, and in some cases `23505` and `23P01`, which may instead be persistent; retries are not guaranteed to complete. https://www.postgresql.org/docs/current/mvcc-serialization-failure-handling.html
[^pg-tutorial]: PostgreSQL documentation (current docs, version 18), "3.4. Transactions": `BEGIN`, `COMMIT`, `ROLLBACK`, implicit transactions for single statements, client libraries issuing them, and savepoints with `ROLLBACK TO`. https://www.postgresql.org/docs/current/tutorial-transactions.html
[^pg-locking]: PostgreSQL documentation (current docs, version 18), "13.3. Explicit Locking" (locks held until transaction end, unbounded lock waits) and "19.11. Client Connection Defaults" (`idle_in_transaction_session_timeout`). https://www.postgresql.org/docs/current/explicit-locking.html and https://www.postgresql.org/docs/current/runtime-config-client.html
