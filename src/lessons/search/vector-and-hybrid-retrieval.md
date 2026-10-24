---
title: "Vector and hybrid retrieval"
subtitle: "Vector search finds documents whose embeddings are near the query's, approximately; hybrid retrieval then merges that list with lexical results."
description: "How embedding-based retrieval differs from term matching, why approximate nearest-neighbor recall is not relevance, how filter placement changes results, why changing an embedding model forces reindexing, and how reciprocal rank fusion combines lists."
readingTime: "7 min"
---

A lexical index matches the terms a query shares with a document. **Vector retrieval** turns text into an **embedding**, a list of numbers produced by a model, and retrieves the documents whose vectors are closest to the query's vector. It can match different wording for the same idea. **Hybrid retrieval** runs both approaches and merges their ranked lists.

## Exact and approximate search

The simplest nearest-neighbor search compares the query vector with every stored vector. The FAISS guide presents a flat index as the baseline that guarantees exact results, and says it is the only index among those it lists that can.[^faiss] Exact search costs time proportional to the collection size, so it suits small collections or small filtered subsets. Elasticsearch has an exact brute-force kNN method for the same cases.[^knn] **Approximate nearest neighbor (ANN)** indexes such as HNSW graphs trade some accuracy for speed, with parameters like `efSearch` along that tradeoff.[^faiss] The tradeoff is tunable. In FAISS, an IVF index at `nprobe = nlist` visits every cell and gives the same result as brute force, only slower.[^faster]

The FAISS guide's decision path also assumes indexes live in RAM and picks among them by memory limits. FAISS documents other options, such as on-disk IVF indexes and sharded indexes, with a runtime penalty.[^disk] Treat RAM as that guide's planning default, not a rule for every system.

Query and document vectors must live in a **compatible vector space** under the same similarity metric and dimension. Elasticsearch's guidance is to create them with the same model.[^knn] Some retrievers use separate query and document encoders trained together, a dual-encoder design, so the encoders differ while the space is compatible.[^dpr] **Re-embedding** is required when the embedding representation becomes incompatible: a new model or training objective, or a different dimension. A query-side upgrade that has been verified to stay compatible with the stored document vectors may not need it. Changes to normalization or the similarity metric are different: they may need an index rebuild or reprocessing, but not necessarily a rerun of the embedding model. If you retain the raw vectors, you can often renormalize them or load them into an index configured for another metric, because L2 distance, inner product and cosine are related for unit-length vectors. Whether that is valid depends on how the model was trained and which metric it expects, so check it on judged queries. Keep a model identifier with the vectors, build the new index alongside the old one for either kind of change, and switch readers once it has been checked, a procedure similar to the rebuild in [Search index synchronization](/system/learn/search-index-synchronization/).

## Two different quality questions

**ANN recall** is the fraction of the exact top k that the approximate search returns. **Relevance** is whether results satisfy users, which needs judgments, as in [Relevance signals and evaluation](/system/learn/relevance-signals-and-evaluation/). They are distinct measurements, not interchangeable. In an illustration, an ANN index may return 9 of the exact top 10 (recall 0.9) while the exact top 10 itself contains only 6 results that judges rated relevant (precision@10 of 0.6). Raising recall to 1.0 would reproduce that 0.6, not improve it. Improving it needs a better model, data, or ranking. Measure both numbers separately; neither figure here is a benchmark.

## Filters change what you get

Applications filter by tenant, language, price range, or permission. Where the filter runs matters. In Elasticsearch, a `filter` inside the `knn` clause is applied during the search, so the search returns k matching hits as long as at least k documents are eligible and the search completes. A filter outside the kNN clause is not a pre-filter.[^filter] Two common shapes are easy to get wrong:

- A `knn` query inside a `bool` query with a sibling `filter` applies the filter after the vector search, so it can return fewer than k hits, even none.[^filter]
- A top-level `knn` option beside a `query` does not filter the kNN hits with the query. The two result sets are combined as a boolean OR and their scores are summed.[^knnex]

The second shape leaks across tenants:

```json
{ "knn":   { "field": "vec", "query_vector": [0.1, 0.3], "k": 10, "num_candidates": 100 },
  "query": { "bool": { "filter": { "term": { "tenant": "acme" } } } } }
```

Here the tenant filter constrains only the `query` side, and the nearest vectors of every tenant can appear. Put the rule inside the kNN clause, and in the `query` side as well if you use it:

```json
{ "knn": { "field": "vec", "query_vector": [0.1, 0.3], "k": 10, "num_candidates": 100,
           "filter": { "term": { "tenant": "acme" } } } }
```

Derive the tenant and permission values on the server from the authenticated identity, never from client input, and apply them to every retriever in a hybrid request. A permission list stored in the index is a copy that lags its source (see [Search index synchronization](/system/learn/search-index-synchronization/)), so after a revocation a stale indexed ACL can still let a result through. Recheck current permissions on returned results, or keep the indexed copy fresh. This is design reasoning, not a claim from the sources. The boundary logic is in [Tenant boundaries](/system/learn/tenant-boundaries/).

Filtering can also slow HNSW search. Elasticsearch's documentation describes per-segment brute-force fallback and an `acorn` heuristic for indices created in recent versions.[^filter] Post-filtering is not always wrong, but it is a poor fit when the filter is selective.[^filter]

Updates matter as well. FAISS notes that HNSW indexes do not support removing vectors, so deletions need a plan such as a rebuild or an excluded-ID list.[^faiss]

## Hybrid with reciprocal rank fusion

Lexical scores such as BM25 and vector similarities live on different scales, so adding them directly is unreliable. **Reciprocal rank fusion** (RRF) merges lists using ranks only: `score = Σ 1 / (k + rank)`, summed over each list where the document appears. Elasticsearch's default `rank_constant` is 60, it needs at least two retrievers, and it weights them equally.[^rrf]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/search/hybrid-retrieval-flow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/search/hybrid-retrieval-flow.svg" width="960" height="540" loading="lazy" alt="A query goes down a lexical path with an inverted index and a vector path with a query embedding in a compatible space and an ANN index. The two top lists are fused by reciprocal rank fusion, and a note shows where a filter can run." />
  </a>
  <figcaption>The vector path depends on the embedding model and filter placement; the fusion step sees only ranks.</figcaption>
</figure>

With rank constant 60, suppose lexical order A, B, C and vector order B, D, A:

| Doc | Lexical rank | Vector rank | RRF score |
|---|---|---|---|
| B | 2 | 1 | 1/62 + 1/61 = 0.03252 |
| A | 1 | 3 | 1/61 + 1/63 = 0.03227 |
| D | – | 2 | 1/62 = 0.01613 |
| C | 3 | – | 1/63 = 0.01587 |

B beats A even though A is the top lexical hit, because B is high in both lists. RRF rewards agreement, which is a design choice. Elasticsearch's documentation says RRF can improve relevance over either query alone, but that is a claim to test on your own judged queries, not a guarantee.[^rrf] Its fusion also does not support some features, such as scroll, sort, or rescore.[^rrf]

## Failure boundaries

- Exact identifiers such as SKUs or error codes often need lexical matching, because a vector may rank similar-looking strings together. Check this on your data.
- A candidate missing from both retrievers' top windows (`rank_window_size`) cannot be fused in.
- No fusion method is the best everywhere. Compare candidates on the same judged query set.

<details class="knowledge-check">
<summary>Knowledge check: a team ships a new embedding model whose vectors have a different dimension and training objective, and re-embeds only the new documents. What goes wrong, and what should they have done?</summary>

The change is incompatible: old and new vectors are not in one space, so distances between a query vector and old documents are not meaningful, and results are inconsistent. (A different dimension cannot even be indexed into the same field.) They should re-embed all documents into a new index, embed queries with the matching model, validate on judged queries, and then switch. A query-side update that has been verified to stay compatible with the stored document vectors would not force this.

</details>

**Takeaway:** vector search approximates nearest neighbors in one compatible vector space, so measure ANN recall and relevance separately, put tenant and permission filters inside every retriever, re-embed when the representation becomes incompatible (rebuilding the index when only metric or normalization changes), and treat fusion as a method to evaluate.

## References

[^faiss]: Meta Research, ["Guidelines to choose an index"](https://github.com/facebookresearch/faiss/wiki/Guidelines-to-choose-an-index), FAISS wiki. The flat index (`IndexFlatL2`/`IndexFlatIP`) is described as the only index that can guarantee exact results and as the baseline; HNSW trades accuracy for speed via `efSearch` and does not support removing vectors; the guide states that all Faiss indexes are stored in RAM and chooses among them accordingly. The 0.9 recall and 0.6 precision numbers are the lesson's own illustration, not measurements.
[^faster]: Meta Research, ["Faster search"](https://github.com/facebookresearch/faiss/wiki/Faster-search), FAISS wiki. `nprobe` trades speed against accuracy; "Setting nprobe = nlist gives the same result as the brute-force search (but slower)."
[^disk]: Meta Research, ["Indexes that do not fit in RAM"](https://github.com/facebookresearch/faiss/wiki/Indexes-that-do-not-fit-in-RAM), FAISS wiki. Options include distributed indexes and on-disk IVF storage, with a runtime penalty compared with in-RAM indexes.
[^knn]: Elastic, ["kNN search in Elasticsearch"](https://www.elastic.co/docs/solutions/search/vector/knn), Elasticsearch reference. Approximate and exact brute-force kNN methods; query vectors must have the same dimension and be created with the same model as the document vectors. The wider "compatible vector space" framing is the lesson's own generalization.
[^dpr]: Vladimir Karpukhin et al., ["Dense Passage Retrieval for Open-Domain Question Answering"](https://arxiv.org/abs/2004.04906), EMNLP 2020 (abstract read only). Describes dense retrieval with a dual-encoder framework; the lesson's statement that query and document encoders can differ while their space is compatible rests on that framing, not on a detailed reading of the paper.
[^filter]: Elastic, ["Filter approximate kNN results"](https://www.elastic.co/docs/solutions/search/vector/knn/filtered-knn-search), Elasticsearch reference. A `filter` inside the `knn` option, `knn` query, or `knn` retriever pre-filters so that `k` matching documents are returned; a `bool` filter that is a sibling of a `knn` query applies after the vector search and can return fewer than `k` hits, even none; filters can slow HNSW; per-segment brute-force fallback; the `acorn` heuristic (preview since 9.1); post-filtering can be reasonable when the filter matches most documents. The tenant and ACL guidance in the lesson is the lesson's own reasoning.
[^knnex]: Elastic, ["Approximate kNN query examples"](https://www.elastic.co/docs/solutions/search/vector/knn/approximate-knn-query-examples), Elasticsearch reference, section "Combine the `knn` option with a `query`". The `knn` and `query` matches are combined through a disjunction (boolean OR) and their scores are summed. The two JSON snippets in the lesson are the lesson's own abbreviated shapes (vector and field names are placeholders), not copied from the page.
[^rrf]: Elastic, ["Reciprocal rank fusion"](https://www.elastic.co/docs/reference/elasticsearch/rest-apis/reciprocal-rank-fusion), Elasticsearch reference. `score = Σ 1/(k + rank)`; `rank_constant` default 60; `rank_window_size`; at least two retrievers with equal weight; no scroll, sort, or rescore support; the page's claim of improved relevance over either query alone is reported as the vendor's claim.
