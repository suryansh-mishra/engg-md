---
title: "Durability, repair, and corruption"
subtitle: "Durability is a promise about a named set of failures, and detecting corruption is not the same as repairing it."
description: "What durability does and does not promise, the caches between a write and stable media, how checksums detect accidental corruption, why replicas are not backups, and what repair needs: an independent, verified good copy."
readingTime: "8 min"
---

"The data is durable" is incomplete until you say against what. A write that survives a process crash may vanish on power loss, and three copies may disappear together. This lesson asks what the log, flushes, checksums, and replicas from earlier lessons each cover.

## Durability against a named failure

*Designing Data-Intensive Applications* defines durability as the promise that data written by a committed transaction will not be forgotten, even after a hardware fault or crash. On one node that typically means the data reached nonvolatile storage, using `fsync` and a write-ahead log. In a replicated system it may mean the data was copied to a certain number of nodes before the commit is reported. Perfect durability does not exist: if every disk and backup is destroyed together, nothing helps.[^ddia-dur]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/durability-failure-scopes.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/durability-failure-scopes.svg" width="960" height="540" loading="lazy" alt="A five-row table of failures: process crash, OS crash or power loss, one disk or machine lost, rack or zone lost, and silent corruption or operator error. Each row lists what must be true for data to survive and what remains uncovered." />
  </a>
  <figcaption>Each row adds protection and leaves a gap. Claim durability only for the row you have actually covered.</figcaption>
</figure>

Settings decide which row you are in. PostgreSQL's synchronous commit waits for the transaction's WAL to be flushed before reporting success. Asynchronous commit reports success first, so a crash may lose the most recent transactions, though the database recovers to a self-consistent state. The documentation calls this a risk of data loss, not corruption, with a window bounded by the WAL writer's delay.[^pg-async] RocksDB's Basic Operations wiki says each write is by default asynchronous, returning once the data reaches the operating system, so a machine crash may lose the last few updates while a process crash loses nothing. A write with `sync` set to true returns only after the data is pushed to persistent storage.[^rocks-basic] A success reply is therefore evidence for one failure scope, not all of them. Conversely, a missing reply does not show the write failed: the commit may have completed just before the reply was lost.

## Caches between the write and the platter

A write passes through layers that may hold it in volatile memory. PostgreSQL's reliability chapter lists the operating system buffer cache, a disk controller cache that may be write-back, and the drive's own cache. Write-back caches lose their contents on power failure unless battery-backed, and many SSDs have volatile write-back caches and may not honor flush commands by default. The chapter makes it the administrator's responsibility to ensure the storage components keep data intact.[^pg-rel]

Two more hazards sit in these layers. A page write can be torn by power loss, so PostgreSQL logs a full page image the first time a page is modified after a checkpoint. As with any WAL record, the image has to be durable in the log before the data-file write of that page, not before the in-memory modification.[^pg-rel] And `fsync` can mislead: Petrov describes how Linux may clear the dirty flag after an I/O error and reports errors only to descriptors open at the time, and DDIA notes that PostgreSQL used `fsync` incorrectly for over 20 years and that SSDs have been shown to violate flush guarantees.[^petrov-fsync][^ddia-dur2]

## Checksums detect, they do not repair

A checksum or CRC stored with a page lets the reader detect accidental damage. PostgreSQL by default updates a page checksum on every write and verifies it on every read, covering data pages only, not internal structures or temporary files.[^pg-checksum] Petrov notes the limits: simple checksums miss multi-bit corruption, CRCs catch burst errors, and neither resists intentional changes, for which a strong cryptographic hash is needed.[^petrov-cksum] Even a strong hash stored next to the bytes it covers is not authentication, because whoever can change the bytes can change the hash. Authenticity needs a trusted expected digest, or a MAC or signature made with a key the attacker lacks. That last point is this lesson's note.

| Check | Can tell you | Cannot tell you |
| --- | --- | --- |
| Page checksum or CRC | This block probably changed by accident | How to fix it, who wrote it, or whether it is the latest version |
| Replica comparison | Copies disagree | Which copy is right |

A checksum verifies a page against itself, so a stale but internally valid page, such as a lost write, can still pass. That is this lesson's reasoning, not a cited claim. Checks also run only when data is read, so cold data can decay unseen, as DDIA warns.[^ddia-dur2] Where the checksum is computed matters too: if memory is corrupted before it is calculated, every copy verifies the wrong bytes. Xu and Lam note that in-memory corruption is common at scale and recommend verifying checksums across process boundaries.[^xu-check]

## Repair needs an independent good copy

Repair means detecting the bad block, finding another copy, and checking that the copy is the right one before replacing the bad one. A matching checksum is necessary but not sufficient: a stale replica or an older page can be internally valid and still be the wrong version. The source copy has to be verified against the correct version or an authoritative history, such as a log position or version number. The book's object store reads from other failure domains on a checksum mismatch.[^xu-check] If no verified copy remains, detection only tells you what you lost.

That is why replicas are not backups. A replica applies the same writes, so a bad write or a deletion is copied too. DDIA says filesystem errors on one replica can spread to others, and that when corruption has gone undetected for some time, replicas and recent backups may be corrupted, so a historical backup may be needed.[^ddia-dur2] A WAL is not a backup either: it lets one node recover from its own crash and often shares a disk and failure domain with the data.

Repair also interacts with deletion. Cassandra keeps a tombstone for a grace period, `gc_grace_seconds`, so replicas that missed the delete can receive it, and a replica down longer than that may bring deleted data back.[^cass-tomb] [Compaction and amplification](/system/learn/compaction-and-amplification/) covers why tombstone removal depends on replicas as well as files. For replication, see [replication and the log](/system/learn/replication-and-the-log/) and [replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/).

<details class="knowledge-check">
<summary>A team says its data is durable because every write lands on three replicas in the same rack. Name two failures that could still lose it.</summary>

Two failures could still lose it. First, permanent destruction of the rack, such as a fire or flood, takes all three disks together because they share a failure domain. A mere switch failure or power outage would only make the data unavailable until repaired, not lose it. Second, a bad write, an accidental delete, or silent corruption is replicated to all three copies, because replicas are copies, not independent backups. A third case depends on assumptions: if the replicas acknowledged writes from volatile memory without flushing, a power loss to the whole rack can erase writes that were never on stable storage. A durability claim should name which failures it covers, for example "survives the loss of one machine".

</details>

## Take it with you

Durability is always relative to a failure, and a success reply does not say which. Flush settings, hardware caches, and failure domains decide what survives. Checksums detect some accidental corruption but do not repair it or prove authenticity, and repair requires an independent, verified good copy, which a replica is not guaranteed to be.

## References

[^ddia-dur]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 8, "Durability," printed pp. 282–283 (PDF pp. 306–307). Supports the definition of durability, the single-node and replicated meanings, `fsync` and write-ahead logs, checksums for corrupted or incomplete log entries, and the absence of perfect durability.
[^ddia-dur2]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 8, printed p. 283 (PDF p. 307). Supports correlated faults, asynchronous replication losing recent writes, SSDs violating flush guarantees, PostgreSQL's incorrect `fsync` use for over 20 years, filesystem errors spreading between replicas, gradual undetected corruption, replicas and recent backups also being corrupted, and the need for a historical backup.
[^pg-async]: PostgreSQL documentation, "28.4. Asynchronous Commit" (current docs): synchronous commit waits for WAL flush, asynchronous commit risks losing the most recent transactions but not corruption, the risk window of up to three times `wal_writer_delay`, and `fsync = off` risking arbitrary corruption. https://www.postgresql.org/docs/current/wal-async-commit.html
[^pg-rel]: PostgreSQL documentation, "28.1. Reliability" (current docs), read through the section on partial page writes: operating system, controller, and drive caches, write-back versus write-through, battery-backed units, SSDs not honoring flush by default, the administrator's responsibility, and full page images in the WAL (the text says the image is logged on the first modification after a checkpoint; the ordering against the data-file write is the lesson's application of WAL ordering). The remainder of the page was not read. https://www.postgresql.org/docs/current/wal-reliability.html
[^pg-checksum]: PostgreSQL documentation, "28.2. Data Checksums" (current docs): per-page checksums updated on write and verified on read, only data pages protected, and a cluster-wide setting. https://www.postgresql.org/docs/current/checksums.html
[^petrov-cksum]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 3, "Checksumming," printed p. 59 (PDF p. 79). Supports checksums versus CRCs, their detection limits, non-cryptographic hashes not being tamper-resistant, and per-page checksums in the header.
[^petrov-fsync]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, "Recovery," printed pp. 88–89 (PDF pp. 108–109). Supports the checkpoint and `fsync` description and the Linux behavior of clearing dirty flags after I/O errors and reporting errors only to descriptors open at the time of failure.
[^rocks-basic]: RocksDB wiki, "Basic Operations," sections "Synchronous Writes" and "Non-sync Writes": writes are asynchronous by default and return after the data reaches the operating system; a machine crash may lose the last few updates while a process crash loses nothing; `sync = true` returns only after the data reaches persistent storage via `fsync`, `fdatasync`, or `msync`. https://github.com/facebook/rocksdb/wiki/Basic-Operations
[^xu-check]: Xu, A. and Lam, S., *System Design Interview – An Insider's Guide, Volume 2* (ByteByteGo imprint; Byte Code LLC, 2022), Ch. 9, printed pp. 275–276, PDF pp. 277–278 (PDF = printed + 2, verified on each page of this range). Supports in-memory corruption being common at scale, verifying checksums between process boundaries, and reading from other failure domains on a mismatch.
[^cass-tomb]: Apache Cassandra documentation, "Compaction overview": tombstones, zombies, `gc_grace_seconds` with a default of 864000 seconds, and a node down longer than the grace period causing deleted data to reappear. https://cassandra.apache.org/doc/latest/cassandra/managing/operating/compaction/overview.html
