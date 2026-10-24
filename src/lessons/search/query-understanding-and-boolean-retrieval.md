---
title: "Query understanding and Boolean retrieval"
subtitle: "A query only matches if it is analyzed into the terms the index stored, and Boolean logic then decides membership, not order."
description: "Why index-time and query-time analysis must agree, how Boolean operators combine postings as set operations, how Elasticsearch bool clauses differ in scoring, and why matching is not ranking."
readingTime: "6 min"
---

A search box sends text, but the index holds analyzed terms. **Query understanding** is the step that turns the user's string into terms and operators that can be looked up in the [postings](/system/learn/inverted-indexes-and-postings/). **Boolean retrieval** then combines those lookups with AND, OR, and NOT to decide which documents match.

## Analysis has to agree on both sides

Elasticsearch runs text through an analyzer when a document is indexed and, for full-text queries, again when a query arrives. Its documentation gives the standard example: indexing `The QUICK brown foxes jumped over the lazy dog!` can store lowercased, stemmed terms such as `quick` and `fox`. A search for `Quick fox` is analyzed into the same form, so it matches.[^analysis]

The two analyses do not have to be identical. Elasticsearch allows a different `search_analyzer`, and its documentation describes prefix search over edge n-grams as a case where the index analyzer and the search analyzer deliberately differ.[^analysis][^analyzer] The requirement is **compatibility**: the query's analysis must produce representations that can match the indexed terms of the documents you intend to find. For a single-term lookup, a produced term that the index never stored matches nothing. With `OR` or synonym expansion, some produced terms may legitimately be absent from the index, as long as the intended matches have a compatible representation among them.

Here is an illustrative failure, not taken from any product. The index analyzer stems `shoes` to `shoe`. A query path skips analysis and looks up the raw string `shoes`. No stored term equals `shoes`, so the query returns nothing, although no document was lost.

Changing the analysis of an existing field is a reindexing job. Elasticsearch does not allow the `analyzer` of an existing field to be updated, though `search_analyzer` can be changed.[^analyzer] The stored terms were produced by the old rules, so only a rebuild makes them consistent with new ones.

Fields that are not analyzed behave differently. A `keyword` field has no normalizer by default, so term-level queries match exactly and `Shoes` and `shoes` are different values. If the field configures a `normalizer`, such as the built-in `lowercase`, it is applied both before indexing and at search time, so the two spellings can match.[^keyword][^normalizer]

## Boolean operators are set operations

Using the four documents from the previous lesson, evaluate `(running OR trail) AND shoes AND NOT sale`:

| Step | Operation | Result |
|---|---|---|
| Look up | running, trail, shoes, sale | {d1,d2,d4}, {d4}, {d1,d2,d3}, {d2} |
| OR | running ∪ trail | {d1,d2,d4} |
| AND | ∩ shoes | {d1,d2} |
| NOT | − sale | {d1} |

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/search/boolean-query-evaluation.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/search/boolean-query-evaluation.svg" width="960" height="540" loading="lazy" alt="A query is analyzed, each term is looked up as a set of document IDs, and the sets are combined with union, intersection, and difference to leave document d1." />
  </a>
  <figcaption>Each term yields a set. Operators combine sets. The final answer is a set, not a ranked list.</figcaption>
</figure>

The answer, {d1}, says nothing about which document is better. If the result had been {d1, d2}, Boolean logic alone would give no reason to put either first. **Matching is not ranking.** A separate scoring step, covered in [TF-IDF and BM25](/system/learn/tf-idf-and-bm25/) next, orders the matches.

## Boolean clauses in a real engine

Elasticsearch's `bool` query maps these ideas onto four clause types:[^bool]

| Clause | Must match? | Contributes to score? |
|---|---|---|
| `must` | yes | yes |
| `filter` | yes | no |
| `should` | optional, see below | yes |
| `must_not` | must not match | no |

Two details cause real bugs. First, `filter` and `must_not` run without scoring, so a condition you put there cannot make a document rank higher. Second, `minimum_should_match` defaults to 1 only when a `bool` query has `should` clauses and no `must` or `filter` clause. With a `must` or `filter` present, it defaults to 0, so the `should` clauses only affect the score and do not restrict results.[^bool] A query written as "category is shoes, and prefer sale items" therefore still returns shoes that are not on sale.

## Failure boundaries

- **Understanding is not guessing intent.** Lowercasing, tokenizing, and stemming are deterministic rules. Synonyms and spelling correction are separate choices with their own errors, discussed in later lessons.
- **Boolean precision can return too few or too many results.** `AND` over many terms can return nothing; `OR` can return nearly everything.
- **Unscored clauses need a stable order.** If filters decide membership and all matches score equally, pagination order depends on a tiebreaker you must supply.

<details class="knowledge-check">
<summary>Knowledge check: a query is <code>(running OR trail) AND NOT shoes</code>. Which documents match, and what do you still not know about them?</summary>

Running or trail gives {d1, d2, d4}. Shoes is in {d1, d2, d3}, so removing it leaves {d4}. You still do not know whether d4 is a good answer, only that it satisfies the logic. With a single match there is nothing to order. With more matches, a scoring step would have to rank them.

</details>

**Takeaway:** analyze queries compatibly with the index, treat Boolean operators as set operations, and remember that deciding which documents match is a different job from deciding their order.

## References

[^analysis]: Elastic, ["Index and search analysis"](https://www.elastic.co/docs/manage-data/data-store/text-analysis/index-search-analysis), Elasticsearch reference. Text is analyzed at index time and, for full-text queries, at search time; the quick/fox example; a separate search analyzer is useful for prefix cases such as edge n-grams.
[^analyzer]: Elastic, ["analyzer"](https://www.elastic.co/docs/reference/elasticsearch/mapping-reference/analyzer), Elasticsearch mapping reference. The `analyzer` of an existing field cannot be updated; `search_analyzer` can override the analyzer used at search time. The stemming mismatch example and the statement that a rebuild is required are the lesson's own reasoning.
[^keyword]: Elastic, ["Keyword type family"](https://www.elastic.co/docs/reference/elasticsearch/mapping-reference/keyword), Elasticsearch reference. Keyword fields are used with term-level queries for structured values; the `normalizer` parameter defaults to `null`, meaning the keyword is kept as-is.
[^normalizer]: Elastic, ["normalizer"](https://www.elastic.co/docs/reference/elasticsearch/mapping-reference/normalizer), Elasticsearch mapping reference. The normalizer is applied before indexing and at search time for `match` and term-level queries on the keyword field; a `lowercase` normalizer ships with Elasticsearch.
[^bool]: Elastic, ["Boolean query"](https://www.elastic.co/docs/reference/query-languages/query-dsl/query-dsl-bool-query), Elasticsearch reference. Clauses `must`, `filter`, `should`, `must_not`; `filter` and `must_not` are executed in filter context and do not score; `minimum_should_match` defaults to 1 only when there are `should` clauses and no `must` or `filter`, otherwise 0.
