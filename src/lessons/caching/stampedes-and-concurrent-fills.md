---
title: "Stampedes and concurrent fills"
subtitle: "When many requests miss the same key together, the database receives the same query many times."
description: "See how a hot-key miss becomes a database spike, coalesce fills inside a process, use a cross-process fill lease only as a load optimization, and bound the fills that remain."
readingTime: "7 min"
---

A **stampede**, also called a thundering herd, happens when many requests miss the same key at about the same time and each one loads it from the source. A cache hides database load only while entries are present, so the moments when they are absent matter.

## Where stampedes come from

- A **hot key expires** while thousands of requests per second read it.
- A **restart or scale-out** starts instances with empty in-process caches, and each fetches directly from the dependency.[^v09]
- A data item that was never accessed **suddenly becomes popular**.[^v09]
- A **flush or key-version change** (see [Cache layers and cache keys](/system/learn/cache-layers-and-cache-keys/)) makes every key cold at once.

Illustrative sizing: a hot key read 2,000 times per second with a 0.2 s fill has roughly 400 requests in flight during the fill (rate × duration, as in [Concurrency and capacity](/system/learn/concurrency-and-capacity/)). If the database allows 50 connections, most queue, the fill takes longer, and still more requests arrive. The delay feeds itself.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/caching/single-flight-fill.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/caching/single-flight-fill.svg" width="960" height="540" loading="lazy" alt="Two panels. Left: five requests for the same missing key each query the database, so five identical queries. Right: the five requests share one in-process fill that sends one query; requests 2 to 5 wait for the result. A note says each process has its own fill map." />
  </a>
  <figcaption>Single-flight turns five identical queries into one, within a single process.</figcaption>
</figure>

## Coalesce inside a process

**Request coalescing**, often called single-flight, allows at most one outstanding fetch per key per in-process cache. Ten concurrent requests for the same missing item produce one outbound request.[^v09]

```python
inflight = {}                          # one dict per process

async def load(key):
    task = inflight.get(key)
    if task is None:
        task = asyncio.create_task(fetch_and_fill(key))
        inflight[key] = task
        task.add_done_callback(lambda _: inflight.pop(key, None))
    return await asyncio.shield(task)  # one waiter's cancel keeps the fill
```

Its scope is one process. Twenty instances can still send twenty queries, because each instance has its own map.

## A cross-process fill lease

To limit fills across instances, a filler can claim the key first:

```text
SET fill:v1:tenant=acme:book=42 <token> NX PX 5000
```

`NX` succeeds only if the key is absent, and `PX 5000` makes it expire after 5 s.[^redis-set] The winner loads and fills; the others briefly wait and re-read the cache.

Treat this as a **load optimization, not a correctness guarantee**. A filler can stall past the lease and then still write, while a second filler has already taken over. A delayed write from a client whose lease has expired is the failure that fencing tokens exist for, and the check has to happen at the store that accepts the write.[^ddia-fence] So the fill must be safe if two fillers run: use the version check from [Freshness and invalidation](/system/learn/freshness-and-invalidation/). If the lock store is down, fall open to a bounded number of fills rather than blocking every request.

## Other controls

| Control | What it does | Limit |
|---|---|---|
| Jitter on TTLs | Spreads expiry times | Does nothing for a flush |
| Priming | Loads known-hot keys before traffic arrives | Needs knowing which keys are hot[^azure-aside] |
| Soft and hard TTL | Past the soft TTL, one request refreshes while others get the old value | Only where that staleness is acceptable[^rfc5861] |
| Cap on concurrent fills | A semaphore limits queries per process | Excess requests wait or fail fast |

The soft and hard TTL mirrors HTTP's `stale-while-revalidate`, covered in the last lesson of this section. Only use it if the data requirement allows the extra age.

A cap applies the bulkhead idea, partitioning a shared resource so heavy load in one part cannot degrade the rest, because rate limits alone do not stop heavy requests.[^v11] Reserving database connections for fills is the author's application of it.

<details class="knowledge-check">
<summary>A service runs 30 instances, each with single-flight. A hot key expires and 100 requests per instance miss it. At most how many queries can reach the database, and what lowers that?</summary>

At most 30, one per instance, instead of 3,000. A cross-instance fill lease or a cap on concurrent fills can lower it further, but neither replaces a version check on the write, because two fillers can still run.

</details>

## Takeaway

Coalesce duplicate fills within each process and cap concurrent fills at the database. A cross-process lock reduces load but does not prove a single writer, so keep the fill write safe when two fillers run.

## References

[^v09]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4 (February 2021), ch. 14 "Duplication," §14.3.2 "In-process cache," printed pp. 153–154 (PDF pp. 155–156). Supports each in-process cache fetching an entry separately, the thundering herd on restart or scale-out and when an item suddenly becomes popular, and request coalescing with at most one outstanding request per item per cache (10 concurrent requests, one fetch).
[^redis-set]: Redis documentation, ["SET"](https://redis.io/docs/latest/commands/set/). Supports the `NX` option (set only if the key does not exist) and the `PX` expiry option.
[^ddia-fence]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 9 "The Trouble with Distributed Systems," "Distributed Locks and Leases" (fencing tokens), printed pp. 375–376 (PDF pp. 399–400). Supports that a lease holder paused past expiry can still send a delayed write, and that the storage side must check a token or support a conditional write.
[^azure-aside]: Microsoft Learn, ["Cache-Aside Pattern - Azure Architecture Center"](https://learn.microsoft.com/en-us/azure/architecture/patterns/cache-aside), "Problems and considerations" (priming the cache). Supports prepopulating the cache at startup with data likely to be needed.
[^rfc5861]: M. Nottingham, ["HTTP Cache-Control Extensions for Stale Content"](https://www.rfc-editor.org/rfc/rfc5861.html) (RFC 5861), §3 `stale-while-revalidate`. Supports the HTTP analogue: serving a stale response for a limited time while revalidating in the background.
[^v11]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4, ch. 17 "Upstream Resiliency," §17.4 "Bulkhead," printed pp. 184–185 (PDF pp. 186–187). Supports that rate limiting does not protect against heavy requests and that partitioning a shared resource isolates faults. The book's partitions are per user; the fill cap is an analogy.
