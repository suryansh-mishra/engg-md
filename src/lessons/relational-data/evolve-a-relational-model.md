---
title: "Evolve a relational model"
subtitle: "A schema change must work while old and new code, and old and new rows, coexist."
description: "How to change a live relational schema in compatible steps: expand and contract, what PostgreSQL ALTER TABLE does to locks and rewrites, NOT VALID constraints, and why dropping comes last."
readingTime: "7 min"
---

A schema is not changed in one instant. During a deploy, old and new application versions run together. During a backfill, old and new row shapes coexist.

This lesson covers the shape of a safe change and what PostgreSQL does for common operations. The detailed live-table procedure is in the operations section's lesson on safe schema migrations and backfills.

## Three things change at different speeds

The **schema** changes when a migration runs. The **data** changes only for rows you migrate. The **application code** is replaced instance by instance and may be rolled back. Each step must be safe for every combination that can exist at that moment. This is the compatibility principle from [Encoding, versioning, and compatibility](/system/learn/encoding-versioning-and-compatibility/), applied to tables.

## Expand, then contract

Suppose `people.phone` is renamed `phone_number`, with the same meaning and format. Renaming it in one step breaks any running code that still uses the old name. A straight copy can be kept equal in both columns, so old and new versions can coexist. A change that reshapes data, such as splitting a full name into parts, cannot be reversed by copying and needs explicit business rules, so it does not fit this sequence.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/relational-data/expand-and-contract.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/relational-data/expand-and-contract.svg" width="960" height="540" loading="lazy" alt="Five steps joined by arrows: expand by adding the new column, deploy code that writes both columns, backfill existing rows with a guarded copy, switch reads to the new column while still writing both, and finally contract by stopping writes to and dropping the old column. A dashed band says steps one to four keep the previous and next code versions working, and step five is the one-way step after old code and the rollback window are gone." />
  </a>
  <figcaption>Through step 4 both code versions work. Step 5 is a one-way door.</figcaption>
</figure>

1. **Expand:** add `phone_number`, nullable, with no new constraint.
2. **Dual write:** deploy code that writes both columns and still reads the old one. Writers that know only the old column must be drained before the backfill, or a trigger must mirror their writes. Otherwise the backfill can miss or overwrite fresh data.
3. **Backfill:** copy into rows where the new column is still null, with a guarded, idempotent statement (below). It never overwrites a value written since step 2 and is safe to re-run. Batching a large table is covered in the operations section.
4. **Switch:** deploy code that reads the new column but still writes both. Check for rows where the columns disagree, then add constraints.
5. **Contract:** only after every old reader, writer, and job is gone and the rollback window has closed, stop writing the old column and drop it. Code that needs the old column cannot run afterward.

```sql
UPDATE people SET phone_number = phone
WHERE phone_number IS NULL AND phone IS NOT NULL;
```

Do not rush step 5. Until then, rolling code back is safe because both columns stay current. Stopping the old writes earlier would leave the old column stale for any code still reading it.

## What PostgreSQL does for common changes

The cost of a step depends on the statement. These are PostgreSQL behaviors from its `ALTER TABLE` documentation; check the page for your version:[^pg-alter]

- **Add a column** with no default or a non-volatile default only changes metadata. A volatile default, stored generated column, or identity column rewrites the table.
- **Change a column's type** usually rewrites the table and its indexes, with exceptions.
- **Add a `CHECK` or `NOT NULL`** scans the table to verify existing rows.
- **Add a constraint as `NOT VALID`** skips that scan, but only for the types the documentation lists: foreign key, `CHECK`, and not-null in version 18. New and updated rows are checked. A later `VALIDATE CONSTRAINT` checks old rows under `SHARE UPDATE EXCLUSIVE`, which lets normal reads and writes continue. Unique and primary key constraints cannot be `NOT VALID`.
- **Add a foreign key** takes `SHARE ROW EXCLUSIVE`. Most other constraint additions take `ACCESS EXCLUSIVE`.
- **Drop a column** hides it instead of rewriting the table.

For step 4, assuming the business rule requires a phone number:

```sql
ALTER TABLE people ADD CONSTRAINT phone_number_present
  CHECK (phone_number IS NOT NULL) NOT VALID;
-- after the backfill and dual writes are verified
ALTER TABLE people VALIDATE CONSTRAINT phone_number_present;
```

A `CHECK` passes on `NULL`, as noted in [Keys, constraints, and invariants](/system/learn/keys-constraints-and-invariants/), so a null-rejecting check must say `IS NOT NULL`.

## Locks and waiting

A statement that needs a strong table lock must wait for conflicting transactions, and PostgreSQL's lock waits are otherwise unbounded.[^pg-locking] An open transaction can therefore stall a migration, and a stalled migration can stall traffic. Set `lock_timeout` on the migration session so it fails fast and can be retried.[^pg-client] An index built without `CONCURRENTLY` also blocks writes; the operations section covers online indexing.

## Keep the data compatible too

Check that old rows satisfy a new rule before enforcing it: query for violations, fix them, then add the constraint. If the change also reaches an API, apply the same steps there, per [API contracts and validation](/system/learn/api-contracts-and-validation/).

<details class="knowledge-check">
<summary>A team renames a column in one migration and deploys the new code at the same time. Why can this fail even if the migration is fast?</summary>

During the rollout some instances still run the old code, which queries the old column name and errors once it disappears. Rollback also fails, since the previous code needs the old name. Adding the new column, dual writing, backfilling, switching reads while still writing both, and only then dropping the old column avoids both problems.

</details>

## Take it with you

Change a live schema in compatible steps: expand, dual write, guarded backfill, switch reads, and contract only after old code and the rollback window are gone. Know which `ALTER TABLE` forms rewrite or scan the table, and bound lock waits.

## References

[^pg-alter]: PostgreSQL documentation (current docs, version 18), `ALTER TABLE` reference: metadata-only `ADD COLUMN` with a non-volatile default and the cases that rewrite, type-change rewrites, constraint scans, `NOT VALID` (currently allowed only for foreign-key, `CHECK`, and not-null constraints) and `VALIDATE CONSTRAINT` lock levels, foreign key and other constraint lock modes, and `DROP COLUMN`. https://www.postgresql.org/docs/current/sql-altertable.html
[^pg-locking]: PostgreSQL documentation (current docs, version 18), "13.3. Explicit Locking": table lock modes and unbounded lock waits. https://www.postgresql.org/docs/current/explicit-locking.html
[^pg-client]: PostgreSQL documentation (current docs, version 18), "19.11. Client Connection Defaults": `lock_timeout`. https://www.postgresql.org/docs/current/runtime-config-client.html
