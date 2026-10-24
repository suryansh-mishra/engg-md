---
title: "LSM writes, memtables, and SSTables"
subtitle: "A log-structured merge tree absorbs writes in a sorted in-memory table backed by a log, then flushes it as an immutable sorted file."
description: "The write path of an LSM storage engine: WAL append, memtable insert, memtable switch and flush to an SSTable, why deletes and updates are just new records, how recovery uses the log, and where the durability and backpressure caveats lie."
readingTime: "7 min"
---

A B-tree finds the right page and updates it in place. A **log-structured merge tree** (LSM tree) avoids that random work on the write path. It records each write in a log, holds recent writes in a sorted in-memory table, and periodically writes that table to disk as a new immutable sorted file. The cost is paid later, at read time and in background rewriting.

## The write path

Petrov describes the structure in three parts: a mutable in-memory **memtable**, a **write-ahead log** that protects its contents, and immutable disk-resident tables.[^petrov-lsm] A write follows these steps:

1. Append the record to the WAL.
2. Insert it into the memtable, which keeps entries sorted by key.
3. When the memtable reaches its size limit, switch: it becomes read-only and a fresh memtable, with a fresh log segment, takes new writes.
4. Flush the frozen memtable by writing its sorted contents sequentially into a new file, a **sorted string table**, or SSTable.
5. Once the new SSTable's contents are durable and the engine has durably recorded it as part of the database's current file set, the log section covering that memtable can be discarded.[^petrov-flush][^rocks-wal][^rocks-manifest]

A finished file write is not enough for step 5. If the SSTable bytes were still in a cache, or the engine had not yet recorded the file in its metadata, a crash would leave a log that was already discarded and a file recovery does not know about. RocksDB records state changes, such as adding a flushed file, as version edits in its MANIFEST log, and it does so because file system operations are not atomic.[^rocks-manifest] That ordering is this lesson's reasoning from those descriptions, and other engines may arrange it differently. Where one log is shared by several tables or column families, as in RocksDB, a log file can go only after every memtable with data in it has been flushed, not just the one that triggered the switch.[^rocks-wal]

Because the data is already sorted in memory, creating the file is a sequential write. During the flush, both the flushing memtable and the current one remain readable. Until the flush has completed and been recorded, the only disk copy of that data is in the log.[^petrov-flush]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/lsm-write-path.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/lsm-write-path.svg" width="960" height="540" loading="lazy" alt="Flow from a client put to a WAL append on disk, a memtable insert in memory, a memtable freeze when full, a flush to an immutable SSTable file, and discarding the old WAL segment; with a recovery box describing WAL replay after a crash." />
  </a>
  <figcaption>The log protects what is only in memory. Flushing turns it into a sorted file, and the log segment can go only after that file is durable and recorded in the file metadata.</figcaption>
</figure>

## Memtable and file

The memtable needs ordered iteration and cheap inserts. A skip list is a common choice, which Petrov describes in its own section, though a balanced tree also works.[^petrov-skip] An SSTable is a file of key-value pairs sorted by key. RocksDB's block-based table format lays one out as data blocks holding the sorted pairs, then meta blocks such as the filter, an index block, and a fixed-size footer at the end of the file.[^rocks-table] The next lessons use that structure for reads.

## Updates and deletes are new records

An LSM write does not find and modify older data. An update is a newer record for the same key, and a delete is a **tombstone** record, with redundant records reconciled during reads.[^petrov-flush] Simply deleting the key from the memtable would be wrong: an older disk table might still hold the key, so the old value would come back, or the delete would have no effect. Petrov's example has `k1 = v1` on disk and `k1 = v2` in the memtable. Removing `v2` from the memtable and flushing would bring `v1` back.[^petrov-flush]

## A worked example

Suppose a memtable limit of 64 MiB, which is an assumed figure, and records of about 1 KiB. Each memtable holds about 65,536 records, ignoring per-entry overhead. If clients write 8 MiB/s, the memtable fills every 8 seconds, so a flush starts about every 8 seconds. If a flush takes longer than the next memtable needs to fill, memtables accumulate. *Designing Data-Intensive Applications* notes that many engines, including RocksDB, apply backpressure when writes cannot be written out fast enough.[^ddia-compare] RocksDB's documentation says its write stalls slow or stop *writes*, for example when the number of memtables waiting to flush reaches `max_write_buffer_number`, when level-0 files pile up, or when pending compaction bytes grow too large. Writing threads block unless the caller sets `no_slowdown`, in which case the write returns `Status::Incomplete()`. A stall applies to the whole database even if one column family triggers it. The page does not describe reads being blocked as such, though a backlog raises read amplification and compaction competes for I/O.[^rocks-stall] A high peak write rate can therefore be absorbed for a while, but a sustained rate above the engine's ability to flush and compact cannot.

## Recovery and what durable means

On restart, the engine reads the log and rebuilds the memtable. A crash can leave a partial or corrupt record at the end, and checksums in the log let the engine detect and discard those records. Immutable files help here: if a crash interrupts a flush or merge, the engine can delete the unfinished SSTable and start afresh.[^ddia-memtable]

How durable an acknowledged write is depends on the write's sync setting. RocksDB's Basic Operations wiki says each write is by default asynchronous: it returns after the data has been pushed from the process into the operating system, and the transfer to persistent storage happens later. A crash of just the process loses nothing, but a crash of the machine may lose the last few updates. Setting `sync` to true for a write makes it return only after the data has been pushed to persistent storage, using `fsync`, `fdatasync`, or `msync`.[^rocks-basic] So with the default, a power loss can drop recent acknowledged writes, and with `sync = true` it should not, provided the operating system, drive, and any caches honor the flush. With `manual_wal_flush`, WAL writes sit in an internal buffer until flushed by the user, and a write with `disableWAL` skips the log and can be lost even in a process crash.[^rocks-basic][^rocks-wal] Treat "acknowledged" and "durable" as separate claims, and name the failure and setting.

A WAL here protects a single node against a crash. It is not a replica and not a backup, and sharing a disk with the data gives it the same failure domain. For log-based replication, see [replication and the log](/system/learn/replication-and-the-log/).

<details class="knowledge-check">
<summary>Why can't an LSM engine implement a delete by removing the key from the memtable?</summary>

An older SSTable may still hold a record for the key. If the delete simply removed the memtable entry, a read would find the older record and return a value that was meant to be deleted. The engine instead writes a tombstone as a newer record, so reads see the delete first. The tombstone must stay until nothing older can still hold the key, which the lesson on compaction covers.

</details>

## Take it with you

LSM writes go to a log and a sorted memtable, and full memtables are flushed as immutable SSTables. Deletes and updates are new records, recovery replays the log, and the durability of an acknowledged write depends on the log's flush setting rather than on the structure.

## References

[^petrov-lsm]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 7, printed pp. 130–135 (PDF pp. 150–155). Supports the motivation for immutable structures, the LSM structure of a memtable, a write-ahead log, and disk-resident tables, and the two-component and multicomponent trees.
[^petrov-flush]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 7, printed pp. 135–136 (PDF pp. 155–156). Supports the memtable switch and flush, sequential writing of sorted contents, both memtables staying readable during a flush, the WAL being the only disk copy until the flush completes, trimming the log afterward, reconciliation of redundant records at read time, and the k1/v1/v2 resurrection example.
[^petrov-skip]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 7, "Skiplist," printed pp. 148–150 (PDF pp. 168–170).
[^rocks-wal]: RocksDB wiki, "Write Ahead Log (WAL)": every update goes to the memtable and the WAL, a single WAL captures writes for all column families, default process-crash consistency by flushing the WAL after every user write, WAL deletion once all column families have flushed past its largest sequence number, `DBOptions::manual_wal_flush`, and `WriteOptions::disableWAL`. https://github.com/facebook/rocksdb/wiki/Write-Ahead-Log-(WAL)
[^rocks-manifest]: RocksDB wiki, "MANIFEST": file system operations are not atomic, so RocksDB keeps a transactional log of state changes as version edits in manifest log files and restores the latest consistent state from it on restart. The requirement that the SSTable and its version edit be durable before the log is discarded is this lesson's reasoning. https://github.com/facebook/rocksdb/wiki/MANIFEST
[^rocks-basic]: RocksDB wiki, "Basic Operations," sections "Synchronous Writes" and "Non-sync Writes": writes are asynchronous by default and return after the data reaches the operating system; a machine crash may lose the last few updates while a process crash loses nothing; `sync = true` returns only after the data reaches persistent storage via `fsync`, `fdatasync`, or `msync`; `manual_wal_flush` buffers WAL writes internally; `disableWAL` can lose writes in a process crash. https://github.com/facebook/rocksdb/wiki/Basic-Operations
[^rocks-stall]: RocksDB wiki, "Write Stalls" (read 2026-10-23): stalls are triggered by too many memtables, level-0 files, or pending compaction bytes; writes are slowed or fully stopped; writers block unless `no_slowdown` is set; slowdown and stop triggers are per column family but the stall applies to the whole DB; a backlog increases read amplification. The statement that reads are not blocked by a stall is an inference from the page describing only writes as stalled. https://github.com/facebook/rocksdb/wiki/Write-Stalls
[^rocks-table]: RocksDB wiki, "Rocksdb BlockBasedTable Format": data blocks of sorted pairs, meta blocks including the filter, the index block, and the fixed-size footer. https://github.com/facebook/rocksdb/wiki/Rocksdb-BlockBasedTable-Format
[^ddia-compare]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed p. 129 (PDF p. 153). Supports backpressure when the memtable fills faster than it can be written out, with RocksDB cited as an example.
[^ddia-memtable]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed pp. 120–122 (PDF pp. 144–146). Supports the memtable flushed to an SSTable, a log protecting the memtable, checksums used to detect and discard incomplete log records, and deleting an unfinished SSTable after a crash.
