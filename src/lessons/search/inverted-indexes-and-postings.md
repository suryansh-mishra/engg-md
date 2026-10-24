---
title: "Inverted indexes and postings"
subtitle: "Store, for each term, the documents and positions where it occurs, so a query reads a few lists instead of scanning every document."
description: "How an inverted index maps analyzed terms to postings lists of document IDs, frequencies, positions, and offsets, what each level makes possible, and how segments handle updates and deletes."
readingTime: "6 min"
---

A document naturally lists its words. A query needs the opposite: given a word, which documents contain it? An **inverted index** answers that by keeping a **term dictionary** and, for each term, a **postings list** of the documents where it appears.[^lucene]

## From text to terms

An analyzer first turns field text into tokens. The index stores the resulting **terms**, not the original strings. In Lucene a term is a field name plus a sequence of bytes, so the same bytes in two fields are two different terms.[^lucene]

A field can be tokenized into many terms, or used literally as one term. Lucene calls this out for identifier-like fields.[^lucene] Elasticsearch follows the same split: `keyword` fields hold structured values such as IDs, tags, and status codes, and its documentation advises against using them for full-text search.[^keyword]

The examples use four documents, lowercased and split on spaces, with token positions counted from 0:

| Doc | Text |
|---|---|
| d1 | red running shoes |
| d2 | blue running shoes sale |
| d3 | red shoes red laces |
| d4 | trail running |

The resulting postings, written as `document: frequency @ positions`:

| Term | Postings |
|---|---|
| red | d1: 1 @0; d3: 2 @0,2 |
| running | d1: 1 @1; d2: 1 @1; d4: 1 @1 |
| shoes | d1: 1 @2; d2: 1 @2; d3: 1 @1 |
| blue, sale, laces, trail | one posting each |

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/search/inverted-index-postings.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/search/inverted-index-postings.svg" width="960" height="540" loading="lazy" alt="Four documents are lowercased and split into terms. A term dictionary lists red, running, shoes and blue, and each term points to postings giving document, term frequency and zero-based positions. A note explains that red and shoes are adjacent in document 3 but not in document 1." />
  </a>
  <figcaption>A query reads only the lists for its terms. Positions let a phrase query check adjacency without reopening documents.</figcaption>
</figure>

## What a posting can carry

Elasticsearch's `index_options` setting controls how much each posting stores. Each level includes the previous ones:[^idxopt]

| Level | Stored per posting | Makes possible |
|---|---|---|
| `docs` | document ID | Does the term occur in this field? |
| `freqs` | plus term frequency | Scoring that rewards repeated terms |
| `positions` | plus token positions | Phrase and proximity queries |
| `offsets` | plus character start and end | Faster highlighting by mapping a term back to the original text |

For `text` fields the default is `positions`.[^idxopt] Lucene's file format keeps document and frequency lists, positions, offsets and payloads, and per-field length factors called norms in separate structures.[^lucene] Every extra level adds data to store and write, as extra relational indexes add write work in [Indexes and write cost](/system/learn/indexes-and-write-cost/).

For the phrase `red shoes`, intersect the lists first: red is in {d1, d3} and shoes is in {d1, d2, d3}, so d1 and d3 contain both words. Positions then decide. In d3 `red` is at 0 and `shoes` is at 1, which is adjacent. In d1 `shoes` is at 2, so the words are separated. Only d3 matches. A `docs`-only index could confirm that both words occur but could not distinguish these two documents.

## Segments, updates, and deletes

A Lucene index is a set of **segments**, each a fully independent index that can be searched on its own. Indexes change by adding segments for new documents and by merging existing segments. Deleted documents leave gaps and are dropped when segments merge, and the format tracks which documents are live.[^lucene] Space freed by a delete is therefore reclaimed later, at merge time.

## Failure boundaries

- **Matching depends on analysis, not raw text.** A search for the literal string `Red Shoes` matches only if the query is analyzed into the same terms the index holds. The next lesson covers this compatibility rule.
- **Disabling positions disables phrase checks.** A field indexed with only `docs` or `freqs` has no positions to compare.
- **Offsets serve highlighting, not ranking.**[^idxopt]
- **`semantic_text` is a different thing.** Its `index_options` configures vector index settings, not lexical postings.[^idxopt]
- **Do not store internal document numbers.** Lucene warns that its integer document numbers may change and are unique only within a segment. Keep your own stable document ID.[^lucene]

<details class="knowledge-check">
<summary>Knowledge check: using the postings above, which documents match the phrase "running shoes", and what can a docs-only index tell you about the phrase "shoes running"?</summary>

Running is in {d1, d2, d4} and shoes in {d1, d2, d3}, so d1 and d2 contain both. In both, running is at 1 and shoes at 2, so the phrase matches d1 and d2. A docs-only index returns the same candidate set for "shoes running" because it has no positions, even though the order is reversed in every document.

</details>

**Takeaway:** an inverted index maps analyzed terms to postings. What each posting stores (document, frequency, positions, offsets) decides which queries and highlighting features the index can support.

## References

[^lucene]: Apache Lucene 10.3.1, ["org.apache.lucene.codecs.lucene103 (Lucene 10.3 file format)"](https://lucene.apache.org/core/10_3_1/core/org/apache/lucene/codecs/lucene103/package-summary.html). Read the Definitions, Inverted Indexing, Types of Fields, Segments, Document Numbers, and file-extension summary sections: terms are field plus bytes; an index lists the documents that contain a term; fields may be stored and/or indexed and tokenized or used literally; segments are independent indexes that are added and merged; deleted documents are dropped at merge; document numbers are segment-local and may change; separate files hold the term dictionary, frequencies, positions, payloads/offsets, norms, and live-document information.
[^keyword]: Elastic, ["Keyword type family"](https://www.elastic.co/docs/reference/elasticsearch/mapping-reference/keyword), Elasticsearch reference. `keyword` is for structured content such as IDs, tags, and status codes and is used for term-level queries, sorting, and aggregations; the page advises avoiding it for full-text search.
[^idxopt]: Elastic, ["index_options"](https://www.elastic.co/docs/reference/elasticsearch/mapping-reference/index-options), Elasticsearch reference. Values `docs`, `freqs`, `positions` (default), and `offsets`, each including the previous ones; positions support proximity and phrase queries; offsets support the unified highlighter; for `semantic_text` the parameter configures vector index settings instead. The statement that a docs-only field cannot verify adjacency is the lesson's inference from this.
