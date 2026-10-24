---
title: "Cache invalidation"
description: "Making stale copies stop being served, and why it is hard to do everywhere at once."
---

Cache invalidation is the act of removing or marking stale a cached copy because the source changed. Common forms are deleting the key on write, versioning the key so old entries are never read, and sending invalidation messages to the nodes that hold copies.[^redis] It is not the same as expiry by TTL, which waits for a timer, nor eviction, which frees space. The hard part is reach and ordering. A delete can race with a concurrent read that refills the old value, and the origin cannot reach every cache: a browser or a CDN node may hold a copy that no message touches, so expiry and revalidation remain the safety net.[^rfc9111] The common pitfall is invalidating the cache before the store commits, which lets a reader repopulate the old value. Update the store first, then invalidate, and still give entries a bounded lifetime. See [freshness and invalidation](/system/learn/freshness-and-invalidation/) and [TTL and eviction](/notebook/ttl-and-eviction/).

[^redis]: Redis documentation, ["Client-side caching"](https://redis.io/docs/latest/develop/clients/client-side-caching/): invalidation messages tell clients which keys changed.
[^rfc9111]: R. Fielding et al., [RFC 9111, "HTTP Caching"](https://www.rfc-editor.org/rfc/rfc9111.html), §4.4: invalidation applies only to caches the request passes through, so other caches may keep serving the stored response.
