---
title: "Distributed search and shards"
subtitle: "Splitting an index across shards lets queries run in parallel, but merging results is correct only under stated assumptions."
description: "How a coordinator fans a query out to shards and merges local top results, why shard-local statistics change scores, why deep pagination multiplies work, and how ties and failures affect correctness."
readingTime: "7 min"
---

One machine eventually cannot hold or search the whole index. A **shard** is a slice of the index, itself a complete searchable index over a subset of documents. A **coordinator** sends the query to the shards, each shard searches only its own slice, and the coordinator merges the answers.

## Scatter, local top-k, merge

Each shard scores its own matches and returns its best candidates. Why is the union of local top lists enough? Suppose each document has one score for the query, whichever shard holds it, and all orderings use the same total order (score, then a tiebreaker). If a document is in the global top k but not in the top k of its own shard, at least k documents in that shard outrank it, and they also outrank it globally, so it could not be in the global top k. The argument holds under four assumptions:

1. **Disjoint ownership.** Each document is searched on exactly one shard copy per query, such as one replica per shard. If the same document can come back twice, deduplicate by ID, and request enough candidates that k distinct documents remain.
2. **Fixed scores and order.** A document's score does not depend on which shard answers, and ties are broken the same way everywhere.
3. **Enough candidates.** Each shard returns k hits, or all of its eligible hits if it has fewer than k. A shard that legitimately has fewer than k matches hides nothing.
4. **Every shard answers.**

This reasoning is the lesson's own, not a quotation.

## Shard-local statistics

[BM25](/system/learn/tf-idf-and-bm25/) uses the document count and the number of documents containing a term. If each shard computes these from its own documents, the same term gets a different weight on different shards. Elasticsearch's evaluation API documents the choice: `query_then_fetch` uses shard-local term and document frequencies and is faster but less accurate, while `dfs_query_then_fetch` uses global statistics and is slower but more accurate.[^rank]

Keep two questions apart. The coordinator's top-k merge is exact for the scores it receives; the proof above does not break. What local statistics change is the scoring function that produced those numbers: the result is the ranking by shard-local scores, not the ranking a global-statistics BM25 would give. Whether that difference matters is a relevance question about your intended ranking.

Take identical documents with tf = 1 and length equal to the average. In Lucene's form the tf factor is then the same constant on every shard (1/(1 + k1) with the default k1), so each term score is proportional to its idf (Lucene's formula, see the BM25 lesson[^lucene]):

| Statistics used | Documents | Containing the term | idf (score ∝ idf) |
|---|---|---|---|
| Shard A | 100 | 50 | ln 2 = 0.693 |
| Shard B | 100 | 2 | ln 40.4 = 3.699 |
| Global | 200 | 52 | ln(1 + 148.5/52.5) = 1.343 |

Two textually identical documents differ by about 5 times in score (the ratio of the idf values) only because they landed on different shards. With global statistics both get the same idf, 1.343. The extra statistics pass costs time, so whether global statistics are worth it for your index is a tradeoff to measure, not a rule.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/search/scatter-gather-shards.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/search/scatter-gather-shards.svg" width="960" height="540" loading="lazy" alt="A client talks to a coordinator that queries three shards and merges their local top candidates. A side panel compares shard-local idf values 0.693 and 3.699 with the global value 1.343. A note shows deep paging at from 990 over 5 shards merging 5000 candidates." />
  </a>
  <figcaption>Local scoring is fast, but local statistics can make scores incomparable. The coordinator merges whatever the shards return.</figcaption>
</figure>

## Pagination multiplies work

To return results 991 to 1000, no shard can know where its documents fall globally, so each must supply its top 1000. Elasticsearch states that each shard loads `from + size` hits, including those from earlier pages, and that `index.max_result_window` (default 10,000) limits this.[^page] With 5 shards, `from = 990` and `size = 10`, the coordinator merges 5 × 1000 = 5000 candidates to return 10.

For deep traversal, Elasticsearch recommends `search_after` with a point in time (PIT), which continues from the previous page's last sort values instead of skipping rows.[^page] The sort needs a **tiebreaker**, because equal-scored documents on different replicas can have different internal document IDs, and ties may then order inconsistently between requests.[^page] Pick a stable unique field, such as your own document ID.

## Failure boundaries

- **Missing shard, missing results.** If a shard does not answer, the merged list may omit documents that belong in the top k, and it is still sorted and plausible-looking. Decide whether your product returns partial results and whether it tells the caller.
- **Too few candidates.** A shard asked for fewer than k hits, or whose list is truncated below k while it still has eligible matches, can hide a better document. Returning fewer than k because fewer documents match is fine.
- **Skew.** If documents or traffic concentrate on one shard, the slowest shard sets query latency. See [Partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/) for the same pattern in data stores.
- **Replicas are not identical to the millisecond.** Refresh timing can differ, so repeated queries may return different results during updates.
- **Scores are not absolute.** A score is meaningful for ordering within one query's result set, not as a quality threshold across shards or queries.

<details class="knowledge-check">
<summary>Knowledge check: a query asks for <code>from = 200, size = 20</code> on 8 shards. How many candidates does each shard load, and how many does the coordinator merge?</summary>

Each shard loads from + size = 220 hits, so the coordinator merges 8 × 220 = 1,760 candidates to return 20. The cost grows with the page offset, which is why deep pages are expensive and `search_after` is preferred for traversal.

</details>

**Takeaway:** merging shard-local top-k lists is exact when each document is counted once, scores and tie-breaks are fixed, and every shard returns its top k and answers; local statistics change which ranking you get, and deep pages multiply the work.

## References

[^rank]: Elastic, ["Evaluate ranked search results"](https://www.elastic.co/docs/api/doc/elasticsearch/operation/operation-rank-eval), Elasticsearch API reference. The `search_type` parameter: `query_then_fetch` uses term and document frequencies local to each shard (faster, less accurate); `dfs_query_then_fetch` uses global frequencies (slower, more accurate).
[^lucene]: Apache Lucene 10.3.1, ["BM25Similarity"](https://lucene.apache.org/core/10_3_1/core/org/apache/lucene/search/similarities/BM25Similarity.html), core API. The idf formula `ln(1 + (docCount − docFreq + 0.5) / (docFreq + 0.5))`; the table values are the lesson's own arithmetic under the stated tf and length assumptions, and the constant-tf-factor reasoning relies on the form shown in the [Lucene 10.3.1 source](https://github.com/apache/lucene/blob/releases/lucene/10.3.1/lucene/core/src/java/org/apache/lucene/search/similarities/BM25Similarity.java).
[^page]: Elastic, ["Paginate search results"](https://www.elastic.co/docs/reference/elasticsearch/rest-apis/paginate-search-results), Elasticsearch reference. Each shard loads `from + size` hits including earlier pages; `index.max_result_window` defaults to 10,000; `search_after` with a point in time for deeper traversal; a tiebreaker is needed because replicas may assign different internal document IDs, so equal-score ordering can vary.
