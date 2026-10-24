---
title: "Choose a data store"
subtitle: "Pick a data model from the questions you must answer, then count the cost of every extra store."
description: "Match relational, document, key-value, wide-column, graph, and columnar analytics models to access patterns, with explicit assumptions and the operational cost of running more than one."
readingTime: "7 min"
---

A data store is a bet about which questions you will ask most often. Choose from the access pattern: how records are read, written, joined, and scanned, and how large the data and load are. A product name is not an access pattern.

## State your assumptions first

Take a marketplace. Written down, the assumptions are:

- Orders and payments need multi-row rules: an order must reference a real customer, and money must not vanish halfway through a write.
- The catalog holds products whose fields differ by category, and a page loads one whole product.
- Shopping carts are looked up by a single known cart ID.
- Analysts compute sales by weekday and category over a whole year.
- "Customers who bought this also bought" needs links between customers and products.

Change an assumption and the answer changes. These are illustrations, not a ranking of products.

## What each model is good at

| Model | Fits when | Watch for |
| --- | --- | --- |
| Relational | Joins, many-to-many links, and rules across rows | Schema changes on very large tables take operational care |
| Document | A tree of one-to-many data usually loaded whole; varied structure | Nested items cannot be referenced directly; whole document usually rewritten on update |
| Key-value | Read and write by one known key | Often no secondary indexes; you must know the partition key |
| Wide-column | Related columns grouped (column families) for locality | Access pattern must match the grouping |
| Graph | Many-to-many relationships and multi-hop traversal | Poor fit if relationships are rare |
| Columnar analytics | Aggregates over a few columns across many rows | Not a design for single-row transactional updates |

The details come from DDIA. For documents, the main arguments are schema flexibility, locality, and a closer match to application objects, while the relational model counters with better joins and many-to-many support. The locality benefit applies only if you need large parts of the document at once, so keep documents fairly small. Document databases are better described as schema-on-read than schemaless, since reading code assumes a structure. The two models have converged: relational systems added JSON, and some document databases added joins and secondary indexes.[^ddia-doc]

For graphs, DDIA says that as many-to-many connections grow more complex, modelling them as vertices and edges becomes more natural; adjacency lists suit traversals.[^ddia-graph] For analytics, a warehouse fact table may be over a hundred columns wide while a typical query reads four or five, so storing each column together lets the query skip the rest.[^ddia-col] In sharded key-value systems, the partition key is the first part of the primary key or the whole of it, and secondary indexes are often absent, which is why the routing-by-key discussion in the sharding lessons matters.[^ddia-kv]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/access-pattern-to-model.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/access-pattern-to-model.svg" width="960" height="540" loading="lazy" alt="Six access patterns, each with an arrow to the data model that fits it: relational, document, key-value, wide-column, graph, and columnar analytics." />
  </a>
  <figcaption>The question determines the model; the model narrows the products.</figcaption>
</figure>

## The cost of more than one

In the marketplace you might end up with a relational store for orders, a document model for the catalog, a key-value store for carts, and a warehouse for analysts. Each is defensible alone. Together they mean four things to operate, back up, and secure, plus copies of the same facts that must agree. When the catalog changes price, who updates the warehouse and when?

A cheaper path often exists. A relational database with JSON columns may cover the catalog; a single store with indexes may cover carts. Start with the fewest stores that meet each requirement with margin, and add one when a specific pattern or scale you can measure demands it. The earlier [bottlenecks and load tests](/system/learn/bottlenecks-and-load-tests/) lesson covers how to find that evidence, and [model data around queries](/system/learn/model-data-around-queries/) covers designing around the questions.

<details class="knowledge-check">
<summary>A team wants a graph database for one "friends of friends" feature on a table of 50,000 users. What should they check before adding a second store?</summary>

Whether the existing store can answer the query at the needed latency and load; at this size a join or recursive query might. Add a graph store only if measured traversals are too slow or complex, and then plan how its copy stays in sync.

</details>

## Take it with you

Write the access patterns, the sizes, and the rules across records, then choose the model that makes those cheap. Every additional store needs its own justification, because the cost lives in operations and synchronization, not only in the first query.

## References

[^ddia-doc]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 3 "When to Use Which Model" through "Convergence of document and relational databases," printed pp. 80–84 (PDF pp. 104–108). Supports the document-versus-relational tradeoffs, schema-on-read, locality, column families, and convergence.
[^ddia-graph]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 3 "Graph-Like Data Models," printed pp. 84–85 (PDF pp. 108–109).
[^ddia-col]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 4 "Column-Oriented Storage," printed pp. 136–138 (PDF pp. 160–162).
[^ddia-kv]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 7 "Sharding and Secondary Indexes," printed p. 268 (PDF p. 292).
