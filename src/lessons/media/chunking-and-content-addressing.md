---
title: "Chunking and content addressing"
subtitle: "Cutting files into chunks named by their hash lets you resume, sync only what changed, and store identical bytes once, but a hash names bytes, not permission."
description: "How files are split into chunks, named by hash, and tied together by a manifest; fixed-size versus content-defined chunking; what a content hash does and does not prove; deduplication privacy limits; and how many small chunks are stored and cleaned up."
readingTime: "8 min"
---

A large file is awkward to move or store as one unit. Cut into **chunks**, it can be uploaded in pieces, resumed after a failure, synced by sending only the changed pieces, and stored once when pieces repeat.

## Chunks, hashes, and a manifest

In the Google Drive design, a block server splits a file into blocks of at most 4 MB, gives each a unique hash, and rebuilds the file by joining blocks in order.[^xu1-blocks] If a client edits blocks 2 and 5, only those two need uploading. This is delta sync.[^xu1-delta]

In **content addressing**, a chunk's name is a cryptographic hash of its bytes. Identical bytes get the same name, and a changed chunk gets a different one.[^ipfs-cid] This relies on the hash being collision-resistant: with a strong hash, two different chunks sharing a name is assumed to be negligibly unlikely. That is a security assumption about the hash function, not a mathematical guarantee for every possible change. A **manifest**, the ordered list of chunk hashes with the file's size, describes the file. The manifest is bytes too, so its own hash can identify the whole file version. Reading a chunk and re-hashing it shows whether it arrived intact, but it says nothing about who wrote it. See [binary formats and checksums](/system/learn/binary-formats-and-checksums/).

## Where the cuts go

- **Fixed-size chunks** are simple. An edit that keeps the length the same and falls inside one chunk changes only that chunk. An insertion or deletion shifts every later byte, so every later chunk boundary lands on different bytes and the later chunks get new hashes.
- **Content-defined chunking** picks boundaries from the data using a rolling hash, so an insertion moves only nearby boundaries. IPFS documentation mentions this approach (Rabin and Buzhash chunkers).[^ipfs-cid]

With hypothetical numbers, a 100 MB file in 4 MB fixed chunks has 25 chunks. Insert one byte at the front of non-repetitive data and every following byte moves by one position, so all 25 chunks have new content, and the file now has 26 chunks: 25 full chunks plus a 1-byte tail. (Highly repetitive data can accidentally keep some hashes, so the example assumes it is not.) Overwrite one byte in the middle instead and only that one chunk changes. With content-defined chunking, an insertion would typically change only the chunks near the edit. The trade-off is chunk size: large chunks mean fewer blocks to track, small chunks mean less data to re-send after a change.[^ipfs-cid]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/media/chunks-hashes-and-manifest.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/media/chunks-hashes-and-manifest.svg" width="960" height="540" loading="lazy" alt="Version 1 of a file is five chunks, each with a short hash, listed in manifest v1. After editing one chunk, version 2 has four identical chunks and one new chunk, with a new hash and manifest v2. A metadata row keeps the same file ID and points to a different manifest per version. Four notes cover reuse, hash versus permission, hash versus file ID, and packed chunk storage." />
  </a>
  <figcaption>An edit creates one new chunk and one new manifest. The other chunks are reused, and the file ID does not change.</figcaption>
</figure>

## What a hash does not tell you

**It is not a universal file name.** An IPFS content identifier hashes the root of a chunked graph, not the plain file, so the same file can get different identifiers with a different chunk size, layout, or format.[^ipfs-cid] "Same bytes, same name" holds only under one fixed chunking recipe.

**It is not a file ID.** A stable file ID stays the same through every edit, rename, and share. A hash changes with each edit. Your metadata maps `file_id → version → manifest hash`, and that mapping is what users, permissions, and history attach to.

**It is not permission.** Anyone who knows a hash can ask for those bytes. IPFS states that anyone with a content identifier can fetch the data.[^ipfs-privacy] In your own system, a fetch by hash must still check that the caller may read the file that references it.

**It is not confidentiality.** IPFS provides transport encryption but not content encryption, and provider records in its public DHT are visible.[^ipfs-privacy] If chunks must be secret, encrypt before chunking. Secure encryption randomizes or keys its output, so identical plaintext under different keys or nonces gives different chunks, which defeats dedup across them. Never reuse a nonce just to force chunks to match; that breaks the encryption's guarantees. Accept the lost dedup, or scope it to chunks encrypted under the same key.

**Deduplication has a privacy edge.** If one global chunk store skips an upload because "this hash already exists," the shortcut can reveal that someone else has the file. That is this lesson's reasoning, not a source claim. The book's Drive design deduplicates by hash within an account.[^xu1-dedup] See [authentication and authorization](/system/learn/authentication-and-authorization/) and [tenant boundaries](/system/learn/tenant-boundaries/).

## Storing many small chunks

One filesystem file per small chunk wastes space and inodes. The book's object store packs small objects into large append-only files, then makes a full file read-only. It keeps an `object_mapping` index of object ID, file, start offset, and size, and serializes writes to the active file.[^xu2-pack] For chunks, the key is the hash and the value is a file, offset, and length. See [object storage](/system/learn/object-storage-data-and-metadata/).

**Check the name before trusting it.** If a client uploads bytes and claims they have hash H, the server must hash the bytes itself and compare. Otherwise a bad client can store different bytes under an existing name and corrupt every file that uses it. Write chunks with a create-only conditional put, which fails if the key exists,[^s3-cond] so an existing chunk is never replaced.

Writes need an order, because the boundaries are failure boundaries:

1. Write and verify chunk bytes.
2. Write the manifest naming them.
3. Publish the version row pointing at the manifest.

A crash after step 1 leaves unreferenced chunks. A crash after step 2 leaves an unreferenced manifest. Neither is visible, and both are garbage to collect.[^xu2-gc] Because identical chunks upload to the same name, concurrent or repeated uploads are harmless.

The dangerous step is deletion. A chunk can look unreferenced just as a new manifest is about to claim it, perhaps because a client was told "already stored" for that hash. A grace period or a second check before deleting narrows that window but does not close it: a manifest can attach right after the recheck, and a slow writer can outlast any grace. Two designs are safe. Use an authoritative reference or pin: a dedup hit and every manifest publication record a reference before replying, and the collector moves a chunk by compare-and-set from "zero references" to a tombstone, so a pin that arrives afterward fails. Or use bounded epochs with coordinated writers, where every in-flight upload registers its chunks, and the collector deletes only chunks unreferenced since before the oldest active writer began. In both, never delete a chunk that a new manifest can still claim.

The tombstone alone does not finish the job, because the physical delete runs later. If a client re-uploads the same hash after the tombstone, a delayed collector can delete the new copy, and equal hashes will not save it: the name matches, the bytes are gone. Close that gap one of two ways. Keep the tombstoned hash closed, with no dedup hits and no re-publication, until the old delete is confirmed and the record is cleared. Or give each incarnation its own generation (a new key or location) and make both references and deletes name that generation, so a late delete of generation 1 cannot touch generation 2. Readers need the same protection if you promise that an in-flight download finishes: a reader takes a pin on the version or manifest it started with, and the collector counts those pins as references. These designs are this lesson's own reasoning, not a quoted protocol.

<details class="knowledge-check">
<summary>A client uploads only the hash of a file it claims to own, and the server answers "already stored, no upload needed." What did the server verify, and what could go wrong?</summary>

It verified only that some stored bytes have that hash. The client never proved it holds those bytes. If the server then grants the client read access to the file, anyone who learns a hash gets the content. The answer also tells the client that someone has stored that file. Require proof of possession (for example, upload or hash challenged ranges of the bytes) and authorize access through the metadata row, not the hash. Scope dedup to an account if existence must stay private. Also, "already stored" must take a reference on the chunk before it replies, or a collector can delete the chunk just after the answer.

</details>

## Take it with you

A chunk hash gives you integrity, reuse, and cheap delta sync, under the assumption that the hash has no practical collisions. It gives no identity for the file, no access control, and no secrecy. Verify names before storing, keep chunk bytes, manifests, and version rows as separate steps, publish them in that order, never delete a chunk a new manifest can still claim or a late collector can hit after re-upload, and let a metadata layer decide who may read which version.

## References

[^xu1-blocks]: Xu, A., *System Design Interview: An Insider's Guide*, 2nd ed. (Volume 1), Ch. 15, "Design Google Drive," PDF p. 253 (the PDF has no printed page numbers). Supports block servers splitting files into blocks of at most 4 MB with a unique hash per block and reconstruction by joining blocks in order.
[^xu1-delta]: Xu, A., *System Design Interview, Volume 1*, Ch. 15, PDF p. 255. Supports delta sync uploading only the modified blocks.
[^ipfs-cid]: IPFS Docs, "Content Identifiers (CIDs)," https://docs.ipfs.tech/concepts/content-addressing/, read for this lesson. Supports identifiers derived from a cryptographic hash, any content change changing the identifier, the identifier not equalling a plain file hash, different identifiers for the same file under different chunking or layout, the chunk-size trade-off, and content-defined chunkers.
[^ipfs-privacy]: IPFS Docs, "Privacy and encryption," https://docs.ipfs.tech/concepts/privacy-and-encryption/, read for this lesson. Supports transport but not content encryption, anyone with an identifier being able to fetch the data, and public provider records.
[^xu1-dedup]: Xu, A., *System Design Interview, Volume 1*, Ch. 15, PDF p. 260. Supports eliminating redundant blocks by comparing hashes at the account level.
[^xu2-pack]: Xu, A. and Lam, S., *System Design Interview – An Insider's Guide, Volume 2* (ByteByteGo imprint; Byte Code LLC, 2022), Ch. 9, "S3-like Object Storage," printed pp. 267–269 (PDF pp. 269–271; scanned book, read through OCR). Supports packing small objects into large append-only files, serialized writes to the read-write file, read-only files after a threshold, and the `object_mapping` offset index.
[^xu2-gc]: Xu, A. and Lam, S., *System Design Interview, Volume 2*, Ch. 9, printed pp. 284–285 (PDF pp. 286–287). Supports garbage collection for orphan data and compaction. The book does not give the pin, tombstone, or epoch protocols above.
[^s3-cond]: Amazon Web Services, "How to prevent object overwrites with conditional writes," *Amazon S3 User Guide*, https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html, read for this lesson. A vendor example of a create-only write: `If-None-Match` makes a write fail if the key already exists.
