---
title: "Freshness and invalidation"
subtitle: "Deleting a key on write is not enough: a slow reader can refill it with the old value."
description: "Set a freshness requirement per kind of data, compare expiry, writer deletes, versioned keys, and change data capture, and trace the race in which a stale refill follows an invalidation."
readingTime: "7 min"
---

**Freshness** is how old a served copy may be compared with the source, a requirement per kind of data. **Invalidation** removes or replaces a copy before it would expire.

## Decide the requirement first

In the library platform, a book's title can lag by minutes and a reservation count by seconds. A librarian who just changed a book's status must see the new status on the next page load: read-your-writes (see [Requirements and invariants](/system/learn/requirements-and-invariants/)). If no requirement says how stale a read may be, decide that before caching it.

## Four ways to keep copies fresh

| Mechanism | How the copy is replaced | What can still go wrong |
|---|---|---|
| Expiry | The entry ages out | Stays until it expires, and may be old when stored |
| Writer deletes the key | The code that commits also deletes | A writer path that forgets; a lost delete; the race below |
| Versioned keys | The key contains a row or namespace version, so old entries are no longer read | Readers must learn the current version from an authoritative source |
| Change data capture (CDC) | A consumer of the database's change log updates or deletes keys | Lag, and the initial snapshot |

Delete-on-write is the default from [Cache-aside and write patterns](/system/learn/cache-aside-and-write-patterns/). It needs every writer to do it: an external process can change the store at any time, unseen by the cache.[^azure-aside] The database and cache updates are not one transaction.[^xu1]

## The invalidation and refill race

Reader A misses and reads version 1. Before A stores it, B commits version 2 and deletes the key. A then stores version 1.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/caching/invalidation-refill-race.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/caching/invalidation-refill-race.svg" width="960" height="540" loading="lazy" alt="Sequence between reader A, writer B, cache, and database. A gets a miss, A reads version 1 from the database, B commits version 2, B deletes the key, then A sets the key to version 1. The cache holds version 1 while the database holds version 2." />
  </a>
  <figcaption>The delete ran before the refill, so it could not undo it.</figcaption>
</figure>

No step failed, yet the cache holds a value the database no longer has. This resembles the dual-write race, where interleaved updates leave two systems permanently inconsistent with no error, and Microsoft describes the same effect for the wrong delete order.[^ddia-dual][^azure-aside] The window runs from A's read to A's cache write, and delays have no fixed upper bound.

## Narrowing the race

A **delayed second delete** sent after a pause shortens the stale period, but a reader stalled longer still refills afterward. It lowers the chance and does not close the race.

A **version-checked fill** rejects older fills while a newer version is retained. Every cached value carries the row's version, and the fill is one atomic cache operation, such as a Redis script, that writes only if the cache holds no newer version. A plain delete leaves nothing to compare, so the writer stores a marker with the new version instead; a fill of version 1 is then rejected. This borrows the fencing-token idea: the storage side rejects a write numbered lower than one it already accepted, so it needs a store that can compare or write conditionally.[^ddia-fence] Applying it to a cache is the author's design. The protection lasts only while the marker or newer value stays: when it expires, is evicted, or the cache is lost, a delayed reader holding version 1 can fill again and the race reopens.

## CDC does not remove the race by itself

A single database's change log carries changes in its commit order, and consumers that apply them in that order cannot see two writers reordered.[^ddia-cdc] That needs one ordered source and a consumer preserving per-key order; parallel workers, shards, or partitions give no global order (the author's caution). Consumers are usually asynchronous, so replication lag applies, and a new consumer needs a snapshot tied to a stream position. In-order deletes still do not stop a slow reader storing its older row afterward (the author's inference).

<details class="knowledge-check">
<summary>A reader starts a database read at t=0 that stalls for 3 s. A writer commits and deletes the key at t=1. The reader stores its value at t=3, with an expiry of 300 s. What do later reads see, and why does a second delete at t=2 not help?</summary>

Later reads see the old value until about t=303 or the next delete; the data was already stale when stored. A delete at t=2 runs before the store at t=3 and removes nothing. A delayed delete helps only if it lands after the store, and stalls are unbounded.

</details>

## Takeaway

Start from how stale each kind of data may be. A delete on write can be followed by a stale refill from an earlier reader. A short expiry limits how long a stored entry stays, not how old its data is, so protect data that needs more with a version check.

## References

[^azure-aside]: Microsoft Learn, ["Cache-Aside Pattern - Azure Architecture Center"](https://learn.microsoft.com/en-us/azure/architecture/patterns/cache-aside), sections "Problems and considerations" (consistency; staleness after writes) and the "Example" note on the order of update and delete. Supports that the pattern does not guarantee consistency, that an external process can change the store without the cache seeing it, and that deleting first lets a reader re-cache the outdated item.
[^xu1]: Alex Xu, *System Design Interview: An Insider's Guide*, 2nd ed., ch. 1 "Considerations for using cache," PDF pp. 15–16 (no printed page number was visible in the supplied PDF). Supports that keeping the data store and cache consistent is difficult because their updates are not in a single transaction.
[^ddia-dual]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 12 "Stream Processing," "Databases and Streams," "Keeping Systems in Sync," printed pp. 501–502 (PDF pp. 525–526). Supports the dual-write race, in which interleaving leaves two systems permanently inconsistent with no error. The book's example is a search index; the cache case is an analogy.
[^ddia-cdc]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., ch. 12 "Change Data Capture" and "Implementing CDC," printed pp. 503–505 (PDF pp. 527–529). Supports that CDC applies changes in the source database's order when consumers apply them in that order, that it is usually asynchronous so replication-lag issues apply, and that a new consumer needs a snapshot tied to a known position in the change log. The per-key, shard, and parallel-worker caution is the author's.
[^ddia-fence]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., ch. 9 "The Trouble with Distributed Systems," "Distributed Locks and Leases" (fencing tokens), printed pp. 375–376 (PDF pp. 399–400). Supports a monotonically increasing token that the storage side checks to reject delayed writes, and that the storage service must compare tokens or support a conditional write.
