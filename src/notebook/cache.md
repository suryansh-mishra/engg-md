---
title: "Cache"
description: "A faster copy of data that lives somewhere else, and why it is never the source of truth."
---

A cache is a faster, usually smaller store that holds copies of data whose authoritative home is elsewhere, so repeated reads avoid slower work such as a database query, a remote call, or a recomputation. It exists to save time and load. A read cache is rebuildable: entries can be lost, evicted, or out of date, and the system must still be correct, if slower, when it is empty. The role sets the obligations, not the product. Redis can be a cache or the authoritative database, and a write-back cache can hold the only current copy of a write until it is flushed, so its durability and replication become a requirement rather than a bonus.[^redis] A cached copy is also not automatically fresh: the original can change, and an entry never expired or invalidated keeps serving the old answer.[^azure] [^rfc9111] The common pitfall is relying on a "cache" as the only copy, or assuming a hit is current. Decide the staleness bound, miss behavior, and any durability promise. See [caching strategies](/notebook/caching-strategies/) and the lesson on [cache layers and cache keys](/system/learn/cache-layers-and-cache-keys/).

[^redis]: Redis documentation, ["Redis persistence"](https://redis.io/docs/latest/operate/oss_and_stack/management/persistence/): RDB snapshots and the append-only file are how Redis data survives a restart.
[^azure]: Microsoft Azure Architecture Center, ["Cache-Aside pattern"](https://learn.microsoft.com/en-us/azure/architecture/patterns/cache-aside): cached data can't always remain consistent with the data store; plan for staleness and expiry.
[^rfc9111]: R. Fielding et al., [RFC 9111, "HTTP Caching"](https://www.rfc-editor.org/rfc/rfc9111.html), §4.2 (freshness) and §4.4 (invalidation): a stored response is reused while fresh, and an origin cannot reach every cache.
