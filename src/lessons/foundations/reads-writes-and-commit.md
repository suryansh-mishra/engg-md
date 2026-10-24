---
title: "Reads, writes, and commit"
subtitle: "What PostgreSQL promises when COMMIT returns, and what it does not."
description: "Compare a read with a write, see what COMMIT waits for in PostgreSQL, and separate the moment a change is durable from the moments the application and client learn about it."
readingTime: "6 min"
---

A read, such as this catalog lookup, returns data and is not meant to change business state. A write changes stored state, so the question is no longer only "what did the application see?" but "what is now true, and for how long?"

## Reads and writes

`GET /books/42` is a read: repeating it leaves the catalog unchanged, although logs and statistics may still be updated. Reserving a book is a write. Group the steps that must succeed or fail together in a **transaction**: the database applies all of them or none of them, and other sessions do not see the intermediate states.[^tx]

```sql
BEGIN;
INSERT INTO reservations (book_id, customer_id) VALUES (42, 7);
COMMIT;
```

In PostgreSQL, a statement sent without `BEGIN` still runs in an implicit transaction that commits if the statement succeeds, so the explicit block above is for clarity.[^tx] The example table has no uniqueness constraint, so running the `INSERT` twice creates two reservations. [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) builds on this.

## Four moments

One write passes through four moments, at different times: the `INSERT` runs inside the transaction, then `COMMIT` completes, then the application is told, then the client is told.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable timeline of commit and acknowledgment">
  <a href="/images/lessons/foundations/commit-and-acknowledgment.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the commit and acknowledgment timeline at full size">
    <img src="/images/lessons/foundations/commit-and-acknowledgment.svg" alt="Timeline of four moments. 1: the INSERT runs. 2: COMMIT completes after the write-ahead log is flushed. 3: the application is told the commit succeeded and sends a 200 response. 4: the client receives the response. A bracket from moment 2 onward says the reservation exists even if either reply is lost. A footnote lists the assumptions: fsync on, synchronous_commit on, no synchronous standbys, storage that honors flushes." width="840" height="320" loading="lazy" />
  </a>
  <figcaption>Figure 1. The reservation is committed at moment 2, before the application or client has been told.</figcaption>
</figure>

The application can send `200 OK` only after the database reports that the commit succeeded, and the client can learn of it only after that. The failure model: the network, the application, or the database host can fail or stall at any point, and a caller knows only what it was told. What that tells it:

| What happened | Reservation exists? | What the caller sees |
| --- | --- | --- |
| The database confirms an abort (an error for the transaction, or `ROLLBACK`) | Not from this attempt | A definite failure of this attempt, if the error reaches the application |
| `COMMIT` succeeded, then the application failed before replying | Yes | Error or timeout |
| The `200` was sent but the client never received it | Yes | Timeout |
| A timeout, lost connection, or host crash before any commit result was seen | Unknown. It may have committed, aborted, or still be running. After a crash it persists only if its commit record had reached the durable log. | Timeout or connection error |

A missing acknowledgment never proves the reservation is absent. In this single attempt, only a confirmed abort shows that this transaction did not commit, and a dropped connection is not a confirmed abort. Even then, an earlier attempt could have created a reservation. The last three rows leave the caller unable to tell, which is the subject of the next lesson.

## What COMMIT waits for

PostgreSQL writes each change to the **write-ahead log (WAL)** before the data files. The rule: a transaction is not committed until the log is forced up to its commit record.[^petrov] At `COMMIT` PostgreSQL flushes the WAL, and it does not have to flush all the modified data pages. Some of those pages may be written before or after `COMMIT`, but only after their log records are flushed. After a crash PostgreSQL replays the log to redo the changes.[^wal]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of what COMMIT waits for">
  <a href="/images/lessons/foundations/wal-durability.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the write-ahead log diagram at full size">
    <img src="/images/lessons/foundations/wal-durability.svg" alt="Two rows. Top: the WAL record is flushed to storage, then COMMIT returns success. Bottom: changed data pages sit in memory buffers and are written to the table files before or after COMMIT, for example by eviction or at a checkpoint, always after their log records are flushed. COMMIT need not wait for all of these writes. A crash before the data pages are written is recovered by replaying the WAL. A footnote says this is local crash recovery only, with fsync and synchronous_commit on, and not replication or backup." width="840" height="300" loading="lazy" />
  </a>
  <figcaption>Figure 2. COMMIT waits for the log record, not for all the table-file writes.</figcaption>
</figure>

That promise has conditions:

- `fsync` is on, `synchronous_commit` is on, and the storage actually honors flush requests. With `synchronous_commit = off`, `COMMIT` can return before the WAL is flushed, so a crash can lose a recently reported commit, though the database stays consistent. With `fsync = off`, a crash can leave the database unrecoverably corrupted.[^config]
- It covers a crash and restart of this host. The WAL is neither replication nor a backup: if the disk or host is lost, a log on the same disk goes with it. Synchronous standbys change what `COMMIT` waits for, and this lesson assumes none.

<details class="knowledge-check">
<summary>The application crashes after the database commits the reservation but before it sends the 200. Does the reservation exist? What does the client see?</summary>

Yes. The commit is durable at moment 2, before the application reports anything. The client sees a connection error or timeout, with nothing indicating that the write happened.

</details>

**Takeaway:** a successful `COMMIT` means the WAL was flushed, under stated assumptions. It says nothing about whether the caller heard. The next lesson is about what a caller should do when it did not: [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

## References

[^tx]: PostgreSQL documentation, ["Transactions," tutorial §3.4](https://www.postgresql.org/docs/current/tutorial-transactions.html). A transaction's steps are all-or-nothing and intermediate states are invisible to other transactions; each statement run without `BEGIN` has an implicit `BEGIN` and `COMMIT` around it.
[^petrov]: Alex Petrov, Database Internals, ch. 5, "Transaction Processing and Recovery," "Log Semantics," printed p. 90 (PDF p. 110). A transaction cannot be considered committed until the log is forced up to the LSN of its commit record.
[^wal]: PostgreSQL documentation, ["Write-Ahead Logging (WAL)," §28.3](https://www.postgresql.org/docs/current/wal-intro.html). Changes to data files must be logged first; only the WAL must be flushed at commit; the log is used to redo changes after a crash.
[^config]: PostgreSQL documentation, ["Write Ahead Log" settings](https://www.postgresql.org/docs/current/runtime-config-wal.html), `fsync` and `synchronous_commit`. `synchronous_commit = off` can lose recently committed transactions without causing inconsistency; `fsync = off` can cause unrecoverable data corruption after a crash.
