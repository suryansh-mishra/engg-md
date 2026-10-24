---
title: "Cache-aside and write patterns"
subtitle: "The application loads on a miss and invalidates on a write, and no step makes the two copies consistent."
description: "Follow a cache-aside read and write step by step, see why a write updates the database before deleting the key, handle a failed delete, and compare write-through and write-behind."
readingTime: "6 min"
---

In **cache-aside**, the application talks to both the cache and the database. On a miss it loads the data and stores it in the cache itself. The cache is a plain key-value store that knows nothing about the database. In an **inline** cache, the cache performs that fetch on a miss, and the client only talks to the cache.[^v08] Sources use "read-through" for both flows, so ask who performs the load on a miss rather than trusting the name.[^xu1]

## The read path

```python
def get_book(tenant, book_id):
    key = f"v1:tenant={tenant}:book={book_id}"
    value = cache.get(key)                     # None on a miss
    if value is not None:
        return value
    value = db.query_book(tenant, book_id)     # source of truth
    if value is not None:
        cache.set(key, value, ex=300)          # always pass an expiry
    return value
```

A miss costs the cache lookup, the database query, and the cache write, so a cache with a low hit rate adds work.[^azure-aside] The expiry is explicit because Redis `SET` discards any existing time to live on the key. An update path that forgets `ex=` silently makes the entry permanent.[^redis-set]

## The write path

When the application changes data, it writes the database and then deletes the cached key. The next read misses and reloads the new row.[^azure-aside] The order matters. If the key is deleted first, a reader can miss, read the old row before the write commits, and put the old value back.[^azure-aside] Delete after `COMMIT` has returned (see [Reads, writes, and commit](/system/learn/reads-writes-and-commit/)).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/caching/cache-aside-read-and-write.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/caching/cache-aside-read-and-write.svg" width="960" height="540" loading="lazy" alt="Sequence between application, cache, and database. Read on a miss: get key, miss, select the row, row returned, set key with expiry. Write: update and commit, committed, then delete key. A note says a failed delete leaves the old entry until it expires or is deleted." />
  </a>
  <figcaption>The application performs every step. The delete is a separate call from the commit.</figcaption>
</figure>

The application deletes rather than writing the new value into the cache. Two concurrent writers that each update the database and then a second system can land in different orders in each, leaving the copies permanently different with no error raised.[^ddia-dual] Deleting makes the database the only source of the next value.

Deleting does not make the cache consistent. Between the commit and the delete, readers can see the old value. Another process can change the database without touching the cache. A reader that loaded before the commit can still store its older row after the delete, which the next lesson examines.[^azure-aside]

## When the delete fails

If the commit succeeds and the delete times out, the application does not know whether the delete ran (see [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/)). A delete of an absent key leaves the same state, so it is safe to retry, within a deadline. If it keeps failing, the old entry stays until its expiry. This is why every entry needs one: it is the backstop for lost deletes, not a promise that data is current.

## Write patterns compared

| Pattern | On write | Next read | Main risk |
|---|---|---|---|
| Cache-aside, invalidate | Write the database, delete the key | Miss, reload | Stale entry if the delete is lost or races |
| Write-through | One write operation updates store and cache | Sees the new value after success | The cache layer must keep both in step |
| Write-behind | Update the cache, write the store later | Sees the new value at once | Cache holds the only copy until flushed |

Write-through updates the store and the cache in the same write operation, so readers see the new value right after a successful write. Azure's guidance suggests it when read-heavy paths need read-after-write freshness.[^azure-aside] Write-behind makes the cache the only copy until the flush, which conflicts with the rule that memory is volatile and cache restarts lose data.[^xu1] That is an inference from the two sources, not a documented property of every product. Use it only where losing recent writes is acceptable.

Start with cache-aside, delete after commit, and an expiry. Move to another pattern when a named freshness requirement fails.

<details class="knowledge-check">
<summary>A handler commits an update, then its <code>DEL</code> times out. What should it do, and what can a reader see?</summary>

Retry the delete a bounded number of times, because deleting an absent key is safe to repeat. Report the write as committed, since the database is the source of truth. Until a delete succeeds or the entry expires, readers can still see the old value, so the expiry sets the worst case.

</details>

## Takeaway

Cache-aside loads on a miss and invalidates on a write, updating the database first. Nothing in it makes the cache and database agree: lost deletes and races leave stale entries until expiry.

## References

[^v08]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4 (February 2021), ch. 14 "Duplication," §14.3.1 "Policies," printed pp. 152–153 (PDF pp. 154–155). Supports the aside versus inline distinction. It names the client-driven flow "aside cache," the other "inline."
[^xu1]: Alex Xu, *System Design Interview: An Insider's Guide*, 2nd ed., ch. 1 "Cache tier" and "Considerations for using cache," PDF pp. 15–16 (no printed page number visible in the supplied PDF). Supports calling the check-cache, query-on-miss, store flow a "read-through cache," and that cache memory is volatile so important data belongs in a persistent store.
[^azure-aside]: Microsoft Learn, ["Cache-Aside Pattern - Azure Architecture Center"](https://learn.microsoft.com/en-us/azure/architecture/patterns/cache-aside), sections "Solution," "Problems and considerations" (consistency, staleness after writes), and the example's note on update order. Supports the read and write steps, write-then-invalidate order, no consistency guarantee, the staleness window, write-through freshness, and the low-hit-rate caution in "When to use this pattern."
[^redis-set]: Redis documentation, ["SET"](https://redis.io/docs/latest/commands/set/). Supports that a successful `SET` discards the key's previous time to live unless `KEEPTTL` is given, and the `EX` expiry option.
[^ddia-dual]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 12 "Stream Processing," "Databases and Streams," "Keeping Systems in Sync," printed pp. 501–502 (PDF pp. 525–526). Supports dual writes (including invalidating cache entries) and the interleaving that leaves two systems permanently inconsistent without an error. The book's worked example uses a search index, applied here by analogy.
