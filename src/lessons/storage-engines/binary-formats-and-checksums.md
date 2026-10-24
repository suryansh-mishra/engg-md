---
title: "Binary formats and checksums"
subtitle: "On-disk formats are byte-level contracts, and a checksum can reveal accidental damage to them but cannot repair or authenticate anything."
description: "How binary file formats use fixed fields, length prefixes, flags, magic numbers, and versions; what endianness changes; and what page checksums and CRCs do and do not guarantee."
readingTime: "6 min"
---

A database file is bytes. There are no structs on disk, only a convention about which byte means what. That convention is the file format, and it has to be exact: a reader written years later, possibly on different hardware, must decode the same bytes the same way. A checksum adds a second layer, which helps a reader notice that the bytes it got back are not the bytes that were written.

## Building blocks of a format

A format is assembled from a few ordinary pieces, which the figure combines in one invented record.[^petrov-binary]

- **Fixed-width integers.** A 16-bit field is two bytes, a 32-bit field four. Fixed width makes offsets computable.
- **Byte order.** A multi-byte number can be stored most significant byte first (big-endian) or last (little-endian). Writer and reader must use the same order.[^petrov-binary]
- **Length prefixes.** A variable-size value such as a string is typically stored as its length followed by that many bytes, so a reader knows where it ends without scanning.[^petrov-binary]
- **Flags.** Several yes/no properties can share one integer, one bit each, tested with bit masks. Petrov's example flags mark whether a page is a leaf, holds variable-size values, or has overflow pages.[^petrov-binary]
- **Magic numbers and versions.** A fixed byte pattern near the start helps identify a file or page kind, and a version number tells a reader which layout to decode. Real systems record versions in file names or in a small metadata file, for example Cassandra's file-name prefixes and PostgreSQL's `PG_VERSION`.[^petrov-version]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/binary-record-and-checksum.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/binary-record-and-checksum.svg" width="960" height="540" loading="lazy" alt="An example record layout of magic number, version, flags, length, payload, and a trailing checksum; the number 300 stored as bytes 2C 01 in little-endian and 01 2C in big-endian; and a checksum round trip where equal values mean no damage was detected and different values mean the data must not be trusted." />
  </a>
  <figcaption>An invented record layout. The checksum is computed over the preceding bytes, stored, and recomputed on read.</figcaption>
</figure>

## One number, two byte orders

The length 300 is `0x012C`. Stored little-endian it appears on disk as `2C 01`; big-endian, as `01 2C`. A reader that assumes the wrong order sees 11,265 instead of 300, because `0x2C01` is 11,265. Nothing in the bytes announces which order was used, so the format document, or a marker in the header, must say.

## What a checksum does

Before a block is written, the engine computes a small value from its bytes and stores it with the block, commonly in the page header. On read it recomputes the value and compares. A mismatch means the data should not be used.[^petrov-checksum]

PostgreSQL stores a checksum in each data page, enabled by default, updating it when a page is written and verifying it when the page is read. Only data pages are covered: internal structures and temporary files are not, and each WAL record has its own CRC-32C.[^pg-checksums][^pg-reliability] The documentation also assumes the machine uses ECC memory, since correctable memory errors are not something PostgreSQL protects against.[^pg-reliability]

## What it does not do

| Claim | Is it true? | Why |
| --- | --- | --- |
| A mismatch means something changed | Yes | Different bytes produced a different value, or the stored value itself is damaged |
| A match proves the data is correct | No | Some damage can leave the checksum unchanged; a 32-bit value has about 4.3 billion possible results |
| A checksum repairs the page | No | It only detects; repair needs another copy, such as a replica, a backup, or a full-page image in the log |
| A CRC shows no one tampered with the data | No | It is designed for accidental change, and anyone can recompute it; tamper evidence needs a cryptographic hash or signature with a secret or trusted key[^petrov-checksum] |

Petrov also separates the families. Simple checksums built from XOR or summation are the weakest and miss many multi-bit errors. CRCs detect burst errors, where several adjacent bits are corrupted, better, but are not designed to resist an attacker.[^petrov-checksum]

A checksum is also scoped to what it covers. A page checksum cannot tell you that a page was *lost* or that a stale but internally valid page was returned, because a stale page has a correct checksum for its own old content.

Message formats between services raise related questions about adding fields and keeping old readers working, covered in [encoding, versioning, and compatibility](/system/learn/encoding-versioning-and-compatibility/). The next lessons use these pieces inside B-tree pages and logs.

<details class="knowledge-check">
<summary>A page's stored checksum matches the recomputed value on read. What can you conclude, and what can you not?</summary>

You can conclude that the bytes read match the bytes the checksum was computed over, up to the chance of an undetected change. You cannot conclude that the page is the *latest* version, that it was written where it should be, that nobody modified it on purpose, or that it holds correct data. A mismatch, by contrast, is a reliable sign that something is wrong, though the checksum cannot say how or fix it.

</details>

## Take it with you

A format fixes field sizes, byte order, lengths, flags, and a version. A checksum is a cheap detector for accidental damage: it can flag a bad page, but it cannot repair it, prove it is current, or show it is authentic.

## References

[^petrov-binary]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 3, printed pp. 47–51 (PDF pp. 67–71). Supports big-endian and little-endian byte order and the need to agree on it, fixed-width integers, length-prefixed strings, and bit-packed flags with masks such as leaf and overflow-page markers.
[^petrov-version]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 3, printed pp. 57–59 (PDF pp. 77–79) and Ch. 4, printed pp. 61–62 (PDF pp. 81–82). Supports versioning through file names or metadata, with the Cassandra file-name prefix and PostgreSQL `PG_VERSION` examples, and magic numbers.
[^petrov-checksum]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 3, "Checksumming," printed p. 59 (PDF p. 79). Supports the distinction between simple checksums, CRCs, and cryptographic hashes, CRCs not being tamper-resistant, compute-on-write and compare-on-read, and page-level checksums in the page header.
[^pg-checksums]: PostgreSQL documentation (current docs), "28.2. Data Checksums": enabled by default, updated on write and verified on read, only data pages protected, cluster-wide setting. https://www.postgresql.org/docs/current/checksums.html
[^pg-reliability]: PostgreSQL documentation (current docs), "28.1. Reliability": CRC-32C on WAL records, checksums on data pages and full-page images, structures and temporary files not checksummed, and the assumption of ECC memory. https://www.postgresql.org/docs/current/wal-reliability.html
