---
title: "Resources and pagination"
subtitle: "Naming collections, returning them in pages, and what a cursor does not prove."
description: "Model an API around resources, return large collections in pages, and compare offset with keyset pagination, including stable ordering, opaque tokens, and why a page token is never authorization."
readingTime: "7 min"
---

A client asks for the reservations in a library system. Returning every row in one response is slow for the client and costly for the server, and it gets worse as the table grows. The API needs a way to return a collection in pieces.

## Resources and collections

A resource API names things with nouns and applies a small set of methods. `/v1/reservations` is a collection, `/v1/reservations/981` is one resource, and `GET`, `POST`, `PUT`, and `DELETE` act on them. Vitillo describes resources identified by URLs and manipulated with standard methods, and notes that a collection that can grow large should be paginated.[^vitillo-resource]

Method choice matters when a response is lost: `GET` is safe and idempotent, `PUT` and `DELETE` are idempotent but not safe, and `POST` is neither by default.[^vitillo-methods] The [errors and retry lesson](/system/learn/errors-and-retry-contracts/) builds on this. See also the [HTTP note](/notebook/http/).

## Offset pagination

The simplest scheme is `?limit=3&offset=3`. PostgreSQL's `LIMIT` and `OFFSET` work this way, but the documentation requires an `ORDER BY` with a unique ordering, otherwise the page contents are unpredictable. It also warns that rows skipped by `OFFSET` are still computed, so a large offset can be inefficient.[^pg-limit]

Offset counts positions, and positions move. If a new row is inserted at the top between page 1 and page 2, every later row shifts down by one, and the last row of page 1 appears again at the top of page 2. A deletion causes the opposite: a row is skipped.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/interfaces/offset-vs-keyset.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/interfaces/offset-vs-keyset.svg" width="960" height="540" loading="lazy" alt="Two rows of boxes compare offset and keyset pagination after row 11 is inserted. Offset page two repeats row 8. Keyset page two continues after row 8 with rows 7, 6, and 5." />
  </a>
  <figcaption>Offset counts positions, which shift when rows change. Keyset continues from the last key seen.</figcaption>
</figure>

## Keyset pagination

Keyset (also called seek or cursor-based) pagination remembers the last row's sort key and asks for rows after it. With a stable order of `(created_at DESC, id DESC)`, the next page is rows where `(created_at, id) < (:last_created_at, :last_id)`. PostgreSQL compares row constructors element by element from the left, which is what makes that condition work; if any compared element is `NULL`, the result can be unknown, so sort keys should not be nullable.[^pg-row]

The `id` is the tiebreaker. Without it, two rows with the same `created_at` have no defined order, and a page boundary between them can drop or repeat one. Check with your database's query plan that an index supports the order.

Keyset avoids shifting positions but is not a snapshot. If a row's sort key changes between requests, it can still be skipped or repeated.

## The token contract

APIs usually hide the keyset behind a token. Google's guidance for list methods, which is a convention and not part of HTTP, sets these rules:[^aip-158]

- The page size is a maximum. A response may contain fewer items than requested, even before the end of the collection.
- A missing or empty next-page token is the only end signal. A short page does not mean the end.
- The token is opaque. Base64 encoding is not protection, and clients must not parse it.
- Other request parameters, such as filters and ordering, must be the same across pages.
- Adding pagination to an existing endpoint later is a breaking change, so decide early.

The same guidance states that tokens must not provide any form of authorization: the server authorizes every request regardless of whether a page token is present.[^aip-158] A cursor records where to resume. It does not say who may read what follows. A token could be copied into another session, outlive a revoked role, or be edited by a client. Decode it as untrusted input, and apply the caller's authorization and [tenant](/system/learn/tenant-boundaries/) filters to every page, as the [authorization lesson](/system/learn/authentication-and-authorization/) requires.[^owasp-authz]

Treat counts with care too: a total may be only an estimate.[^aip-158]

<details class="knowledge-check">
<summary>A client gets a page with only 2 items when it asked for 10, and no next-page token. Another client gets 4 items with a token. What should each do, and why is the token not a permission?</summary>

The first client has reached the end only because the token is absent. The second must send the token again to continue, since a short page does not mean the end. The token only encodes a resume position; the server must still authenticate the caller and check access to each page's rows, because tokens can be copied or tampered with.

</details>

## Takeaway

Paginate collections with a stable, unique order. Use keyset tokens to resume from a key instead of a shifting position, and keep authorization on every page request, because a cursor says where to continue, not who may read.

## References

[^vitillo-resource]: Roberto Vitillo, Understanding Distributed Systems, ch. 5 "APIs," resources and URLs, printed pp. 44-46; supplied PDF pp. 46-48. Supports resources identified by URL, manipulated through standard methods, and paginating large collections.
[^vitillo-methods]: Roberto Vitillo, Understanding Distributed Systems, ch. 5 "APIs," "Request methods," printed pp. 45-46; supplied PDF pp. 47-48. Supports the safe/idempotent classification of GET, PUT, DELETE, and POST.
[^pg-limit]: PostgreSQL Global Development Group, ["7.6. LIMIT and OFFSET"](https://www.postgresql.org/docs/current/queries-limit.html), PostgreSQL documentation (current). Supports the need for a unique ORDER BY and the cost of skipped OFFSET rows.
[^pg-row]: PostgreSQL Global Development Group, ["9.25. Row and Array Comparisons"](https://www.postgresql.org/docs/current/functions-comparisons.html), row constructor comparison, PostgreSQL documentation (current). Supports left-to-right row comparison and unknown results when elements are NULL.
[^aip-158]: Google, ["AIP-158: Pagination"](https://google.aip.dev/158). Supports page size as a maximum, the empty token as the end signal, opaque tokens, matching parameters across pages, that pagination added later is breaking, that totals may be estimates, and that tokens must not provide authorization. This is one organization's convention.
[^owasp-authz]: OWASP Cheat Sheet Series, ["Authorization Cheat Sheet"](https://cheatsheetseries.owasp.org/cheatsheets/Authorization_Cheat_Sheet.html). Supports validating permissions on every request for the specific object.
