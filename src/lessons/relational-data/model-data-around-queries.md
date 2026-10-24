---
title: "Model data around queries"
subtitle: "Tables are decided by the questions you must answer and the facts that must not disagree."
description: "Derive a small relational model from reads and writes: entities, a join table, normalized versus copied values, and the update obligation every copy creates."
readingTime: "6 min"
---

A schema decides which questions are cheap to answer and which facts can fall out of agreement. Start from the operations the application must perform, then choose tables that serve them.

## List the operations first

Take a workshop-registration app. These operations are illustrative:

- **R1**: show a workshop page with its title, start time, and the host's display name.
- **R2**: list one person's registrations, soonest first.
- **R3**: list the attendees of one workshop.
- **W1**: register a person for a workshop.
- **W2**: change a host's display name.

For each one, note which values it needs together, how often those values change, and how stale a reader may be. Those answers drive the design more than the nouns in the product description do.

## One fact, one place

The default design stores each fact once and links rows by key. A display name is a fact about a person, so it lives in `people`. A workshop references its host by `host_id`. A person can attend many workshops and a workshop has many attendees, so a join table holds one row per pairing.[^ddia-model]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/relational-data/workshop-tables-and-queries.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/relational-data/workshop-tables-and-queries.svg" width="960" height="540" loading="lazy" alt="Three tables: people, registrations, and workshops. Registrations is a join table with foreign keys to both. Workshops has a host_id foreign key to people. A list below shows which tables each of three read queries touches." />
  </a>
  <figcaption>The join table stores the many-to-many link once; each read query follows keys to the tables it needs.</figcaption>
</figure>

R1 follows `host_id` with a join:

```sql
SELECT w.title, w.starts_at, p.display_name AS host
FROM workshops w
JOIN people p ON p.id = w.host_id
WHERE w.id = 42;
```

With this shape, W2 changes one row, and every page shows the new name. R1 now touches two tables, and whether that matters depends on indexes, table sizes, and the query plan, so it is a measurement question, not a reason to skip the model.

## A copy is derived data

Copying a value into another row removes a join from a read but creates an update obligation. If `workshops` also stored `host_name`, W2 would have to rewrite every workshop that person hosts, and a crash or bug between those writes would leave two names for one person. Treat each copy as derived data and ask who keeps it current.[^ddia-denorm]

A counter is the common case. Storing `seats_taken` on `workshops` makes R1 cheap, but W1 must now insert a registration and change the counter together. A transaction makes both changes commit or neither, yet concurrent registrations can still interfere, which later lessons address. Without a transaction, a failure between the two writes leaves the counter and the registrations disagreeing.[^ddia-multi]

| Choice | Read gets | Write and consistency cost |
| --- | --- | --- |
| Join to `people` at read time | Always-current name | An extra table lookup on R1 |
| Copy `host_name` into `workshops` | One table for R1 | W2 must update every copy |
| Store `seats_taken` | No count on R1 | W1 and cancel must update it atomically |
| Count registrations at read time | Always matches the rows | Work grows with the number of registrations |

Not every duplicate is a defect. A confirmation that records the workshop title as the attendee saw it is a separate, point-in-time fact, not a stale copy. The question is whether the value should follow the source or freeze it.

Choose between these rows from measured read and write patterns. "Always normalize" and "denormalize for scale" are both slogans.[^ddia-denorm]

## Keys come from the queries too

R2 and R3 each filter the join table by a different column, so each direction needs an efficient lookup. A relational schema usually gets that from secondary indexes on both foreign-key columns.[^ddia-model] Indexes cost write work, covered in the lesson on indexes and write cost. Declaring keys and constraints so the database enforces the relationships belongs to the next lesson, on keys, constraints, and invariants. For the underlying idea that a requirement is an invariant to be protected, see [Requirements and invariants](/system/learn/requirements-and-invariants/).

<details class="knowledge-check">
<summary>A confirmation row stores the workshop title copied at registration time. The host later retitles the workshop. Is that copy a defect?</summary>

It depends on what the fact means. If the row is meant to show the current title, the copy is stale and must be updated or replaced by a join. If it records what the attendee was shown at that moment, it is a separate fact and should not change.

</details>

## Take it with you

List the reads and writes before drawing tables. Store each fact once unless a copy has a named owner that keeps it current.

## References

[^ddia-model]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 3 "Normalization, Denormalization, and Joins" and "Many-to-One and Many-to-Many Relationships," printed pp. 72–77 (PDF pp. 96–101). Supports ID references versus duplicated values, join tables for many-to-many relationships, and indexing both sides of a relationship.
[^ddia-denorm]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 3, printed pp. 73–75 (PDF pp. 97–99). Supports treating denormalized copies as derived data needing an update process, and the point that normalization and denormalization are trade-offs rather than rules.
[^ddia-multi]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 8 "Single-Object and Multi-Object Operations," printed pp. 284–285 (PDF pp. 308–309). Supports keeping a denormalized counter and the rows it summarizes in sync with an atomic transaction.
