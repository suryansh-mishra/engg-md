---
title: "Indexes and write cost"
subtitle: "An index trades extra work on every write for fewer rows examined on matching reads."
description: "How B-tree indexes in PostgreSQL speed specific queries, why each index adds write and storage cost, and how multicolumn, partial, covering, and foreign-key indexes are chosen."
readingTime: "6 min"
---

An index is an extra structure, derived from the table, that lets the database find rows without examining all of them. It changes how fast queries run, not what they return. Every index also has to be kept in step with the table.[^ddia-index]

This lesson stays at the level of what an index can answer and what it costs. How a B-tree organizes its pages is covered in the storage-engine lessons on B-tree pages and splits.

## What a B-tree index can serve

PostgreSQL's default index type is the B-tree. It handles comparisons (`<`, `<=`, `=`, `>=`, `>`), `BETWEEN`, `IN`, `IS NULL`, and some `LIKE` patterns anchored at the start of the string, and it can return rows in index order.[^pg-types] The last point matters for `ORDER BY ... LIMIT`, where an index can supply the first rows already sorted, avoiding a full sort.[^pg-types]

An index helps a query only if the planner estimates it to be cheaper than the alternative. If a query matches a large fraction of the table, scanning everything can be faster, and the planner may skip the index.[^pg-intro] The next lesson shows how to see that choice.

## Column order matters

A multicolumn index is useful in proportion to its leading columns. Equality conditions on leading columns plus a range on the next one limit how much of the index is scanned. Conditions on later columns alone usually help much less.[^pg-multi] PostgreSQL 18 added a limited form of skip scan that can relax this in some cases, so check the documentation for your version before relying on either rule.

For the read in the diagram, `(customer_id, created_at)` serves both the filter and the ordering:

```sql
CREATE INDEX orders_customer_recent ON orders (customer_id, created_at);

SELECT id, total FROM orders
WHERE customer_id = 7
ORDER BY created_at DESC
LIMIT 20;
```

## Every index is a write cost

Each insert, delete, and update that touches indexed columns must update the matching indexes. The table plus three indexes below means four structures to change for one new row.[^pg-intro] Indexes also consume storage, and the PostgreSQL documentation notes that an index can prevent some updates from taking a cheaper path, which is one reason to drop indexes that no query uses.[^pg-intro]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/relational-data/write-fan-out.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/relational-data/write-fan-out.svg" width="960" height="540" loading="lazy" alt="An INSERT fans out to the table and three indexes. On the right, a read query with a customer filter and ordering uses only the customer-and-time index and then the table." />
  </a>
  <figcaption>One insert touches the table and every index. This read uses only one of them.</figcaption>
</figure>

No fixed number of indexes is right. The cost depends on write rate, row width, and which indexes each query path uses, so measure on representative data rather than adopting a rule of thumb. Compare also with the model lesson: a denormalized copy and an extra index both trade write work for read speed.

## Shrinking the cost

Two options reduce what an index maintains:

- **Partial indexes** cover only rows matching a condition, such as `WHERE status = 'open'`. They are smaller and are updated only for rows in the subset, which is useful when queries target a small, stable slice.[^pg-cover]
- **Covering indexes** can add payload columns with `INCLUDE`, letting some queries be answered from the index alone. An index-only scan still needs the table's visibility information, kept by vacuum, so it can fall back to visiting table rows. The extra columns also make the index larger and slower to write.[^pg-cover][^ddia-index]

## Index your foreign keys deliberately

PostgreSQL does not index referencing columns for you. If you delete or update referenced rows, or look up children by parent, index the referencing column.[^pg-constraints] That index is a regular write cost as well.

## Creating and dropping indexes safely

A plain `CREATE INDEX` blocks writes to the table while it builds. PostgreSQL offers `CREATE INDEX CONCURRENTLY`, which builds without blocking writes but has its own caveats.[^pg-intro] Procedures for adding indexes to a live system belong to the online indexing lesson in the operations section.

<details class="knowledge-check">
<summary>A table has indexes on <code>(a, b)</code> and on <code>(b)</code>, and the workload is mostly writes. A query filters only on <code>b</code>. What should you check before keeping both?</summary>

Check whether the planner uses `(b)` for that query and whether the `(a, b)` index could serve it instead. If one index is unused or redundant, dropping it removes write and storage cost without hurting reads. Verify with the query plan on representative data.

</details>

## Take it with you

Create indexes for named queries, and count them as write cost. Drop indexes no plan uses.

## References

[^ddia-index]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 4 "Storage and Indexing for OLTP," printed pp. 117 and 133 (PDF pp. 141 and 157). Supports an index as a derived structure whose cost falls mainly on writes, choosing indexes from query patterns, and covering indexes answering some queries from the index at the cost of extra space and slower writes.
[^pg-types]: PostgreSQL documentation (current docs, version 18), "11.2. Index Types" (B-tree) and "11.4. Indexes and ORDER BY." https://www.postgresql.org/docs/current/indexes-types.html and https://www.postgresql.org/docs/current/indexes-ordering.html
[^pg-intro]: PostgreSQL documentation (current docs, version 18), "11.1. Introduction" (indexes add write overhead, can block heap-only updates, planner chooses by estimated cost, plain `CREATE INDEX` blocks writes). https://www.postgresql.org/docs/current/indexes-intro.html
[^pg-multi]: PostgreSQL documentation (current docs, version 18), "11.3. Multicolumn Indexes." https://www.postgresql.org/docs/current/indexes-multicolumn.html
[^pg-cover]: PostgreSQL documentation (current docs, version 18), "11.8. Partial Indexes" and "11.9. Index-Only Scans and Covering Indexes" (`INCLUDE`, visibility map). https://www.postgresql.org/docs/current/indexes-partial.html and https://www.postgresql.org/docs/current/indexes-index-only-scans.html
[^pg-constraints]: PostgreSQL documentation (current docs, version 18), "5.5. Constraints," foreign keys: referencing columns are not automatically indexed. https://www.postgresql.org/docs/current/ddl-constraints.html
