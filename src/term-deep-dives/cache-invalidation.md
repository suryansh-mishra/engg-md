---
title: "Cache invalidation"
description: "Treat invalidation as an ordering problem: enumerate the interleavings where a late fill beats a delete, and see what a version guard, a tombstone, and a monotonic version source each add."
readingTime: "8 min"
---

Invalidation sounds like one command: delete the key. It is really a claim about ordering. "Delete" means "no copy read before this moment should be served", but a cache entry does not record when its data was read. Something has to carry that information, or a slow reader can put an old value back.

## Try every interleaving

One reader runs three steps: cache miss, database read, cache fill. One writer runs two: commit, then invalidate. Each side keeps its own order, so there are only 10 ways to interleave them. [cache-invalidation.py](/examples/terms/cache-invalidation.py) runs all 10 for four designs and counts the runs that end with a live cache entry older than the database. It is a bounded model: one reader, one writer, a dictionary each for the cache and database, no tombstone expiry in the 10-run count, and each cache call atomic by construction. That is a finite check of one pair of operations, not a proof about a distributed system. Nothing here ran against Redis, and a real guarded fill would need one atomic server-side operation.

```python
    def tombstone(self, key, version):
        current = self.entries.get(key)
        if current is None or current[0] < version:
            self.entries[key] = (version, None)

    def fill_not_older(self, key, version, value):
        current = self.entries.get(key)
        if current is None or version >= current[0]:
            self.entries[key] = (version, value)
            return True
        return False
```

```text
delete after commit              stale in 1 of 10 interleavings
delete before commit             stale in 6 of 10 interleavings
version guard, delete forgets    stale in 1 of 10 interleavings
version guard + tombstone        stale in 0 of 10 interleavings
```

The single failing interleaving for "delete after commit" is the one where the reader reads before the commit and fills after the delete: miss, read v1, commit v2, delete, fill v1. The "1 of 10" is a count of orderings, not a probability. It shows only that the ordering exists, and slow queries, pauses, and retries make it real. Deleting *before* the commit is far worse: any v1 fill after the delete stays until it expires or is invalidated again, and that happens in 6 of 10. That is why the order is write, then invalidate.[^deep-cache-invalidation-azure]

A version guard that a delete can erase does not help. `delete` removes the entry together with the version it held, so a later fill finds nothing to compare against. The tombstone keeps the key with only a version, and the late v1 fill is refused.

<figure class="lesson-figure">
  <a href="/images/terms/cache-invalidation.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/cache-invalidation.svg" width="960" height="440" loading="lazy" alt="A six-step table of one interleaving. After the writer commits version 2 and invalidates, the plain cache is empty and accepts the reader's late version 1 fill, while the cache with a tombstone remembers version 2 and refuses it." /></a>
  <figcaption>Step 5 is the same reader action in both columns. Only the cache that remembered a version can tell it is late.</figcaption>
</figure>

## Three conditions on the guard

The program's last two checks show where the fix can be broken.

```text
fill of version 1 after the tombstone expired accepted: True
fill of recreated row at reset version 1 accepted: False
```

- **A finite tombstone lifetime is not a safety proof.** Once the tombstone expires, the old fill passes, as the first output line shows. What has to be bounded is when an old fill can be *applied at the cache*, not when the client sent it. A client that checks "this read took under 5 seconds" can still pause after the check, and its cache command can sit in a network queue or retry buffer until after the tombstone is gone. With unbounded pauses and queues, no finite TTL is safe. There are three sound ways out. (1) Keep an independent per-key high-water mark or generation indefinitely, so no fill below it is ever accepted; indefinite retention is a valid design, with a cost in memory that you can budget. (2) Rebuild or revalidate the mark durably, for example from the database's current version, before accepting a fill. (3) Have the cache itself enforce an admission or expiry rule, such as a lease or a fill deadline checked at the server, and state the clock and delay assumptions that make it safe.
- **Versions strictly advance and survive delete and recreate.** Each distinct authoritative version of a key must get a larger stamp than every earlier one, including across a delete followed by an insert. A per-row counter that restarts looks older than the mark, and the guard then refuses the new row, as the second output line shows. Use a store-wide sequence, a log position, or a commit-order stamp. Ordinary wall-clock timestamps are not enough: clocks step and skew, and two commits can share a reading.
- **The comparison must be atomic at the cache.** Check-then-fill from the client reintroduces the race inside the guard. The idea is the same as a fencing token: the resource that is protected does the comparison.[^deep-cache-invalidation-ddia-fence]

## What "write then delete" does not prove

It narrows the window. It does not show that the cache is fresh. The techniques compare like this:

| Technique | Closes the late-fill race? | Still needed |
|---|---|---|
| Delete after commit | No | A TTL as backstop |
| Second delayed delete | Only if every stall and queue delay is shorter than the delay | A bound that holds at the cache |
| Version guard plus tombstone | Yes, while the mark is retained | Atomic compare, monotonic version, a retention or admission rule |
| Invalidation from the change log | Keeps invalidations in commit order | A guard against reader fills |

A crash between the commit and the delete leaves the old entry, so the delete also needs a retry path, such as driving it from the change log, as in [freshness and invalidation](/system/learn/freshness-and-invalidation/). Dual writes to two systems can interleave into permanent disagreement with no error.[^deep-cache-invalidation-ddia] And an origin can invalidate only the caches that the unsafe request passes through; browsers and CDN nodes elsewhere keep serving until expiry or revalidation.[^deep-cache-invalidation-rfc9111]

Related terms: [TTL and eviction](/notebook/ttl-and-eviction/) is the expiry backstop; [caching strategies](/notebook/caching-strategies/) is where the write paths come from; the lesson on [stampedes and concurrent fills](/system/learn/stampedes-and-concurrent-fills/) covers how many readers fill at once.

<details class="knowledge-check">
<summary>A design uses a version guard with a tombstone that lives 5 seconds, and clients drop any fill whose database read took over 5 seconds. Is the guard sound?</summary>

No. The client's check happens before it sends the fill. It can pause after the check, or its cache command can be delayed in a queue, so the fill is applied after the tombstone has expired and the old value is accepted. Keep a per-key high-water version indefinitely, or reconstruct and revalidate it from the database before accepting a fill, or have the cache enforce a fill deadline with stated clock and delay assumptions. A TTL on every entry remains a backstop for staleness, not a replacement for the fence.

</details>

## Takeaway

Invalidation works only when the cache can compare a fill against something. Commit first, invalidate second, and keep a version fence for as long as an old fill can still be applied at the cache, which with unbounded delays means indefinitely or until it is revalidated. Take versions from a source that strictly advances across delete and recreate, and give every entry a lifetime anyway.

## References

[^deep-cache-invalidation-azure]: Microsoft Azure Architecture Center, ["Cache-Aside pattern"](https://learn.microsoft.com/en-us/azure/architecture/patterns/cache-aside), "Problems and considerations" and the example's note on the order of update and delete. Supports that invalidating before the store update lets a reader re-cache the outdated item, and that the pattern does not guarantee consistency.
[^deep-cache-invalidation-ddia]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 12, "Databases and Streams," "Keeping Systems in Sync," printed pp. 501–502 (PDF pp. 525–526). Supports the dual-write interleaving that leaves two systems permanently inconsistent without an error. The book's example is a search index; the cache case is an analogy.
[^deep-cache-invalidation-ddia-fence]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed., ch. 9, "Distributed Locks and Leases" (fencing tokens), printed pp. 375–376 (PDF pp. 399–400). Supports a monotonically increasing token checked by the storage side so a delayed writer is rejected. The cache version guard, and the point that the check must be enforced where the fill is applied, are this page's analogy to that mechanism, not something the book describes.
[^deep-cache-invalidation-rfc9111]: R. Fielding et al., [RFC 9111, "HTTP Caching"](https://www.rfc-editor.org/rfc/rfc9111.html), §4.4 "Invalidating Stored Responses." A cache must invalidate the target URI on a non-error response to an unsafe request, which applies to caches that see the request, not to others.
