---
title: "Read a query plan"
subtitle: "A plan shows the steps the database chose and its estimates. ANALYZE adds what actually happened."
description: "Read a PostgreSQL EXPLAIN tree, tell estimated cost from measured execution, and use EXPLAIN ANALYZE safely, including on statements that write."
readingTime: "6 min"
---

When a query is slow, guessing at indexes is expensive. The database will tell you what it intends to do and, if asked, what it did. That output is a query plan.

A relational database parses a query, and an optimizer then picks an execution plan using statistics about the data, such as estimated row counts. The storage layer executes it.[^petrov-arch] The plan is where the optimizer's guesses become visible.

## The plan is a tree

`EXPLAIN` prints a tree of nodes. Rows flow upward from scans at the leaves through joins and sorts to the root. Each node line shows the operation and, in parentheses, the planner's estimates.[^pg-explain]

```text
Limit  (cost=95.0..95.3 rows=10 width=40)
  ->  Sort  (cost=95.0..95.3 rows=10 width=40)
        Sort Key: created_at DESC
        ->  Seq Scan on orders  (cost=0.00..90.0 rows=10 width=40)
              Filter: (customer_id = 7)
```

The numbers above are invented to show the layout. Read them like this:

- **cost** is two numbers: the cost before the first row can be returned, then the total. The unit is arbitrary planner units, loosely tied to page fetches, and it is useful for comparing plans, not for predicting time.[^pg-explain]
- A parent's cost **includes** its children's cost.
- **rows** is the estimated number of rows the node emits, not the number it examines. A `Filter` condition is applied during the scan and does not make the scan itself cheaper.[^pg-explain]

## Estimate versus actual

Plain `EXPLAIN` only plans the query. `EXPLAIN ANALYZE` actually executes it and adds measured values: actual time per node in milliseconds, actual rows, and `loops`, the number of times the node ran, with the other figures averaged per loop.[^pg-explain] Adding `BUFFERS` reports block access counts, and recent versions may enable it by default with `ANALYZE`, so check yours.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/relational-data/plan-tree-annotated.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/relational-data/plan-tree-annotated.svg" width="960" height="540" loading="lazy" alt="A plan tree with Limit above Sort above a sequential scan on orders. Each node shows estimated rows, and an added line shows actual rows. The bottom scan estimates 10 rows but returns 4800, which is marked as the first place to investigate." />
  </a>
  <figcaption>Illustrative numbers. The first node where estimated and actual rows diverge widely is where to start.</figcaption>
</figure>

The useful move is to compare estimated and actual rows node by node. A large gap means the optimizer chose the plan on a wrong belief, often from stale or coarse statistics. Statistics come from sampling the table, and the planner's choice of scan or join follows from them.[^pg-explain] Running `ANALYZE` on the table refreshes them. Not every gap is a defect, though. Under a `LIMIT`, a node may be stopped early, so its actual rows can be lower than its estimate for legitimate reasons.[^pg-explain]

## Using ANALYZE safely

Because `EXPLAIN ANALYZE` executes the statement, running it on `UPDATE`, `DELETE`, or `INSERT` really does the work. The documentation's pattern for keeping the data unchanged is to wrap it in a transaction and roll back:

```sql
BEGIN;
EXPLAIN ANALYZE UPDATE orders SET status = 'closed' WHERE customer_id = 7;
ROLLBACK;
```

The rollback discards the changes to your data, but the statement still ran and its other side effects happen as usual. Do not point it at a busy production table casually.[^pg-sql-explain]

## What a plan does not tell you

Several caveats keep plans from being over-read:

- `EXPLAIN ANALYZE` adds timing overhead, so its numbers can run higher than the plain query.[^pg-explain]
- Reported time excludes network transfer and conversion of results for the client. A plan cannot explain latency that happens outside the database, which is why an end-to-end view such as [Follow one request](/system/learn/follow-one-request/) still matters.
- Do not extrapolate from a toy table. On a table of a page or two, the planner nearly always picks a sequential scan, because reading everything is cheap. Test with data of realistic size and distribution.[^pg-explain]
- Cost values depend on platform and settings. Compare plans on the same system.

## A method

1. Capture the plan with `EXPLAIN (ANALYZE, BUFFERS)` on realistic data.
2. Find the nodes that dominate actual time.
3. Check estimated against actual rows at those nodes.
4. Fix the cause: refresh statistics, adjust the query, or add an index. An index must be worth its write cost, as covered in [the lesson on indexes](/system/learn/indexes-and-write-cost/).
5. Re-run and compare.

<details class="knowledge-check">
<summary>A plan shows <code>Seq Scan</code> on a table even though an index exists on the filtered column. Is that a bug?</summary>

Not necessarily. The planner picks the cheaper plan by its estimates. On a small table, or a filter matching a large fraction of rows, a sequential scan can be cheaper. Check table size, estimated versus actual rows, and statistics before changing anything.

</details>

## Take it with you

`EXPLAIN` shows the planner's estimates. `EXPLAIN ANALYZE` shows actual execution and runs the statement. Compare estimated and actual rows to find where the planner was wrong.

## References

[^petrov-arch]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 1 "Introduction and Overview," printed pp. 9–10 (PDF pp. 29–30). Supports the query processor and optimizer producing an execution plan from statistics such as cardinality estimates, executed by the storage engine.
[^pg-explain]: PostgreSQL documentation (current docs, version 18), "14.1. Using EXPLAIN": plan tree, cost as arbitrary planner units with startup and total, parent costs including children, `rows` as estimated emitted rows, filters, `EXPLAIN ANALYZE` actual time, rows and loops, `BUFFERS`, overhead and exclusions, small-table behavior, and the effect of `LIMIT`. https://www.postgresql.org/docs/current/using-explain.html
[^pg-sql-explain]: PostgreSQL documentation (current docs, version 18), "EXPLAIN" command reference: `EXPLAIN ANALYZE` executes the statement, and the `BEGIN`/`ROLLBACK` pattern for data-modifying statements, with the caveat that other side effects happen as usual. https://www.postgresql.org/docs/current/sql-explain.html
