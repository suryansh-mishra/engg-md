---
title: "Keys, constraints, and invariants"
subtitle: "Let the database reject writes that break a rule it can check."
description: "Primary and foreign keys, NOT NULL, CHECK, unique and exclusion constraints in PostgreSQL, including NULL behavior and the limits of what one constraint can see."
readingTime: "6 min"
---

An invariant is a rule that must hold for every committed state, such as "a registration points at a real workshop." Application code can check it, but only code that every writer passes through. A constraint declared in the database is checked on every write, whatever program issued it.

The behavior below is PostgreSQL's; other databases differ in details.

## Keys give rows identity

A primary key is a unique, non-null identifier for a row. Foreign keys refer to it. A foreign key must point at columns that are a primary key or have a unique constraint, and the database then rejects a registration whose workshop does not exist.[^pg-constraints]

```sql
CREATE TABLE registrations (
  id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  workshop_id bigint NOT NULL REFERENCES workshops (id),
  person_id   bigint NOT NULL REFERENCES people (id),
  status      text   NOT NULL DEFAULT 'active'
);
```

Two cautions. First, PostgreSQL does not create an index on the referencing columns. When someone deletes or updates a referenced row, the database must find the rows that point at it, so you usually index those columns yourself.[^pg-constraints] Second, the `ON DELETE` action is a decision, not a default to accept blindly. `NO ACTION` and `RESTRICT` refuse the delete, `CASCADE` deletes dependents, and `SET NULL` or `SET DEFAULT` detach them.[^pg-constraints]

## NOT NULL and CHECK

`NOT NULL` states that a value must exist. `CHECK` states a condition on a row's own values. A CHECK passes when its expression is true **or NULL**, so `CHECK (capacity > 0)` alone allows a NULL capacity. Pair it with `NOT NULL`.[^pg-constraints]

```sql
capacity integer NOT NULL CHECK (capacity > 0)
```

## Uniqueness, including "only while active"

A `UNIQUE` constraint is backed by a unique index. By default, NULLs count as distinct, so two rows with a NULL in a unique column do not conflict, although `NULLS NOT DISTINCT` changes that.[^pg-constraints]

Rules that apply only to some rows need a partial unique index. If a person may re-register after cancelling, the surrogate key above allows several rows per pairing, and a partial index enforces "one active row":

```sql
CREATE UNIQUE INDEX one_active_registration
  ON registrations (workshop_id, person_id)
  WHERE status = 'active';
```

Unique constraints also settle races. If two requests try to claim the same value, the database lets one commit and rejects the other, even when each checked first and saw it free.[^ddia-unique]

## What a single constraint cannot see

PostgreSQL does not support a `CHECK` that refers to other rows or tables. A check like "registrations never exceed capacity" would read many rows. A function-based workaround may seem to work in simple tests, but it cannot guarantee the condition stays true after other rows change, and the documentation warns it can make a dump fail to restore.[^pg-constraints] The documentation points to `UNIQUE`, `EXCLUDE`, and `FOREIGN KEY` for restrictions across rows.

An exclusion constraint generalizes uniqueness to "no two rows conflict under these operators." Room booking is a classic use: equal room and overlapping time range cannot both be true.[^pg-range]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/relational-data/rules-and-mechanisms.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/relational-data/rules-and-mechanisms.svg" width="960" height="540" loading="lazy" alt="Five rules matched to declared constraints: primary key, not null with check, foreign key, partial unique index, and exclusion constraint. A dashed box shows the capacity rule, which has no direct declarative constraint in this schema and needs transaction control." />
  </a>
  <figcaption>Most structural rules map to a declared constraint. The capacity count across rows needs transaction control.</figcaption>
</figure>

Capacity is that leftover case. No single constraint counts rows directly in this schema, so enforcing it takes a transaction with locking or a stronger isolation level, or a remodel such as pre-created seats. [Transaction boundaries](/system/learn/transaction-boundaries/) and [Isolation and anomalies](/system/learn/isolation-and-anomalies/) cover that.

Remember too that "consistency" in ACID is not something the database delivers alone. The application defines the invariants, and the database can enforce only those it can express.[^ddia-acid]

## Constraints and validation do different jobs

Request validation gives callers a clear, early error, as discussed in [API contracts and validation](/system/learn/api-contracts-and-validation/). Constraints are the last line of defense when validation is bypassed, raced, or buggy. Keep both. For multi-tenant data, a composite key such as `(tenant_id, id)` referenced by a composite foreign key makes cross-tenant references impossible to store.[^pg-constraints] See [Tenant boundaries](/system/learn/tenant-boundaries/).

A violation caused by invalid input is a deterministic rejection, and retrying the same write will not help. A unique violation caused by concurrent decisions, such as two requests choosing the same new value after each inspecting existing rows, can be worth retrying with fresh reads, so classify by what the operation means. [Transaction boundaries](/system/learn/transaction-boundaries/) covers the retry rules.[^pg-retry]

<details class="knowledge-check">
<summary>A table has <code>capacity integer CHECK (capacity &gt; 0)</code> and no NOT NULL. Can a row with no capacity be inserted?</summary>

Yes. A CHECK passes when its condition evaluates to NULL, and `NULL > 0` is NULL. Add `NOT NULL` if a missing value is invalid.

</details>

## Take it with you

Declare every rule the database can check, and remember a constraint sees one row or one index at a time. Rules across many rows need transactions.

## References

[^pg-constraints]: PostgreSQL documentation (current docs, version 18), "5.5. Constraints": check constraints (true-or-NULL passes; no references to other rows or tables), not-null, unique constraints (NULLs distinct by default, `NULLS NOT DISTINCT`), primary keys, foreign keys (referenced columns must be unique, referencing columns not auto-indexed, `ON DELETE` actions), and partial unique indexes. https://www.postgresql.org/docs/current/ddl-constraints.html
[^pg-range]: PostgreSQL documentation (current docs, version 18), "8.17. Range Types," constraints on ranges: `EXCLUDE USING GIST` with `&&` to prevent overlapping reservations; `btree_gist` supplies `=` for scalar columns. https://www.postgresql.org/docs/current/rangetypes.html
[^ddia-acid]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 8 "ACID," printed pp. 280–281 (PDF pp. 304–305). Supports that "consistency" is application-defined invariants and that the database can enforce only those that can be declared.
[^ddia-unique]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 8, printed pp. 305–308 (PDF pp. 329–332). Supports using a unique constraint to settle racing claims on the same value.
[^pg-retry]: PostgreSQL documentation (current docs, version 18), "13.5. Serialization Failure Handling": in some cases it is appropriate to retry unique-key (`23505`) and exclusion (`23P01`) failures, for example when concurrent instances choose the same new key, but they may also be persistent. https://www.postgresql.org/docs/current/mvcc-serialization-failure-handling.html
