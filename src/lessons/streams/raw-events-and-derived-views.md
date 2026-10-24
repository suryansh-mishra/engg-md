---
title: "Raw events and derived views"
subtitle: "Keep the facts that happened, compute the views people read, and rebuild the views when the computation changes."
description: "Separate raw events from derived views such as counts, caches, and indexes, and see what a log of events lets you repair, what it costs, and where it stops being enough."
readingTime: "6 min"
---

A shop's database holds each cart as one row. When a bug miscounts "most-added items," the row cannot tell you what the customers actually did. A log of cart events can.

## Two kinds of data

A **system of record** holds the authoritative copy. If two copies disagree, the record wins. **Derived data** is produced from it by a transformation and can be created again: caches, indexes, materialized views, denormalized columns, and trained models. Which one a store is depends on how you use it, not on the product.[^ddia1]

A **raw event** is a small, immutable record that something happened, with a timestamp.[^ddia12] You append events and never edit them. A **derived view** is a function of those events:

```text
view = fold(events, code_version)
```

The fold is any repeatable computation: sum, latest value per key, an inverted index. Because the view is derived, a wrong view is a bug to fix, not a loss.

## An illustrative example

Suppose a shop appends events such as `ItemAdded(cart=7, sku=A)` and `ItemRemoved(cart=7, sku=A)`. Three views read the same log:

| View | What it holds | Cost of a wrong answer |
| --- | --- | --- |
| Current cart | Net contents per cart: an add puts a SKU in, a removal takes it out | Customer sees a stale cart |
| Daily add counts | Number of `ItemAdded` events per SKU per day. Removals are not subtracted, because this metric counts adds, not net quantity | Wrong report |
| Recommendation features | Co-occurring SKUs | Weaker suggestions |

A different metric, such as "daily net quantity added," would subtract removals. That is a separate view with its own name, so say which one you mean.

Now suppose the add-count code also counted `ItemRemoved` events as adds. For the sequence "add A, remove A" in cart 7, the add count for A should be 1 and the net quantity 0, but the buggy view reports 2 adds. With only the cart table, the history of the removal is gone. With the log, you fix the code and run it over the same events again to get a new counts table, then switch readers to it.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/streams/raw-events-and-derived-views.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/streams/raw-events-and-derived-views.svg" width="960" height="540" loading="lazy" alt="An append-only event log feeds three derived views: a current-cart table, a daily-count table, and a feature table. A dashed path shows a rebuild: fixed code reads the log from the start and writes a replacement view." />
  </a>
  <figcaption>One log, many views. A rebuild reads the log again with different code and writes a new view.</figcaption>
</figure>

## Why this helps

- **Repair by recomputing.** Batch jobs read input without modifying it and write their output fresh each run, so you can fix the code and run again.[^ddia11] A log consumer can do the same by moving its position back and writing to a different output.[^ddia12b]
- **Many shapes from one source.** Each consumer builds the shape it needs. A data lake takes this furthest by storing raw data and letting each consumer transform it.[^ddia1]
- **A history to ask questions of.** An audit can run different code versions over the same events and compare the results.[^xu]

## What it costs

- **Views lag.** A reader may not see a write in a view yet. Views built asynchronously are eventually consistent, so a user can fail to see their own change.[^ddia12c]
- **Retention is a decision.** A log that deletes old segments cannot rebuild from before the retention boundary. [Replay and rebuild](/system/learn/replay-and-rebuild/) covers that.
- **Immutable data conflicts with deletion.** Privacy rules can require removing personal data, and a heavily changing dataset can make an append-only history grow large.[^ddia12c]
- **The log is not automatically the record.** A log that mirrors a database is derived. An event-sourced log where events are the source of truth is a design choice with its own rules.[^ddia12d]

For how an event log is stored and consumed, see [Task queues and event logs](/system/learn/task-queues-and-event-logs/).

<details class="knowledge-check">
<summary>Knowledge check: a nightly job writes an "orders per customer" table from the order events. You find it counted refund events as extra orders for three weeks. What can you do, and what must be true?</summary>

Fix the code and run it over the retained events to write a replacement table, then switch readers. This works only if the events from three weeks ago are still retained, the job reads them unchanged, and the old output can be discarded. If the events were deleted, the old table is the only copy and cannot be rebuilt.

</details>

**Takeaway:** keep immutable events as the facts and treat counts, caches, and indexes as views computed from them. That lets you fix a view by recomputing it, as long as the events are retained and you accept lag and the deletion rules.

## References

[^ddia1]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 1, "Systems of Record and Derived Data," printed pp. 10-11 (PDF pp. 34-35). A system of record holds the authoritative data; derived data such as caches, indexes, materialized views, and models can be re-created from it; the distinction is about usage, not tooling; data lakes keep raw data and let each consumer transform it.
[^ddia12]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Stream Processing," printed pp. 487-488 (PDF pp. 511-512). An event is a small, self-contained, immutable record with a time-of-day timestamp.
[^ddia11]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 11, "Batch Processing," printed pp. 451-453 (PDF pp. 475-477). Inputs are read-only; output is generated from scratch each run and is derived data; fixing the code and re-running is possible.
[^ddia12b]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 499-500 (PDF pp. 523-524). A consumer can rewind its offset and reprocess, writing to a different output, possibly with different code.
[^xu]: Alex Xu and Sahn Lam, System Design Interview, Volume 2 (ByteByteGo, 2022), ch. 12 "Digital Wallet," printed pp. 359-361 (PDF pp. 360-362). Immutable events with a deterministic state machine make history reproducible, and auditors can run different code versions over the events and verify identical results; read-side views are separate and lag, and eventually catch up.
[^ddia12c]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 508-512 (PDF pp. 532-536). Asynchronous derived views lag behind writes, which creates a read-your-writes problem; limits of immutability include dataset churn and deletion obligations, with crypto-shredding as one approach.
[^ddia12d]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 500-502 and 507-508 (PDF pp. 524-526 and 531-532). Event sourcing treats the event log as the system of record, which differs from change data capture on a database.
