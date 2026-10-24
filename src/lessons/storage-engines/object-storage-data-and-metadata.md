---
title: "Object storage: data and metadata"
subtitle: "An object store keeps immutable bytes and mutable names in separate systems, so correctness depends on how the two are ordered, replicated, and cleaned up."
description: "How an S3-like object store separates a data store from a metadata store, packs small objects into large files with an offset mapping, uses replication or erasure coding across failure domains, and handles orphans and garbage collection."
readingTime: "9 min"
---

A filesystem keeps a file's name and its bytes tied together through an inode. An object store splits those apart at a much larger scale: names and attributes live in one system, and immutable bytes live in another. Everything difficult about the design comes from keeping the two consistent.

## Two stores, two jobs

Xu and Lam's S3-like design borrows the UNIX filesystem split. A **metadata store** plays the inode, mapping an object name to an object ID. A **data store** plays the disk, holding bytes addressed only by that ID. Objects are immutable, so the data store holds immutable data and the metadata store mutable data, and each can be optimized separately.[^xu-split]

An upload touches both. The API service sends the payload to the data store, which persists it and returns a UUID, and then creates a metadata entry with the object name, bucket, and UUID. A download looks up the UUID by name, then fetches bytes by UUID.[^xu-flow]

## Packing small objects

One file per small object wastes space, because a file under 4 KB still uses a whole block, and it can exhaust a node's inodes. The book instead appends many small objects to one large read-write file, like a write-ahead log. At a threshold of a few gigabytes the file becomes read-only and a new one starts. Writes to the active file must be serialized, and one file per core is the suggested fix for the bottleneck.[^xu-pack]

Each data node keeps an `object_mapping` table of object ID, file name, start offset, and size, in a small relational database (the book picks SQLite) because the mapping is local to the node and the access pattern is write once, read many.[^xu-map] A read therefore does two lookups through two different "metadata" tables: names to UUIDs globally, and UUIDs to byte ranges per node.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/object-packing-and-metadata-flow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/object-packing-and-metadata-flow.svg" width="960" height="540" loading="lazy" alt="Upload flow: the API service sends bytes to a data node that appends to a read-write file, replicates to two secondaries, inserts a mapping row, and returns a UUID; the API service then inserts a name-to-UUID row in the metadata store. Below: what a crash after each step leaves behind, the rule to make bytes durable before pointers, and the separate failure domains." />
  </a>
  <figcaption>Three durable writes make one upload. Where a crash lands between them decides what is left to clean up.</figcaption>
</figure>

## What a crash between writes leaves behind

The book describes the steps but not what happens if a node dies partway through. This is the lesson's own analysis, to be confirmed against any real implementation.

- Bytes written, no mapping row yet: no index entry reaches the bytes. If the upload is dead they are garbage that only a scan or file compaction can reclaim, but while it is still running they look identical, so cleanup has to tell the two apart.
- Mapping row written, no metadata row: the object has a UUID but no name leads to it. It is an orphan.
- The reverse order, a metadata row pointing at bytes that never became durable, yields a name that resolves to nothing. That is the harmful case, so bytes and the mapping needed to find them should be durable before the name appears.

"Durable" is scoped here too. An append sitting in an operating-system buffer, or an uncommitted mapping insert, does not survive power loss, and only the failures covered by a flush or by replication to other failure domains are protected. Whether the append and the mapping update must be atomic together is a design choice the source leaves open. Related ordering questions appear in [WAL and crash recovery](/system/learn/wal-and-crash-recovery/). A client that times out cannot conclude nothing was stored; see [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

## Replication, erasure coding, and failure domains

The book keeps three copies: a primary copies to two secondaries. It describes replying after all three have stored the data as strongly consistent among the data nodes, at the cost of waiting for the slowest replica, and replying after the primary alone as lowest latency and weakest guarantee, since losing the primary before it copies loses the only copy.[^xu-persist] Read the first option as a durability and replica-agreement choice. A success reply then means three nodes stored the bytes, which protects against losing one or two nodes if each node's write was actually flushed. It does not by itself give linearizable reads for the whole store, which also depends on the metadata store and how reads are routed. Those are separate questions.

For a rough estimate the book assumes a 0.81% annual drive failure rate. All three copies failing has probability 0.0081³, about 5.3 × 10⁻⁷, so survival is about 0.9999995, which the book rounds to six nines and calls very rough.[^xu-dur] The arithmetic assumes independent failures and ignores how fast lost copies are re-created. Shared racks, power, or bugs break independence, which is why the book spreads copies across failure domains such as node, rack, and availability zone.[^xu-dur]

**Erasure coding** splits data into chunks and adds parity so lost chunks can be rebuilt. With 4 data chunks and 2 parity chunks, overhead is 50%, against 200% for three full copies. The cost is more complexity and compute, and slower reads when chunks are missing.[^xu-ec] The book says that to read an object under (8+4) coding, the data router reads from at least 8 healthy nodes, where replication reads one healthy copy. That describes reconstructing a whole object. In the book's layout the data chunks are stored as they are, so by this lesson's note a small range read that lies inside one data chunk could read just that chunk while it is healthy.

| | 3-way replication | 4 + 2 erasure coding |
| --- | --- | --- |
| Storage overhead | 200% | 50% |
| Losses tolerated | 2 copies | any 2 chunks, for a code where any 4 of 6 chunks suffice |
| Whole-object read | One healthy copy | At least 4 chunks |

"Any 2 chunks" assumes a code with the property that any 4 of the 6 chunks can rebuild the data, such as a Reed–Solomon code. The book states the property for 8+4 and shows a 4+2 layout, and the 4+2 tolerance of 2 is this lesson's inference. It is real only if the pieces sit in distinct failure domains: six chunks on one rack disappear with that rack.[^xu-ec]

## Verification and cleanup

The book appends a checksum to each object and a file-level checksum before a file becomes read-only, and on a mismatch reads from other failure domains.[^xu-check] That detects accidental corruption. It does not show who wrote the data, and the book's list that includes HMAC blurs integrity with authentication. See [durability, repair, and corruption](/system/learn/durability-repair-and-corruption/).

**Garbage collection** reclaims lazily deleted objects, orphans such as half-finished uploads, and corrupted data. The book's compaction copies live objects into a new file, then updates the mapping table, preferably in one transaction.[^xu-gc] Two hazards follow, and the book does not address either, so both are this lesson's reasoning:

- **Old file versus in-flight readers.** A committed mapping transaction is not enough to delete the old file. A reader that fetched the old offsets before the commit may still be reading, so the old file must be kept until such readers have drained or are otherwise protected, or readers must be able to re-resolve the mapping and retry after a miss.
- **Orphan cleanup versus active uploads.** Bytes that are written but not yet mapped or named look exactly like an orphan while an upload is still running. A collector that deletes them can destroy a live upload, so it needs a record of in-flight uploads or a retention period, coordinated with the writers.

It is the same rewrite-live-data pattern as [compaction and amplification](/system/learn/compaction-and-amplification/) and the append-only idea of [Bitcask](/system/learn/append-only-storage-and-bitcask/).

<details class="knowledge-check">
<summary>A data node dies after appending an object to its file and before inserting the mapping row. The client never got a reply. What is the state, and what should the client do?</summary>

The bytes may be on disk and even replicated, but no mapping row reaches them and no metadata row names them, so the object is not readable and the bytes are garbage. The client cannot take the missing reply as proof of failure in general, since in other interleavings the upload may have completed. It should check or retry, ideally with a client-chosen key or idempotency token so a retry cannot create two visible objects, and garbage collection must eventually reclaim the unreferenced bytes.

</details>

## Take it with you

Separating immutable bytes from mutable names makes each easier to scale, but it turns every write into several durable steps that can stop partway. Make bytes durable before pointers, name the failure domain of each copy, and plan for orphans and garbage collection. Replication and erasure coding trade overhead and read cost, and a durability number depends on its independence assumptions.

## References

[^xu-split]: Xu, A. and Lam, S., *System Design Interview – An Insider's Guide, Volume 2* (ByteByteGo imprint; Byte Code LLC, 2022), Ch. 9, "S3-like Object Storage," printed pp. 257–258, PDF pp. 259–260. Supports object immutability, the inode analogy, and the separation into an immutable data store and a mutable metadata store.
[^xu-flow]: Xu, A. and Lam, S., *System Design Interview, Volume 2*, Ch. 9, printed pp. 260–262, PDF pp. 262–264. Supports the upload flow of persisting bytes to get a UUID and then creating a metadata entry, and the download flow of name to UUID to bytes.
[^xu-pack]: Xu, A. and Lam, S., *System Design Interview, Volume 2*, Ch. 9, printed pp. 267–268, PDF pp. 269–270. Supports the small-file block and inode problems, merging small objects into a read-write file that becomes read-only, serialized writes, and per-core files.
[^xu-map]: Xu, A. and Lam, S., *System Design Interview, Volume 2*, Ch. 9, printed pp. 268–270, PDF pp. 270–272. Supports the `object_mapping` fields, per-node SQLite, and the updated persistence flow.
[^xu-persist]: Xu, A. and Lam, S., *System Design Interview, Volume 2*, Ch. 9, printed pp. 266–267, PDF pp. 268–269. Supports the primary replicating to two secondaries and the three acknowledgment options with their consistency and latency trade-offs. The book calls the all-replicas option strongly consistent among data nodes; the lesson limits that to replica agreement on the data write and does not extend it to linearizability of the whole store.
[^xu-dur]: Xu, A. and Lam, S., *System Design Interview, Volume 2*, Ch. 9, printed pp. 270–271, PDF pp. 272–273. Supports the 0.81% annual failure rate assumption, the three-copy estimate described as very rough, failure domains at node, rack, and availability zone level, and replication across zones. The independence and repair-time caveats are this lesson's.
[^xu-ec]: Xu, A. and Lam, S., *System Design Interview, Volume 2*, Ch. 9, printed pp. 271–274, PDF pp. 273–276. Supports 4+2 and 8+4 erasure coding, the 8+4 claim of reconstruction with at most 4 nodes down (the 4+2 tolerance of 2 follows the same logic and is this lesson's inference), chunks across failure domains, reading from at least the data-chunk count of nodes, and the 50% versus 200% overhead. The need for an MDS-style code to claim any-2 tolerance, and the possibility of reading a single healthy data chunk for a range inside it, are this lesson's notes and not stated in the book.
[^xu-check]: Xu, A. and Lam, S., *System Design Interview, Volume 2*, Ch. 9, printed pp. 275–276, PDF pp. 277–278. Supports per-object and per-file checksums and reading from other failure domains on a mismatch.
[^xu-gc]: Xu, A. and Lam, S., *System Design Interview, Volume 2*, Ch. 9, printed p. 284, PDF p. 286. Supports the three kinds of garbage and compaction that copies live objects to a new file and then updates the mapping, ideally in a transaction. The hazards of deleting an old file while readers still hold old offsets, and of collecting unpublished uploads as orphans, are this lesson's reasoning, not the book's.
