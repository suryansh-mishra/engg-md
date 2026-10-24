---
title: "Caching strategies"
description: "Compare write paths by where the acknowledgment falls and what a cut leaves behind, using a step-by-step crash simulation of write-through, write-around, delete-on-write, and write-back."
readingTime: "7 min"
---

The strategy names say who touches the cache and the store. What matters in operation is narrower: **which copies hold a write at the moment you acknowledge it**, and **what repairs the copies when they disagree**. Answer those two questions for a strategy and you know its failure behavior without memorizing a table.

## Two questions

At acknowledgment, a write may be in the store only (write-around, delete-on-write), in both (write-through), or in the cache only (write-back). After a partial failure, the disagreement is repaired by a retry, a timer, an invalidation, a flush, or by nothing at all. The read side, cache-aside versus read-through, changes who runs the miss logic, not what a write guarantees.[^deep-caching-strategies-azure] [^deep-caching-strategies-aws]

## Cutting every path short

[caching-strategies.py](/examples/terms/caching-strategies.py) models each write path as an ordered list of steps over two dictionaries that both start with `k=v1`. It "crashes" before each step in turn, then reports what the store and cache hold. This is a simulation of step order, not a run of Redis or a database, and it has no concurrent writers.

```python
PATHS = {
    "write-through, store first": [("store write", store_put), ("cache write", cache_put), ("ack", ack)],
    "write-through, cache first": [("cache write", cache_put), ("store write", store_put), ("ack", ack)],
    "update store, delete key": [("store write", store_put), ("cache delete", cache_delete), ("ack", ack)],
    "write-around": [("store write", store_put), ("ack", ack)],
    "write-back": [("cache write", cache_put), ("ack", ack), ("flush", flush)],
}
```

```text
write-through, store first
  crash before cache write store=v2 cache=v1 acked=False -> cache stale
write-through, cache first
  crash before store write store=v1 cache=v2 acked=False -> cache ahead of store
write-around
  no crash               store=v2 cache=v1 acked=True  -> cache stale
write-back
  crash before flush     store=v1 cache=v2 acked=True  -> acked, only in cache
write-back, ack then cache lost: ACKED WRITE LOST
```

Reading the lines:

- **Store first** leaves the old value in the cache. No acknowledgment was sent, so the client retries, but until a retry or expiry the cache serves v1.
- **Cache first** is worse: readers can see v2 although the store never received it. If the store write then fails for good, the cache holds a value that never existed anywhere authoritative.
- **Write-around** goes wrong with no crash. If the key was already cached, a store-only write leaves the old entry in place, so the strategy needs an invalidation or a TTL for keys that are read.
- **Write-back** acknowledges at step 2. The store still has v1 and the only copy of v2 is in the cache. If the cache survives, the flush completes. If the cache is lost first, an acknowledged write is gone.

<figure class="lesson-figure">
  <a href="/images/terms/caching-strategies.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/caching-strategies.svg" width="960" height="440" loading="lazy" alt="Five write paths drawn as ordered steps with the acknowledgment step shaded. A cut between the first two steps of the write-through and delete-on-write paths leaves a stale or phantom cache entry; write-around leaves an existing entry old; write-back acknowledges before the flush." /></a>
  <figcaption>The shaded box is the acknowledgment, and its position is the durability boundary the client is promised: whatever sits to its left is done when success is returned. Work to its right can still be unfinished then, and a write-back acknowledgment says only that the cache has the write, not that it was flushed.</figcaption>
</figure>

| Strategy | Ack after | A cut leaves | What repairs it |
|---|---|---|---|
| Write-through | Store and cache | Stale or phantom cache entry | Client retry, TTL |
| Update store, delete key | Store and delete | Old entry still cached | Delete retry, TTL, change feed |
| Write-around | Store | Any cached entry stays old | TTL or explicit invalidation |
| Write-back | Cache | Acknowledged write only in cache | Flush, plus the cache's own durability |

## The misconception: write-through is consistent

Write-through narrows the stale window, but two updates in two systems are still not one transaction.[^deep-caching-strategies-xu] Beyond the crash gaps above, two concurrent writers can reach the store in order 1, 2 and the cache in order 2, 1, leaving the cache on the older value with no error anywhere. That is the dual-write race, which remains permanent until something rewrites the entry.[^deep-caching-strategies-ddia] Invalidating instead of updating, putting one writer per key, versioning entries, or driving the cache from the store's change log all remove that race, and the [freshness and invalidation](/system/learn/freshness-and-invalidation/) lesson covers the ways that can still fail.

Write-back is a durability decision, not a speed setting. The exposed writes are those acknowledged but not yet durable or replicated. With a Redis-like store that depends on its persistence settings: a documented append-only configuration that fsyncs each second can lose about a second of writes, and snapshots can lose more.[^deep-caching-strategies-redis] Treat a write-back cache as a database for those writes. [Cache failure and database fallback](/system/learn/cache-failure-and-database-fallback/) covers the read side of losing a cache.

For the term itself, start at [cache](/notebook/cache/); the race that the write paths here leave open is detailed in [cache invalidation](/notebook/cache-invalidation/); the lesson on [cache-aside and write patterns](/system/learn/cache-aside-and-write-patterns/) sets out the operating rules for each pattern.

<details class="knowledge-check">
<summary>A write-back cache acknowledges each write and flushes dirty entries every 500 ms. The node loses power. Which writes can be lost, and does replicating the cache to a second node fix that?</summary>

Any write acknowledged but not yet flushed to the store, and not yet held durably elsewhere. That is up to roughly the last flush interval of writes, more if flushing lags. Replicating each write to a second node before acknowledging shrinks the exposure to a failure of both nodes before the flush. Replicating asynchronously still leaves a window, so neither choice removes the risk entirely.

</details>

## Takeaway

For any strategy, ask where the acknowledgment sits and which mechanism repairs a cut. Write-through is not atomic, write-around needs an invalidation story for cached keys, delete-on-write needs bounded lifetime as a backstop, and write-back makes the cache responsible for durability.

## References

[^deep-caching-strategies-azure]: Microsoft Azure Architecture Center, ["Cache-Aside pattern"](https://learn.microsoft.com/en-us/azure/architecture/patterns/cache-aside), "Problems and considerations" and the example's note on update order. Supports the read and write steps, no consistency guarantee, and the staleness window after writes.
[^deep-caching-strategies-aws]: AWS Whitepaper, ["Database Caching Strategies Using Redis: Caching patterns"](https://docs.aws.amazon.com/whitepapers/latest/database-caching-strategies-using-redis/caching-patterns.html). Supports lazy loading and write-through as named patterns and their trade-offs.
[^deep-caching-strategies-xu]: Alex Xu, *System Design Interview: An Insider's Guide*, 2nd ed., ch. 1 "Considerations for using cache," PDF pp. 15–16 (no printed page number visible in the supplied PDF). Supports that keeping the store and cache consistent is difficult because their updates are not in a single transaction.
[^deep-caching-strategies-ddia]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 12, "Databases and Streams," "Keeping Systems in Sync," printed pp. 501–502 (PDF pp. 525–526). Supports the dual-write interleaving that leaves two systems inconsistent with no error. The book's example is a search index; the two-writer cache ordering here is an analogy.
[^deep-caching-strategies-redis]: Redis documentation, ["Redis persistence"](https://redis.io/docs/latest/operate/oss_and_stack/management/persistence/). Supports AOF with fsync every second losing about one second of writes in a crash and RDB snapshots losing more. It is product documentation and may change between versions.
