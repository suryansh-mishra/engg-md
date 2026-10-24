---
title: "Bloom filters and false positives"
subtitle: "A Bloom filter can say a key is definitely absent or maybe present, which lets an LSM read skip files it would otherwise search."
description: "How a Bloom filter works, why it has false positives but no false negatives when built correctly, how to estimate its false-positive rate, how LSM engines attach one to each SSTable, and what it cannot do."
readingTime: "7 min"
---

An LSM lookup for a key that does not exist, or that was last written long ago, may have to check many files. A **Bloom filter** is a small summary stored with each file that answers one question quickly: could this key be here? A "no" is certain and a "yes" is only a maybe, and that asymmetry is what makes it useful.

## How a Bloom filter works

A Bloom filter is a bit array plus several hash functions. To add a key, hash it with each function to get bit positions and set those bits to 1. To test a key, compute the same positions. If any probed bit is 0, the key was never added. If all are 1, the key might be present.[^petrov-bloom]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/bloom-filter-bit-array.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/bloom-filter-bit-array.svg" width="960" height="540" loading="lazy" alt="A sixteen-bit array with bits 3, 5, 8, 10, and 14 set after two keys are inserted, and two lookups: key3 finds all probed bits set and is a false positive, key4 finds two probed bits clear and is definitely absent." />
  </a>
  <figcaption>Two keys set five of sixteen bits. A third key that was never added happens to probe only set bits, which is a false positive.</figcaption>
</figure>

The figure follows Petrov's example: a 16-bit array and three hash functions. Key1 and key2 set five bits between them, with one shared. Key3 was never added, but its three bits were all set by other keys, so the filter says "maybe". Key4 probes a bit that is still 0, so it is certainly absent.[^petrov-bloom] A 1 bit only says some hash of some key landed there, which is why a "yes" proves nothing.

## Why no false negatives, and when that holds

The guarantee comes from the construction: every added key set all of its bits, and bits are never cleared, so a key that was added can never find a 0. This makes "definitely absent" safe to act on, which is why an engine can skip a file on a negative answer.[^petrov-bloom][^ddia-bloom] The guarantee has conditions:

- **Correct construction.** The filter must be built from every key in its file, with the same hash functions used at lookup. A filter built from a different key set, or read with the wrong parameters, can return false negatives.
- **No unsafe deletion.** Clearing bits to remove a key can erase bits that other keys share, creating false negatives. Standard filters therefore do not support removal. This follows from the mechanism above rather than from a quoted source.
- **Sound concurrency.** The usual LSM design builds the filter once when an immutable file is written, so readers never see it change. A filter shared by concurrent writers would need atomic updates, or a lost bit-set could create a false negative. That too is reasoning from the mechanism, not a cited claim.

Corruption is another risk. A damaged filter block may not give correct answers, which is one reason files and blocks carry checksums, as in [binary formats and checksums](/system/learn/binary-formats-and-checksums/).

## Estimating the false-positive rate

False positives depend on the number of keys, the array size, and the number of hash functions. A larger array gives fewer collisions but uses more memory. For a fixed array of *m* bits, adding hash functions does not add memory; it adds hashing and probing work. It also helps only up to a point: with *n* keys the rate is lowest near *k* ≈ (*m*/*n*) ln 2, and beyond that extra hashes set more bits and make the false-positive rate worse. That optimum is a standard result of the approximation below, not something taken from the sources.[^petrov-bloom] With *n* keys, *m* bits, and *k* hashes, a standard approximation is *p ≈ (1 − e^(−kn/m))^k*, which assumes independent, uniform hashing. For the figure, *m* = 16, *n* = 2, *k* = 3 gives about 3.1%; directly, five of sixteen bits are set and (5/16)³ is about 3.05%.

At 10 bits per key with *k* = 7 the formula gives about 0.8%. *Designing Data-Intensive Applications* gives the rule of thumb of 10 bits per key for about 1%, with the probability falling tenfold for each additional 5 bits per key.[^ddia-bloom] RocksDB's documentation shows the same shape:[^rocks-bloom]

| Bits per key | Approximate false-positive rate |
| --- | --- |
| 4.9 | 10% |
| 9.9 | 1% |
| 15.5 | 0.1% |

*These figures are RocksDB's for its own filter implementation; others differ slightly.*

A cost example with assumed numbers: one million keys at 10 bits each need about 1.25 MB. An absent-key lookup checking five files, each at a 1% false-positive rate, is expected to waste about 5 × 0.01 = 0.05 file reads instead of five. That expectation follows from linearity of expectation, so it does not need the filters to err independently.

## Where filters fit in an LSM tree

Immutable files make filters practical because the number of keys is known when the file is written, so the filter can be sized for a target rate.[^petrov-bloom] RocksDB builds a filter per file, and when files are merged, a new filter is built from scratch for the output.[^rocks-bloom] The filter is stored in the file as a meta block.[^rocks-table]

Filters have limits:

- A whole-key filter does not help range queries, because you cannot hash every possible key in a range. RocksDB's prefix filters can help prefix seeks, not arbitrary ranges.[^ddia-compare][^rocks-bloom]
- They help most for absent or old keys. A key that is present still needs the sparse index and a block read, as in [LSM reads and sparse indexes](/system/learn/lsm-reads-and-sparse-indexes/).
- They cost memory or cache, and engines can skip them where it pays little, such as the last level when most lookups are hits.[^rocks-bloom]
- A false positive wastes one block read but never returns a wrong answer, because the real file is still checked.[^ddia-bloom]

<details class="knowledge-check">
<summary>A Bloom filter for an SSTable says "not present" for key X, but X is in the file. What does that tell you?</summary>

A correctly built filter cannot do that, so something is wrong: the filter was built from different keys, was damaged, was read with different hash settings, or was altered by an unsafe deletion or racing update. This is why a negative answer can be trusted only under correct construction. A "maybe present" answer for a key that is not in the file is a normal, expected false positive.

</details>

## Take it with you

A Bloom filter turns "check every file" into "check only files that might hold the key". It never misses a key that was added, provided it is built and used correctly, and it pays with a tunable false-positive rate that costs memory to reduce. It cannot help with ranges, and it is only a read optimization, not a correctness mechanism.

## References

[^petrov-bloom]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 7, "Bloom Filters," printed pp. 146–148 (PDF pp. 166–168). Supports the bit array with multiple hash functions, false positives without false negatives, the 16-bit three-hash example with key1 to key4, the roles of array size and hash count in general terms, and known key counts for immutable tables. The optimal-k formula and the numbers below it are this lesson's own calculation from the standard approximation.
[^ddia-bloom]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed pp. 122–123 (PDF pp. 146–147). Supports a Bloom filter per SSTable, "definitely absent" versus "likely present," false positives costing only extra work, and the rule of thumb of 10 bits per key for 1%, with a tenfold drop for every 5 extra bits.
[^rocks-bloom]: RocksDB wiki, "RocksDB Bloom Filter": filters built per SST file, a 0 bit meaning definitely not present, the bits-per-key to false-positive table, new filters built when SSTs are merged, prefix versus whole-key filters, and `optimize_filters_for_hits`. https://github.com/facebook/rocksdb/wiki/RocksDB-Bloom-Filter
[^rocks-table]: RocksDB wiki, "Rocksdb BlockBasedTable Format": the filter as a meta block in the file. https://github.com/facebook/rocksdb/wiki/Rocksdb-BlockBasedTable-Format
[^ddia-compare]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed p. 129 (PDF p. 153). Supports Bloom filters not helping range queries.
