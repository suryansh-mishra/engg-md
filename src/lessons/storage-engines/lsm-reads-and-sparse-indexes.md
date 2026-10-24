---
title: "LSM reads and sparse indexes"
subtitle: "A read checks the memtable and then files from newest to oldest, using a sparse index to touch only one block per file."
description: "How an LSM tree answers point lookups and range scans: read order, shadowing by newer records and tombstones, merge-iteration across sorted sources, and sparse indexes that locate one block in an SSTable."
readingTime: "7 min"
---

LSM writes are cheap because they do not look for existing data. The bill arrives at read time, when one key may have records in the memtable and in several files. Reads stay practical because every source is sorted and each file has a small index.

## Point lookups

The algorithm in *Designing Data-Intensive Applications* is short. Look in the memtable and then in the most recent on-disk segment. If the key is not there, move to the next-older segment, until you find the key or run out of segments.[^ddia-read] The first record found is the answer, because newer sources hold newer facts. If that record is a tombstone, the answer is "deleted", and older files are not consulted.

That is a simplified model in which segments are ordered by age. "Newer" has to mean newer in the engine's logical order of writes, such as sequence numbers or run order, which is not the same as the file's creation time. After a compaction, a freshly created file may hold old data merged from older files, so file creation time alone would give the wrong precedence. This lesson also reads only the latest version. Engines that serve snapshot or MVCC reads must keep older versions that a live snapshot can still see, and a read at a snapshot looks for the newest record visible to that snapshot, not the newest overall. How an engine orders files and tracks versions is specific to it.

This makes the cost of a lookup depend on how many sources the key must be checked against. A key written recently is found quickly. A key that was last updated long ago, or does not exist at all, can require checking every file, which is why engines add filters.[^ddia-bloom] The next lessons cover how compaction limits the file count and how Bloom filters skip files, in [compaction and amplification](/system/learn/compaction-and-amplification/) and [Bloom filters and false positives](/system/learn/bloom-filters-and-false-positives/).

## Finding a key inside one file

An SSTable is sorted, so a lookup does not need every key in memory. The file is grouped into blocks of a few kilobytes, and a **sparse index** stores only the first key of each block. To find a key, locate the last index entry whose first key is less than or equal to it, seek to that block, and scan. If the key equals an index entry's first key, that block begins with it, so "the entry before it" would pick the wrong block.[^ddia-sparse] In DDIA's example, the lookup for `handiwork` falls between the index entries `handbag` and `handsome`, so the engine reads the block that begins at `handbag`.[^ddia-sparse]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/sstable-sparse-index-lookup.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/sstable-sparse-index-lookup.svg" width="960" height="540" loading="lazy" alt="Top row: memtable then SSTables C, B, and A checked in order. Below: a zoomed SSTable B with a sparse index of three first keys and offsets, pointing from handbag to the data block at offset 0 where handiwork would be found by scanning." />
  </a>
  <figcaption>The sparse index narrows a lookup to one block. The offsets and keys are made up for illustration.</figcaption>
</figure>

RocksDB's block-based table format has the same shape: sorted data blocks, then an index block, with the index used to find the data block that may contain a key by binary search, and a fixed footer pointing to the meta blocks.[^rocks-table]

A rough size estimate shows the point. Assume a 1 GiB file, 4 KiB blocks, and about 40 bytes per index entry for a key and an offset. These are assumed numbers. The file has 262,144 blocks, so the index is about 10 MB. A dense index over 1 KiB records would have about a million entries, roughly 42 MB at the same entry size. The sparse index is smaller by about the number of records per block, and the price is scanning one block after the seek.

## Range scans and merge-iteration

A range scan cannot stop at the first match, because each source may hold part of the range. Petrov describes merge-iteration: every source offers a cursor over its sorted contents, and a priority queue holding each cursor's current head yields the smallest key next, so the output is sorted.[^petrov-merge] When several sources hold records for the same key, **reconciliation** decides which one wins, using metadata such as timestamps, and shadowed records are not returned.[^petrov-merge]

A small example. Suppose the newest file holds `k2 = <tombstone>`, and an older file holds `k1 = a`, `k2 = b`, `k3 = c`. A scan of `k1` to `k3` visits `k1` from the old file, then sees two records for `k2`, keeps the newer tombstone and emits nothing for the key, then returns `k3`. The result is `k1, k3`. The tombstone did not remove `b` from disk. It only hid it from the read.[^petrov-tomb]

| Operation | Sources consulted | What bounds the work |
| --- | --- | --- |
| Point read, key present recently | Often the memtable or a newer file | Files checked before a hit |
| Point read, key absent | Possibly every file | File count, unless filters rule files out |
| Range scan | A cursor in every file overlapping the range | File count and range size; point-key Bloom filters do not help[^ddia-compare] |

How these costs compare with a B-tree depends on the workload, key sizes, cache, and settings. DDIA's rule of thumb is that LSM trees suit write-heavy applications and B-trees favor reads, but it warns that benchmarks are sensitive to workload details and engines may blend both approaches.[^ddia-compare]

<details class="knowledge-check">
<summary>A lookup for key X finds nothing in the memtable and nothing in SSTable C. Does that prove X does not exist?</summary>

No. It only shows that X is not in those two sources. Older files may still hold X, so the read continues until it finds a record or has checked the older files. Only after all relevant sources lack the key, or after a filter correctly rules them out, can the engine answer "not found".

</details>

## Take it with you

An LSM read walks sources from newest to oldest in the engine's logical write order, not by file creation time, and returns the first record it finds that is visible to the read, tombstones included. Sparse indexes keep each file lookup to a seek plus a block scan, and range scans merge sorted cursors and reconcile duplicates.

## References

[^ddia-read]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed p. 120 (PDF p. 144). Supports reading the memtable and then segments from most recent to oldest until the key is found or the oldest segment is reached.
[^ddia-bloom]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed p. 122 (PDF p. 146). Supports reads of old or nonexistent keys needing several segment checks, and Bloom filters being included to speed them up.
[^ddia-sparse]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed p. 119 (PDF p. 143). Supports blocks of a few kilobytes, the sparse index of block-first keys, and the handbag, handsome, and handiwork example.
[^rocks-table]: RocksDB wiki, "Rocksdb BlockBasedTable Format": sorted data blocks, index block finding the data block covering a key by binary search, meta blocks, and the fixed footer. https://github.com/facebook/rocksdb/wiki/Rocksdb-BlockBasedTable-Format
[^petrov-merge]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 7, "LSM Tree Lookups," "Merge-Iteration," and "Reconciliation," printed pp. 137–140 (PDF pp. 157–160). Supports cursors over sorted tables, the priority queue merge, precedence by metadata such as timestamps, and shadowed records not being returned.
[^petrov-tomb]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 7, printed pp. 136–137 (PDF pp. 156–157). Supports tombstones as explicit delete entries that reconciliation uses to filter out shadowed values.
[^ddia-compare]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed pp. 129–130 (PDF pp. 153–154). Supports comparing B-trees and LSM-trees as a workload-sensitive question, the write-heavy versus read-heavy rule of thumb with its benchmark caveat, LSM reads checking several SSTables, and Bloom filters not helping range queries.
