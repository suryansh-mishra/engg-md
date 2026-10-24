---
title: "Cache layers and cache keys"
subtitle: "A copy is only as safe as its layer's owner and the key that selects it."
description: "Tell browser, CDN, in-process, shared, and database page caches apart, and build cache keys that include every input affecting a value, including the tenant, without bypassing authorization."
readingTime: "6 min"
---

A **cache** keeps a copy of a result so a later request can reuse it instead of repeating the work. A **hit** is answered from the copy; a **miss** goes on to the source. A cache pays off only when requests keep asking for the same data, called locality of reference.[^v08] Two decisions determine whether it is safe: which layer holds the copy, and which key selects it.

## Five layers, five owners

| Layer | Stores | Reuse is decided by |
|---|---|---|
| Browser (private HTTP cache) | Responses for one user | Response headers |
| CDN or proxy (shared HTTP cache) | Responses for many users | Response headers, plus purge on managed caches |
| In-process cache | Objects in one process | Your code |
| Shared cache service (for example Redis) | Objects for all instances | Your code |
| Database page cache | Pages of the database's files | The database engine |

An HTTP cache keys on the URL plus the request headers named by `Vary`.[^mdn-http] A private cache holds one user's responses; a shared cache can serve one user's stored response to another, which matters for personalized data. The last lesson in this section covers [HTTP](/notebook/http/) caching headers.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/caching/cache-layers.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/caching/cache-layers.svg" width="960" height="540" loading="lazy" alt="Five boxes in a row: browser, CDN or proxy, app instance, cache service, database. Each contains a gray cache box and an arrow showing a miss moving right. Below each is its key and who shares it. A note says the database holds the authoritative data and a page-cache hit still costs a database call." />
  </a>
  <figcaption>A miss moves one layer to the right. Only the database holds authoritative data.</figcaption>
</figure>

An in-process cache has no network hop, but each instance holds its own copy, so versions can differ, each instance fetches once, and a restart or scale-out starts cold. A shared cache shows every instance one version, which may still be out of date, and source load stops growing with instance count. The price is another service and a network call per lookup.[^v09]

The **database page cache** is a different kind of thing. It sits inside the engine and holds pages of the database's own files, so a repeated query can avoid disk reads. Only the engine writes those files, so the application manages no invalidation. Modified ("dirty") pages must be written back before eviction, so this layer is not expendable.[^p04] A page-cache hit still arrives as a query on a connection, as in [Follow one request](/system/learn/follow-one-request/): it saves disk reads, not the call.

An application cache is the opposite: a copy of data owned elsewhere. Losing it costs time, not data, so never make it the only copy of data that matters, because memory is volatile.[^xu1]

## What a key must contain

A key decides which requests may reuse an entry. Include every input that changes the stored value and nothing else.

```text
book:42                            # too little
v3:tenant=acme:book=42:lang=en     # one value, fully identified
```

If the value holds Acme's loan counts, the first key serves them to every tenant. Check each input:

- **Tenant.** Take it from verified server-side context, not a request field (see [Tenant boundaries](/system/learn/tenant-boundaries/)).
- **Object and representation.** The id, plus anything that changes the output, such as language or selected fields.
- **Schema version** (`v3`). A deploy that changes the serialized shape then reads only new-shape entries, which matters during a rolling deploy (see [Encoding, versioning, and compatibility](/system/learn/encoding-versioning-and-compatibility/)).
- **Not** request IDs, timestamps, or trace headers: each request would get its own key and nothing is reused.

Two hazards remain. If a component can contain the separator, different inputs can build the same key, so encode components before joining. Unbounded user-supplied parts, such as raw search text, create keys read once that fill memory; normalize them or skip the cache.

## A hit must still be authorized

A tenant in the key separates tenants, not callers. Two designs work:

1. Key the entry by what the value depends on and authorize every request before returning it, as in [Authentication and authorization](/system/learn/authentication-and-authorization/).
2. If the value itself differs by permission, put the distinguishing input, such as the user or a policy version, in the key.

A cached "allowed" decision keeps granting access after revocation. Microsoft's cache-aside guidance says caching sensitive or security-related data in a shared cache may be inappropriate; read the primary source instead.[^azure-aside]

<details class="knowledge-check">
<summary>A deploy changes the cached JSON for <code>book:42</code> from <code>{title}</code> to <code>{title, subtitle}</code>, and old and new instances share one cache. What goes wrong with the unversioned key, and what does a version prefix cost?</summary>

Each side can read entries written by the other and get a shape it does not expect. With <code>v2:</code> and <code>v3:</code> prefixes each version reads only its own entries. The cost is a cold start for the new keys.

</details>

## Takeaway

Know which layer holds a copy and who decides when it is reusable. A key must contain every input that changes the value, including the tenant, and a hit still needs an authorization check.

## References

[^v08]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4 (February 2021), ch. 14 "Duplication," §14.3 "Caching," printed pp. 152–153 (PDF pp. 154–155). Supports the definition of a cache, hit, miss, and the need for locality of reference.
[^v09]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4, ch. 14 "Duplication," §14.3.2 "In-process cache" and §14.3.3 "Out-of-process cache," printed pp. 153–155 (PDF pp. 155–157). Supports independent in-process copies that can differ, one fetch per cache, cold starts after restart or scale-out, a single shared version with reduced source load, and the extra service and network call.
[^p04]: Alex Petrov, *Database Internals* (O'Reilly, 2019), ch. 5 "Transaction Processing and Recovery," "Buffer Management," "Caching Semantics" and "Cache Eviction," printed p. 83 (PDF p. 103). Supports the page cache as an engine-managed layer between logical page access and storage, one-way synchronization to the file, dirty pages, and flush-before-eviction.
[^xu1]: Alex Xu, *System Design Interview: An Insider's Guide*, 2nd ed., ch. 1 "Cache" and "Considerations for using cache," PDF pp. 15–16 (no printed page number was visible in the supplied PDF). Supports caching as temporary memory storage and keeping important data in a persistent store because a cache restart loses its contents.
[^mdn-http]: MDN Web Docs, ["HTTP caching"](https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/Caching), sections "Types of caches" (private, shared, managed caches, purging through a managed cache) and "Vary." Supports the private/shared distinction and the URL-plus-`Vary` key.
[^azure-aside]: Microsoft Learn, ["Cache-Aside Pattern - Azure Architecture Center"](https://learn.microsoft.com/en-us/azure/architecture/patterns/cache-aside), section "When to use this pattern." Supports the caution about sensitive or security-related data in a shared cache. This is one vendor's pattern guidance, not a general rule.
