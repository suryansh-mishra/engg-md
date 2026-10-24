---
title: "TF-IDF and BM25"
subtitle: "Score a matching document by how rare the query term is and how often it appears, with diminishing returns and a length adjustment."
description: "How term frequency, inverse document frequency, saturation, and length normalization combine into TF-IDF and BM25 scores, with a checked worked example and the variant and default caveats."
readingTime: "7 min"
---

Boolean matching says a document qualifies. A **scoring function** says how well. TF-IDF and BM25 both build a score from two observations: a term that occurs often in a document is evidence of relevance, and a term that occurs in few documents is more informative than one that occurs in most.

## TF-IDF

**Term frequency** (tf) is how many times a term occurs in a document. **Document frequency** (df) is how many documents contain it, and **inverse document frequency** (idf) turns a large df into a small weight. Scikit-learn's `TfidfTransformer` computes `idf = ln(n/df) + 1` unsmoothed, and `idf = ln((1+n)/(1+df)) + 1` by default with smoothing. It multiplies tf by idf and, by default, L2-normalizes each document vector. Its `sublinear_tf` option replaces tf with `1 + ln(tf)`.[^sk]

With the four-document corpus from earlier lessons, `red` has df = 2 and n = 4. The smoothed idf is ln(5/3) + 1 = 1.5108. Document d1 has tf = 1 and scores 1.5108. Document d3 has tf = 2 and scores 3.0217 before normalization. With sublinear tf, d3's factor is 1 + ln 2 = 1.6931 and its score is 2.5580. Raw tf lets repeats grow without limit, and the sublinear option is one way to flatten that.

## BM25

BM25 is a family of functions that came out of the Okapi system at TREC-3.[^lucene] Lucene's `BM25Similarity` documents its idf and two parameters:[^lucene]

- `idf = ln(1 + (docCount − docFreq + 0.5) / (docFreq + 0.5))`
- `k1` controls term-frequency saturation, default 1.2.
- `b` controls document-length normalization, default 0.75.
- Average field length is `sumTotalTermFreq / docCount`.

The Javadoc page does not print the term-frequency expression. The Lucene 10.3.1 source does: its explanation of the score says `tf` is computed as `freq / (freq + k1 × (1 − b + b × dl / avgdl))` and that the term score is `boost × idf × tf`.[^src] That matches the classic BM25 weight of Robertson and Zaragoza, which multiplies the same saturating tf factor by an idf-like weight.[^rz] So, for one query term, ignoring boost:

`score(term, doc) = idf × tf / (tf + K)`, where `K = k1 × (1 − b + b × dl / avgdl)`

Here `dl` is the document's field length and `avgdl` is the average. As tf grows, `tf / (tf + K)` approaches 1, so one repeated word cannot dominate forever. A document longer than average has a larger `K`, which lowers its score at the same tf. Setting `b = 0` turns length normalization off. A document's score for a query is the sum over its terms.[^rz]

Published variants differ, which is why scores from different engines are not comparable. A common one multiplies the tf factor by `k1 + 1`. That constant is the same for every term and does not change the ranking.[^rz] Lucene also stores field length in a one-byte norm decoded through a 256-entry table, so its `dl` is an encoded value rather than an exact count.[^src] The toy lengths below are small, and the arithmetic is the lesson's own.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/search/bm25-saturation.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/search/bm25-saturation.svg" width="960" height="540" loading="lazy" alt="A line chart of the BM25 term-frequency factor tf divided by tf plus K against term frequency. The curve for an average-length document rises quickly and flattens toward 1. The curve for a longer document is lower and rises more slowly." />
  </a>
  <figcaption>Computed from tf / (tf + K) with k1 = 1.2, b = 0.75, and average length 3.25. The first few occurrences matter most.</figcaption>
</figure>

## A checked example

The corpus has lengths 3, 4, 4, and 2, so `avgdl = 13/4 = 3.25`. For `red`, with df = 2 and docCount = 4, Lucene's idf is ln(1 + 2.5/2.5) = ln 2 = 0.6931.

| Doc | tf | dl | K | tf factor | Score |
|---|---|---|---|---|---|
| d1 | 1 | 3 | 1.1308 | 0.4693 | 0.3253 |
| d3 | 2 | 4 | 1.4077 | 0.5869 | 0.4068 |

Doubling the term frequency raised the score by about 25%, not 100%, and d3 is also slightly longer than d1. For one document of average length (K = 1.2), the factor is 0.455 at tf = 1, 0.625 at 2, 0.806 at 5, 0.893 at 10, and 0.943 at 20, with limit 1. If dl = 8, it is 0.284, 0.443, 0.665, 0.799, and 0.888.

These numbers are from a four-document toy corpus. They show how the formula behaves and are not a benchmark of ranking quality.

## Failure boundaries

- **Defaults are not universal.** `k1 = 1.2` and `b = 0.75` are Lucene's documented defaults, not laws. Tuning needs judged queries, covered in [Relevance signals and evaluation](/system/learn/relevance-signals-and-evaluation/).
- **Variants differ.** Idf, tf, and normalization details vary across BM25 and TF-IDF implementations, so scores from two systems are not comparable.
- **Statistics are per field.** Length and df come from the indexed field, so a title and a body have different averages.
- **Statistics are local to what was counted.** In a sharded index, each shard counts only its own documents unless configured otherwise, a problem taken up in the distributed search lesson.
- **Frequency is not meaning.** A high score means the words match, not that the answer is correct.

<details class="knowledge-check">
<summary>Knowledge check: in the formula, what happens to a document's score for a term as tf goes to infinity, and what does <code>b = 0</code> change?</summary>

The tf factor `tf / (tf + K)` approaches 1, so the score approaches `idf` and stops growing (in the `k1 + 1` variant the limit is `k1 + 1`, 2.2). Setting `b = 0` removes the document-length term from `K`, so a long document and a short one with the same tf get the same tf factor.

</details>

**Takeaway:** TF-IDF and BM25 multiply a rarity weight by a frequency effect. BM25 saturates frequency and adjusts for length, but the exact constants and form are implementation choices to verify and tune.

## References

[^sk]: scikit-learn, ["TfidfTransformer"](https://scikit-learn.org/stable/modules/generated/sklearn.feature_extraction.text.TfidfTransformer.html), API reference. Unsmoothed idf `ln(n/df) + 1`, smoothed default `ln((1+n)/(1+df)) + 1`, `sublinear_tf` replacing tf with `1 + ln(tf)`, default L2 norm. The scores 1.5108, 3.0217, and 2.5580 are the lesson's own arithmetic from those formulas.
[^lucene]: Apache Lucene 10.3.1, ["BM25Similarity"](https://lucene.apache.org/core/10_3_1/core/org/apache/lucene/search/similarities/BM25Similarity.html), core API. Okapi at TREC-3 origin; idf formula; `k1` (default 1.2) controls saturation; `b` (default 0.75) controls length normalization; average field length is `sumTotalTermFreq / docCount`. The page does not print the tf expression.
[^src]: Apache Lucene, [`BM25Similarity.java` at tag `releases/lucene/10.3.1`](https://github.com/apache/lucene/blob/releases/lucene/10.3.1/lucene/core/src/java/org/apache/lucene/search/similarities/BM25Similarity.java), source. `explainTF` describes `tf` as `freq / (freq + k1 * (1 - b + b * dl / avgdl))`; the score explanation is `boost * idf * tf`; the scorer precomputes a 256-entry norm cache. The scorer rewrites the expression algebraically for numeric monotonicity; the lesson states the mathematical form. The worked values are the lesson's own arithmetic using that form, not Lucene output.
[^rz]: Stephen Robertson and Hugo Zaragoza, ["The Probabilistic Relevance Framework: BM25 and Beyond"](https://www.staff.city.ac.uk/~sbrp622/papers/foundations_bm25_review.pdf), *Foundations and Trends in Information Retrieval* 3(4), 2009, pp. 333–389 (DOI 10.1561/1500000019). Section 3.4, Equations 3.12–3.15 (soft length normalization and the classic BM25 weight); section 3.5.1 on variants, including that a `(k1 + 1)` numerator factor is the same for all terms and does not affect the ranking; the document score sums term weights over the query terms. Read from the author's hosted PDF.
