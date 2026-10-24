---
title: "Relevance signals and evaluation"
subtitle: "A ranking is only as good as the judgments, query set, and metric used to measure it, so state all three."
description: "How ranking signals are combined, what a relevance judgment is, how precision, recall, MRR, and nDCG differ, and how unlabeled results, query selection, and bias change a metric."
readingTime: "7 min"
---

A [BM25 score](/system/learn/tf-idf-and-bm25/) is one **relevance signal**, a measurable input to ranking. A real ranker may also use fields (a title match versus a body match), freshness, popularity, or quality. Each signal is a hypothesis about what a user wants, and a hypothesis needs a measurement.

## What evaluation needs

Elasticsearch's ranking evaluation API states its requirements directly: a set of representative queries and, for each, **ratings** saying how relevant specific documents are.[^eval] Three parts matter:

1. **Judgments.** A person or process assigns each (query, document) pair a grade, such as 0 for irrelevant up to 3 for ideal. Who judges, with what guidelines, is part of the result.
2. **A query population.** The queries must resemble real traffic. A set made only of popular queries says little about rare ones.
3. **A missing-label policy.** Judging every document is impossible, so many returned documents have no label. Elasticsearch's `ignore_unlabeled` option defaults to false, which counts unlabeled documents as irrelevant. The response lists them as `unrated_docs`.[^eval]

## Metrics answer different questions

Elasticsearch documents these metrics:[^eval]

| Metric | Question it answers | Note |
|---|---|---|
| Precision@k | What fraction of the top k is relevant? | Position-insensitive within the top k |
| Recall@k | What fraction of all relevant documents appears in the top k? | Needs a known relevant set |
| MRR | How high is the first relevant result? | Ignores everything after it |
| DCG / nDCG | How good is the ordering when relevance has grades? | Normalization is optional in the API |
| ERR | How likely is the user to be satisfied, under a cascade model? | Assumes users stop once satisfied |

The Elasticsearch page does not print an nDCG formula, and variants exist (linear versus exponential gain, different discounts). This lesson uses one stated definition:

`gain = 2^grade − 1`, `discount at rank i = 1 / log2(i + 1)`, `DCG@k = Σ gain_i × discount_i`, `nDCG@k = DCG@k / IDCG@k`.

Here IDCG is DCG for the best possible ordering of the judged documents. If a query has no judged document with gain above zero, IDCG@k is 0 and the ratio is undefined. Decide the policy in advance (skip the query, or define its nDCG as 0 or 1) and report it, rather than dividing by zero.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/search/ndcg-worked-example.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/search/ndcg-worked-example.svg" width="960" height="540" loading="lazy" alt="Two tables for one query. The returned order of documents A, B, C, D has grades 3, 0, 2, 1 and DCG at 4 of 8.931. The ideal order of judged documents A, C, D, E has IDCG at 4 of 9.823. The ratio is 0.909." />
  </a>
  <figcaption>The same query judged against the same labels. Putting a grade-0 document at rank 2 costs score; an unjudged better document would not be noticed.</figcaption>
</figure>

## A checked example

One query has five judged documents: A = 3, B = 0, C = 2, D = 1, and E = 1. The system returns A, B, C, D in that order, and E is not retrieved in the top 4.

- Gains for the returned order: 7, 0, 3, 1. Discounts: 1, 0.631, 0.5, 0.431.
- DCG@4 = 7 + 0 + 1.5 + 0.431 = 8.931.
- The ideal order of judged documents is A, C, D, E with gains 7, 3, 1, 1. IDCG@4 = 7 + 1.893 + 0.5 + 0.431 = 9.823.
- nDCG@4 = 8.931 / 9.823 = 0.909.

Now the label policy. Suppose a different list returns A = 3, B = 0, C with no label, D = 1, and "relevant" means grade ≥ 1. If unlabeled counts as irrelevant, precision@4 = 2/4 = 0.5. If unlabeled documents are ignored, it is 2/3 ≈ 0.667. Same results, two defensible numbers, so the policy must be reported.

## Failure boundaries

- **A metric is an average over a sample of queries.** One query's 0.909 says little. Compare systems on the same query set, and look at the queries that got worse.
- **Judgments inherit bias.** If labels were collected only on results from the current system, a new system's different results are mostly unlabeled and are scored as irrelevant. Click data has a similar problem because users click what is shown near the top. This is general evaluation reasoning, not an Elasticsearch claim.
- **Ideal order is limited to what was judged.** A better but unjudged document is invisible to IDCG.
- **Metric choice encodes a user model.** MRR suits a user who wants one answer. nDCG suits graded lists. Precision@k ignores order within k.
- **A better score is not a deployment decision.** It supports one if the query set and labels match real use.

<details class="knowledge-check">
<summary>Knowledge check: a team improves nDCG@10 from 0.70 to 0.74 on 40 hand-picked queries. What should you ask before trusting it?</summary>

Ask how the queries were chosen and whether they represent real traffic, who produced the labels and whether they were collected from the old system's results, how unlabeled results were scored, which exact nDCG variant was used, and how many individual queries improved or regressed. A small average gain on 40 selected queries can hide large losses elsewhere.

</details>

**Takeaway:** evaluation is judgments, queries, a missing-label policy, and a stated formula together. Change any of them and the number changes.

## References

[^eval]: Elastic, ["Ranking evaluation"](https://www.elastic.co/docs/reference/elasticsearch/rest-apis/search-rank-eval), Elasticsearch reference, and ["Evaluate ranked search results"](https://www.elastic.co/docs/api/doc/elasticsearch/operation/operation-rank-eval), Elasticsearch API reference (the operation page). Requires a set of typical queries with rated documents; metrics precision@k (not position-aware), recall@k, mean reciprocal rank, DCG with an optional `normalize`, and expected reciprocal rank under a cascade model; `ignore_unlabeled` defaults to false, so unlabeled results count as irrelevant; the response reports `unrated_docs`. The page does not state a DCG or nDCG formula; the formula, the worked values, and the bias discussion are the lesson's own definition and reasoning, recomputed from the stated formula.
