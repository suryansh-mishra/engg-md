---
title: "Design a search service"
subtitle: "The database stays the truth and the index is a rebuildable copy, so ordering, deletes, and permissions each need their own rule."
description: "A bounded multi-tenant search design: an outbox of full after-images with per-document external versions that tolerate out-of-order relays, an enforced barrier before delete markers are purged, query-time tenant and ACL checks with version-verified snippets, refresh lag versus durability, two-way reconciliation, and a Postgres full-text alternative."
readingTime: "12 min"
---

A search service is two systems that are easy to confuse. One owns the documents and decides who may see them. The other is an index that makes queries fast. If the index is allowed to decide anything, its stale copy of a permission will eventually show something it should not.

## Scope and invariants

Assume a multi-tenant knowledge base: tenants own documents, documents have access-control lists of group IDs, and users search by keyword with filters. Ranking quality, autocomplete, and vector search are covered in other lessons, such as [Tf-idf and BM25](/system/learn/tf-idf-and-bm25/). The target is a stated indexing delay, a few seconds for example, that you measure rather than assume.

Invariants:

1. **The database is the source of truth.** The index can be dropped and rebuilt from it.
2. **Accepted versions only increase.** The index accepts a document's change only if its version is higher than the one stored, and every event is a full after-image or a tombstone, so arrival order does not matter.
3. **No resurrection.** After a delete is applied, no delayed older write makes the document searchable again, within a bound that the system enforces.
4. **No cross-tenant or unauthorized output.** Hits, snippets, counts, and suggestions are all produced under access that is checked when the query runs, not only from permissions frozen into the index.
5. **A search result is not a read-your-writes promise.** The index lags by design.

| Access | Pattern | Rule |
|---|---|---|
| Write a document | row change plus an outbox event with the full after-image, one transaction | atomic, versioned |
| Index update | consume events | idempotent, accepted only if the version is higher |
| Query | filter by tenant and groups, rank, verify hits | enforced at query time |
| Fetch by ID | read the database | the path for fresh data |

## Minimal topology

The application writes `documents(id, tenant_id, version, deleted, acl_groups, body, ...)` and an outbox row holding the document's full after-image, both in one transaction. One or more relays publish outbox rows to a log. Indexer workers consume it, and the query service queries the search cluster and then checks the hits against the database. This is the pattern of [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/), applied here because writing the database and the index separately can leave them permanently disagreeing when two writes race.[^ddia-sync]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-connected-search-truth-and-index.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-connected-search-truth-and-index.svg" width="960" height="540" loading="lazy" alt="A database with an outbox of full after-images feeds a log through relays that may publish out of commit order, then an indexer that applies an external version only if it is higher, into a search index. A query service validates the tenant, resolves current groups, filters the index query, and then verifies hits against the database for existence, access and version before returning results, rebuilding stale text from the database." />
  </a>
  <figcaption>Figure 1. The write path moves versions from the database to the index and tolerates arrival order. The read path takes the tenant and groups from current state and verifies hits, and the text shown, at the database.</figcaption>
</figure>

## Versions, order, and the delete problem

Every change, including a delete, increments `version` in the same transaction as its outbox row, and the outbox payload is the full after-image: every indexed field, including the ACL, or a tombstone with `deleted = true`. A delete is a row update that sets `deleted = true` and bumps the version; the row is not removed yet. Because the row is locked by each update, one document's versions commit in order.

That does not mean they are published in order. Keying the log by document ID orders what is *published*, not what *committed*. With several relays claiming outbox rows using `FOR UPDATE SKIP LOCKED`, relay A can claim version 6 and pause while relay B claims and publishes version 7, and the log then holds 7 before 6. A two-session test on PostgreSQL 16 shows exactly that.[^own] There are two ways out:

- **Ordered relays.** One relay owns each partition of document IDs and publishes in outbox order. It costs parallelism within a partition.
- **Order-insensitive indexing.** Make the indexer's rule monotonic, so arrival order cannot change the final state. This lesson relies on it, and adds ordered relays only to reduce wasted work.

The indexer writes with `version_type=external`. Elasticsearch accepts an external version only if it is greater than the stored one and otherwise reports a version conflict as HTTP 409.[^es-api] Since each event is a full after-image, "apply if higher" gives the same result for 7-then-6 as for 6-then-7: version 7 wins, and version 6 is rejected. The indexer treats **only the version-conflict error** as "already applied or superseded." Any other 409, any other error, and any timeout is retried and then dead-lettered, because swallowing it would drop an update silently. This makes redelivery harmless, so the indexer can crash after a write and before committing its log offset; see [Idempotent consumers](/system/learn/idempotent-consumers/).

The sharp edge is the delete marker. Deleting a document in Elasticsearch increments its version, but that version is retained only for `index.gc_deletes`, which defaults to 60 seconds.[^es-gc] After that, a delayed older upsert finds nothing to lose against; a model of this applied a stale version 6 after the delete record was forgotten and the document came back. Follow the guard from [Search index synchronization](/system/learn/search-index-synchronization/): write the delete into the index as a *versioned soft-delete* that every query excludes with a filter.

When can the marker be purged? Only when no older write can still arrive, and that is a property of every producer, not of the broker. Relay retries, a dead-letter queue, a manual replay tool, an old indexer version, and a restore from backup can all deliver an old event. Broker retention alone cannot prove the bound. So enforce it where the write lands:

- Every event carries `emitted_at`, and the indexer rejects events older than a horizon `H`, however they got there. Replays and dead-letter redrives go through the same indexer.
- A backup restore older than `H` is followed by a full reconciliation before it serves queries.
- Purge a marker only `H` after its delete.

If you cannot enforce a bound, do not purge. Keep a ledger of the highest version ever issued per document ID, which the database's tombstone row already is, or add a generation to events and drop those from an earlier generation after a rebuild. A document ID that is reused after deletion must continue the version series, or the new document needs a new identity. Resetting to version 1 would make the new document lose to the old tombstone, or the old tombstone lose to stale events.

## Query-time tenant and permission enforcement

Do not rely on the indexed ACL alone. It is a copy, and it lags. The query service does four things, in order:

1. **Tenant** is derived from the authenticated principal. A request may carry a tenant *selector*, for example when one person belongs to several tenants, but the service validates it against the principal's memberships and rejects anything else. An unvalidated parameter is never trusted. The tenant is then added as a filter on every query. A bool query's `filter` clauses run in filter context, where nothing is scored.[^es-api] See [Tenant boundaries](/system/learn/tenant-boundaries/).
2. **Groups** are resolved from the membership database at query time, and the query filters `acl_groups` by that current set. A user removed from a group stops matching at their next query, even though the index still lists the group on documents. The index can only say "this document was readable by group G when indexed."
3. **Verify the hits.** For the page about to be returned, ask the database in one batch for each document ID: still exists, not deleted, tenant matches, current version, and this user is still allowed under current ACLs. Drop failures. If the page is short, fetch more, with a bounded number of rounds. This costs a database read per page, as [Distributed search and shards](/system/learn/distributed-search-and-shards/) notes about deep pages in general.
4. **Build output from verified content.** A fresh ACL check is not enough to show the indexed snippet. A body can be redacted or corrected without any ACL change, and the index may still hold the old text. Show index-derived snippets and highlights only if the hit's indexed version equals the database's current version. Otherwise drop the hit, or rebuild the snippet from the current authorized body in the database. In the model, an ACL-only check returned the old sentence and the version check did not.[^own]

Counts, facets, and suggestions are the hard residue. The index computes them before verification, over its own copy of the ACL, so they can include documents the user may no longer see. Derive them from verified hits only, or label them approximate and limit them to fields that are safe for any member of the tenant, or leave them out for ACL-sensitive dimensions. Suggestions built from document text need the same filter as hits.

## Refresh is not durability

Acknowledgment from the index and searchability are separate. Elasticsearch makes changes searchable through a refresh, by default every second for indices that have been searched recently, and the `refresh` request parameter can wait for or force one, at a cost.[^es-nrt] Durability is another thing again: Lucene commits are not per request, and the translog is what protects acknowledged writes. By default it is fsynced per request, and with `async` durability a crash can lose acknowledged writes.[^es-nrt] So the durable record is the database plus its outbox. The indexer should not make users wait on a refresh per document; people who need to see their own edit read it by ID from the database.

A periodic reconciliation repairs what a lost index node, an `async` translog loss, or a dropped event leaves behind, and it must look in **both** directions. Walk the ID space in ranges on both sides and compare `(id, version, deleted)`. A document that is missing or older in the index gets its event re-emitted. A document that is in the index but absent or deleted in the database, which is how a resurrected or orphaned entry looks, gets a versioned delete. Comparing only the live database ranges would never notice an extra entry in the index.

To build a new index, snapshot the database at a known log position, load it, replay the log from that position, then switch an alias. DDIA describes this snapshot-plus-position approach for building a full-text index from a database.[^ddia-sync] See [Replay and rebuild](/system/learn/replay-and-rebuild/).

## Worked trace, with a failure

Document `d7` in tenant T1 is at version 5, readable by group `g-fin`. Ann and Bob are in `g-fin`.

| Step | What happens | Result |
|---|---|---|
| 1 | An editor changes `d7`: version 6, outbox row with the full after-image | committed |
| 2 | An admin deletes `d7`: version 7, `deleted = true`, tombstone outbox row | committed |
| 3 | Relay A claims the version 6 row and pauses; relay B publishes version 7 first | log order: 7, then 6 |
| 4 | The indexer applies 7 as a soft-delete, then gets 6 and receives a version conflict | index at 7, filtered; 6 ignored as superseded |
| 5 | An indexer error on another document is a 409 of a different kind | not swallowed: retried, then dead-lettered |
| 6 | Before the refresh, Ann searches; the searchable segment still holds `d7` at version 5 | hit, then dropped by the database check |
| 7 | A redrive of the dead-letter queue replays version 6 after the horizon `H`, when the soft-delete marker has been purged | rejected by `emitted_at`; not resurrected |
| 8 | `d9`'s body is redacted (version 6) but its ACL is unchanged; the index is still at version 5 | version mismatch: hit rebuilt from the database, so the old sentence is not shown |
| 9 | Bob is removed from `g-fin` at 10:00; at 10:01 he searches and `d8`, readable only by `g-fin`, matches in the index | filter uses his current groups, so `d8` is not returned |

Step 4 shows why order does not need to be perfect. Step 7 shows why the barrier is enforced by the indexer, not assumed from the broker. Steps 6, 8, and 9 show why access is decided when the query runs.

## Alternatives and tradeoffs

Start with full-text search inside the relational database if it fits. PostgreSQL supports full-text matching over a `tsvector`, with GIN indexes, which store each word with a list of matching rows.[^pg-fts] The document, its ACL join, and the text index change in one transaction, so there is no lag, no outbox, no resurrection, and permissions are a SQL join. You give up the analyzers, relevance tuning, and horizontal scaling of a search engine. Move when you can name the query you cannot serve, then add the machinery in this lesson.

<details class="knowledge-check">
<summary>Knowledge check: two outbox relays publish with SKIP LOCKED, and the log is keyed by document ID. Version 7 is published before version 6. Why is keying by document ID not enough, and what keeps the index correct anyway?</summary>

The key orders messages in the log in the order they were published, not the order the database committed them, and two relays can publish out of commit order. The index stays correct because each event is a full after-image and the indexer accepts only a higher version: it applies 7, then rejects 6 as a version conflict. Only that conflict is ignored. Any other error is retried or dead-lettered.

</details>

**Takeaway:** keep the database as the truth, send versioned full after-images through an outbox and accept only higher versions, purge delete markers only behind an enforced bound, and decide access at query time from current state, including the text you show.

## References

[^ddia-sync]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 12, "Keeping Systems in Sync": the dual-write race with a search index, printed pp. 501–502 (PDF pp. 525–526); change data capture and initial snapshots at a known log position, printed pp. 503–504 (PDF pp. 527–528). PDF = printed + 24.
[^es-api]: Elastic, ["Create or update a document in an index,"](https://www.elastic.co/docs/api/doc/elasticsearch/operation/operation-index) Elasticsearch API reference, and ["Boolean query,"](https://www.elastic.co/docs/reference/query-languages/query-dsl/query-dsl-bool-query), Query DSL reference, both retrieved 2026-10-23. With `version_type=external`, an operation succeeds only if the supplied version is greater than the stored version; otherwise a version conflict is returned with status 409. The page notes this suits indexing from a source database that has its own versions. Bool `filter` clauses must match, run in filter context, and do not contribute to the score.
[^es-gc]: Elastic, ["Delete a document,"](https://www.elastic.co/docs/api/doc/elasticsearch/operation/operation-delete) Elasticsearch API reference, and ["Index modules,"](https://www.elastic.co/docs/reference/elasticsearch/index-settings/index-modules) setting `index.gc_deletes`, both retrieved 2026-10-23. A delete increments the version, and the deleted document's version stays available for `index.gc_deletes`, default 60 seconds. The consequence for a late older upsert is this lesson's inference from the documented behavior; test it on your version.
[^es-nrt]: Elastic, ["Near real-time search,"](https://www.elastic.co/docs/manage-data/data-store/near-real-time-search), ["The refresh parameter,"](https://www.elastic.co/docs/reference/elasticsearch/rest-apis/refresh-parameter), and ["Translog settings,"](https://www.elastic.co/docs/reference/elasticsearch/index-settings/translog), retrieved 2026-10-23. Refresh makes operations searchable without a full Lucene commit; the default is every second for indices searched in the last 30 seconds; `wait_for` waits for a refresh and `true` forces one. The translog is fsynced per request by default, and `async` durability can lose acknowledged writes on a crash.
[^pg-fts]: PostgreSQL Global Development Group, ["12.2. Tables and Indexes,"](https://www.postgresql.org/docs/current/textsearch-tables.html) and ["12.9. Preferred Index Types for Text Search,"](https://www.postgresql.org/docs/current/textsearch-indexes.html), PostgreSQL 18 documentation, retrieved 2026-10-23. Full-text search can run without an index; GIN indexes are inverted indexes with an entry per lexeme and a compressed list of matching locations.
[^own]: The relay-ordering test (two sessions claiming outbox rows with `FOR UPDATE SKIP LOCKED` on PostgreSQL 16.14, which published version 7 before version 6; the `SKIP LOCKED` behavior itself is documented in PostgreSQL's `SELECT` reference), the purged-marker resurrection, and the stale-snippet cases are this lesson author's own small models, not benchmarks or source claims. The horizon `H` is a design parameter you must choose, not a value from any source.
