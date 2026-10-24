---
title: "Recent and related searches"
subtitle: "Recent searches are one user's private history; related searches are aggregates, and the line between them must be enforced in the data model."
description: "How to store bounded per-user recent searches, derive related searches from aggregated sessions with distinct-user thresholds, and keep tenant and user data from leaking into shared suggestions or caches."
readingTime: "6 min"
---

Two features sit near the search box and look similar: **recent searches** ("what did I search for?") and **related searches** ("what do people search for next?"). The first is personal data about one user. The second is derived from many users' behavior. Mixing the two is the main way these features leak information.

## Recent searches: a small private list

A recent-search list belongs to one (tenant, user) pair. A simple design is a bounded list with the newest query first. Re-searching a query moves it to the front instead of adding a duplicate, and the oldest entry drops off at the cap. With an illustrative cap of 3, the list `[a, b, c]` becomes `[b, a, c]` after searching `b`, then `[d, b, a]` after searching `d`.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/search/recent-and-related-scopes.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/search/recent-and-related-scopes.svg" width="960" height="540" loading="lazy" alt="Recent searches are stored per tenant and user on the left. A dashed aggregation boundary separates them from a per-tenant table of related-search counts on the right, where a pair is shown only if at least 3 distinct users produced it. A note shows a capped recent list updating." />
  </a>
  <figcaption>Raw history stays inside the per-user scope. Only counts that pass a threshold cross the dashed boundary.</figcaption>
</figure>

Four rules follow from the data being personal. This section is design reasoning, not a quotation from a source.

1. **Derive the scope on the server.** The tenant and user come from the verified session, not from a request parameter, as in [Tenant boundaries](/system/learn/tenant-boundaries/).
2. **Cache privately, and do not treat `private` as a user partition.** HTTP's `Cache-Control: private` means a shared cache must not store the response. Xu's autocomplete design uses it for browser caching of suggestions.[^xu] A shared cache keyed only by the query string would serve one user's history to another, and even a private browser cache can serve the next user of a shared browser. Put user and tenant in the key or validate every reuse, as in [HTTP caching and revalidation](/system/learn/http-caching-and-revalidation/).
3. **Set retention and deletion.** Queries can contain names, health topics, or other sensitive text. Decide how long entries live, let users clear them, and make deletion remove every copy, including logs and derived stores.
4. **Show the user's own latest search.** A user who just searched expects it at the top. If the list is read from a lagging copy, it may not appear, which is the read-your-writes problem in [Replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/).

## Related searches: aggregate, then threshold

Related searches come from sessions. For each session, count pairs of consecutive queries. Suppose five sessions in one tenant:

| Session | User | Queries |
|---|---|---|
| s1 | u1 | running shoes → trail running shoes |
| s2 | u1 | running shoes → trail running shoes |
| s3 | u2 | running shoes → trail running shoes |
| s4 | u3 | running shoes → trail running shoes |
| s5 | u4 | running shoes → marathon training plan |

The first pair has 4 sessions but 3 distinct users, because u1 repeated it. The second has 1 session and 1 user. With an illustrative rule of at least 3 distinct users, only `trail running shoes` is shown. Counting distinct users instead of sessions stops one person from creating a "related" pair by repeating a search.

A threshold is a heuristic, not a formal privacy guarantee. A rare query can still reveal something if the underlying text is sensitive, so filtering applies to the text as well as the count. Xu's autocomplete design applies the same idea: a filter layer removes unwanted suggestions, and the offending data is physically removed later so the next build is clean.[^xu] It also samples logging, for example 1 in N queries, which reduces cost but also makes small counts noisy.[^xu]

## Keep the tenants apart

Aggregate per tenant by default. A table of `(query, next query)` counts shared across tenants can expose one customer's internal terms, product names, or customers to another. If a product intentionally pools data across tenants, that needs an explicit decision, contract terms, and stronger filtering. Xu's follow-up on regional differences suggests building separate tries per country,[^xu] which is a partition by audience too, though aimed at relevance rather than privacy.

| | Recent searches | Related searches |
|---|---|---|
| Key | (tenant, user) | (tenant, query) |
| Contents | Raw query text | Counts of query pairs |
| Visibility | Owner only | Anyone in the tenant, after thresholds |
| Freshness need | Immediate | Batch is usually enough |
| Main risk | Leaking history | Re-identification, popularity bias |

## Failure boundaries

- **Popularity bias.** Showing the most common pair makes it more common, so related searches can reinforce themselves without improving relevance. Check them with judged queries, as in [Relevance signals and evaluation](/system/learn/relevance-signals-and-evaluation/).
- **Stale aggregates.** A batch rebuild lags behind new vocabulary.
- **Shared devices.** A recent list in a browser on a shared computer exposes history to the next person.
- **Copies.** Logs, analytics tables, and caches may hold the same text outside the primary store.

<details class="knowledge-check">
<summary>Knowledge check: u5 repeats "running shoes → marathon training plan" three more times. Does that pair now pass the 3-distinct-user threshold?</summary>

No. The pair still has distinct users u4 and u5, which is 2. Repeats by one user raise the session count but not the distinct-user count. A third distinct user would be needed under this illustrative rule.

</details>

**Takeaway:** keep recent searches in per-user, per-tenant storage with retention and private caching, and let only thresholded, filtered, per-tenant aggregates feed related searches.

## References

[^xu]: Alex Xu, *System Design Interview – An Insider's Guide*, vol. 1 (2nd ed.), Chapter 13 "Design a search autocomplete system" (PDF pp. 200–218 read). Browser caching with `Cache-Control: private, max-age=3600`, where `private` means a shared cache must not store results; 1-in-N data sampling; a filter layer in front of the trie cache with asynchronous physical removal; per-country variation answered by building separate tries per country. The scoping rules, cap, session table, and distinct-user threshold are the lesson's own design reasoning and are not drawn from a source.
