---
title: "WAL and crash recovery"
subtitle: "A write-ahead log lets an engine acknowledge a commit after flushing a sequential log, and rebuild lost page changes after a crash."
description: "The write-ahead rule stated precisely, what commit does and does not flush, four crash points on a timeline, checkpoints, torn pages, how ARIES differs from PostgreSQL's documented recovery, and which settings and hardware assumptions durability depends on."
readingTime: "8 min"
---

Pages live in memory and reach the data file later. If the machine crashes in between, those changes would vanish. A **write-ahead log** (WAL) records each change in an append-only file first, so recovery can reconstruct what the data file missed. It is the main reason a commit can be fast and still survive a crash.

## The rule, stated carefully

PostgreSQL's documentation says changes to data files must be written only after the WAL records describing them have been flushed to permanent storage.[^pg-wal-intro] The ordering is between the log *reaching stable storage* and the data page *being written*. The in-memory modification of a buffered page is not restricted by the rule.

Petrov describes records with increasing log sequence numbers (LSNs), a log buffer forced to disk in LSN order, and a rule that a transaction is not committed until the log is forced up to its commit record.[^petrov-wal] PostgreSQL stores in each page header the LSN of the last WAL record that touched the page, which an engine can compare with the flushed log position before writing that page.[^pg-page]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/wal-ordering-timeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/wal-ordering-timeline.svg" width="960" height="540" loading="lazy" alt="A timeline across buffer pool, WAL file, client and data file lanes: modify the page in memory, append the WAL record, flush the WAL through the commit record, tell the client, write the dirty page, checkpoint. Four dashed crash points A to D are explained below the timeline." />
  </a>
  <figcaption>Commit waits for the log flush, not for the page write. The page may reach the data file earlier or later, so long as the log it depends on is already stable.</figcaption>
</figure>

## What commit does and does not flush

With synchronous commit, PostgreSQL waits for the transaction's WAL records to be flushed before returning success. It need not flush the changed data pages, because recovery can redo them from the log. One sequential `fsync` of the WAL can commit many concurrent transactions, whereas flushing each changed page means scattered writes.[^pg-wal-intro]

Some of those pages may already be on disk before the commit. Allowing a page modified by an uncommitted transaction to be flushed is a **steal** policy, and letting a transaction commit with modified pages unflushed is **no-force**. Petrov's account is that once uncommitted pages may reach disk, the engine needs a way to undo their effects; ARIES does this with logged undo information.[^petrov-steal] That is not the only way. PostgreSQL's MVCC keeps old row versions, decides visibility from transaction IDs and recorded commit status, and reclaims dead versions later with VACUUM, so it does not need to physically reverse each page change of an aborted transaction.[^pg-vacuum] That description is this lesson's reading of the documentation, not a full account of PostgreSQL's recovery code.

## Four crash points

The figure marks four crash points. Reading them in order shows what recovery decides from the log alone:

- **A**, the WAL flush has not completed: the commit record may or may not be on stable storage, because the operating system or drive may already have written some or all of it. No reply has gone out. After a crash, recovery decides from what it finds. A valid commit record means the transaction is committed and its changes are redone; none means it is not committed and leaves no visible state. Either way the client never saw an answer.
- **B**, after the flush completed but before the reply: the commit is durable and the client saw nothing. A missing acknowledgment does not prove the transaction aborted. Clients that retry blindly need idempotent operations, a point developed in [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).
- **C**, after the reply but before the page write: the data file is behind, and recovery redoes the change.
- **D**, after the page write: replay finds the change already applied.

## Checkpoints bound the replay

Replaying the whole log on every restart would take ever longer. PostgreSQL's documentation says a checkpoint guarantees that data files contain every change logged before a *redo record*, flushes dirty data pages, and writes a checkpoint record. Recovery starts replay from that redo record, and older WAL segments can be recycled unless archiving, a lagging replication slot, or `wal_keep_size` requires them.[^pg-wal-config] Checkpoint I/O is throttled and the database keeps accepting writes meanwhile, so pages dirtied after the redo record are not covered by the guarantee. Replay therefore meets pages that may or may not already hold a change (crash point D), so redo has to be safe on either; the page LSN stored in each PostgreSQL page header is the kind of information an engine can use for that check.[^pg-page] More frequent checkpoints shorten recovery but increase page writes and full-page-image log volume.[^pg-wal-config] Petrov describes fuzzy checkpoints, which do not pause all work.[^petrov-wal] The same boundary matters in [buffer pools and page management](/system/learn/buffer-pools-and-page-management/).

A page write is not atomic either: a crash can leave some sectors written and others not. PostgreSQL logs a full page image the first time a page is modified after a checkpoint, so recovery can restore a partially written page. `full_page_writes` can be turned off only if the file system prevents partial page writes.[^pg-reliability]

## ARIES and PostgreSQL

Petrov uses ARIES as the reference design: an analysis pass, a redo pass, and an undo pass that writes compensation log records, so that a crash during rollback is itself recoverable.[^petrov-aries] That is a published algorithm. It is not a description of PostgreSQL's exact procedure, whose documentation presents crash recovery as replaying WAL from the last checkpoint's redo point.[^pg-wal-config] Use ARIES as vocabulary for the problem, and check an engine's own documentation for what it implements.

## What the guarantee depends on

"Durable" here means "flushed to something that survives the failure you care about." PostgreSQL's reliability chapter lists the layers in between: the operating system's cache, controller caches, and drive caches, some of which are volatile and can ignore flush requests, so the administrator must verify the whole path.[^pg-reliability]

| Configuration | Possible loss after a crash | Corruption risk |
| --- | --- | --- |
| Synchronous commit, flushes honored | None of the acknowledged transactions, for the failures the storage survives | None expected if the storage assumptions hold |
| Asynchronous commit | The last few transactions, up to about three times `wal_writer_delay` | The database recovers to a consistent earlier state[^pg-async] |
| `fsync = off` | Arbitrary | A crash can leave arbitrarily bad corruption[^pg-async] |

The flush call itself can fail: Petrov recounts that on Linux, `fsync` could clear dirty flags after an I/O error and report it only to descriptors open at the time, so a checkpointer could wrongly assume data reached disk.[^petrov-fsync] WAL on the same disk as the data shares one failure domain; it is neither replication nor a backup. Archived WAL plus a base backup supports point-in-time recovery,[^pg-wal-intro] and replication is covered in [replication and the log](/system/learn/replication-and-the-log/). For the broader view see [reads, writes, and commit](/system/learn/reads-writes-and-commit/).

<details class="knowledge-check">
<summary>A transaction commits and its data pages are not flushed. The machine loses power and the disk's volatile write cache held the WAL tail. What happens, and what was the real failure?</summary>

Recovery can only replay the WAL that actually reached stable storage, so the committed transaction may be gone even though the client was told it committed. The failure was the broken assumption that the flush reached durable media, not the WAL design. Disk caches that ignore flush commands, or `fsync` misbehaving, defeat the ordering the rule depends on.

</details>

## Take it with you

The write-ahead rule orders the log flush before the data-page write, while commit waits only for the log. Recovery redoes missing page changes from the log, checkpoints bound the work, and durability holds only as far as the flushes and failure domains underneath it.

## References

[^pg-wal-intro]: PostgreSQL documentation (current docs), "28.3. Write-Ahead Logging (WAL)": changes to data files written only after WAL records are flushed, no need to flush data pages at commit, sequential WAL syncing, one `fsync` possibly committing many transactions, and WAL enabling point-in-time recovery with archiving. https://www.postgresql.org/docs/current/wal-intro.html
[^pg-reliability]: PostgreSQL documentation (current docs), "28.1. Reliability": operating-system, controller, and drive caches, volatile write-back caches including many SSDs, the administrator's responsibility, partial page writes, full-page images logged on the first modification after a checkpoint (the lesson applies WAL ordering: the image must be durable in the WAL before that page's data-file write, not before the in-memory change), and `full_page_writes`. https://www.postgresql.org/docs/current/wal-reliability.html
[^pg-wal-config]: PostgreSQL documentation (current docs), "28.5. WAL Configuration": a checkpoint guarantees data files hold all information written before it, flushes dirty data pages and writes a checkpoint record; recovery starts REDO from the redo record, and changes before that point are guaranteed on disk. Also supports recycling of old WAL, throttled checkpoint I/O, first-modification full-page logging, and retention for archiving, replication slots, and `wal_keep_size`. The statement that writes continue during a checkpoint and later-dirtied pages are not covered is this lesson's inference. https://www.postgresql.org/docs/current/wal-configuration.html
[^pg-vacuum]: PostgreSQL documentation (current docs), "24.1. Routine Vacuuming": an UPDATE or DELETE does not immediately remove the old row version, MVCC visibility depends on transaction IDs, and VACUUM reclaims dead versions; commit status is stored in pg_xact ("Database File Layout," https://www.postgresql.org/docs/current/storage-file-layout.html). Supports the MVCC description only. The contrast with ARIES-style physical undo is this lesson's reading. https://www.postgresql.org/docs/current/routine-vacuuming.html
[^pg-async]: PostgreSQL documentation (current docs), "28.4. Asynchronous Commit": loss of the most recent transactions without corruption, maximum risk window of three times `wal_writer_delay`, and `fsync = off` risking arbitrarily bad corruption. https://www.postgresql.org/docs/current/wal-async-commit.html
[^pg-page]: PostgreSQL documentation (current docs), "66.6. Database Page Layout": the page header's first field is the LSN of the last WAL record for the page. https://www.postgresql.org/docs/current/storage-page-layout.html
[^petrov-wal]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, "Recovery," printed pp. 88–91 (PDF pp. 108–111). Supports the WAL as an append-only log, LSNs, forcing the log in LSN order, a transaction not being committed until the log is forced through its commit record, trimming at checkpoints, and fuzzy checkpoints. Its sentence that operations are logged "before the contents of the associated pages can be modified" is looser than the PostgreSQL rule above, which is about flushing before the page write.
[^petrov-steal]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, printed pp. 91–92 (PDF pp. 111–112). Supports the definitions of steal, no-steal, force, and no-force, redo-only recovery under no-steal, the need for undo information when uncommitted pages may be flushed, and ARIES being steal/no-force.
[^petrov-aries]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, "ARIES," printed pp. 92–93 (PDF pp. 112–113). Supports the analysis, redo, and undo phases and compensation log records.
[^petrov-fsync]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, "PostgreSQL Versus fsync()," printed pp. 88–89 (PDF pp. 108–109). Supports the Linux behavior of clearing dirty flags after failed flushes and reporting errors only to descriptors open at the time.
