---
title: "Files, pages, and record layouts"
subtitle: "A database file is a sequence of fixed-size pages, and a slot array lets variable-size records move inside a page without changing their address."
description: "How storage engines divide files into pages, why slotted pages give records stable slot numbers, what deleting and compacting does to a page, and how a worked 8 KB example adds up."
readingTime: "6 min"
---

A storage engine rarely reads or writes single records. It splits its files into fixed-size **pages** and moves whole pages between disk and memory. The interesting question is how variable-size records are arranged inside a page, so that they can grow, shrink, and be deleted without breaking everything that points at them.

## Why a page

Pages are the unit of I/O and of caching. PostgreSQL's default page is 8 kB, and the database book *Designing Data-Intensive Applications* gives 16 KiB as the MySQL InnoDB default.[^ddia-pages][^pg-page] A page size is a fixed property of a database file format, so a reader can find page *n* by arithmetic: byte offset `n × page_size`. Reading one 40-byte record still costs a whole page of I/O, which is why engines try to keep records that are used together on the same page.

## The slotted page

The common layout for variable-size records is the **slotted page**. A small header sits at the start. A **slot array** follows it, growing toward the end of the page. The record bytes, often called **cells**, are packed from the end of the page toward the front. Free space is the gap in the middle.[^petrov-slotted]

PostgreSQL's page follows this shape. A 24-byte header comes first, then an array of 4-byte item identifiers, each holding an offset and a length, then free space, then the items themselves.[^pg-page] Free space is simply what remains between the end of the array and the start of the item area.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/slotted-page-layout.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/slotted-page-layout.svg" width="960" height="540" loading="lazy" alt="Two 8192-byte pages. On the left a header, three slots pointing at records A, B and C packed from the end, and 7,796 bytes of free space. On the right, after record B is deleted and cells are compacted, slot 1 is unused, slot 2 stores a new offset, and free space is 7,856 bytes." />
  </a>
  <figcaption>The slot array is an indirection layer. Cells can move; the slot number, which outside structures remember, stays put. Not to scale.</figcaption>
</figure>

## Why the indirection matters

An index entry or another record needs a way to name a row. If it stored the row's byte offset, every move would break it. Instead it stores the page number and the slot number. PostgreSQL's tuple identifier is exactly that pair, and an item's slot index stays the same even when the item itself moves within the page.[^pg-page]

| Reference stored | Survives moving the cell in the page | Survives moving the page |
| --- | --- | --- |
| Byte offset in the file | No | No |
| Page number + slot number | Yes | No, unless slot references are updated |

Slot numbers are stable only until the slot is freed and reused. After that, the same number can name a different record, so code that kept the old reference needs a rule for when it may be discarded.[^pg-page]

## A worked example

Take an 8,192-byte page with a 24-byte header, and insert records of 100, 60, and 200 bytes. Each needs a 4-byte slot. Used space is 24 + 3 × 4 + 360 = 396 bytes, leaving 7,796 free. The record cells sit at offsets 8092, 8032, and 7832, so free space ends at 7832, which agrees: 7832 − 36 = 7796.

Now delete the 60-byte record and mark its slot unused. The cell leaves a 60-byte hole, but the contiguous gap is still 7,796 bytes. Total free space is larger, 7,856 bytes, yet the largest *contiguous* region has not grown. A page that cannot fit a new record because of such holes is **fragmented**, and compacting the cells fixes this by moving them together and updating each slot's offset.[^petrov-free] After compacting, the 200-byte cell moves to offset 7892 and the contiguous gap is 7,856 bytes.

The arithmetic ignores alignment padding and the per-row headers a real engine adds, so real pages hold less than this.

## Limits of this picture

A slotted page says nothing about how pages are ordered in a file, which is the job of the structure above it, such as a heap or a B-tree. Dead row versions that still occupy slots belong to [MVCC and vacuum](/system/learn/mvcc-and-vacuum/). Records larger than a page need extra machinery, covered in the next lessons.

<details class="knowledge-check">
<summary>An update shrinks a record from 200 to 150 bytes. Why can the engine keep the same (page, slot) reference even if it moves the bytes?</summary>

The reference names the slot, not the byte offset. The engine can rewrite the cell somewhere else on the page and store the new offset in the same slot. Anything holding the old (page, slot) pair still finds the record. If the record had to move to a different page, the reference would need updating or a forwarding mechanism.

</details>

## Take it with you

Engines read and write fixed-size pages. A slotted page keeps a slot array of offsets so cells can move, be deleted, and be compacted while outside references to the slot stay valid.

## References

[^ddia-pages]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed p. 125 (PDF p. 149). Supports fixed-size pages as the unit of B-tree storage and the PostgreSQL 8 KiB and MySQL InnoDB 16 KiB defaults.
[^pg-page]: PostgreSQL documentation (current docs), "66.6. Database Page Layout": 8 kB pages, the 24-byte page header, 4-byte item identifiers holding offset and length, free space between the identifier array and items, stable item-identifier index while the item moves, and the page-number-plus-index tuple pointer. https://www.postgresql.org/docs/current/storage-page-layout.html
[^petrov-slotted]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 3, printed pp. 52–54 (PDF pp. 72–74) and pp. 54–57 (PDF pp. 74–77). Supports the slotted page with slot pointers and cells growing from opposite ends, and slot identifiers as stable references.
[^petrov-free]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 3, printed pp. 57–59 (PDF pp. 77–79). Supports reclaiming space from deleted cells by defragmenting the page and the distinction between total free space and contiguous free space.
