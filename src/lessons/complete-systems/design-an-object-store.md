---
title: "Design an object store"
subtitle: "An object is bytes plus a metadata row: the bytes are made durable first, a replicated metadata commit publishes them, and everything not published is garbage that must not race a live upload."
description: "A bounded S3-like object store design: locally durable bytes with a mapping, ordered metadata publication, retries after an unknown outcome, erasure-code parameters and the placement assumptions they depend on, why replica acks and valid checksums do not prove the current version, and safe compaction and orphan garbage collection."
readingTime: "14 min"
---

An object store is easy to describe: `PUT` bytes under a key, `GET` them back. It is hard to get right because two separate things must agree. The bytes live on data nodes. The fact that a key now refers to those bytes lives in a metadata service. Most of the interesting failures are a disagreement between the two.

## Scope and invariants

Assume buckets and keys, objects from a few bytes up to a few GB via multipart, and a few flavors of failure: a process crash, a disk loss, a rack loss. Numbers below are illustrative, not measurements of any real service.[^xu2-s3]

Invariants:

1. A key resolves only to a version whose bytes are stored durably on enough nodes to survive the failures the design promises.
2. **Publication is atomic:** the metadata commit is the moment an object becomes visible, and nothing is visible before it.
3. An acknowledged `PUT` stays readable through the stated failures.
4. A `GET` returns bytes that match the checksum recorded for the version the metadata named.
5. Space is reclaimed only when no reader or upload could still need it.

Access patterns: `PUT`, `GET`, `DELETE`, `LIST` by prefix, multipart upload, and background repair, compaction, and garbage collection.

## Minimal topology

Gateways authenticate and orchestrate. A **metadata store** holds the bucket and object rows, sharded by a hash of `(bucket, key)` and replicated for fault tolerance. A **placement service** picks data nodes. **Data nodes** hold bytes. Xu's design separates metadata from data in just this way and keeps placement in a small consensus-replicated cluster.[^xu2-s3]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-platform-object-store-publish.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-platform-object-store-publish.svg" width="960" height="540" loading="lazy" alt="Write sequence for an object store: bytes become durable on data nodes, a replicated metadata commit publishes the object, and the crash windows around that commit are labeled. A strip below shows compaction retaining old files until readers drain." />
  </a>
  <figcaption>Figure 1. Bytes first, then one replicated metadata commit. The labeled crash windows show what each failure leaves behind, and the strip shows compaction keeping old files for readers.</figcaption>
</figure>

## The write path and what each step proves

1. The gateway generates a unique `object_id` and the client's request carries a `client_token`.
2. The gateway streams the bytes to data nodes. Each node appends them to a file and computes a checksum. The node's acknowledgment must cover **both** the bytes and the local mapping `(object_id) -> (file, offset, size)`: either both are flushed before it replies, or the mapping can be rebuilt after a crash by scanning self-describing records (each record carries its `object_id`, size, and checksum in a header). If a node acked after the bytes alone and lost the mapping in a crash, the bytes would exist and be unfindable. Xu describes small objects packed by appending into larger files, with the mapping kept in a per-node store.[^xu2-s3]
3. The gateway waits for the durable-write condition (below).
4. The gateway commits one metadata row: `(bucket, key) -> version, object_id, size, checksum, placement`, together with a durable operation record for the `client_token` (see below), inside a transaction that first locks the key's persistent slot. The metadata store replicates that commit using a consensus protocol. This commit is the **publication point**.
5. Only now does the gateway answer the client.

Be exact about "durable". An acknowledgment from a data node means whatever your node promises: bytes in a page cache are not bytes on disk. If you want a crash-safe claim, the node must flush before replying, and you must say so. A node-local acknowledgment also says nothing about whether other nodes or the metadata row exist. Xu's replication examples show a choice of how many replicas respond before the ack: all three, or the primary alone, and he labels the first the strongest consistency and the others eventually consistent.[^xu2-s3] Treat that as a statement about **durability policy**: how many copies exist when the client is told success. It does not say what a reader sees. Read visibility is decided at the metadata row, as the next section explains, and a policy that waits for all replicas can still serve a stale read if reads are not ordered against writes.

### Why replica acks do not give linearizability

A linearizable store behaves as if each key had one copy: once a read returns a new value, every later read returns it too, until some later write or delete changes the key.[^ddia-linear] Acks from data replicas do not provide that. Which version a key names is decided by the metadata row, so reads must go through the same serialization point as writes. A leader that serves reads from its own state must know it is still the current-term leader, by confirming with a quorum on the read, by reading through the log, or by holding a lease that is valid under a stated clock bound. A node that merely believes it is leader, or any one quorum read, is not enough. Quorum overlap alone is also not enough: a failed write that reached one replica can be returned by one quorum read and missed by the next.[^petrov-quorum] Asynchronous follower replication can lose an acknowledged write if the leader is lost.[^ddia-async] Real S3 documents strong read-after-write for a single key, which your design must earn the same way.[^s3-consistency]

## Unknown outcomes and retries

The client times out after step 4 and does not know whether the key changed. A retry has to be recognized. Storing the `client_token` on the current metadata row is not enough. Suppose request A (token `tA`) commits `v1`, then another writer commits `v2` with token `tB`. The row now holds `tB`. A late retry of A finds no `tA` on the row and overwrites `v2` with A's bytes, losing a newer write. So keep a **durable operation record** keyed by `(bucket, key, token)`, separate from the head: the request fingerprint (a hash of the key, size, checksum, and preconditions) and the result (`v1`). A retry finds the record and returns `v1` without applying anything. A token reused with a different fingerprint is rejected.

Records cannot be kept forever, and once one is pruned, an old opaque token looks the same as a new one. So the token carries its own limit. `begin_put` returns a token the gateway signs: an HMAC over `(bucket, key, op_id, expires_at)`, where `op_id` is a fresh random operation id. Without `op_id`, two `begin_put` calls for the same key and expiry could return the same token and be mistaken for one request. Admission rejects a bad signature or an expired token before any work.

Expiry is an **admission cutoff**, not a promise about when a commit lands. Every key has a persistent **key slot** row under `UNIQUE(bucket, key)`, created with `INSERT ... ON CONFLICT DO NOTHING` (the first `PUT` creates it, and everyone else's insert is a no-op). The slot holds the head pointer, and it is kept after a logical delete, where the head just points at a delete marker, so a lock on it always exists. The commit transaction then runs `SELECT ... FOR UPDATE` on that slot. A lock on a row that does not exist cannot serialize anything, which is why the slot comes first. Only after the lock is held does it read the metadata store's clock and refuse a token past `expires_at`. A lock wait, a slow replication round, or a delayed commit can still finish after that reading, so operation records are kept until `expires_at` plus the longest admitted transaction time, the longest in-flight retry, and a clock margin. After that point a pruned record always belongs to a token that admission would refuse.

Duplicate tokens must serialize before the head is overwritten, or two retries of one request could both write. Because every request for the key, whatever its `op_id`, takes the same slot lock, the first `PUT` and all its retries run one at a time. With the lock held, the commit looks up `(bucket, key, op_id)` as a fresh statement and, under READ COMMITTED, sees the first request's committed record. A repeatable-read snapshot taken before the wait could miss it, so that level needs a different design. A request that finds no record applies the new head and inserts the operation record in the same transaction, and one that finds a record returns its result.

For an expired token the answer is an explicit "outcome unknown". Reading the key does not settle it: if the original commit was later overwritten, the current version shows nothing about it. A client that wants to try again makes a deliberate new mutation with a fresh token, and attaches a precondition such as an expected version or S3's `If-None-Match` on `PutObject` and `CompleteMultipartUpload` for create-only,[^s3-multipart] so the new write fails if state has changed. A blind retry with a new token does not recover the earlier history. Without a token, an identical unversioned `PUT` retry is harmless only if no other write intervened. If one did, it overwrites it. See [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) and [Errors and retry contracts](/system/learn/errors-and-retry-contracts/).

Multipart uploads add a trap. Parts can be sent in any order, re-uploading a part number overwrites it, and the complete request must list part numbers and ETags. A complete call can succeed even after another request deleted the key.[^s3-multipart] The completion is the publication point, so apply the same metadata commit rules to it.

## Erasure coding: parameters and assumptions

Three full copies cost 200% extra storage. A 4+2 erasure code splits an object into 4 data chunks, computes 2 parities, and can rebuild from losses of any two of the six pieces, for 50% extra. An 8+4 code does the same with 12 pieces and tolerates 4 lost.[^xu2-s3] "Any k of n pieces rebuild the object" is the property of an MDS (maximum distance separable) code such as Reed-Solomon. The Xu pages state the tolerance, and the MDS term is general coding theory I am adding.

Two assumptions carry the whole claim:

- **Placement.** The tolerance counts lost *pieces*, so it holds only if failures take out at most `n - k` pieces. Put pieces in different failure domains: Xu spreads the 12 chunks of an 8+4 setup across 12 failure domains.[^xu2-s3] Put three of six pieces of a 4+2 object in one rack and a rack failure loses the object.
- **Publication rule.** Choose how many pieces must be confirmed durable before commit. At acknowledgment the object tolerates `confirmed - k` further piece losses, not `n - k`: the full `n - k` margin exists only once all `n` pieces are stored. A rule such as `k + 1` of `n` (5 of 6 for 4+2) is an example policy, not Xu's. It commits with a margin of one more lost piece and schedules repair for the missing one. Also separate "lost" from "unavailable". A rack that is down for a few minutes makes its pieces unavailable, so reads need other pieces or must wait, but the bytes on its disks are not gone. Count a piece as lost, and trigger repair, by a stated policy such as a timeout.

Degraded reads and repair need `k` pieces fetched and recomputed, so erasure coding costs CPU and network that replication does not. Small objects are poor candidates; see [Durability, repair, and corruption](/system/learn/durability-repair-and-corruption/).

## A valid checksum is not the current version

Xu verifies checksums between process boundaries and can read the data from another failure domain when a copy fails verification.[^xu2-s3] That detects corruption of bytes. It does not tell you the bytes are what the key currently means. A stale replica, a deleted version, or an old object under a reused `object_id` can all verify. So a read resolves the key in metadata first, gets `(object_id, checksum)` from that row, and compares the bytes against the **metadata's** checksum, not one the node reports about itself.

## Compaction and orphan garbage collection

Appending small objects into large files means deletes leave holes. Compaction copies live objects into a new file, skipping deleted ones, and then updates the mapping, which Xu suggests wrapping in a database transaction.[^xu2-s3] The book does not discuss what happens to the old file or to readers, which I add as my own reasoning: a `GET` that resolved the old mapping may still be reading the old file. Delete it only after the mapping switch and after in-flight readers have drained (a lease or reference count), or make the read retry-safe so a "file not found" re-resolves the mapping and tries once more.

Orphans are bytes with no metadata row, such as an upload that died before step 4 and abandoned multipart parts. They look identical to bytes whose commit is a few milliseconds away. Checking age, re-checking the metadata, and delaying between mark and sweep all narrow the window, but none closes it: a publisher can still commit right after the collector's check and before its delete. Closing it needs one authoritative record that both sides compare-and-set:

1. Every upload has an `uploads` row `(upload_id, state, expires_at)` with state `active`, `published`, or `deleting`. Data nodes write pieces under the `upload_id`, and an `upload_id` is never reused.
2. **Publishing** is one metadata transaction that requires `uploads.state='active'` and an unexpired `expires_at`, writes the object row, and sets the upload to `published`. A publisher whose upload is `deleting` or expired fails and the client restarts with a new upload.
3. **The collector** moves an upload from `active` to `deleting` with a conditional update, only when `expires_at` has passed. It deletes pieces only if that update succeeded, and never touches a `published` upload, so referenced versions are excluded. Whoever commits first wins, so there is no check-then-act gap and no resurrection of deleted pieces.
4. The `deleting` state stops late **publication**. It cannot stop a data write that is already in flight and finishes after the cleanup. That write only leaves an orphan piece that no row names. So bound the transfer time, repeat the cleanup after the longest write a node will accept, and because upload ids are not reused the late piece can never be mistaken for a new upload's data.
5. The time delay is a safety margin, not the safety argument. It is valid only because the upload lifetime is bounded and enforced: publishing refuses after `expires_at`, and long uploads must renew the row.

Readers are protected the same way: a delete or overwrite of an object makes its pieces collectible only after a retention period that outlives any read lease, or after the references drop to zero. Incomplete multipart uploads persist, and are billed, until completed or aborted, which is why S3 offers a lifecycle rule to abort them.[^s3-multipart]

## Worked trace

1. `PUT photos/a.jpg`, token `t9`. Bytes go to six nodes as 4+2 pieces in six racks. Node 5 crashes after its piece landed but before replying.
2. Five nodes reply that bytes and mapping are durable. The policy `k+1 = 5` is met, so the object tolerates one more lost piece until repair. The metadata shard commits `(photos/a.jpg) -> v1, obj 7f, placement [n1..n6]` and the operation record for `t9` by majority, marking piece 5 as needing repair.
3. The gateway crashes before replying. Meanwhile another client commits `photos/a.jpg` as `v2` with token `t10`, so the row no longer mentions `t9`. The first client retries with `t9`, which has not expired. The shard finds the operation record for `t9` and returns `v1`. It does not overwrite `v2`.
4. A repair job rebuilds piece 5 from any four pieces on a new node in another rack. A rack that went offline for ten minutes is treated as unavailable, not lost, so no repair starts for it.
5. Separately, a `PUT` of `b.jpg` died after the pieces were durable but before step 4. Its `uploads` row expires. The collector's conditional update moves it to `deleting`, and the pieces are deleted. A late publish for that upload would fail because the state is no longer `active`. A piece still in flight when the delete ran would be removed by the repeated cleanup after the longest allowed transfer.

## Alternatives and tradeoffs

- **Three-way replication** gives simpler reads and repair at 200% overhead. It suits hot or small objects.
- **Erasure coding across many failure domains** gives better storage efficiency, and costs CPU, network, and operational complexity.
- **Metadata in a SQL or key-value database** is simpler than a custom consensus layer if its failure behavior matches your invariants.

<details class="knowledge-check">
<summary>The collector finds object <code>7f</code> older than the longest allowed upload plus a margin, re-checks that no metadata row exists, waits a minute after marking it, and deletes. A slow client's publish commits just after the re-check. What went wrong, and what is the fix?</summary>

Age, a re-check, and a delay still leave a check-then-act gap: the publisher can commit after the check and before the delete, so the collector deletes pieces a new row now names. The fix is one authoritative `uploads` record that both sides compare-and-set. The collector moves `active` to `deleting` only once the upload has expired, and deletes only if that update succeeded. Publishing requires `active` and unexpired, so a publisher that loses the race fails and restarts. The delay is a margin, valid only because the upload lifetime is bounded and enforced.

</details>

**Takeaway:** make bytes and mapping durable on enough nodes first, then publish with one replicated metadata commit that also records the operation, under a server-signed token with an expiry, for retries. Treat anything unpublished as garbage only through a compare-and-set on one upload record, with a bounded, enforced lifetime. Replica acks, valid checksums, and erasure-code math each prove one narrow thing, and none of them proves that a key's current version is the one you are about to return.

## References

[^xu2-s3]: Alex Xu and Sahn Lam, *System Design Interview, Volume 2*, ch. 9, "S3-like Object Storage," scanned PDF, printed pp. 253-289 (for this chapter, PDF = printed + 2). Used for: separate metadata and data stores (printed pp. 257-258); data persistence flow and the three acknowledgment options, with options 2 and 3 called eventually consistent (printed pp. 266-267, PDF pp. 268-269); packing small objects with a per-node mapping (printed pp. 267-269); durability and failure domains (printed pp. 270-271); 4+2 and 8+4 erasure coding with 50% overhead and 12 chunks across 12 failure domains (printed pp. 271-274, PDF pp. 273-276); checksums (printed pp. 275-276); garbage collection and compaction (printed pp. 284-285, PDF pp. 286-287). Pagination in this scan is variable across chapters; the numbers were read from OCR of the scan.
[^ddia-linear]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 10, "What Makes a System Linearizable?" printed pp. 404-405 (PDF pp. 428-429; PDF = printed + 24). After any read returns the new value, all following reads must return it too.
[^ddia-async]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 6, "Synchronous Versus Asynchronous Replication," printed pp. 200-201 (PDF pp. 224-225). In a fully asynchronous setup an acknowledged write that has not reached followers is lost if the leader is lost and not recoverable.
[^petrov-quorum]: Alex Petrov, *Database Internals* (O'Reilly, 2019), ch. 11, "Tunable Consistency" and "Quorums," printed pp. 235-236 (PDF pp. 255-256; PDF = printed + 20). R + W > N guarantees overlap, but quorum reads and writes do not guarantee monotonic reads after a partially failed write.
[^s3-multipart]: Amazon Web Services, ["Uploading and copying objects using multipart upload,"](https://docs.aws.amazon.com/AmazonS3/latest/userguide/mpuoverview.html), ["Add preconditions to S3 operations with conditional requests,"](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html), and ["Configuring a bucket lifecycle configuration to delete incomplete multipart uploads,"](https://docs.aws.amazon.com/AmazonS3/latest/userguide/mpu-abort-incomplete-mpu-lifecycle-config.html), Amazon S3 User Guide, retrieved 2026-10-23. Parts can arrive in any order and a repeated part number overwrites; the completion request lists parts and ETags; a complete call can succeed after the key was deleted; incomplete uploads persist until completed or aborted; `If-None-Match` is supported on `PutObject` and `CompleteMultipartUpload`.
[^s3-consistency]: Amazon Web Services, ["What is Amazon S3?"](https://docs.aws.amazon.com/AmazonS3/latest/userguide/Welcome.html) (Amazon S3 data consistency model), Amazon S3 User Guide, retrieved 2026-10-23. S3 documents strong read-after-write consistency for `PUT` and `DELETE`, atomic single-key updates with no cross-key atomicity, and no object locking for concurrent writers.
