---
title: "Compaction and amplification"
subtitle: "Compaction merges files to reclaim space and cut read work, and every strategy chooses which of write, read, and space overhead to pay."
description: "Why LSM engines compact, how leveled and size-tiered compaction differ, how level targets are computed, why tombstones cannot be dropped early, and what write, read, and space amplification mean."
readingTime: "8 min"
---

Flushing never overwrites anything, so an LSM tree accumulates files that hold overwritten values, tombstones, and overlapping key ranges. **Compaction** is the background work that merges those files, discards what no reader can need, and keeps lookups from checking an ever-growing pile.

## What compaction does

Petrov describes compaction as picking several disk tables, iterating over their contents with the same merge and reconciliation used by reads, and writing a new table. Because the inputs are sorted, memory use is bounded by one iterator head per input, and the reads and writes are sequential. The inputs stay readable until the new table is complete, so the disk must have room for the output while the inputs still exist.[^petrov-compact]

Compaction can fall behind. If the engine cannot compact as fast as writes arrive, flushes back up and the engine may stall writes, as the previous lessons noted.[^ddia-compare]

## Two common strategies

| | Size-tiered | Leveled |
| --- | --- | --- |
| Idea | Merge files of similar size into a larger one | Fixed-size, key-range-partitioned files in levels; push data down |
| Typical strength | Heavy write throughput, since data is rewritten fewer times | Fewer files to check per read, less temporary space |
| Typical cost | Large merges need temporary disk space; old data may sit in several overlapping files | More rewriting of the same data as it moves down levels |

This summary follows DDIA's description, which also gives a rule of thumb: size-tiered tends to suit mostly-write workloads, and leveled tends to suit read-dominated ones. It adds that engines offer several strategies for different workloads, so treat both as starting points rather than rules.[^ddia-compaction]

For size-tiered, DDIA's example merges four 256 MB files into one 898 MB file. The inputs total 1,024 MB, so about 126 MB, roughly 12%, was reclaimed from deletions, overwrites, and expirations.[^ddia-compaction]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/compaction-levels-and-tombstones.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/compaction-levels-and-tombstones.svg" width="960" height="540" loading="lazy" alt="Three levels of files. L0 has three overlapping files. L1 has three files and the middle one is picked. L2 has five files and the three overlapping the picked file are merged with it. A side panel gives the tombstone-retention rule and a bottom panel names write, read, and space amplification." />
  </a>
  <figcaption>One leveled compaction step. The picked L1 file is rewritten with every L2 file whose key range overlaps it.</figcaption>
</figure>

## Leveled compaction in detail

In RocksDB's leveled scheme, L0 holds files freshly flushed from the memtable, and they may overlap. Every other level is a single sorted run, range-partitioned into files, so a key can live in at most one file per level. When L0 reaches a file-count trigger, its files are merged into L1. If a level then exceeds its target size, one or more of its files are picked and merged with the overlapping files of the next level.[^rocks-level]

Target sizes grow geometrically. With an assumed L1 target of 256 MiB and a multiplier of 10, the targets for L1 to L3 are 256, 2,560, and 25,600 MiB. Together that is 28,416 MiB, of which the last level holds about 90% when every level is full.[^rocks-level] RocksDB's dynamic mode derives targets from the actual size of the last level, aiming for that same shape.[^rocks-level]

Files within a level do not overlap, so a lookup needs at most one file per level plus the L0 files. The price is rewriting. If keys are spread evenly, one picked file overlaps about as many next-level files as the multiplier, so moving one unit of data down a level can rewrite around ten more. That is a simplified estimate, not a measured figure; real amplification depends on key distribution, file sizes, and tuning.

## Tombstones constrain cleanup

A tombstone hides older records, so it cannot vanish before they do. Petrov's rule is that tombstones are preserved until the engine is certain no record for the key with a smaller timestamp exists in any other table. RocksDB keeps them until the bottommost level, and Cassandra until the GC grace period passes so other nodes observe the delete.[^petrov-tomb] DDIA states the single-node form: once the tombstone is merged into the oldest segment, it can be dropped.[^ddia-tomb]

Replication adds a second condition. Cassandra's documentation gives a default `gc_grace_seconds` of 864000 seconds (ten days) and explains that a tombstone can be purged only when compaction also includes the files holding the older data. If a replica misses the delete and the tombstone is purged before it arrives, the old value can reappear as a "zombie". Replicas must receive the tombstone, by normal delivery or repair, within the grace period, and a node down longer than that is a danger.[^cass-tomb] Dropping a tombstone is a decision about files and replicas, not only time.

## Three amplifications

Petrov names the costs. **Read amplification** is the work of consulting several tables for one key. **Write amplification** comes from compaction rewriting data repeatedly. **Space amplification** is redundant records stored for the same key. Reclaiming space more aggressively raises write amplification, and rewriting less raises read and space amplification.[^petrov-amp] His RUM conjecture is a rough model: improving two of read, update, and memory overheads tends to worsen the third.[^petrov-amp]

Whether a B-tree or an LSM tree has lower write amplification is, in his words, a long-running dispute. B-tree amplification comes from writing pages back and updating the same page repeatedly, and LSM amplification comes from compaction, so comparing them directly can mislead.[^petrov-amp] Neither wins on all workloads, so measure with your own.[^ddia-compare]

<details class="knowledge-check">
<summary>A leveled engine deletes key K and later compacts the tombstone into L3 of five levels, while an older record for K sits in L5. Can the tombstone be dropped?</summary>

No. The older record in a deeper level is still live, so dropping the tombstone would let a read find it and return a deleted value. The tombstone must keep moving down, or at least be retained, until it reaches the bottommost level or the engine can show no older record for K exists. In a replicated system, replicas that have not yet seen the delete add a further condition.

</details>

## Take it with you

Compaction is the background rewrite that keeps an LSM tree from filling with stale data. Leveled and size-tiered strategies trade write, read, and space overhead differently, tombstones are removed only when no older record or lagging replica can bring the data back, and workload decides which trade is better.

## References

[^petrov-compact]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 7, "Maintenance in LSM Trees," printed p. 141 (PDF p. 161). Supports compaction as merge and reconciliation into a new table, sequential I/O, bounded memory, inputs remaining readable, and the need for free disk space.
[^petrov-tomb]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 7, "Tombstones and Compaction," printed p. 141 (PDF p. 161). Supports preserving tombstones until no record with a smaller timestamp exists in another table, RocksDB keeping them to the bottommost level, and Cassandra keeping them to the GC grace period.
[^petrov-amp]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 7, "Read, Write, and Space Amplification" and "RUM Conjecture," printed pp. 143–145 (PDF pp. 163–165). Supports the three amplifications, the B-tree versus LSM write-amplification caution, and the RUM conjecture as an approximate model.
[^ddia-compaction]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed p. 124 (PDF p. 148). Supports the size-tiered and leveled descriptions, the 256 MB to 898 MB example, and the write-heavy versus read-heavy rule of thumb.
[^ddia-tomb]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed p. 121 (PDF p. 145). Supports tombstones discarding older values during merges and being droppable once merged into the oldest segment.
[^ddia-compare]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed pp. 129–130 (PDF pp. 153–154). Supports backpressure when compaction cannot keep up and benchmarks being sensitive to workload details.
[^rocks-level]: RocksDB wiki, "Leveled Compaction": L0 files from the memtable, other levels as sorted runs, the L0 file-count trigger, picking a file to merge with the overlapping next-level range, geometric target sizes with a multiplier, and the dynamic-level-bytes mode that keeps about 90% of data in the last level. https://github.com/facebook/rocksdb/wiki/Leveled-Compaction
[^cass-tomb]: Apache Cassandra documentation, "Compaction overview," on tombstones, `gc_grace_seconds` (default 864000), purge requiring the files containing older data, `only_purge_repaired_tombstones`, and data resurrection when a node is down past the grace period. https://cassandra.apache.org/doc/latest/cassandra/managing/operating/compaction/overview.html
