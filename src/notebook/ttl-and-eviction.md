---
title: "TTL and eviction"
description: "Two different ways an entry leaves a cache: time runs out, or space does."
---

TTL, time to live, is a time limit attached to a cache entry or record: after it passes, the entry may no longer be used without being refreshed. Eviction is removal to make room when the cache is full, chosen by a policy such as least-recently-used, regardless of whether the entry's TTL has passed.[^redis] They are separate mechanisms that often work together, and Redis implements both: keys with a TTL expire passively when accessed and actively through sampling, while `maxmemory` policies evict under memory pressure.[^expire] A TTL is also not proof of staleness. The data may still be correct after it expires and may be wrong long before; the TTL is a bound on how long you are willing to trust a copy, so it must match how fast the source changes. DNS adds a wrinkle: resolvers may even serve a record past its TTL when authoritative servers cannot be reached.[^rfc8767] The common pitfall is expecting a cache to hold data until its TTL; eviction can drop it earlier. See [TTL and eviction](/system/learn/ttl-and-eviction/) and [cache invalidation](/notebook/cache-invalidation/).

[^redis]: Redis documentation, ["Key eviction"](https://redis.io/docs/latest/develop/reference/eviction/): `maxmemory` and eviction policies.
[^expire]: Redis documentation, ["EXPIRE"](https://redis.io/docs/latest/commands/expire/): passive and active expiration of keys with a timeout.
[^rfc8767]: D. Lawrence et al., [RFC 8767, "Serving Stale Data to Improve DNS Resiliency"](https://www.rfc-editor.org/rfc/rfc8767.html): a resolver may answer with expired records when it cannot refresh them.
