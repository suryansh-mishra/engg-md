---
title: "Design a file sync service"
subtitle: "A synced file is an identity with a chain of versions: every commit names the version it was based on, and a stale base is a conflict, not an overwrite."
description: "A bounded file sync design: a stable file ID separate from path and content hash, commits with a base-version precondition, resumable chunk upload with server-side integrity checks, authorization and privacy limits on deduplication, and policies for conflicts and for delete versus concurrent update."
readingTime: "13 min"
---

Sync looks like "copy the newest file everywhere". Two devices that edit the same file offline show why that is not enough. If "newest" decides, one person's work disappears without a trace. The design question is how the server learns that an edit was made against an old version.

## Scope and invariants

Assume users keep folders on several devices, devices go offline, and files can be large. Illustrative limits: files up to a few GB, chunks of a few MB, a handful of devices per user.[^xu1-drive]

Invariants:

1. A committed version is never silently replaced. Every change either extends the version it was based on or is reported as a conflict.
2. A version references only chunks that exist on the server and whose content hash the server verified itself.
3. A chunk hash is not a permission. Knowing a hash, or having bytes that match one, does not grant access to someone else's data.
4. A delete is an ordinary version, so it can be ordered against concurrent edits.
5. A device that has uploaded changes can recover after a crash without uploading everything again.

Access patterns: `upload(file, base_version, chunks)`, `list_changes(since)`, `download(file, version)`, and `rename`, `move`, `delete`. See [Requirements and invariants](/system/learn/requirements-and-invariants/).

## Three different identities

Keep these separate. They answer different questions.

| Identity | Answers | Changes when |
| --- | --- | --- |
| `file_id` (server-assigned, stable) | Which file is this? | Never |
| `path` (a field on the file) | Where does the user see it? | Rename or move |
| chunk or content hash | Which bytes are these? | Any content change |

Make rename a metadata update on the same `file_id`. If sync identified files by hash, a rename and an edit made on two devices would look like two unrelated files. If it identified them by path, a rename would look like a delete plus a create and would lose history. Two files with identical bytes have different `file_id`s and may belong to different owners. Xu's design has the same split: a `File` row, read-only `File_version` rows, and `Block` rows keyed by version and order.[^xu1-drive]

## Minimal topology

A client with a local database of `(file_id, path, base_version, chunk list)`, an API and metadata database that is the authority for file and version rows, a block store, and a change feed devices poll or hold open. The metadata store must offer a single-row compare-and-set; Xu picks a relational database to get strong consistency for this part.[^xu1-drive]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-platform-file-sync-version-conflict.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-platform-file-sync-version-conflict.svg" width="960" height="540" loading="lazy" alt="Two devices commit from the same base version: the first commit extends the chain, the second gets a conflict and keeps its uploaded chunks in a conflicted copy." />
  </a>
  <figcaption>Figure 1. Two devices commit from the same base version. The first extends the chain; the second gets a conflict and keeps its uploaded chunks in a conflicted copy.</figcaption>
</figure>

## Commit with a precondition

Each file has a `head_version`. A commit sends `file_id`, `base_version`, the mutation (kind, path or new parent, delete flag, and chunk list), and a client-generated `commit_id`. The server runs one transaction, always taking locks in the same order: file row, then chunk rows, then the account row.

1. **Lock the file row.** `SELECT head_version FROM files WHERE file_id = :id FOR UPDATE`. Everything below happens while this lock is held, so two requests for one file run one at a time.
2. **Look up the commit.** A `commits` table has a unique key `(file_id, commit_id)` and stores a fingerprint of the **whole mutation** and the resulting version. The fingerprint covers `kind`, `path` or new parent (for rename and move), the delete flag, `base_version`, and the ordered chunk list. If the row exists and the fingerprint matches, return the stored result. If the fingerprint differs, reject the request: the id was reused for a different mutation.
3. **Check and advance.** If `head_version = :base`, set `head_version = head_version + 1`, insert the new read-only version row, increment the reference count on each chunk row (next section), insert the `commits` row, and insert the change-feed row, all in the same transaction. Otherwise return a conflict that includes the current head.

The lock in step 1 and its place before step 2 matter. Suppose the laptop's commit succeeds but its reply is lost. It retries with `base=7`, and the head is now 8. A compare-and-set alone would report a conflict, so the client would be told its own successful commit lost to someone else and would save a conflicted copy of its own change. Looking up the `commit_id` first returns `v8`. But a lookup that runs without the lock has its own race. A retry that overlaps the original can read "no `commits` row" before the original commits, then wait on the head update, find the head moved to 8, and return a conflict. The unique key never helps, because the loser never reaches the insert. Taking the file row lock first makes the retry wait, and when it runs it finds the committed `commits` row. This needs READ COMMITTED, the default in PostgreSQL: the lookup in step 2 is a new statement after the lock is granted, so it sees the original's committed row. In a repeatable-read or snapshot transaction the snapshot is fixed before the wait, so the lookup can still miss the original's ledger row even after waiting. A transport acknowledgment or a reconnect says nothing about whether the application applied the first request, which is why the commit carries its own id;[^ddia-ack] see [Errors and retry contracts](/system/learn/errors-and-retry-contracts/) and [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/). The shape of the write, naming the state it expects, is the same as an object store's `If-Match` or `If-None-Match`.[^s3-cond]

Every mutation goes through this path, not just content edits. A rename, a move, and a delete are versions committed with a `base_version`, so a rename made against a stale version conflicts like any other write. Never reuse a `file_id`, and never lower or reset `head_version`, even after a delete. A later file at the same path gets a new `file_id`. Otherwise a stale device could commit against a recycled identity.

The alternative, "last write wins by timestamp", keeps one version and silently discards the other, and clock skew can make the older edit win.[^ddia-conflict] For a document someone spent an hour on, that is data loss. Two writes are concurrent when neither was made knowing the other, even if they were made days apart. A base-version check is how the server detects that.

## The change feed

Devices learn about new versions through `list_changes(since)`, and it must not skip a commit. A bare database sequence cannot promise that. Sequence values are allocated before the transaction commits, so the transaction holding 100 can commit after the one holding 101. A device that reads up to 101 stores that cursor and never sees 100. Rolled-back transactions also leave gaps.

Use a per-account counter instead. `accounts.change_seq` is incremented inside the commit transaction (`UPDATE accounts SET change_seq = change_seq + 1 ... RETURNING change_seq`, or your database's equivalent). The row lock is held until commit, so the feed order for an account is its commit order. The feed row `(account, change_seq, file_id, version)` commits in the same transaction as the head, version, and chunk references, so the feed cannot say something the files table does not. A feed derived from the database log by change data capture can do the same, if it replays committed transactions in log order (see [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/)). The cost is that one account's commits serialize on one row, which suits a handful of devices. A device's cursor is the last `change_seq` it applied: a committed, ordered prefix. The server keeps feed rows for a bounded time. A cursor older than that floor gets a resync: the client fetches a snapshot of file heads taken at a known `change_seq` `N`, then continues from `N`. This feed design is mine, not Xu's.

## Chunking and resumable upload

A client splits a file into chunks, hashes each, and uploads only the chunks the server does not already have for that file. Xu uses fixed 4 MB blocks with compression and encryption, so a small edit uploads only the blocks it touches.[^xu1-drive] Fixed boundaries break when someone inserts bytes near the start, because every later boundary shifts; content-defined chunking avoids that at the cost of more client CPU.

Uploads go in an upload session on the server. The server recomputes each chunk's hash on receipt, so a client cannot claim a hash it did not send. On a crash the client asks for the chunks of its session and resumes. That is the same idea as multipart upload, where each part is independent and the completion call lists the parts and their checksums.[^s3-mpu] The commit step then checks that every listed chunk exists in the block store for this account.

Uploaded chunks that no version references are garbage, but a timer alone is unsafe, and so is a reference check that does not serialize with the collector. A chunk row is identified by `(account, hash, gen)`, not by hash alone, because the same hash can exist in many accounts and, after a delete, in more than one generation. The row is `(account, hash, gen, state, ref_count, pin_expires)` with `state` of `live` or `deleting`, and the physical object key includes all three. Every predicate below names the full identity. Three actors change that one row:

- **Upload session.** Before it hands out or reuses an object identity, the session's transaction pins the live row: `UPDATE chunks SET pin_expires = greatest(pin_expires, :session_expires) WHERE account = :a AND hash = :h AND gen = :g AND state = 'live'`. If that changes a row, it uses generation `g`. Otherwise it allocates a new generation from a separate, durable **generation counter** `gens(account, hash, high_water)`. That row is never deleted with the chunk rows and never reset: it is created with `INSERT ... ON CONFLICT DO NOTHING`, locked with `SELECT ... FOR UPDATE`, and only ever increased. Under that lock the session first retries the pin on the live row, because a racing session may have just created one. If there is still none, it sets `high_water = high_water + 1`, inserts that generation as a new live, pinned row, and uploads to that generation's own physical key. A generation number is therefore never issued twice, even after every chunk row for the hash is gone, so a late delete of an old physical key can never hit a new upload. (Globally unique random generation IDs would do the same job.) It never pins or reopens a `deleting` row. Using `greatest` means a second session with a shorter lifetime cannot shorten an earlier, longer pin. Session lifetime is bounded and enforced by the database clock, not by a client's idea of time.
- **Commit.** In step 3 it runs `UPDATE chunks SET ref_count = ref_count + 1 WHERE account = :a AND hash = :h AND gen = :g AND state = 'live'` for each chunk, in sorted order, and aborts if any update changes no row. The version records `(hash, gen)` for each chunk, so a read fetches exactly that generation's object. The client re-uploads a chunk that was aborted.
- **Collector.** `UPDATE chunks SET state = 'deleting' WHERE account = :a AND hash = :h AND gen = :g AND state = 'live' AND ref_count = 0 AND pin_expires < now()`. Only if that changed a row does it delete the object `(account, hash, gen)`. When the delete is confirmed, it removes that closed row, and only that generation's row. Until then the `deleting` row stays as a tombstone, and a new upload starts a new generation from the counter, whether or not the old row still exists.

These are updates to the same row, so the database serializes them and the loser re-checks its condition after the winner commits. This relies on PostgreSQL's default READ COMMITTED level, where an update that waited for a lock re-evaluates its `WHERE` clause against the newest committed row. A check written as an `EXISTS` over a separate references table would not do that: under snapshot reads the collector can miss a reference that commits at the same moment. A slow delete of `(account, hash, gen)` can never remove the object of any later generation, because the key and the completion step both name the generation and the counter never reissues one. These bounds assume the pin, the session lifetime, and the object-delete retry are all enforced by the server, not left to timers on a client. See [Object storage: data and metadata](/system/learn/object-storage-data-and-metadata/).

## Deduplication and privacy

Skipping an upload because the server already has the bytes saves bandwidth, but it is observable. If the server answers "already have it" for a hash that belongs to a different account, any client can test whether anyone stores a given file. Defaults, which are my design choices rather than claims from the cited sources: deduplicate within one account, which is Xu's account-level scheme,[^xu1-drive] and never let a hash alone authorize a download. Downloads check access to the file version that references the chunk, and the server computes every hash itself from bytes it received. Chunks are immutable once referenced.

Cross-account deduplication is optional and has a cost. A proof of possession, such as hashes over server-chosen random ranges, shows the client has those ranges. It does not show the client has the whole file, and it does not grant authorization. The "already exists" answer and its timing still leak. If you accept that leak for the savings, treat the proof as a partial check, not as permission, and keep the download rule above.

## Conflicts and deletes

On conflict the client downloads the head, sees it differs from its own base, and keeps both. Xu's policy is that the first commit processed wins and the later one is reported; the user then sees both copies and merges by hand.[^xu1-drive] The usual implementation saves the loser as a new file, such as `report (conflicted copy from laptop)`, with a new `file_id`. Its chunks are already on the server, so nothing is uploaded again.

Delete versus concurrent edit needs an explicit rule. A delete is a version with a `deleted` flag, committed through the same guarded path. If device A deletes at `v7 -> v8` and device B commits an edit with `base=7`, the check fails like any stale base. The policy I choose here: **an edit is never discarded because of a delete.** B's client may restore its content as a new version based on `v8`, as a deliberate action, or as a conflicted copy. The opposite policy ("delete wins") is easier to explain and loses B's work. Choose one and document it; see [Collaboration and conflict resolution](/system/learn/collaboration-and-conflict-resolution/) for automatic merging when the file's structure allows it.

## Worked trace

1. File `F` is at `v7` with chunks `[h1 h2 h3]`. Laptop and phone both have `v7`. The phone goes offline.
2. The laptop edits chunk 2, uploads `h2'`, and commits `base=7, [h1 h2' h3]`. The compare-and-set succeeds and `head=8`.
3. The phone, still offline, edits chunk 3. It reconnects and uploads `h3'` in a resumable session. The upload connection drops halfway and resumes with the missing part.
4. The phone commits `base=7, [h1 h2 h3'], commit_id c2`. The server locks the file row, finds no `commits` row for `c2`, sees `head=8`, and returns conflict.
5. The phone downloads `v8`, creates `F'` with a new `file_id` pointing at `[h1 h2 h3']`, and surfaces both files to the user. No chunk is re-uploaded.
6. A response is lost during step 2, or the laptop retries `c1` while the first request is still running. The retry waits for the file-row lock, then finds the `commits` row for `c1` with a matching fingerprint and returns `v8`, not a conflict and not `v9`. Because the feed row committed with `v8`, the phone's cursor, which reads in `change_seq` order, sees the change.

## Alternatives and tradeoffs

- **Exclusive locks (check-out)** prevent conflicts for large binary files, and fail when a user goes offline holding the lock.
- **Automatic merge** (CRDT or operational transformation) fits content whose structure the application understands, such as text or a structured document. A sync service that treats files as opaque bytes has no format-aware merge, so it keeps a conflicted copy. A domain-aware editor for a particular format can merge, but that is an editing model, not generic file sync.
- **Content-addressed whole-file identity** is attractive for backup, but sync still needs `file_id` for rename and history.

<details class="knowledge-check">
<summary>The laptop sends commit <code>c1</code> (base 7), and its client times out and retries the same <code>c1</code> while the original is still running. The retry looks up <code>c1</code>, finds nothing yet, then waits on the head update. The original commits and the head becomes 8. What does the retry return, and what is the fix?</summary>

A conflict, and that is wrong: it is the client's own successful commit. The unique key on `commits` never helps, because the retry never reaches the insert. The fix is to lock the file row first, then look up `(file_id, commit_id)`, then check the base. The retry then waits on the lock, finds the committed `commits` row, and a matching fingerprint returns `v8`. A different fingerprint under the same id is rejected, and the fingerprint covers the whole mutation, not only the base and chunks. The head, version, chunk reference counts, `commits` row, and feed row commit together.

</details>

**Takeaway:** a file is its `file_id` and a chain of versions, and every mutation, including rename and delete, names the version it is based on. The server locks the file row, then checks whether it already applied this commit before it decides a stale base is a conflict; chunk references and collection serialize on the chunk row, and the change feed reads committed work in order. A content hash identifies bytes. It never identifies a file, and it never grants access.

## References

[^xu1-drive]: Alex Xu, *System Design Interview: An Insider's Guide*, 2nd ed., ch. 15, "Design Google Drive," user-supplied PDF pp. 244-263. This edition's PDF has no printed folios, so only PDF pages are cited. Used for: requirements and resumable upload (PDF pp. 246-249), the sync-conflict policy where the first processed version wins and both copies are shown (PDF pp. 251-252), 4 MB blocks, per-block hashing, compression, encryption, and delta sync (PDF pp. 253-255), strong consistency with a relational database and the file, version, and block schema (PDF pp. 256-257), account-level deduplication (PDF p. 260), and failure handling (PDF pp. 260-261). The numbers in this lesson are illustrative.
[^ddia-conflict]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 6, "Dealing with Conflicting Writes," printed pp. 222-226 (PDF pp. 246-250; PDF = printed + 24). Concurrent means neither write knew of the other; last write wins silently discards one write and is sensitive to clock skew; siblings and manual resolution are the alternatives. This lesson's `commits` table, change feed, and chunk-collection states are my own design, not from DDIA, Xu, or S3.
[^s3-cond]: Amazon Web Services, ["Add preconditions to S3 operations with conditional requests,"](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html) Amazon S3 User Guide, retrieved 2026-10-23. `If-None-Match` prevents overwriting an existing key and `If-Match` compares the ETag, on `PutObject`, `CompleteMultipartUpload`, and `CopyObject`. Used only as an analogy for "the write names the state it expects."
[^s3-mpu]: Amazon Web Services, ["Uploading and copying objects using multipart upload,"](https://docs.aws.amazon.com/AmazonS3/latest/userguide/mpuoverview.html) Amazon S3 User Guide, retrieved 2026-10-23. Parts are independent and can be uploaded in any order; each has a part number and an ETag; the completion request lists them; and an incomplete upload persists until completed or aborted.
[^ddia-ack]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 9, "The Limitations of TCP," printed pp. 348-349 (PDF pp. 372-373; PDF = printed + 24). A transport-level acknowledgment says only that the receiving kernel got the data, and TCP's retransmission deduplication is limited to one connection, so a reconnecting application that resends can duplicate. This is why the commit carries its own `commit_id`.
