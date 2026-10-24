---
title: "File versions and sync conflicts"
subtitle: "A stable file ID with immutable versions, plus a save that names its base version, turns lost updates into explicit conflicts."
description: "Model synced files as a stable ID with immutable versions, detect concurrent edits with a base-version check instead of clocks, choose between keeping both copies, merging, or last-write-wins, and handle upload completion and notification lag."
readingTime: "8 min"
---

A sync service keeps the same file on several devices. Edits happen on each one, sometimes while offline, so two devices will eventually change the same file without seeing each other's change. The design question is what the server does when the second save arrives.

## A stable ID with immutable versions

Separate the file from its versions. The **file ID** is stable and carries the name, owner, and sharing. Each save adds an immutable **version** that points to its content, such as a manifest of chunks from [chunking and content addressing](/system/learn/chunking-and-content-addressing/). The file's **head** names the current version. Xu's Drive schema follows this shape: File_version rows are read-only, and the block records belong to a version.[^xu1-schema] Keeping a limit on how many versions are kept bounds the storage cost, and old versions are cheap because they share unchanged chunks.[^xu1-limits]

## When two saves meet

Suppose devices A and B both hold version 3. A saves and the head becomes version 4. B, offline, edited version 3 and now saves. If the server stores whatever arrives last, B's save replaces A's edit and nobody is told. This is a **lost update**.

"Last write wins" depends on timestamps from different machines, so clock skew can pick the wrong winner, and it silently discards one concurrent write.[^ddia-lww] That is lossless only when concurrent updates cannot happen, such as insert-only data with unique keys, where there is nothing to overwrite. Anywhere else it is a lost-update policy: you have decided, explicitly, that dropping one write is acceptable, for example for a setting where the latest choice should win. Do not pick it by default for files. And "concurrent" does not mean "at the same moment." It means neither operation knew about the other, so a save hours later from an offline device can still be concurrent.[^ddia-conc]

The fix is to compare versions, not clocks. Each save carries its **base version**, the version it was edited from. The server updates the head only if the base equals the current head, as one atomic compare-and-update on up-to-date metadata. Otherwise it reports a conflict. Xu's Drive design does this: the first version processed wins, and the later one gets a conflict and is shown both copies to merge or override.[^xu1-conflict] The design also requires strong consistency for metadata.[^xu1-consistency] A check against a lagging replica could miss the newer head and accept a stale save, so see [replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/).

Tagging writes with the version they were based on is also the idea behind Kleppmann's version-number algorithm. A write that carries a version tells the server which state it built on. A write with no version is concurrent with all others and overwrites nothing. In that algorithm the server keeps concurrent values side by side as siblings, and the client merges them.[^ddia-version] S3 offers a related guard for objects: a conditional write with `If-Match` fails if the stored ETag differs, and `If-None-Match` fails if the key already exists.[^s3-cond]

Three details keep that check honest:

- **A conflict may be your own earlier save.** If B's save committed but the reply was lost, B retries with base version 3 while the head is already B's version 4. Give every save a stable client-generated **operation ID** and store it on the version. A retry whose operation ID already produced a version returns that version as success, not a conflict. See [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).
- **Never reuse a head or version identifier.** If a revert moved the head back to version 3, a stale save with base 3 would pass the check against different history (the ABA problem). Record a revert as a new version whose content equals version 3, and never recycle version numbers or file IDs.
- **A delete is a change too.** Record deletion as a tombstone version rather than erasing the file ID. An offline edit based on version 3 that arrives after the tombstone fails the base check, and you then choose to keep the edit as a conflict copy or to restore the file. Silently dropping the edit, or silently resurrecting the file, are both lost-update policies to avoid.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/media/two-device-save-conflict.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/media/two-device-save-conflict.svg" width="960" height="540" loading="lazy" alt="Device A saves with base version 3 and the server moves the head to version 4. Device B, which edited offline, saves with base version 3 and the server rejects it because the head is version 4. Device B then chooses to keep both copies, merge, or save again on top of version 4. Notes explain why overwrite loses data, why versions are compared instead of clocks, and why the check must be atomic on fresh metadata." />
  </a>
  <figcaption>The server never decides by time. It compares the base version a save claims with the head it holds.</figcaption>
</figure>

## Resolving a conflict

| Approach | Use it when | Cost |
| --- | --- | --- |
| Keep both (conflict copy) | Any file, especially opaque binary files | Users must clean up. No data lost. |
| Manual merge | A person can see both sides | Needs interface work. A careless union can resurrect deleted items.[^ddia-siblings] |
| Automatic merge (CRDT or operational transformation) | Structured or text data with a merge rule | A merge function per data type.[^ddia-crdt] |
| Last write wins | Only when updates cannot be concurrent (insert-only with unique keys), or when you explicitly accept losing one write | Silently drops one write.[^ddia-lww] |

A photo or video has no meaningful automatic merge, so keeping both is the safe default. A shared text document may justify merge machinery.

## Finishing a save and telling others

A new version should become the head only after its content is complete and verified. In the Drive upload flow, the version's metadata starts as `pending` and becomes `uploaded` through an upload-completion callback, and a notification then tells other clients.[^xu1-upload] The callback alone is not the guard. The server marks the version `ready` only after it has checked the stored content itself, as in [direct uploads](/system/learn/direct-uploads-signed-urls-and-multipart/), and the head move is one guarded operation: set the head to the new version only if the head still equals the base and the new version is `ready`. A crash before that leaves a pending version that a sweeper must finish or discard, and the head never points at a half-uploaded version.

Other devices learn of the new head through a notification service, which the book builds with long polling.[^xu1-notify] Treat notifications as hints, not the record. They can be lost, delayed, or sent to a device that is offline.

The record is a durable change log per account. A file's own version number cannot answer "what changed in my account since I was last here?", because it only counts that one file's saves. Instead, the metadata store assigns each head change an increasing position in the account's log, in the same transaction that moves the head. A device remembers its cursor and asks for changes after it. Replaying the durable log is correct, and a device that was offline for weeks gets the same answer as one that was online. If the log was trimmed past the device's cursor, send a snapshot of current state matched with a new cursor, and continue from there.[^ddia-cdc] Derived systems that follow a change stream apply changes in the same order but asynchronously, so they lag.[^ddia-cdc] For delivery details, see [polling, SSE, and WebSockets](/system/learn/polling-sse-and-websockets/) and [transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/). The cursor design is this lesson's own composition of those ideas.

Offline operation is just a very long network delay, which is why sync designs must expect old base versions.[^ddia-sync]

<details class="knowledge-check">
<summary>The server resolves two saves by keeping the one with the later device timestamp. B's laptop clock runs 5 minutes fast. What goes wrong, and what is the alternative?</summary>

B's save wins even if A saved after seeing B's earlier state, and A's edit is dropped without any message. Skewed clocks can decide the winner, and the loser is never shown the conflict. Instead, require each save to carry its base version, accept it only if that base equals the current head, and otherwise return a conflict so both copies are kept or merged.

</details>

## Take it with you

Give files a stable ID and immutable versions, and make every save name its base version and a stable operation ID so the server can compare it atomically against the head and recognize its own retries. Never reuse versions, record deletes as tombstones, and keep both copies when you cannot merge. Make a version the head only when it is verified complete, and let devices catch up from a durable per-account change log rather than trusting that every notification arrived.

## References

[^xu1-schema]: Xu, A., *System Design Interview: An Insider's Guide*, 2nd ed. (Volume 1), Ch. 15, "Design Google Drive," PDF pp. 256–257 (the PDF has no printed page numbers). Supports the File, File_version, and block records, with File_version rows read-only.
[^xu1-limits]: Xu, A., *System Design Interview, Volume 1*, Ch. 15, PDF p. 260. Supports limiting the number of stored versions and moving old data to cold storage.
[^ddia-lww]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed., printed pp. 224–225 (PDF pp. 248–249). Supports last write wins silently discarding concurrent writes, its sensitivity to clock skew, and its use being safe when updates are avoided.
[^ddia-conc]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., printed pp. 222–223 and 238 (PDF pp. 246–247 and 262). Supports defining concurrent operations as ones where neither is aware of the other, regardless of wall-clock time.
[^xu1-conflict]: Xu, A., *System Design Interview, Volume 1*, Ch. 15, PDF pp. 251–252. Supports the first processed version winning, the later version receiving a conflict, and both copies being presented to merge or override.
[^xu1-consistency]: Xu, A., *System Design Interview, Volume 1*, Ch. 15, PDF pp. 256–257. Supports the strong-consistency requirement for metadata.
[^ddia-version]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., printed pp. 239–240 (PDF pp. 263–264). Supports the version-number algorithm: writes carrying the version of a prior read, keeping concurrent values as siblings, the client merging them, and a write without a version being concurrent with everything and overwriting nothing. This is a leaderless-replication design, used here for the idea, not as the Drive design.
[^s3-cond]: Amazon Web Services, "How to prevent object overwrites with conditional writes," *Amazon S3 User Guide*, https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html, read for this lesson. A vendor example of conditional writes: `If-None-Match` fails if the key exists, and `If-Match` fails if the ETag does not match.
[^ddia-siblings]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., printed pp. 225–226 (PDF pp. 249–250). Supports manual resolution with siblings and the shopping-cart example where a naive union can bring back removed items.
[^ddia-crdt]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., printed pp. 226–227 (PDF pp. 250–251). Supports automatic merging with CRDTs and operational transformation.
[^xu1-upload]: Xu, A., *System Design Interview, Volume 1*, Ch. 15, PDF pp. 257–258. Supports the pending-to-uploaded metadata status through an upload-completion callback and the follow-up notification.
[^xu1-notify]: Xu, A., *System Design Interview, Volume 1*, Ch. 15, PDF pp. 259–260. Supports the notification service using long polling.
[^ddia-cdc]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., printed pp. 503–504 (PDF pp. 527–528). Supports change data capture, derived systems applying changes in the same order, asynchronous lag, and needing an initial snapshot when history is truncated.
[^ddia-sync]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., printed pp. 220–222 (PDF pp. 244–246). Supports sync engines and treating offline operation as a very large network delay.
