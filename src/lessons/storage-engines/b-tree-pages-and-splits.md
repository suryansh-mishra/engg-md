---
title: "B-tree pages and splits"
subtitle: "A B-tree stores sorted keys in pages, and a split divides a full page while keeping every key findable, even when the update to the parent lags."
description: "How B-tree pages route lookups, what a page split does step by step, why the right-link and high key let searches survive a concurrent or interrupted split, and what the write-ahead log adds."
readingTime: "7 min"
---

A B-tree keeps keys in sorted order across fixed-size pages. Internal pages hold separator keys and pointers to child pages; leaf pages hold the keys and their values or row references. A lookup reads one page per level. Insertion is simple until a leaf is full, and then the page has to split.

## Why the tree is shallow

Each internal page holds many separators, so the branching factor is large and the tree stays shallow. A worked example with assumed numbers: take 4 KiB pages, every page full, and 500 entries per page. Count the root as level 1.

| Level | Pages | Role |
| --- | --- | --- |
| 1 | 1 | Root (internal) |
| 2 | 500 | Internal |
| 3 | 250,000 | Internal |
| 4 | 125,000,000 | Leaves |

The three internal levels are about 250,501 pages, roughly 1 GB. The 125 million leaves take 125,000,000 × 4 KiB ≈ 512 GB and hold about 62.5 billion entries. Those entries are keys with either inline values or pointers to records stored elsewhere. In the second case the records add space that this count excludes. Real pages are rarely full, since a split leaves two half-full pages, and real keys vary in size, so real branching factors are lower and vary by page. *Designing Data-Intensive Applications* also gives a four-level capacity example and notes that most databases fit in a tree three or four levels deep.[^ddia-btree] Its total depends on how levels are counted, so this lesson uses the explicit count above instead. Treat the figures as arithmetic, not a benchmark.

## What a split does

When an insert does not fit, the engine allocates a new page, moves about half the entries into it, and adds a separator key and pointer for the new page to the parent. If the parent is full it splits in the same way, and splits can reach the root. When the root splits, a new root is created above it and the tree grows one level taller.[^petrov-split][^ddia-btree]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/btree-leaf-split.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/btree-leaf-split.svg" width="960" height="540" loading="lazy" alt="Three panels showing a full leaf, then the leaf split into two pages while the parent still lacks a pointer to the new page but a right-link reaches it, then the parent receiving a new separator." />
  </a>
  <figcaption>The leaf split and the parent update are separate steps. Between them, the right-link and the high key keep lookups correct.</figcaption>
</figure>

In the example, a leaf holding 10, 20, 30, 40 receives 25. It splits into 10, 20, 25 and 30, 40, and the parent gains separator 30. The figure uses the convention that the left page holds keys below its bound. Real systems differ on whether the bound is inclusive; PostgreSQL's README describes a subtree's key range as Ki < v ≤ Ki+1, which makes the upper bound inclusive.[^pg-nbtree]

Variable-size keys change the rule for choosing the split point. PostgreSQL tries to equalize the *bytes* on the two pages, not the number of items, and includes the incoming item in the calculation so it is sure to fit.[^pg-nbtree]

What happens to an entry too large for a page is an engine choice. Petrov describes overflow pages as a general technique: payload that does not fit in a page continues in linked overflow pages.[^petrov-overflow] PostgreSQL's btree does not take that route for index entries: its documentation says an index entry cannot exceed about one third of a page, after TOAST compression if applicable, so an oversized key can be rejected.[^pg-btree-doc]

## A split touches several pages

A split modifies the old page, the new page, the parent, and, in PostgreSQL, which also keeps left-links for backward scans, the old right sibling's left-link. That is why the tempting statement, "a split is atomic," is wrong. What the design offers is a sequence of steps, each leaving the tree valid, under a stated concurrency model.

The model used by PostgreSQL's `nbtree` follows Lehman and Yao. Each page has a **right-link** to its right sibling and a **high key**, an upper bound on the keys allowed on the page. If a search arrives at a page and its key is above the high key, the page must have split meanwhile, so the search follows the right-link. This lets readers cope with concurrent splits without holding locks on several levels at once, though PostgreSQL does add short page-level locks because its buffers are shared between backends.[^pg-nbtree][^petrov-blink]

| Point reached | State of the tree | Searches |
| --- | --- | --- |
| New page created and linked beside the old one | Right-link exists, parent has no downlink | Correct: right-link recovers the key |
| Parent separator inserted | Complete | Direct |
| Crash between the two, with a log to replay | Leaf-level action replays; downlink still missing | Still correct, but slower if many are missing |

PostgreSQL logs the leaf-level part of a split as one write-ahead log record and the parent insertion as a second. If a crash falls between them, the downlink is missing after recovery. The left page carries an incomplete-split flag, and the next insertion that passes through finishes the job, because a second split of the same page would otherwise not find where to insert its separator.[^pg-nbtree]

Without such a log, overwriting several pages is dangerous. A crash after only some are written can leave an orphan page that no parent points to, and hardware that cannot write a page atomically can leave a torn page.[^ddia-reliable] The log is the subject of the [next lesson](/system/learn/wal-and-crash-recovery/).

Deleting is gentler in PostgreSQL than splitting: it does not merge partly filled pages, only removes pages that become entirely empty.[^pg-nbtree]

<details class="knowledge-check">
<summary>A crash happens after a leaf split is on disk but before the parent has the new separator. Can a lookup for a key on the new page still succeed?</summary>

In a Lehman–Yao style tree, yes. The search lands on the old page through the parent, sees that its key is above that page's high key, and follows the right-link to the new page. The cost is an extra page read and a missing downlink that a later insertion should complete. In a design without such links or without a log, the same crash can leave an orphan page.

</details>

## Take it with you

A split moves half of a full page to a new page and adds a separator to the parent, possibly splitting upward to a new root. It is not one atomic write. Right-links, high keys, and write-ahead logging are what keep the tree searchable and recoverable at each step.

## References

[^ddia-btree]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, printed pp. 126–127 (PDF pp. 150–151). Supports page splitting into two half-full pages, propagation to the root with a new root created, balanced depth, and that most databases fit in a tree three or four levels deep. It also gives a four-level, 4 KiB, branching-factor-500 capacity example, whose total this lesson does not repeat because it depends on how levels are counted.
[^petrov-split]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 2, "Page splits" and "Page merges," printed pp. 39–42 (PDF pp. 59–62). Supports allocating a node, moving half the entries, promoting the separator to the parent, propagation to the root, and root splits increasing height.
[^petrov-overflow]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 4, "Overflow Pages," printed pp. 65–67 (PDF pp. 85–87). Supports overflow pages as a general B-tree technique for payload that does not fit in a page; it is not a statement about PostgreSQL.
[^pg-btree-doc]: PostgreSQL documentation (current docs), "B-Tree Indexes," Introduction: an index entry cannot exceed approximately one-third of a page, after TOAST compression if applicable. https://www.postgresql.org/docs/current/btree.html
[^petrov-blink]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 4, printed pp. 62–65 (PDF pp. 82–85), and Ch. 5, "Concurrency Control," printed pp. 105–108 (PDF pp. 125–128). Supports sibling links and high keys in Blink-trees, the half-split, and latch crabbing as the contrasting locking approach.
[^pg-nbtree]: PostgreSQL source repository, `src/backend/access/nbtree/README` (master branch): Lehman and Yao right-link and high key, page-level read locking because buffers are shared, byte-equalizing splits, root split, empty-page-only deletion, WAL logging of a split as separate atomic actions, the incomplete-split flag, and lazy completion of missing downlinks. https://github.com/postgres/postgres/blob/master/src/backend/access/nbtree/README
[^ddia-reliable]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4, "Making B-trees reliable," printed p. 128 (PDF p. 152). Supports overwriting several pages in a split as dangerous, orphan pages, torn pages, and the write-ahead log.
