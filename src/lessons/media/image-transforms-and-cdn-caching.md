---
title: "Image transforms and CDN caching"
subtitle: "One stored original becomes many cached variants, so the cache key and the allowed parameters decide correctness, cost, and who sees what."
description: "Serve resized and re-encoded images through a CDN: which request values belong in the cache key, how to bound the transform space, why signed or private alone does not make a shared cache authorize correctly, and how to version URLs."
readingTime: "7 min"
---

You store one original image, but pages need a thumbnail, a card, and a full-width view, in whichever format the browser handles best. You can generate those **variants** when the file is uploaded, or on the first request at the edge or in an image service, then cache the result. On-demand generation saves storage and gives flexibility. It also turns URL parameters into inputs to expensive work.

## A variant is a different response

Take `/img/9f2/v3?w=400&fmt=webp`. The width and format change the bytes, so both must be part of the **cache key**, the value the cache uses to decide whether two requests may share a response. CloudFront's default key is only the distribution domain and URL path. The guide says to include any request value that changes the response, because leaving one out is unsafe, while including one that does not change it creates duplicate entries.[^cf-key]

Two failures follow:

- **Key too small:** if width is not in the key, the first request, say 400 px wide, fills the entry and a 1600 px request gets the small image.
- **Key too large:** if a tracking parameter such as `utm=x` is in the key, every distinct value creates a new entry and a new transform. The hit ratio falls and origin work rises.

If the browser's `Accept` header picks the format, the response varies by that header. HTTP says a shared cache must not reuse a stored response with `Vary` unless the named request headers match.[^rfc9111-vary] But whether a particular CDN keys on that header is its own configuration. In CloudFront, the cache policy names the headers, cookies, and query strings added to the key;[^cf-key] the guide does not describe a `Vary` response header adding to that set. So either include `Accept` in the cache policy (and accept more entries, since every distinct `Accept` value is a separate key unless you normalize it first), or put the format in the URL. CloudFront's guidance for variable request values is to prefer distinct URLs.[^cf-key]

## Bound the transform space

Each unique source-and-parameters combination is cached and billed as its own transformation in Cloudflare's image service.[^cf-images] If clients can pick any width from 1 to 10,000, they choose how many variants exist and how much work you do. At the edge, before building the key, you can:

1. Keep only parameters that change bytes, and drop the rest.
2. Allow named variants, or a few widths and formats, and reject everything else.
3. Restrict which source origins the transformer may fetch. Cloudflare's default accepts sources only from the same zone.[^cf-images]
4. Limit decoder resources. OWASP advises decoding and re-encoding images, stripping metadata, and sandboxing processors with resource limits.[^owasp]

A parameter is a rendering request, not protection. Cloudflare warns that `blur` should not hide content, because anyone can edit the URL to remove it. Restrict access to the original instead.[^cf-features]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/media/image-variant-cache-key.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/media/image-variant-cache-key.svg" width="960" height="540" loading="lazy" alt="Four requests enter edge rules that check the signature, keep only width and format, and allow listed values. Two valid requests map to cache keys that name image, version, width, and format. Two requests with unlisted widths are rejected without origin work. Three boxes below show a key that is too small, a key that is too large, and a shared cache holding per-user bytes." />
  </a>
  <figcaption>Normalize and bound the request before it reaches the cache key. The key then names every input that changes the bytes.</figcaption>
</figure>

## Signed or private does not make a shared cache correct

A CDN is a **shared cache**: one stored response can answer many users. HTTP says a shared cache must not reuse a response to a request carrying `Authorization` unless the response's `Cache-Control` explicitly allows it.[^rfc9111-auth] The `private` directive keeps a response out of shared caches, but the specification notes that it controls only where a response may be stored, not the privacy of its content.[^rfc9111-private]

Signed URLs add a check, not a key. In CloudFront, the edge validates the signature and then does the normal cache lookup or origin fetch.[^cf-signed] That works when the signature means "this caller may fetch this object" and the object's bytes are the same for everyone allowed. It breaks if the same path returns different bytes per user or tenant, such as a watermarked copy or a per-tenant crop. A cached copy for one user then answers another. Options:

| Content | Safe pattern |
| --- | --- |
| Same bytes for every allowed viewer | Validate authorization at the edge before any hit, and cache one entry per variant. |
| Bytes differ by user or tenant | Put a server-derived identity or representation name in the key, and still authorize each request; or skip the shared cache. |
| Public images | A plain immutable variant URL needs no check. |

See [cache layers and cache keys](/system/learn/cache-layers-and-cache-keys/), [HTTP caching and revalidation](/system/learn/http-caching-and-revalidation/), and [tenant boundaries](/system/learn/tenant-boundaries/).

## Change the URL, not the cache

When the original changes, the old variants still sit in caches. Putting a version or content identifier in the path (`/img/9f2/v3/...`) makes the new original a new key, so new references never hit a stale entry. This is cheaper and more predictable than purging. It is not revocation: the old URL keeps working, and the old object stays stored and cached until it is deleted or expires. If the old image must stop being served, delete it or change authorization, and purge where needed. See [freshness and invalidation](/system/learn/freshness-and-invalidation/).

Likewise, putting a user or tenant in the key keeps representations apart but never replaces a per-request authorization check. Derive that identity on the server from the authenticated session or from verified signed claims, never from a client-supplied parameter, or a client can name someone else's key.

<details class="knowledge-check">
<summary>A CDN serves `/avatar/42?w=200` with a signed URL. The origin returns a face-blurred copy for viewers outside the team and the sharp copy for team members. Why is this a cache bug, and what would fix it?</summary>

The signature only proves the caller may fetch the path. The cache key is still path plus width, so whichever viewer fills the entry decides what everyone else sees, and an outsider can receive the sharp copy or a member the blurred one. Fix it by giving each representation its own URL or key (for example `blurred` and `full`) and authorizing which one a caller may request, or by not caching the per-viewer response in a shared cache.

</details>

## Take it with you

Treat a transform as a function of the original and a small allowed set of parameters, and build the key from exactly those. Reject everything else before work happens. Authorization is a separate check: make sure either every representation under a key is safe for every viewer who can hit it, or the viewer is part of the key.

## References

[^cf-key]: Amazon Web Services, "Control the cache key with a policy" and "Understand the cache key," *Amazon CloudFront Developer Guide*, https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/controlling-the-cache-key.html, read for this lesson. Supports the default key of domain plus path, the cache policy naming the headers, cookies, and query strings included in the key, including every value that changes the response, the duplicate-entry cost of extra values, and preferring distinct URLs for variable request values.
[^rfc9111-vary]: Fielding, R., Nottingham, M., and Reschke, J., "HTTP Caching," RFC 9111 (IETF, 2022), Section 4.1, https://www.rfc-editor.org/rfc/rfc9111.txt, read for this lesson. Supports the rule that a cache must not use a stored response with `Vary` unless the nominated request headers match.
[^cf-images]: Cloudflare, "Transformations: Overview," *Cloudflare Images docs*, https://developers.cloudflare.com/images/optimization/transformations/overview/, read for this lesson (a vendor example, not a general rule). Supports each unique source-and-parameter combination being cached and billed separately and the default same-zone source restriction.
[^owasp]: OWASP, "File Upload Cheat Sheet," https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html, first part read for this lesson. Supports re-encoding images, stripping metadata, and sandboxed processors with resource limits.
[^cf-features]: Cloudflare, "Features," *Cloudflare Images docs*, https://developers.cloudflare.com/images/optimization/features/, first part read for this lesson. Supports the warning that `blur` should not reliably obscure content because the URL can be modified.
[^rfc9111-auth]: RFC 9111, Section 3.5, "Storing Responses to Authenticated Requests," https://www.rfc-editor.org/rfc/rfc9111.txt, read for this lesson. Supports a shared cache not reusing a response to an `Authorization` request unless a directive such as `public`, `s-maxage`, or `must-revalidate` allows it.
[^rfc9111-private]: RFC 9111, Section 5.2.2.7, "private," https://www.rfc-editor.org/rfc/rfc9111.txt, read for this lesson. Supports the note that `private` controls only where a response may be stored and cannot ensure privacy of its content.
[^cf-signed]: Amazon Web Services, "Use signed URLs," *Amazon CloudFront Developer Guide*, https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/private-content-signed-urls.html, read for this lesson. Supports the edge validating the signature and then proceeding with normal cache lookup or origin fetch.
