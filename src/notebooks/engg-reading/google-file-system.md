---
title: "The Google File System"
subtitle: "A 2003 storage design shaped by constant failure, huge files and concurrent appenders, and what its relaxed consistency asks of applications."
description: "A guided reading of the 2003 Google File System paper: the workload assumptions, single master and 64 MB chunks, leases and mutation order, record append and its duplicates, and what the paper does and does not promise."
readingTime: "14 min"
---

The GFS paper is worth reading as a worked example of letting a workload set the rules. It gives up some of what a general-purpose file system promises, and then it tells you, unusually plainly, what applications have to do about it. This guide follows that bargain.

## The source and what was read

Sanjay Ghemawat, Howard Gobioff, and Shun-Tak Leung, ["The Google File System,"](https://research.google/pubs/the-google-file-system/) SOSP '03, October 19–22, 2003, Bolton Landing, New York. I read the full 15-page conference PDF from the [direct PDF](https://research.google.com/archive/gfs-sosp2003.pdf) (the file I downloaded is byte-identical to it) on 2026-10-23 UTC; the Google Research entry above is the bibliographic landing page, and I did not use it as a source. The PDF carries no printed page numbers, so citations use PDF page numbers.[^source]

Footnotes record what the paper says. Paragraphs marked **Our analysis** are mine. The paper is a description of a system in 2003 and its measurements are of 2003 clusters, so none of it is a statement about Google's storage today. The 2012 Spanner paper, for one, describes its own storage layer as Colossus, "the successor to the Google File System."[^colossus]

## The workload and the problem

The paper's assumptions drive everything else. Components fail routinely. Files are large: multi-GB files are the common case. Reads are mostly large streaming reads plus some small random reads. Writes are mostly appends, files are seldom modified once written, and many clients append concurrently to one file, in some cases hundreds of producers on separate machines. High sustained bandwidth matters more than low latency.[^workload]

**Our analysis.** Read each design choice below as an answer to one of those sentences. If your workload differs, the answers may not transfer.

## Suggested reading order

1. **§2.1–§2.4** (PDF pp. 2–3): assumptions, interface, architecture, the single master.
2. **§2.5–§2.6** (PDF pp. 3–4): chunk size and what the master stores.
3. **§2.7** (PDF pp. 4–5): the consistency model. This is the heart of the paper; read Table 1 slowly.
4. **§3.1 and §3.3** (PDF pp. 5–7): leases, the write flow in Figure 2, and record append.
5. **§4.5 and §5.2** (PDF pp. 9–10): stale replicas and checksums.
6. **§6 and §7** (PDF pp. 10–14), as a skim: 2003 measurements and the lessons about disks.

## The mechanism

**One master, many chunkservers.** A cluster has a single master and many chunkservers. Files are split into fixed 64 MB chunks, each with a 64-bit handle, stored as ordinary Linux files and by default replicated three times. The master keeps the namespace, the file-to-chunk map and chunk locations in memory. It logs the first two to a replicated operation log, but does not persist chunk locations; it asks chunkservers at startup. Clients get metadata from the master, cache it, and read and write data directly with chunkservers.[^arch]

**Metadata durability.** The operation log is the only persistent record of metadata changes. The paper says the master does not make a metadata change visible to clients, or reply to the client operation, until the log record has been flushed to disk both locally and on remote replicas, and it batches several records per flush. That is a different durability path from chunk data, which goes to chunkservers by the write flow below. Chunk-data acknowledgment and metadata-log acknowledgment are separate rules.[^oplog]

**Why 64 MB.** A large chunk means fewer master requests, longer-lived connections, and little metadata to hold in memory. The paper's own cost is hot spots: a small file can be a single chunk, and it reports an executable written as a single-chunk file and started on hundreds of machines at once, which overloaded the few chunkservers holding it.[^chunk]

**Leases fix the order of writes.** For each chunk the master grants a lease to one replica, the primary. The primary assigns serial numbers to mutations, and every replica applies them in that order. A lease starts at 60 seconds and is extended through heartbeat messages. If the master loses contact with a primary, the paper says it can safely give a new lease to another replica after the old one expires.[^lease]

**Our analysis (lease regrant).** The safe moment is expiry, not the first missed heartbeat. A silent primary may be partitioned or slow rather than dead, and it may still be mutating until its own lease runs out. Regranting early would give two primaries ordering writes for one chunk. The paper's sentence relies on the old primary stopping at expiry, which in practice means the master's and primary's clocks do not drift apart by more than the margin allowed; the paper, in the sections I read, does not state a clock model, so I am not claiming one. See [Leases and fencing tokens](/system/learn/leases-and-fencing-tokens/) for the general failure mode.

In Figure 2's write flow, the client learns the primary and replicas from the master and pushes the data to all replicas. After all acknowledge receipt, it sends the write request to the primary, which orders it, applies it and forwards it to the secondaries, then replies to the client. If any replica errors, the client's request fails and the region is left inconsistent. The client code retries steps 3–7 a few times.[^write]

**Record append.** The client supplies only the data. GFS appends it atomically at least once, at an offset it chooses, and returns that offset. The primary pads the chunk and asks the client to retry on the next chunk if the record would exceed 64 MB, and a record can be at most a quarter of the chunk size. If an append fails at any replica, the client retries, so replicas can hold different data, possibly with duplicates of the record in whole or in part.[^append]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/paper-gfs-write-append.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/paper-gfs-write-append.svg" width="960" height="540" loading="lazy" alt="A five-step record append and three replica rows. The primary and secondary S1 hold the record at offset 100 and again at offset 140, while secondary S2 holds missing or partial data at offset 100 and the record at offset 140. The offset 100 region is marked inconsistent and the offset 140 region is marked defined. Notes explain what a reader may see and what record append guarantees." />
  </a>
  <figcaption>An original trace of record append with one failed attempt. The retry produces a good copy on all replicas but leaves the earlier region different across replicas, which is why readers must be able to skip fragments and duplicates.</figcaption>
</figure>

## What the consistency model says

The paper defines a file region as *consistent* if all clients see the same data from any replica, and *defined* if it is consistent and shows exactly what a mutation wrote. Restated in my words, its Table 1 says:[^table]

| Mutation outcome | Plain write | Record append |
| --- | --- | --- |
| Serial success | defined | defined, with inconsistent regions interspersed |
| Concurrent successes | consistent but undefined (mingled fragments) | defined, with inconsistent regions interspersed |
| Failure | inconsistent | inconsistent |

A failed write or append leaves replicas that may show different data at different times. The paper adds that GFS may insert padding or duplicates between successful records, and that those regions count as inconsistent.[^table]

**What readers do about it.** The paper's applications mostly append rather than overwrite, write a file and then rename it, or checkpoint how much was written. For concurrent appenders, each record is self-validating: it carries a checksum so readers can discard padding and fragments, and a unique identifier so readers can discard duplicates when duplicates would trigger non-idempotent work.[^apps]

**Chunkservers verify their own copies.** Because replicas may legally differ, the paper says it would be impractical to detect corruption by comparing replicas. Each chunkserver checksums its own data in 64 KB blocks with 32-bit checksums and verifies on read before returning data.[^checks] Stale replicas, those that missed mutations while down, are detected through chunk version numbers that the master raises when it grants a lease.[^stale]

## Limits and cautions

- **The model is not POSIX and not a transaction system.** It is an application-aware contract: a reader of record-append files needs the checksum and ID discipline the paper describes.
- **Stale reads are possible within a window.** Clients cache chunk locations, so they may read from a stale replica until the cache expires or the file is reopened, though the paper notes that for append-only files a stale replica usually returns a premature end of chunk, not outdated data.[^window]
- **One master is a deliberate trade.** The paper names its mitigations: a replicated log and checkpoints, restart in seconds, an external process to start a new master, and read-only shadow masters that may lag slightly.[^master] It does not claim the master cannot be a bottleneck.
- **Dated measurements.** The numbers in §6 are for 2003 clusters and hardware, and I do not reproduce them as current guidance.

## How this connects to the core course

[Object storage: data and metadata](/system/learn/object-storage-data-and-metadata/) covers the same split between a small metadata service and bulk data nodes. The lease and primary arrangement is the setting for [Leases and fencing tokens](/system/learn/leases-and-fencing-tokens/), and the ordered mutation log connects to [Replication and the log](/system/learn/replication-and-the-log/). The reader-side checksum and unique-ID discipline is [Binary formats and checksums](/system/learn/binary-formats-and-checksums/) and [Idempotent consumers](/system/learn/idempotent-consumers/) in practice, and it echoes the [End-to-End Arguments](/system/reading/end-to-end-arguments/) reading.

<details class="knowledge-check">
<summary>Knowledge check: after a retried record append</summary>

A client's record append fails at one secondary, then succeeds on retry. A reader scans the file from one replica and sees the record twice. Is that a bug in GFS according to the paper, and what should the reader's application have arranged?

**Answer:** No. The paper says record append writes at least once and may leave duplicates and inconsistent regions between defined ones, and replicas need not be bytewise identical. The application should have made records self-validating and self-identifying, with a checksum so fragments and padding are dropped and a unique ID so duplicates can be filtered when they matter.
</details>

**Takeaway:** GFS trades strict file semantics for scale and simplicity: write order comes from a leased primary, record append promises at-least-once atomic writes, and applications carry the checksums and IDs that make duplicates and fragments harmless.

## References

[^source]: Ghemawat, Gobioff, and Leung, ["The Google File System,"](https://research.google/pubs/the-google-file-system/) SOSP '03, Bolton Landing, NY, October 19–22, 2003 (conference line on PDF p. 1). I read the full direct PDF of 15 pages, [research.google.com/archive/gfs-sosp2003.pdf](https://research.google.com/archive/gfs-sosp2003.pdf); citations use PDF page numbers because it has no printed folios.
[^oplog]: GFS paper, §2.6.3, PDF p. 4: the operation log is the only persistent metadata record; changes are not made visible until persistent; replication on remote machines; the reply goes only after flushing the log record locally and remotely; batching. §5.1.3, PDF p. 9: a mutation to the master state is considered committed only after its log record is flushed locally and on all master replicas.
[^colossus]: Corbett et al., ["Spanner: Google's Globally-Distributed Database,"](https://www.usenix.org/conference/osdi12/technical-sessions/presentation/corbett) OSDI '12, §2.1, PDF p. 3, which calls Colossus "the successor to the Google File System."
[^workload]: GFS paper, §2.1, PDF p. 2: the six assumptions, including component failures, multi-GB files, streaming reads, appends, concurrent appenders and bandwidth over latency.
[^arch]: GFS paper, §2.3, PDF p. 2, and §2.6, PDF pp. 3–4: architecture, 64-bit handles, three replicas by default, in-memory metadata, the operation log, and chunk locations not stored persistently.
[^chunk]: GFS paper, §2.5, PDF p. 3: the 64 MB chunk size, its advantages, and the hot-spot case with a single-chunk executable.
[^lease]: GFS paper, §3.1, PDF p. 5: leases, the 60-second initial timeout, heartbeat extensions, and the sentence that the master "can safely grant a new lease to another replica after the old lease expires." The expiry-versus-missing-heartbeat and clock reading is our analysis.
[^write]: GFS paper, §3.1, PDF pp. 5–6, Figure 2: the seven-step write flow and the retry behavior; §3.2, PDF p. 6, on data flow decoupled from control flow.
[^append]: GFS paper, §3.3, PDF pp. 6–7: record append, padding when a record does not fit, the quarter-chunk limit, failure and retry, duplicates, and "GFS does not guarantee that all replicas are bytewise identical." The figure's offsets and the replica contents are an illustrative trace constructed from these rules, not an example from the paper.
[^table]: GFS paper, §2.7 and Table 1, PDF pp. 4–5: definitions of consistent and defined, the states after serial and concurrent successes and failure for writes and record appends, and the statement that padding and duplicates occupy regions considered inconsistent. The table in this guide is my restatement; the paper's Table 1 text in my extracted copy was partly garbled, and I confirmed the entries against the prose of §2.7, §3.1 and §3.3.
[^apps]: GFS paper, §2.7.2, PDF p. 5: appending, checkpointing and self-validating, self-identifying records; checksums to drop padding and fragments; unique identifiers to filter duplicates.
[^checks]: GFS paper, §5.2, PDF p. 10: per-chunkserver checksums over 64 KB blocks, verification on read, and the statement that divergent replicas may be legal under record append.
[^stale]: GFS paper, §4.5, PDF p. 9: chunk version numbers raised at each lease grant, and the master treating stale replicas as nonexistent until garbage collection.
[^window]: GFS paper, §2.7.1, PDF p. 5: the client-cache window for reading a stale replica and the premature-end-of-chunk behavior for append-only files.
[^master]: GFS paper, §5.1.3, PDF pp. 9–10: master replication, restart, a new master started by monitoring outside GFS, and shadow masters.
