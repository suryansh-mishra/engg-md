---
title: "HTTP caches, CDNs, and revalidation"
subtitle: "A cache reuses a stored response while it is fresh, asks the origin cheaply when it is not, and must key by every request header the response varies on. Most caching bugs are wrong freshness, wrong keys, or storing what should not be stored."
description: "How HTTP caches decide to store, reuse and revalidate responses: freshness, validators and 304, Vary and cache keys, no-cache versus no-store, which redirects can be cached, CDN behavior, invalidation, and cache poisoning, with a runnable loopback cache."
readingTime: "10 min"
---

A cache is a shortcut that must still agree with the origin about what a response means. RFC 9111 defines when a cache may store a response, when it may reuse one, and how to check with the origin. A CDN is a geographically distributed set of caches run as a service. For the application-level patterns, see [HTTP caching and revalidation](/system/learn/http-caching-and-revalidation/) and the [HTTP notebook](/notebook/http/); this lesson covers the protocol mechanics.

## Where caches sit

Browsers keep **private** caches for one user. Proxies and CDN servers are **shared** caches serving many users. The book describes caches at the browser, at a site-wide proxy, and inside an ISP, and notes that HTTP was designed to make this easier through headers such as `Expires` and cache directives that every cache on the path must obey.[^book-caching] It describes a CDN as a set of geographically distributed server surrogates that behave as caches, with redirectors that steer each client to an appropriate one; the book's example replicates mostly static content.[^book-cdn] That was the classic use, not a rule: modern CDNs can also cache generated or dynamic responses when the origin's headers allow it, and many offer edge logic, so what is cached depends on the response's cache headers and the provider's configuration. Shared caches have extra rules because they can leak one user's response to another.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable flowchart of how an HTTP cache answers a request">
  <a href="/images/notebooks/networking/http-cache-decision.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the cache decision flowchart at full size">
    <img src="/images/notebooks/networking/http-cache-decision.svg" width="900" height="440" loading="lazy" alt="A request reaches a cache. With no matching stored response the cache forwards to the origin and stores the reply only if allowed. With a fresh match it serves from cache with no origin traffic. With a stale match it sends a conditional request; a 304 reuses the stored body and refreshes freshness, and a 200 replaces the stored response. A side panel lists max-age, no-cache, no-store, private and Vary." />
  </a>
  <figcaption>Figure 1. The three paths through an HTTP cache: absent, fresh, and stale. Original diagram summarizing RFC 9111.</figcaption>
</figure>

## Storing: not everything is cacheable

RFC 9111 §3 lists conditions a cache must satisfy before storing a response: a request method the cache understands and whose definition allows caching (GET and HEAD, and POST only with explicit freshness plus a matching `Content-Location`; a `PUT` response is not cacheable),[^rfc9110-methods] a final status code it understands, no `no-store`, for shared caches no `private` and no `Authorization` header unless explicitly allowed, and at least one sign of cacheability: `public`, `max-age`, `s-maxage`, `Expires`, or a status code that is *heuristically cacheable*.[^rfc9111-store] The heuristically cacheable codes in RFC 9110 include 200, 203, 204, 206, 300, 301, 308, 404, 405, 410, 414 and 501; every other status code is not.[^rfc9110-status]

That list answers a common misconception. A **302** is not heuristically cacheable, so a bare 302 is not reused. But 302 is not "uncacheable": a 302 carrying an explicit freshness lifetime, such as `Cache-Control: max-age=60`, satisfies the storage rule and may be reused, as the demo below shows. RFC 9110 describes 302 as a temporary redirect that clients should keep using the original URI for.[^rfc9110-302]

## Freshness and revalidation

A stored response is **fresh** while its age is below its freshness lifetime, taken from `max-age` (or `s-maxage` in shared caches), or from `Expires`. The age is not restarted from zero at each hop: a cache adds the `Age` the upstream cache reported, the delay of the response, and its own residence time (`current_age = corrected_initial_age + resident_time`), so a response that sat in a CDN for 50 s of a 60 s `max-age` has 10 s of life left when a downstream cache stores it.[^rfc9111-age] Without explicit freshness, a cache *may* assign a heuristic lifetime only for heuristically cacheable codes, commonly a fraction (typically about 10%) of time since `Last-Modified`.[^rfc9111-heur] When the response goes **stale**, the cache can revalidate: it sends a conditional request with `If-None-Match` (using the stored `ETag`) or `If-Modified-Since`. If the representation is unchanged, the origin returns `304 Not Modified` with no body, and the cache refreshes the stored response; otherwise it returns a full response that replaces it.[^rfc9111-valid] Revalidation saves bandwidth but still costs a round trip to the origin.

`no-cache` is widely misread. It does not mean "do not store"; it means the response must not be reused without successful validation with the origin. `no-store` means the cache must not store any part of the request or response, but the RFC adds that it is not a reliable or sufficient privacy mechanism.[^rfc9111-cc] Stale serving is disallowed where those directives or `must-revalidate` apply. Otherwise a cache must not generate a stale response unless it is disconnected from the origin or the client, origin or an out-of-band contract explicitly permits it, for example through `max-stale` or an extension such as `stale-while-revalidate`.[^rfc9111-stale]

## Vary: the cache key is more than the URL

If a response carries `Vary: Accept-Language`, a cache may reuse it only for requests whose `Accept-Language` matches the original request; a `Vary: *` never matches.[^rfc9111-vary] Omitting `Vary` when the response really depends on a header makes the cache serve the wrong variant to the next client. Overusing it, such as varying on `User-Agent` or `Cookie`, fragments the cache and cuts the hit rate.

## Security and invalidation

RFC 9111 treats caches as an attack surface. **Cache poisoning** inserts a malicious response that a shared cache then serves to many users, and a common route is *parsing differences* between a proxy and a server, which is the framing problem from the [HTTP framing lesson](/networking/#application-protocols).[^rfc9111-sec] `Set-Cookie` does not stop caching, so a cacheable personalized response can be served to someone else; use explicit `Cache-Control`.[^rfc9111-sec] After a successful unsafe request (PUT, POST, DELETE) a cache must invalidate the target URI, and may invalidate URIs in `Location` or `Content-Location` of the same origin.[^rfc9111-inval] That covers caches that see the request, not every cache between the origin and clients; a CDN therefore needs short freshness, versioned URLs, or the provider's own purge mechanism.

## What I ran

`http_cache_demo.py` starts a real stdlib HTTP origin on `127.0.0.1` (OS-chosen port) and puts a small cache in front, driven by a fake clock. It is a toy, not a conforming or production cache: it assumes a fresh direct origin and a fake clock, ignores `Age`, `Date` and upstream headers (so the age arithmetic above is not modeled), keeps its stored `max-age` after a 304 instead of merging the 304's headers, and implements only the rules in the figure. Actual output on macOS, Python 3.14 (condensed):

```text
1. app.js  t=0 MISS | t=10 HIT | t=70 REVALIDATED   origin requests: 2
2. origin changed   t=140 REPLACED (new body v2)    origin requests: 1
3. /page, Vary: Accept-Language   en MISS | fr MISS | en HIT   origin requests: 2
4. /private-data (no-store)       MISS | MISS                  origin requests: 2
5. /go (302, no freshness)        MISS | MISS                  origin requests: 2
   /go-cached (302, max-age=60)   MISS | HIT                   origin requests: 1
```

The script prints each request on its own line; run it to see the full output.

[Download http_cache_demo.py](/examples/networking/http_cache_demo.py)

## Failure trace

| Symptom | Likely cause | Check |
| --- | --- | --- |
| Users see old content after a deploy | Long `max-age` on a mutable URL | Version asset URLs; shorten freshness for entry pages |
| One user sees another's page | Personalized response cached by a shared cache | `Cache-Control: private` or `no-store`; `Vary`; `Set-Cookie` use |
| Wrong language or encoding served | Missing `Vary` | Response headers that depend on request headers |
| Hit rate far below expectation | Over-broad `Vary` or unique query strings | Cache key; `Vary: Cookie` |
| Every request reaches the origin | No freshness, no validators, or `no-cache` | `Cache-Control`, `ETag`, `Last-Modified` |

<details class="knowledge-check">
  <summary>Is a 302 response never cacheable?</summary>
  <p>No. A 302 is not heuristically cacheable, so without explicit freshness information a cache will not reuse it. With an explicit lifetime such as <code>Cache-Control: max-age=60</code> it can be stored and reused, and <code>no-store</code> or <code>private</code> can still forbid it. Check the actual headers, not the status word.</p>
</details>

**Takeaway:** Cache correctness depends on three things: explicit freshness, validators for cheap revalidation, and a cache key that includes every request header the response varies on. Treat `no-cache` as "validate first", `no-store` as "do not store", and never assume a status code decides cacheability by itself.

## References

[^rfc9111-store]: IETF, [RFC 9111 HTTP Caching, §3 Storing Responses in Caches](https://www.rfc-editor.org/rfc/rfc9111#name-storing-responses-in-caches), June 2022.
[^rfc9110-status]: IETF, [RFC 9110, §15.1 Overview of Status Codes](https://www.rfc-editor.org/rfc/rfc9110#name-overview-of-status-codes), June 2022.
[^rfc9110-methods]: IETF, [RFC 9110, §9.2.3 Methods and Caching](https://www.rfc-editor.org/rfc/rfc9110#name-methods-and-caching), with §9.3.3 POST and §9.3.4 PUT ("Responses to the PUT method are not cacheable"), June 2022.
[^rfc9110-302]: IETF, [RFC 9110, §15.4.3 302 Found](https://www.rfc-editor.org/rfc/rfc9110#name-302-found), June 2022.
[^rfc9111-heur]: IETF, [RFC 9111, §4.2.2 Calculating Heuristic Freshness](https://www.rfc-editor.org/rfc/rfc9111#name-calculating-heuristic-fresh), June 2022.
[^rfc9111-valid]: IETF, [RFC 9111, §4.3 Validation](https://www.rfc-editor.org/rfc/rfc9111#name-validation), including §4.3.1 Sending a Validation Request, June 2022.
[^rfc9111-cc]: IETF, [RFC 9111, §5.2.2.4 no-cache](https://www.rfc-editor.org/rfc/rfc9111#name-no-cache-2) and [§5.2.2.5 no-store](https://www.rfc-editor.org/rfc/rfc9111#name-no-store-2), June 2022.
[^rfc9111-age]: IETF, [RFC 9111, §4.2.3 Calculating Age](https://www.rfc-editor.org/rfc/rfc9111#name-calculating-age), June 2022.
[^rfc9111-stale]: IETF, [RFC 9111, §4.2.4 Serving Stale Responses](https://www.rfc-editor.org/rfc/rfc9111#name-serving-stale-responses), June 2022.
[^rfc9111-vary]: IETF, [RFC 9111, §4.1 Calculating Cache Keys with the Vary Header Field](https://www.rfc-editor.org/rfc/rfc9111#name-calculating-cache-keys-with), June 2022.
[^rfc9111-sec]: IETF, [RFC 9111, §7.1 Cache Poisoning](https://www.rfc-editor.org/rfc/rfc9111#name-cache-poisoning) and [§7.3 Caching of Sensitive Information](https://www.rfc-editor.org/rfc/rfc9111#name-caching-of-sensitive-inform), June 2022.
[^rfc9111-inval]: IETF, [RFC 9111, §4.4 Invalidating Stored Responses](https://www.rfc-editor.org/rfc/rfc9111#name-invalidating-stored-respons), June 2022.
[^book-caching]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§9.1.2 World Wide Web (HTTP), "Caching"](https://book.systemsapproach.org/applications/traditional.html#caching), read 2026-10-23. Project reports CC BY 4.0.
[^book-cdn]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§9.4.3 Content Distribution Networks](https://book.systemsapproach.org/applications/overlays.html#content-distribution-networks), read 2026-10-23. Project reports CC BY 4.0.
