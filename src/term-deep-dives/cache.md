---
title: "Cache"
description: "How a cache changes the load on its source, what a hit does and does not promise, and the one test that shows whether something is really a cache."
readingTime: "6 min"
---

The short definition says a cache is a copy. Run one, and three consequences follow: the copy is a load-shedding device for the source, the copy answers on its own authority until something replaces it, and the system must stay correct when the copy is gone.

## What a cache buys

Every request pays the cost of a lookup. A miss pays that cost and then the trip to the source as well, so with hit ratio *h*, mean latency is about the lookup time plus (1 − *h*) times the source time. Source load follows the same shape: it is the miss ratio times the request rate. That makes the last few percent of hits valuable. Going from 90% to 99% hits cuts source reads tenfold, from 100 per 1,000 requests to 10. The effect on mean latency depends on how large the source time is next to the lookup time. With a 1 ms lookup and a 20 ms source, the mean falls from 3 ms to 1.2 ms: 1.8 ms less in absolute terms and 2.5 times lower in relative terms. As the source time grows much larger than the lookup time, the mean approaches (1 − *h*) times the source time and the relative improvement approaches tenfold. Which figure matters depends on whether you care about a user's wait, the source's load, or both.

A hit ratio is not a property of the cache product. It comes from *locality of reference*: whether requests repeat keys, and whether the cache is big enough to hold the keys that repeat.[^deep-cache-vit] It also describes steady state. A cache that restarts empty has a miss ratio near 100% until it warms, so a source sized for 99% hits can be flattened by a cache restart. Size the source and the miss path for the cold case, or limit concurrent fills as in [stampedes and concurrent fills](/system/learn/stampedes-and-concurrent-fills/).

## A worked example

[cache.py](/examples/terms/cache.py) runs the same 2,000 requests, 80% of them on 8 hot keys, through an LRU cache of three sizes in front of a source that counts its reads. It is a simulation of one in-process cache, not a measurement of any product. The latencies are illustrative constants (1 ms hit, 20 ms miss).

```python
class LruCache:
    """A rebuildable copy: it may lose any entry and never decides what is true."""

    # __init__ omitted

    def get(self, key, source):
        if key in self.items:
            self.items.move_to_end(key)
            self.hits += 1
            return self.items[key]
        self.misses += 1
        value = source.read(key)
        self.items[key] = value
        if len(self.items) > self.capacity:
            self.items.popitem(last=False)
        return value
```

```text
capacity  hit ratio  source reads  mean ms
       4      0.324          1352    14.52
      16      0.791           418     5.18
      64      0.849           303     4.03
```

Four slots cannot hold eight hot keys, so they push each other out and the hot set mostly misses. Sixteen slots hold all of it, and the hit ratio more than doubles while source reads fall from 1,352 to 418. Going to 64 gains little more, because the remaining misses are long-tail keys that rarely repeat. Capacity helps until it covers what actually repeats.

<figure class="lesson-figure">
  <a href="/images/terms/cache.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/cache.svg" width="960" height="440" loading="lazy" alt="A reader gets a hit from a cache without touching the source, or a miss that makes the cache read the source and fill a copy. A writer updates the source directly and sends nothing to the cache, so its copy goes old." /></a>
  <figcaption>The reader's path ends at the cache on a hit. The writer's path ends at the source, and nothing connects it to the copy.</figcaption>
</figure>

## Roles set obligations

What you owe depends on what happens if an entry vanishes.

| Role | If the entry is lost | What you must provide |
|---|---|---|
| Read cache | Next read is a miss and is slower | A staleness bound and a miss path that survives load |
| Write-back buffer | An unflushed write is gone | Persistence or replication, as for a database |
| Fast primary store | The data is gone | Everything a database owes: durability and backups[^deep-cache-redis] |

## The misconception: a hit is current

The last lines of the program change the source and ask the cache again. The cache has no way to know.

```text
hit after source change: 'v1-7'; after losing the cache: 'v2-7'; source reads: 2
```

The hit returned the old value with full confidence, and only losing the cache produced the new one. A hit says "I have a copy", not "my copy is current". HTTP draws the same line. A freshness lifetime is a reuse policy: while a stored response is fresh, a cache may serve it without asking the origin, which is permission from the origin's estimate, not proof that the origin still agrees. Freshness is also not the only way to reuse a response. A stale response can be validated with a conditional request, and a cache must not reuse any stored response unless other conditions hold too, such as a matching `Vary` selection and no `no-cache` directive unless it is successfully validated.[^deep-cache-rfc9111] A generic cache like the one in the program has none of that machinery, so its only evidence is its own copy. Deciding how stale is acceptable is a requirement of the data, not a setting of the cache. The second half of that output is also a test you can apply to any system. If flushing the "cache" loses data, it was a database. If flushing it only costs time, it was a cache.

Next, see [caching strategies](/notebook/caching-strategies/) for who writes the copy, [cache invalidation](/notebook/cache-invalidation/) for removing stale copies, and [cache layers and cache keys](/system/learn/cache-layers-and-cache-keys/) for where copies live between a client and the database.

<details class="knowledge-check">
<summary>A cache with a 95% hit ratio fronts a database that handles 100 reads per second. Traffic is 1,000 requests per second. The cache restarts empty. What does the database see, and what limits the damage?</summary>

In steady state it sees 5% of 1,000, or 50 reads per second. Right after the restart nearly every request misses, so up to about 1,000 reads per second arrive at a database that handles 100. It stays overloaded until the cache warms, and slow reads make that worse. Limit it by warming the cache, coalescing concurrent fills for the same key, capping concurrent fills, or shedding load until the database recovers.

</details>

## Takeaway

A cache converts a hit ratio into reduced source load, so size the source for the miss path and the cold start, not for the average. A hit proves only that a copy exists. Keep the copy disposable, set its staleness bound per kind of data, and apply the flush test: if losing it loses data, treat it as a database.

## References

[^deep-cache-vit]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4 (February 2021), ch. 14 "Duplication," §14.3 "Caching," printed pp. 152–153 (PDF pp. 154–155). Supports the definition of hits and misses and the need for locality of reference. The miss-ratio load arithmetic and the cold-start sizing advice are the author's.
[^deep-cache-redis]: Redis documentation, ["Redis persistence"](https://redis.io/docs/latest/operate/oss_and_stack/management/persistence/). Supports that RDB snapshots and the append-only file are how Redis data survives a restart, so a store that is the only copy must use them.
[^deep-cache-rfc9111]: R. Fielding et al., [RFC 9111, "HTTP Caching"](https://www.rfc-editor.org/rfc/rfc9111.html), §4 (conditions for reusing a stored response, including `Vary` matching and `no-cache`), §4.2 "Freshness" (a response is fresh while its age has not exceeded its freshness lifetime, and stale after), and §4.3 "Validation" (a cache that cannot serve a stored response can use a conditional request to let the origin choose a valid stored response or replace it).
