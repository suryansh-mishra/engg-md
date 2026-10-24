---
title: "Append-only storage and Bitcask"
subtitle: "Appending every write to a log makes writes sequential, and an in-memory hash index makes point reads cheap, at the price of RAM, cleanup, and ordered scans."
description: "How an append-only log with a hash index works, how Bitcask structures its files, keydir, merges, and hint files, what a restart must do, and where the design stops being a good fit."
readingTime: "6 min"
---

The simplest write is an append to the end of a file. Appending to a log never moves existing data, so there is no page to split and no in-place update to tear. The cost shows up on the read side and in cleanup. Bitcask is a compact, well-documented example that makes those costs visible.

## From a log to an index

A key-value store built on one append-only file writes each `set(key, value)` at the end. Reading is the problem: to find a key you scan the whole file for its latest occurrence, so lookup cost grows linearly with the data.[^ddia-log]

The first fix is an in-memory hash map from each key to the byte offset of its latest record. A write appends and updates the map; a read uses the map and then seeks to that offset. The remaining problems, as *Designing Data-Intensive Applications* lists them, are that old entries are never freed, that the map is not persisted and must be rebuilt by scanning the log on restart, and that the map has to fit in memory.[^ddia-hash]

## How Bitcask works

Bitcask is a storage engine from Riak built exactly this way. A Bitcask instance is a directory, and only one operating-system process may open it for writing. One file is **active**; when it reaches a size threshold it is closed and a new one starts. A closed file is never written again.[^bitcask]

A write appends an entry to the active file and then updates the **keydir**, an in-memory hash table giving the file, offset, and size of the newest entry for each key. A delete is just another write, of a special tombstone value, which a later merge removes. A read looks up the keydir and does one read at the recorded position.[^bitcask][^petrov-bitcask]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/append-log-and-keydir.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/append-log-and-keydir.svg" width="960" height="540" loading="lazy" alt="Two data files, one closed and one active, with entries including a later overwrite of k1 and a delete of k2; an in-memory keydir pointing k1 and k3 to their latest entries; and a side panel describing a merge that keeps only live records and writes a hint file." />
  </a>
  <figcaption>The keydir references only the newest entry for each key. Older entries stay on disk until a merge rewrites the closed files.</figcaption>
</figure>

## Merging and hint files

Because old values are never overwritten, space grows. A **merge** reads the closed files and writes new ones that contain only the live, latest record of each key.[^bitcask][^petrov-bitcask] It also writes a **hint file** beside each data file. A hint file holds the position and size of each value rather than the value, so a restart can rebuild the keydir by scanning hint files instead of every data file.[^bitcask]

The merge is the same idea you will meet again in log-structured merge trees, in [compaction and amplification](/system/learn/compaction-and-amplification/): rewriting live data to reclaim space is paid for in extra I/O.

## What the design gives and costs

| Property | In this design | Why |
| --- | --- | --- |
| Writes | Sequential appends | The active file is only appended to[^bitcask] |
| Point reads | One keydir lookup plus one read at the recorded location | The keydir holds the latest position[^bitcask] |
| Range scans | Not supported | Keys are unordered in both the keydir and the files[^petrov-bitcask] |
| Memory | The keydir holds every key and must fit in RAM | Hash table keyed by all live keys[^bitcask] |
| Restart | Rebuild the keydir by scanning files, faster with hint files | The keydir is not persisted[^petrov-bitcask][^bitcask] |
| Separate WAL | None | The data files are themselves the log[^petrov-bitcask] |

For a feel for the memory cost, suppose a keydir entry takes about 50 bytes including the key. That figure is an assumption, not from the paper. At 100 million keys it would need roughly 5 GB, independent of how large the values are. The authors report that, in their implementation, many millions of keys used well under 1 GB.[^bitcask]

## Durability depends on settings and the tail

"The data file is the log" does not make a write durable by itself. Bitcask's API has a `sync_on_put` option for writers that want the file synced after every write, and a separate `sync` call, which implies that otherwise a write may sit in operating-system buffers.[^bitcask] A process crash and a power failure are different failures, and what survives each depends on that choice.

A crash can also leave a half-written entry at the end of the active file. The tail has to be recognized as incomplete. In a related log, *Designing Data-Intensive Applications* says such incomplete records are typically detected with checksums and discarded.[^ddia-checksum] Whether Bitcask's entry format provides this check is not covered by the sources read for this lesson.

## When to use it

Bitcask-style storage suits point lookups when all keys fit in memory. It is a poor fit for range queries or for key sets larger than memory. A design that keeps sorted keys in a tree and values in an append-only log, such as WiscKey, targets those limits while adding its own costs, since range scans then need random reads of unsorted values.[^petrov-bitcask] For how indexes affect write cost in relational systems, see [indexes and write cost](/system/learn/indexes-and-write-cost/).

<details class="knowledge-check">
<summary>A Bitcask-style store has 2 GB of data files but only 300 MB of live data. Reads are fast. What is wasted, and what reclaims it?</summary>

Superseded values and tombstones occupy the closed files, and the keydir never points at them. A merge rewrites the live records into new files and produces hint files, after which the old files' space is no longer needed. Reads were unaffected because they only follow the keydir, but disk use and the cost of a full scan on restart grow with the garbage.

</details>

## Take it with you

Append-only storage turns writes into sequential appends and moves complexity into an in-memory index and a periodic merge. Bitcask shows the trade: fast point reads and simple recovery from files, with all keys in RAM, no range scans, and durability that depends on sync settings.

## References

[^ddia-log]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed p. 117 (PDF p. 141). Supports the append-only log, the O(n) lookup by scanning, and the idea that an index speeds reads at some write cost.
[^ddia-hash]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed p. 118 (PDF p. 142). Supports the in-memory hash map to log offsets and its three problems: unreclaimed space, a non-persistent map, and the map needing to fit in memory.
[^ddia-checksum]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed p. 122 (PDF p. 146). Supports incomplete log records after a crash being typically detected with checksums and discarded, in the context of the log protecting an LSM memtable.
[^bitcask]: Sheehy, J. and Smith, D., "Bitcask: A Log-Structured Hash Table for Fast Key/Value Data" (Basho Technologies, 2010), pp. 1–6, read in full. Supports one writer process per directory, active and immutable files, sequential appends, the keydir, single-read lookups, tombstone deletes removed at merge, merging into live records with hint files, keydir rebuild on startup, the keydir fitting in RAM, the `sync_on_put` option and `sync` call, and the memory observation. https://riak.com/assets/bitcask-intro.pdf
[^petrov-bitcask]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 7, "Bitcask" and "WiscKey," printed pp. 153–155 (PDF pp. 173–175). Supports Bitcask as an unordered log-structured engine without a memtable or separate WAL, the in-memory keydir rebuilt at startup, compaction preserving live records, point queries only, and WiscKey's sorted keys with value logs.
