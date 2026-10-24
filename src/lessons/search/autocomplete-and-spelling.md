---
title: "Autocomplete and spelling"
subtitle: "Prefix completion finishes what the user has typed correctly; spelling correction guesses what they meant, and the two use different structures."
description: "How a trie with cached top suggestions answers prefix queries, how updates and rebuilds work, why typo handling needs a dictionary and edit distance, and how caching and filtering shape the system."
readingTime: "7 min"
---

When a user types `te`, **autocomplete** suggests completions such as `tea`, `team`, or `tent`. When a user types `teh`, **spelling correction** suggests `the`. They look alike in a search box but answer different questions. Completion assumes the typed characters are a correct prefix. Correction assumes they might not be.

## Prefix completion with a trie

A **trie** (prefix tree) stores strings along paths, so all strings sharing a prefix share a path. Alex Xu's autocomplete design uses a trie, explicitly scopes out spell check and autocorrect, and caches the top k most frequent queries at each node so a lookup walks to the prefix node and reads a short list instead of traversing the subtree.[^xu] That trades space for response time.[^xu]

With queries `tea` 50, `team` 30, `tear` 8, `tent` 20, and `ten` 12, and an illustrative k = 3, the node `te` caches `[tea 50, team 30, tent 20]`. The queries `ten` (12) and `tear` (8) fall below the cutoff for that node.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/search/trie-top-k-cache.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/search/trie-top-k-cache.svg" width="960" height="540" loading="lazy" alt="A trie of five queries with a shaded path from the root through t, te, ten and tent. The node te caches tea 50, team 30 and tent 20. A panel shows that raising tent to 45 changes tent, ten, te, t and the root." />
  </a>
  <figcaption>Each node holds its own cached top-k, so changing one count rewrites every ancestor.</figcaption>
</figure>

If `tent` rises from 20 to 45, the cached list at `te` becomes `[tea 50, tent 45, team 30]`. Xu notes that updating a node means updating all its ancestors up to the root, which is slow, so the design instead rebuilds the trie weekly from aggregated query logs and swaps it in.[^xu] The consequence is that suggestions trail current behavior. Xu says real-time or trending suggestions need a different design.[^xu]

## Why the trie cannot fix typos

`teh` has no path in the trie, so a prefix lookup returns nothing. Correction needs a **dictionary** of valid words or queries and an **edit distance**, the minimum number of single-character edits between two strings. Plain Levenshtein distance counts insertions, deletions, and substitutions; Elasticsearch's fuzzy query uses Levenshtein distance and lets you count a swap of adjacent characters as one edit via `transpositions`, which defaults to true.[^fuzzy]

The search space is large. Over lowercase `a`–`z`, there are 181 distinct strings within one edit of `teh` (with transpositions), counted by the lesson's own enumeration. Almost all are not words. Checking each against a dictionary finds the real candidates, such as `the` (one transposition), `ten`, `tea`, and `tech`. Then something must choose among them, for example by how often each was searched. Elasticsearch limits work here too: its fuzzy query expands to at most `max_expansions` terms, default 50, and can require an unchanged `prefix_length`, default 0.[^fuzzy]

| Mechanism | Input assumption | Typical structure | Fixes `teh`? |
|---|---|---|---|
| Prefix completion | Typed text is a correct prefix | Trie or completion index | No |
| Fuzzy matching | Typed text is within a few edits | Dictionary plus edit distance | Yes |
| Phrase correction | Whole phrase may be off | N-gram language model | Yes, with context |

Elasticsearch separates these. Its completion suggester is built for search-as-you-type and is "not meant for spell correction", while the term suggester is edit-distance based and the phrase suggester uses an n-gram language model.[^suggest] The completion suggester does support fuzzy prefix queries, so a typo inside the typed prefix can still be tolerated, but that is not full spelling correction.[^suggest] It uses in-memory structures that are expensive to build, and its field type defaults to the `simple` analyzer and `max_input_length` 50.[^suggest][^completion]

## Operating the system

- **Caching.** Xu caches results in the browser for an hour with `Cache-Control: private, max-age=3600`.[^xu] `private` keeps shared caches from storing the response, but it is not a per-user partition: on a shared browser a later user may reuse the entry, as explained in [HTTP caching and revalidation](/system/learn/http-caching-and-revalidation/). Anything personalized needs the scoping covered in [Recent and related searches](/system/learn/recent-and-related-searches/).
- **Sampling.** Logging every query is costly, so a design may log 1 in N.[^xu] Sampling lowers counts' precision for rare queries.
- **Filtering.** Xu adds a filter layer that removes unwanted suggestions by rule, and physically removes them from the data store asynchronously.[^xu] Filtering on the server does not recall a string a browser has already cached for up to an hour. If a suggestion must disappear sooner, such as after a legal or safety decision or an access revocation, use shorter lifetimes, revalidation or invalidation, or filter again when the cached list is delivered. This is the lesson's own design reasoning.
- **Sharding.** Sharding by first letter skews, since some letters start far more queries, so Xu suggests a shard map manager.[^xu]

## Failure boundaries

Completion can suggest popular but wrong or sensitive strings, so filtering is not optional. A stale weekly trie misses new products. A fuzzy search that expands too far returns noisy matches. Treat suggestion lists as ranked data to evaluate, as in [Relevance signals and evaluation](/system/learn/relevance-signals-and-evaluation/).

<details class="knowledge-check">
<summary>Knowledge check: a user types <code>tea</code>. Should the system run a trie lookup or an edit-distance search first, and when would edit distance matter?</summary>

Run the trie lookup: `tea` is a valid prefix and the node already caches its top suggestions. Edit distance matters when the prefix lookup returns nothing or too little, for example for `teh`, where a dictionary check with fuzzy matching can propose `the`.

</details>

**Takeaway:** completion walks a prefix structure to read precomputed suggestions; correction compares against a dictionary by edit distance. Do not expect one structure to do both.

## References

[^xu]: Alex Xu, *System Design Interview – An Insider's Guide*, vol. 1 (2nd ed.), Chapter 13 "Design a search autocomplete system" (PDF pp. 200–218 read; printed page numbers are not visible in the extracted copy). Spell check and autocorrect out of scope; trie with top-k cached at each node; node and ancestor updates; weekly rebuild; real-time needs a different design; browser caching with `private` and `max-age=3600`; 1-in-N sampling; filter layer with asynchronous physical removal; first-letter sharding skew and a shard map manager. The example counts and k = 3 are the lesson's own.
[^fuzzy]: Elastic, ["Fuzzy query"](https://www.elastic.co/docs/reference/query-languages/query-dsl/query-dsl-fuzzy-query), Elasticsearch reference. Levenshtein edit distance, `transpositions` option (default true), `max_expansions` (default 50), `prefix_length` (default 0). The 181-string count is the lesson's own enumeration.
[^suggest]: Elastic, ["Suggester examples"](https://www.elastic.co/docs/reference/elasticsearch/rest-apis/search-suggesters), Elasticsearch reference. The completion suggester is for search-as-you-type and not for spell correction; it relies on in-memory structures that are costly to build and supports fuzzy prefix queries; term suggester (edit distance) and phrase suggester (n-gram language model).
[^completion]: Elastic, ["Completion field type"](https://www.elastic.co/docs/reference/elasticsearch/mapping-reference/completion), Elasticsearch reference. Default analyzer `simple`; `max_input_length` default 50.
