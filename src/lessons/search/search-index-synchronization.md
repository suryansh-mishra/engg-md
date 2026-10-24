---
title: "Search index synchronization"
subtitle: "A search index is a derived copy, so its updates need a source order, a way to reject stale writes, and a plan for deletes and rebuilds."
description: "Why dual writes to a database and a search index can diverge permanently, how change data capture, snapshots, versions, and tombstones keep the index correct, and what refresh lag still means for users."
readingTime: "7 min"
---

The database holds the truth about a product's price. The search index holds a copy shaped for queries. **Index synchronization** is the work of making that copy follow the source without losing, reordering, or resurrecting changes.

## Why two direct writes fail

The obvious design has the application write the database and then write the search index. *Designing Data-Intensive Applications* shows why this is unsafe. If two clients update the same item concurrently, the database may process their writes in one order and the index in the opposite order, and the two systems become permanently inconsistent with no error reported. If one write succeeds and the second fails, the stores also diverge, which is an atomic-commit problem across two systems.[^ddia]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/search/stale-write-timeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/search/stale-write-timeline.svg" width="960" height="540" loading="lazy" alt="Two tables compare the same two price updates. With independent writes the index ends at price 10 while the database ends at 12. With version-carrying changes the index rejects the late version 1 event and stays at 12." />
  </a>
  <figcaption>Independent writes can swap order. A version from the source of truth lets the index discard the late write.</figcaption>
</figure>

## Take the order from the database

Change data capture (CDC) reads the database's own change log, so changes reach the consumer in the order the database applied them. A log-based message broker can preserve that order, and the consumer then updates the index asynchronously, so the index lags behind and a reader can see stale results.[^ddia] The outbox and CDC pattern is covered in [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/), and the event contract in [Change events and event schemas](/system/learn/change-events-and-event-schemas/). Treat the index as another lagging read model, like the replicas in [Replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/).

Order has two parts. The log gives an order **per key**. The consumer must then process each key's events in that order, which means events for one document must not be handled concurrently by different workers. Different keys may be processed in parallel.

## Versions make writes safe to repeat and reorder

Elasticsearch's index API supports `version_type=external`: the write succeeds only if the supplied version is strictly greater than the stored one (a non-negative long), and otherwise returns a 409 conflict. The delete API accepts the same version types.[^index][^delete] The comparison happens inside the index write, so it is atomic with that write. Elasticsearch itself deals with out-of-order replication using sequence numbers and primary terms, but that is an internal mechanism and does not order your application's updates.[^occ]

The version must strictly order the changes **of one key**. A bare log position does not always do that: changes in one transaction may share a commit position, and positions from different sources, or from a restored database, may not be comparable. Use a per-key counter or a value derived from a position plus a sequence number, mapped to a single long. Snapshot rows need versions from the same scheme. This is design guidance, not a claim from the cited sources.

## Deletes need a guard that outlives late upserts

In a compacted log, a **tombstone** (a record with a null value) marks a key as deleted, and compaction keeps the latest record per key.[^ddia] In the index, the version of a deleted document remains available only briefly, set by `index.gc_deletes`, which defaults to 60 seconds.[^delete][^gc] After that, an external-version upsert with a lower number could succeed and recreate the document. This follows from the documented behavior and is the lesson's inference, so test it against your version.

The risk is not how late the *delete* arrives. It is an **old upsert** arriving *after* the delete's version record is gone: a retry, a replayed batch, or a request still in flight. Two guards work:

1. **Persist the delete as a versioned soft-delete.** Write a document with the delete's version and a `deleted` flag, and exclude flagged documents from every query. Stale upserts then fail the same atomic version check. Hard-delete it only after no older upsert can still arrive.
2. **Bound the stale-upsert window and keep the version at least that long.** Measure the time from the applied delete to the last possible older write (retry limits, replay horizon, request timeouts) and set `index.gc_deletes` above it.

A separate lookup, such as "check a deletion store, then index", is not enough. The delete can land between the check and the write, and the stale upsert then succeeds. The guard must be the version comparison on the index write itself.

| Situation | What can go wrong | Defense |
|---|---|---|
| Two concurrent updates | Index ends with the older value | Ordered log, per-key versions, external-version check |
| Delete, then late older upsert | Deleted document reappears | Versioned soft-delete, or a version-retention window longer than the last possible stale upsert |
| Failed index write | Index misses a change | Retry from the log; make updates idempotent, see [Idempotent consumers](/system/learn/idempotent-consumers/) |
| Source schema change | Events no longer parse | Handle schema changes in the log format[^ddia] |

## Starting and rebuilding

A new index needs the existing data too. DDIA notes that building a full-text index requires a full copy of the database, and that the copy must correspond to a known position in the change log so no change falls in the gap. It describes Debezium's incremental snapshots, based on DBLog watermarking, as one way to do this without stopping writes.[^ddia] The same procedure serves a rebuild when analysis changes, because an existing field's analyzer cannot be updated in place.[^analyzer] Build a new index from a snapshot, replay the log from the snapshot position, then switch readers over.

## Refresh lag is separate

Even after the index accepts a write, it may not be searchable yet. Elasticsearch makes new segments visible through a **refresh**, by default every second for indices that have been searched recently.[^nrt] So an update has three delays: database to log, log to consumer, and index write to refresh. A user who edits an item and immediately searches may not see it.

<details class="knowledge-check">
<summary>Knowledge check: a document is hard-deleted at version 5. Ten minutes later a retried upsert at version 4 arrives. With default settings, why can it succeed, and what guard prevents it?</summary>

The deleted document's version is retained only for `index.gc_deletes` (60 seconds by default), so the index no longer has a version to compare against and may accept the write. The guard must outlive any stale upsert: a versioned soft-delete (version 5, flagged and filtered from queries) that rejects version 4 atomically, or a retention window longer than the last possible retry. A lookup in a separate deletion store before the write can race with the delete and is not enough.

</details>

**Takeaway:** keep one source of truth, take change order from it, carry per-key versions into the index, keep delete versions longer than any stale upsert can arrive, and expect refresh lag.

## References

[^ddia]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed., O'Reilly, Chapter 12 "Stream Processing", section "Databases and Streams" (PDF pp. 526–529; printed pp. 502–505). Read for the dual-write race with a search index, the atomic-commit problem, CDC order and asynchronous consumers, schema changes in logical logs, initial snapshots at a known log position and incremental snapshots, log compaction, and tombstones.
[^index]: Elastic, ["Create or update a document in an index"](https://www.elastic.co/docs/api/doc/elasticsearch/operation/operation-index), Elasticsearch API reference. With `version_type=external`, the write is indexed only if the supplied version is strictly higher than the stored version (or the document does not exist); `version` must be a non-negative long.
[^occ]: Elastic, ["Optimistic concurrency control"](https://www.elastic.co/docs/reference/elasticsearch/rest-apis/optimistic-concurrency-control), Elasticsearch reference. Replication requests can arrive out of order; sequence numbers and primary terms are used to detect stale operations.
[^delete]: Elastic, ["Delete a document"](https://www.elastic.co/docs/api/doc/elasticsearch/operation/operation-delete), Elasticsearch API reference. The delete API accepts `version` and `version_type` (`external` requires a strictly higher version). The version of a deleted document remains available for a short period controlled by `index.gc_deletes`.
[^gc]: Elastic, ["General index settings"](https://www.elastic.co/docs/reference/elasticsearch/index-settings/index-modules). `index.gc_deletes` defaults to 60 seconds. The statement about late lower-version writes after that window, the soft-delete guard, and the advice on per-key versions are the lesson's own inference and design reasoning.
[^analyzer]: Elastic, ["analyzer"](https://www.elastic.co/docs/reference/elasticsearch/mapping-reference/analyzer), Elasticsearch mapping reference. The `analyzer` of an existing field cannot be updated.
[^nrt]: Elastic, ["Near real-time search"](https://www.elastic.co/docs/manage-data/data-store/near-real-time-search), Elasticsearch reference. New data becomes searchable after a refresh; the default interval is one second, applied to indices that have received a search request recently.
