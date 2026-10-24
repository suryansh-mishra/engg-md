---
title: "HTTP caching and revalidation"
subtitle: "Response headers tell browsers and proxies when to reuse a copy and how to check it cheaply."
description: "Use Cache-Control, Age, ETag, and conditional requests to reuse fresh responses and revalidate stale ones, and keep personalized or tenant data out of shared caches."
readingTime: "7 min"
---

HTTP has a built-in cache layer: the origin attaches rules to responses, and browsers, proxies, and CDNs follow them. For the protocol, see the [HTTP](/notebook/http/) notebook note.

## Fresh, stale, and age

A stored response is **fresh** while its age is within its freshness lifetime, and **stale** after. Age is roughly time since the origin generated or validated it. A fresh response is reused without asking the origin.[^rfc-fresh]

The lifetime comes from `s-maxage` (shared caches only), then `max-age`, then `Expires`; otherwise a cache may guess, so set one explicitly.[^rfc-fresh]

## Validation instead of refetching

A stale copy may still be right. The cache asks the origin by sending back a validator: `ETag` as `If-None-Match`, or `Last-Modified` as `If-Modified-Since`. `If-None-Match` wins if both are sent.[^mdn-http]

- **304 Not Modified:** no body. The cache updates the stored response from the 304's headers and recomputes freshness from the updated `Date` and `Age`, so it is normally fresh again.[^rfc-validate]
- **200 with a body:** the new response replaces the stored copy.[^rfc-validate]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/caching/http-validation-sequence.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/caching/http-validation-sequence.svg" width="960" height="540" loading="lazy" alt="Sequence between a client cache and an origin. At t=0, a GET returns 200 with ETag v17 and max-age 60. At t=20 the stored response is fresh and reused with no request. At t=90 it is stale, so a conditional GET with If-None-Match v17 returns 304 with no body. At t=300 after a change, the same conditional GET returns 200 with a new body and ETag v18." />
  </a>
  <figcaption>No request while fresh. One conditional request when stale; a body only if the data changed.</figcaption>
</figure>

An origin can derive the ETag from a `version` column without rendering the body. That is safe only if the tag also changes with everything that alters what the caller receives: language, field selection, schema version, and authorized view. `If-None-Match` compares weakly, so a repeated tag yields a 304. Use `W/"..."` only for interchangeable representations, such as a content-coding difference, never for different data or authorized views.[^rfc-etag] (Author's advice.)

## Directives that matter

| Directive | Effect |
|---|---|
| `max-age=N` | Fresh for N seconds from generation |
| `no-cache` | May be stored, but must be validated before each reuse |
| `no-store` | Do not store; not a reliable privacy mechanism |
| `private` | Shared caches must not store it; a private cache may, and is not keyed by user |
| `must-revalidate` | Once stale, never reuse without successful validation |
| `immutable` | Content at this URL will not change while fresh |

The table follows RFC 9111,[^rfc-dir] with `immutable` from MDN.[^mdn-http] `no-store` does not delete a copy already stored elsewhere.[^mdn-http]

| Resource | `Cache-Control` | Reason |
|---|---|---|
| `/assets/app.3f9c1.js` | `public, max-age=31536000, immutable` | Hash in URL; a new build gets a new URL |
| `GET /v1/tenants/7/books/42` | `private, no-cache` plus `ETag` | Tenant is in the URL; each reuse is validated after authorization |
| `GET /v1/me/reservations` | `private, no-cache`, `ETag`, `Vary: Authorization` | One URL for all users: the credential is in the key and each reuse is validated |

## Keys, personalization, and authorization

A cache reuses a response only if the target URI and any `Vary`-nominated request headers match and the response is fresh, validated, or allowed stale.[^rfc-vary] `Vary: *` never matches.

Login identity is not in that rule, and `private` only stops shared caches storing the response. After an account switch in one browser, a fresh `private, max-age=60` response for the same URL can be reused for the new user (author's inference). So put user and tenant in the URL, `Vary` on the credential, or use `no-cache`; add `max-age` only when the key separates users and tenants and delayed revocation is acceptable. The origin must authenticate and authorize before evaluating `If-None-Match`, so a 304 never reaches a caller without access, and the ETag must identify the representation chosen for that caller.

A shared cache must not reuse a response to an `Authorization` request unless it has `public`, `s-maxage`, or `must-revalidate`;[^rfc-share] adding those to tenant data needs tenant separation (see [Tenant boundaries](/system/learn/tenant-boundaries/) and [Authentication and authorization](/system/learn/authentication-and-authorization/)). `Set-Cookie` does not prevent caching.[^rfc-share]

## Invalidation has limits

A non-error (2xx or 3xx) response to an unsafe request such as `PUT` or `DELETE` invalidates the target URI, only in the caches it passes through; a failed request does not.[^rfc-inval] CDNs offer purge APIs, but no standard way deletes from other intermediaries,[^mdn-http] so choose a tolerable lifetime and version asset URLs.

<details class="knowledge-check">
<summary>A response has <code>max-age=60</code> and <code>ETag: "v17"</code>. The book changes at t=30. A client reads at t=45 and t=90. What happens?</summary>

At t=45 the response is fresh, so nothing is sent and the old data is served. At t=90 it is stale, so the client sends <code>If-None-Match: "v17"</code> and gets a 200 with the new body and ETag; a 304 would mean the book had not changed.

</details>

## Takeaway

HTTP caches reuse fresh responses and revalidate stale ones; a 304 saves the body. Set explicit lifetimes, and put user and tenant in the key or validate every reuse; `private` does not.

## References

[^rfc-fresh]: R. Fielding, M. Nottingham, J. Reschke (eds.), ["HTTP Caching"](https://www.rfc-editor.org/rfc/rfc9111.html) (RFC 9111), §4.2 "Freshness" and §4.2.1 "Calculating Freshness Lifetime." Supports the definitions of fresh, stale, and age; reuse of a fresh response without contacting the origin; and the order `s-maxage`, `max-age`, `Expires`, then heuristics. Age is computed from `Age`/`Date` values and resident time (§4.2.3).
[^rfc-validate]: RFC 9111, §4.3.3 "Handling a Validation Response," §4.3.4 "Freshening Stored Responses upon Validation," and §3.2 "Updating Stored Header Fields," with age in §4.2.3. Supports that a 304 lets the cache update its stored response's header fields and reuse it, that freshness is recomputed from the updated `Date`/`Age`, that a full response replaces it, and that strong validators identify the selected representation.
[^rfc-dir]: RFC 9111, §5.2.2 (`max-age`, `must-revalidate` including the 504 behavior, `no-cache`, `no-store`, `private`, `s-maxage`). Supports the directive meanings in the table, including that `private` bars shared-cache storage and that `no-store` is not a reliable mechanism for ensuring privacy. That `private` does not key by user follows from the §4 reuse criteria.
[^rfc-etag]: R. Fielding, M. Nottingham, J. Reschke (eds.), ["HTTP Semantics"](https://www.rfc-editor.org/rfc/rfc9110.html) (RFC 9110), §8.8.1 "Weak versus Strong," §8.8.3 "ETag" with §8.8.3.2 "Comparison," and §13.1.2 "If-None-Match." Supports that a weak validator may stay the same across representations the origin groups as equivalent, that the origin should change it when prior representations are unacceptable substitutes, that validators shared across representations are weak unless the data is identical (for example, with and without a gzip content coding), and that `If-None-Match` uses weak comparison. Requiring a change for different authorized data is the author's application.
[^rfc-vary]: RFC 9111, §4 "Constructing Responses from Caches" and §4.1 "Calculating Cache Keys with the Vary Header Field." Supports the reuse criteria (target URI, method, `Vary`-nominated headers, freshness), which do not include application login identity, and that `Vary: *` always fails to match.
[^rfc-share]: RFC 9111, §3.5 "Storing Responses to Authenticated Requests" and §7.3 "Caching of Sensitive Information." Supports the `Authorization` rule for shared caches (`must-revalidate`, `public`, `s-maxage`) and that `Set-Cookie` does not inhibit caching.
[^rfc-inval]: RFC 9111, §4.4 "Invalidating Stored Responses." Supports that a non-error (2xx or 3xx) response to an unsafe method invalidates the target URI, and that this does not invalidate responses globally, only in the caches the request travels through.
[^mdn-http]: MDN Web Docs, ["HTTP caching"](https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/Caching), sections on validation, `no-store` versus `no-cache`, `immutable` with cache busting, and managed caches. Supports `ETag`/`Last-Modified` validation with `If-None-Match` taking precedence, `no-store` not deleting an already stored response, `immutable` for fingerprinted URLs, and no standard way to delete responses from intermediaries.
