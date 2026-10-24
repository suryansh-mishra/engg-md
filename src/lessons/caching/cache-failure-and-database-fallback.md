---
title: "Cache failure and database fallback"
subtitle: "When the cache cannot answer, the database must not receive all the traffic it was shielded from."
description: "Plan for an unreachable, slow, or cold cache: size the load that reaches the database, bound fallback with timeouts and permits, and decide when serving stale data is allowed."
readingTime: "7 min"
---

A cache can fail, restart empty, evict most of its keys, or return an unreadable value. Falling back to the database keeps reads answering, but it was sized for misses, not every read.

## Failure shapes

- **Unreachable or slow.** Requests wait until their deadlines pass, so threads and connections pile up; slow is often worse than down.
- **Cold.** After a restart or flush every lookup misses (see [Stampedes and concurrent fills](/system/learn/stampedes-and-concurrent-fills/)).
- **Unreadable value.** An old-schema entry fails to decode. Treat it as a miss, delete it, and count it.

Bypassing a down cache may look harmless, but the dependency may not withstand the surge, so the failure can cascade.[^v09] Xu calls a single cache server a single point of failure and suggests several servers;[^xu1] extra servers help only with a replication or failover design not covered here, so plan for the cache being absent. Microsoft's guidance is to fall back to the origin store when the cache malfunctions.[^azure-aside] The permits and breaker below are the author's design.

## Size the fallback

Illustrative model: 4 application instances share 10 database connections, there is no other read traffic, and every query takes a fixed 20 ms. Ideal throughput is 10 ÷ 0.02 = 500 queries per second. Real capacity depends on query mix, I/O, locks, and other load, so 500 is a toy ceiling. The service gets 5,000 reads per second. At a 95% hit rate, 250 per second reach the database. With the cache gone, demand is 5,000 per second, ten times the ceiling. Queries queue and timeouts follow.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/caching/bounded-fallback-flow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/caching/bounded-fallback-flow.svg" width="960" height="540" loading="lazy" alt="Flowchart. A read does a cache lookup with a short timeout. A hit returns the cached value. A miss, error, or timeout asks whether a fallback permit is free. If yes, query the database with a deadline and return the row, refilling the cache if reachable. If no, serve stale only if the data allows it, otherwise fail fast or return a partial result." />
  </a>
  <figcaption>A cache miss earns a database query only if a permit is free.</figcaption>
</figure>

## Bound the fallback

1. **Short cache timeout.** A cache read slower than a small slice of the request budget counts as a failure.
2. **Circuit breaker on the cache client.** After repeated failures, skip cache calls for a while instead of paying a timeout each time.
3. **Fallback permits.** A semaphore caps concurrent fallback queries per process, so the database sees permits × instances. In the model, keep 2 of the 10 connections for writes and other traffic and give each instance 2 permits: 8 concurrent queries, about 400 per second while queries stay at 20 ms. Recompute permits when instances scale, or enforce the limit in the database or a pooler. This is a bulkhead: partitioning a shared resource so one load cannot take all of it.[^v11] Requests without a permit degrade or fail fast.
4. **Degrade deliberately.** Omit optional fields, return partial results (see [Batching and partial results](/system/learn/batching-and-partial-results/)), or return a retryable error (see [Errors and retry contracts](/system/learn/errors-and-retry-contracts/)).
5. **No retry amplification.** Retries multiply load when many clients fail together, and each retrying layer makes the layer above likelier to time out. Cap the backoff and add jitter.[^v10]

## When the database is down instead

Serving an expired entry instead of an error is an availability policy; an inline cache can do it when the dependency is unavailable.[^v08] In HTTP, `stale-if-error` allows a stale response after certain 5xx errors for a stated number of seconds.[^rfc5861] Use it only when the data tolerates the age: a book description may, a reservation count rarely. Never serve authorization from an expired entry. Refusing expired entries does not make revocation immediate, because a still-fresh cached grant can be out of date. If revocation must take effect at once, verify against the authoritative source on each request (see [Authentication and authorization](/system/learn/authentication-and-authorization/)); otherwise state the delay your TTL allows. If neither cache nor source can answer, deny.

## After recovery

A cache returning cold invites a stampede, so warm hot keys first. If it was partitioned from writers, deletes sent meanwhile were lost, so surviving entries may predate committed writes (the author's inference); flush them or use a short TTL. The cache is never the only copy of data.[^xu1]

<details class="knowledge-check">
<summary>Using the model above, 4,000 reads per second normally hit at 90%. The cache fails. What happens with no limits, and with 2 permits on each of 4 instances?</summary>

Without limits, 4,000 queries per second reach a database with a 500-per-second ideal ceiling, so queues and timeouts follow. With the permits, at most 8 queries run at once, about 400 per second if each takes 20 ms; the rest are degraded or rejected. The cap bounds concurrency, and 400 holds only while the model's assumptions do.

</details>

## Takeaway

Bound fallback with short timeouts and permits budgeted across all instances, and serve stale data only when correctness allows. Authorization needs current verification or a stated revocation delay.

## References

[^v09]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4 (February 2021), ch. 14 "Duplication," §14.3.3 "Out-of-process cache," printed p. 155 (PDF p. 157). Supports that bypassing a downed external cache can overload a dependency that is normally shielded by it and cause a cascading failure.
[^xu1]: Alex Xu, *System Design Interview: An Insider's Guide*, 2nd ed., ch. 1 "Considerations for using cache," PDF pp. 15–16 (no printed page number was visible in the supplied PDF). Supports that cache data is volatile, important data belongs in a persistent store, and that a single cache server is a single point of failure (the book suggests multiple servers and overprovisioned memory; replication and failover design are outside the cited pages).
[^azure-aside]: Microsoft Learn, ["Cache-Aside Pattern - Azure Architecture Center"](https://learn.microsoft.com/en-us/azure/architecture/patterns/cache-aside), "Workload design," Reliability row. Supports falling back to the origin data store when the cache malfunctions.
[^v10]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4, ch. 16 "Downstream Resiliency," §16.2.1 "Exponential backoff" and §16.2.2 "Retry amplification," printed pp. 171–172 (PDF pp. 173–174). Supports capped exponential backoff, jitter against simultaneous retries, not retrying authorization failures or non-idempotent calls, and retry amplification across a chain of services.
[^v11]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4, ch. 17 "Upstream Resiliency," §17.4 "Bulkhead," printed pp. 184–185 (PDF pp. 186–187). Supports that rate limiting does not protect against heavy requests and that partitioning a shared resource isolates faults. The book's partitions are per user; the permit pool is an analogy.
[^v08]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4, ch. 14 "Duplication," §14.3.1 "Policies," printed pp. 152–153 (PDF pp. 154–155). Supports that expiration can be deferred and that an inline cache whose dependency is unavailable may return an entry with an expired TTL rather than an error.
[^rfc5861]: M. Nottingham, ["HTTP Cache-Control Extensions for Stale Content"](https://www.rfc-editor.org/rfc/rfc5861.html) (RFC 5861), §4 `stale-if-error`. Supports that a cache may use a stale response when an error occurs for the stated period. It describes HTTP caches; the application-cache use here is an analogy.
