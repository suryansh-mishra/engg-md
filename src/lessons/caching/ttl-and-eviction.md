---
title: "TTL and eviction"
subtitle: "A time to live bounds how long an entry may stay, not how current it is, and memory pressure can remove it sooner."
description: "Separate expiration from eviction, see why a TTL limits an entry's age without making it current, choose eviction policies, and handle negative caching and noisy tenants."
readingTime: "7 min"
---

Two different mechanisms remove cache entries. **Expiration** is an age rule: an entry stays at most its **time to live** (TTL). **Eviction** is a capacity rule: when the cache is full, it drops entries to make room. They have separate policies and separate failure signs.[^v08]

| | Expiration (TTL) | Eviction |
|---|---|---|
| Trigger | Entry's age passes its TTL | Memory limit reached |
| You choose | A lifetime per entry | A policy for which entries go |
| Entry may disappear early? | No | Yes |
| Too aggressive means | Constant refetching | Low hit rate, lost hot entries |

## A TTL bounds age, not currency

A TTL says how long the cache may keep a copy. It does not say the copy matches the source. If the source changes one second after the fill, the entry is stale for almost its whole lifetime. The timeline shows that, plus two other facts.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/caching/ttl-vs-eviction-timeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/caching/ttl-vs-eviction-timeline.svg" width="960" height="540" loading="lazy" alt="Timeline in seconds. Entry 1 has a 60 second TTL and is stale for 40 seconds after the source changes at second 20. Entry 2 is evicted at second 35, before its TTL ends. Entry 3 is read from the database at second 0 and cached at second 5, so it is 65 seconds old when its TTL ends." />
  </a>
  <figcaption>Entry 1 is stale before it expires. Entry 2 leaves before it expires. Entry 3 outlives its TTL as data.</figcaption>
</figure>

The TTL starts when the entry is written, not when the data was read. A fill that reads the database at t=0 and writes the cache at t=5 holds data that is 65 seconds old when a 60 second TTL ends. Pick the TTL from the freshness requirement in [Freshness and invalidation](/system/learn/freshness-and-invalidation/), not from habit. Too short, and the application keeps fetching and re-adding data. Too long, and data goes stale.[^azure-aside]

Illustrative load check: 10,000 hot keys with a 60 s TTL can cost up to about 167 refills per second (10,000 ÷ 60) at the database, even when nothing changes. Jitter, a small random amount added to each TTL, stops entries filled together from expiring together; this is the author's practical advice, not a sourced rule.

## Set the TTL on every write

In Redis, `SET key value EX 60` stores the value with a 60 second expiry. A later `SET` without `EX`, `PX`, or `KEEPTTL` discards the existing TTL, so a code path that rewrites a key can silently make it permanent.[^redis-set] Expiry is also lazy: a key is removed when accessed after its time, and a background process samples keys for the rest, so expired keys may still hold memory for a while.[^redis-expire]

## Eviction policies

When `maxmemory` is reached, Redis acts according to `maxmemory-policy`.[^redis-evict]

| Policy family | Behavior |
|---|---|
| `noeviction` | Writes that add data return errors; reads still work |
| `allkeys-*` (LRU, LFU, random) | Any key may be evicted |
| `volatile-*` | Only keys with a TTL may be evicted; with no such key, behaves like `noeviction` |

Redis LRU is approximate: it samples keys. Choose one policy to fit the access pattern. Since `allkeys-*` can drop any key, an instance holding data you cannot regenerate should not use it. Watch `keyspace_hits`, `keyspace_misses`, `evicted_keys`, and `expired_keys` from `INFO`: rising `evicted_keys` with falling hits means the cache is too small or filled with the wrong keys.[^redis-evict]

One tenant that caches large or numerous entries can evict everyone else's hot data from a shared instance. Bound entry sizes and counts per tenant, or isolate the large tenants (see [Tenant boundaries](/system/learn/tenant-boundaries/)).

## Negative caching

A **negative entry** stores "not found" so repeated lookups of a missing ID skip the database. Without it, a scan of random IDs sends every request to the database, but with it, those IDs also fill memory. Rules:

- Cache only an authoritative not-found from the database, never a timeout or error.
- Use a short TTL, such as 30 s, and store a sentinel that differs from a miss.
- Delete the negative entry in the create path, or a new book looks missing until the TTL ends.
- Scope the key by tenant like any other.

Microsoft's example avoids caching a null value; that is a valid choice when the cost is low.[^azure-aside]

<details class="knowledge-check">
<summary>A write path runs <code>SET book:42 json</code> on a key that was filled with a 300 s TTL, and the instance uses <code>volatile-lru</code>. What changed?</summary>

The TTL is gone, so the entry no longer expires and is no longer an eviction candidate under <code>volatile-lru</code>, which only evicts keys that have a TTL. It stays until deleted, even if the source changes. Pass <code>EX</code> on every write.

</details>

## Takeaway

A TTL caps how long an entry can live, not how current it is, and eviction can remove entries sooner. Set a TTL on every write, choose the eviction policy deliberately, and give negative entries short, scoped lifetimes.

## References

[^v08]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4 (February 2021), ch. 14 "Duplication," §14.3.1 "Policies," printed pp. 152–153 (PDF pp. 154–155). Supports separate eviction (for example LRU) and expiration (TTL) policies, and that expiration need not happen immediately and can be deferred to the next access.
[^azure-aside]: Microsoft Learn, ["Cache-Aside Pattern - Azure Architecture Center"](https://learn.microsoft.com/en-us/azure/architecture/patterns/cache-aside), "Problems and considerations" (lifetime of cached data) and the "Example" code comment "Avoid caching a null value." Supports the too-short and too-long expiration trade-off and the sample's choice not to cache null.
[^redis-set]: Redis documentation, ["SET"](https://redis.io/docs/latest/commands/set/). Supports the `EX`/`PX`/`KEEPTTL` options and that a successful `SET` discards the key's previous TTL.
[^redis-expire]: Redis documentation, ["EXPIRE"](https://redis.io/docs/latest/commands/expire/), sections on how Redis expires keys. Supports passive expiry on access plus periodic active sampling, so expired keys are not freed instantly.
[^redis-evict]: Redis documentation, ["Key eviction"](https://redis.io/docs/latest/develop/reference/eviction/). Supports `maxmemory`, `maxmemory-policy`, `noeviction` behavior, the `allkeys-*` and `volatile-*` families (with `volatile-*` acting like `noeviction` when no key has a TTL), approximated LRU, and the `INFO` fields `keyspace_hits`, `keyspace_misses`, `evicted_keys`, and `expired_keys`. This is the "latest" documentation page and product behavior may change.
