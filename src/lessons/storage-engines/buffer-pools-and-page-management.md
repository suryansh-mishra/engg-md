---
title: "Buffer pools and page management"
subtitle: "A buffer pool keeps hot pages in memory, tracks which are pinned or dirty, and must write dirty pages before reusing their frames."
description: "How a page cache maps page ids to frames, why pinning and dirty flags constrain eviction, how LRU and CLOCK-style policies choose victims, what large scans do to a cache, and how eviction interacts with the log and checkpoints."
readingTime: "7 min"
---

Reading a page from disk is far slower than reading it from memory, and updating a page in place would be wasteful if it were written back after every change. The **buffer pool**, also called the page cache, holds a fixed number of pages in memory frames. Every read or write of a page goes through it, and the interesting work is deciding what stays, what leaves, and when changed pages get written.

## What the pool tracks

A page asked for by id is looked up in a **page table**. On a hit the page is used from memory. On a miss, the pool finds a frame, evicting a page if none is free, reads the page in, and records it.[^petrov-cache] Each frame carries a little state:

- A **pin count**. A page in use must not be evicted or moved; pinning keeps it in memory while a caller works with it.[^petrov-pin]
- A **dirty flag**, set when the page is modified so that its in-memory contents differ from the disk copy.[^petrov-cache]
- In engines with a log, the **LSN** of the last change to the page, used when the page is flushed, as the previous lesson showed.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/storage-engines/buffer-pool-frames.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/storage-engines/buffer-pool-frames.svg" width="960" height="540" loading="lazy" alt="A page table mapping pages 7, 12 and 31 to frames 0 to 2, four frames with different states: pinned and clean, dirty and unpinned, clean and unpinned, and free. A dirty frame is flushed after the log, then written to the data file; a miss reads into a free frame." />
  </a>
  <figcaption>Frame state decides what eviction costs: a pinned page cannot go, a clean page is simply reused, and a dirty page needs a write first.</figcaption>
</figure>

## Choosing a victim

A page that is clean and unpinned can be dropped immediately. A dirty page must be flushed before it is evicted, and a pinned or referenced one must be left alone.[^petrov-evict] To avoid stalling a query on a flush, some systems run a background process that writes pages likely to be evicted soon, and PostgreSQL has one, according to Petrov.[^petrov-evict]

Eviction follows a **replacement policy**, which tries to evict pages least likely to be needed soon. No policy can see the future, so each guesses from past access.[^petrov-policy]

- **FIFO** evicts the oldest-loaded page, regardless of use.
- **LRU** evicts the least recently used.
- **CLOCK** approximates LRU cheaply: frames sit in a ring with an access bit, and a sweeping hand clears set bits and evicts the first frame whose bit is already clear.
- **2Q, LRU-K, and LFU** variants try to separate pages touched once from pages touched repeatedly.

Take a pool of three frames under LRU and the reference sequence A, B, C, A, D, B:

| Access | Hit? | Evicted | Pages in the pool afterward |
| --- | --- | --- | --- |
| A | miss | none | A |
| B | miss | none | A, B |
| C | miss | none | A, B, C |
| A | hit | none | A, B, C (B is now least recent) |
| D | miss | B | A, C, D |
| B | miss | C | A, D, B |

One hit in six accesses. Which policy wins depends entirely on the access pattern and the cache size, so no ranking holds for every workload.

## Scans can flood a cache

A single pass over a very large table touches each page once. Under plain LRU those pages push out the useful ones. Petrov notes that PostgreSQL uses a circular buffer, a FIFO policy, for large sequential scans, and that a process can hint that pages should be loaded ahead of time and evicted right after use.[^petrov-policy][^petrov-evict]

## Writing dirty pages: checkpoints and the log

Dirty pages are not written on every change. Their flushes are coordinated with checkpoints, and log records can only be discarded for operations whose pages have been flushed, which is also why a dirty page cannot just be dropped.[^petrov-evict] The write-ahead rule applies at the moment of the write: the log through that page's LSN must be on stable storage first, as in [WAL and crash recovery](/system/learn/wal-and-crash-recovery/). PostgreSQL's checkpoint flushes the dirty pages needed so that every change logged before its redo record is in the data files, and spreads that I/O over a configurable fraction of the checkpoint interval.[^pg-wal-config] Because the pool keeps serving writes during that time, a page dirtied after the checkpoint began may still be dirty when it ends. That is expected: the log covers it, and a later checkpoint or eviction writes it. This is this lesson's reading of the documentation.

## The operating system's cache is a second layer

A file read also goes through the operating system's page cache. Many engines open files with `O_DIRECT` to bypass it, which avoids storing the same page twice. Petrov, writing in 2019, reports criticism of that approach because it was not asynchronous and had no readahead.[^petrov-cache] Read this as a limit of plain synchronous use, not of direct I/O itself. `O_DIRECT` only bypasses the OS cache. Whether I/O is asynchronous depends on the interface used with it, and an engine can combine direct I/O with asynchronous APIs and its own prefetching. That last point is this lesson's note rather than Petrov's claim, so check the engine's documentation for what it does. PostgreSQL's documentation, for one, treats OS caching as a layer that can hold pages written by a checkpoint, and offers `checkpoint_flush_after` to push them out.[^pg-wal-config] Each design makes its own choice here.

## What to watch

Pool size, hit ratio, and the number of dirty pages describe pressure, but a hit ratio alone does not say why it is low. A working set larger than the pool is one cause. Others are a cold cache after restart, a large sequential scan that touches each page once, and a replacement policy that evicts pages that are about to be reused. A high ratio can also hide a few slow misses. To tell these apart, look at the workload shape and the time window, the eviction and dirty-page counts, and read latency, and test with your own queries. For caching outside the database, see [TTL and eviction](/system/learn/ttl-and-eviction/).

<details class="knowledge-check">
<summary>A buffer pool is full and the least recently used page is dirty. Why can't the engine just drop it, and what must happen before its frame is reused?</summary>

Its changes exist only in memory, and the on-disk copy is stale, so dropping the page would lose them. The engine must write the page to the data file. Under write-ahead logging it must first make sure the log records for that page's changes, up to the page's LSN, are flushed. If the page is pinned, it cannot be chosen at all.

</details>

## Take it with you

A buffer pool is a page table plus frames with pin and dirty state. Eviction is cheap for clean unpinned pages and expensive for dirty ones, and replacement policies are guesses that suit some access patterns more than others.

## References

[^petrov-cache]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, "Buffer Management," printed pp. 81–82 (PDF pp. 101–102). Supports the page cache or buffer pool, the miss-then-evict flow, dirty pages, and `O_DIRECT` with the criticism of it.
[^petrov-pin]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, printed pp. 83–85 (PDF pp. 103–105). Supports pinning pages to keep them in memory.
[^petrov-evict]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, printed pp. 83–85 (PDF pp. 103–105). Supports eviction rules for clean, dirty, and referenced pages, background flushing in PostgreSQL, checkpoint coordination and WAL trimming, and prefetching with immediate eviction.
[^petrov-policy]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 5, "Page Replacement," printed pp. 85–88 (PDF pp. 105–108). Supports FIFO, LRU, CLOCK, 2Q, LRU-K, and LFU families, and PostgreSQL's circular buffer for large sequential scans.
[^pg-wal-config]: PostgreSQL documentation (current docs), "28.5. WAL Configuration": checkpoints flush dirty data pages so data files hold every change logged before the redo record, throttled checkpoint I/O (`checkpoint_completion_target`), and `checkpoint_flush_after` relative to the OS page cache. That pages dirtied during a checkpoint may remain dirty afterward is this lesson's inference. https://www.postgresql.org/docs/current/wal-configuration.html
