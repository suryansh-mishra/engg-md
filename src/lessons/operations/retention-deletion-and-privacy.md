---
title: "Retention, deletion, and privacy"
subtitle: "Deleting a record means finding every copy, and a restore can bring it back."
description: "Learn how to design retention and deletion across databases, caches, indexes, event streams, derived views, and backups, including crypto-shredding and a re-delete policy after restore."
readingTime: "8 min"
---

Keeping data forever feels safe and is not. Every stored copy is something to secure, back up, migrate, and eventually delete, and personal data you never needed is a liability with no benefit. This lesson is engineering design for deletion, not legal advice, and it makes no claim that any approach satisfies a particular law. Your obligations depend on your jurisdiction and your counsel.

## Collect less, keep for less

The cheapest deletion is data you never stored. Data minimization means collecting and keeping only what you need for a purpose you can name.[^ddia1] Start with a **retention policy** per class of data: what it is, why you keep it, how long, and what happens at the end (delete, anonymize, or archive). A few habits make that enforceable:

- Keep personal data out of logs, metrics labels, and traces unless needed. Telemetry is a copy too; see [logs, metrics, and traces](/system/learn/logs-metrics-and-traces/).
- Store a subject or tenant identifier on every record and derived record so you can find them later.
- Expire by rule (a scheduled job or TTL), not by someone remembering.

## One delete, many copies

A delete in the primary database is only the first step. DDIA says plainly that truly deleting data is surprisingly hard because copies can live in many places.[^ddia2] Walk the whole path:

| Place | How the data persists | How it ends |
|---|---|---|
| Primary database | Old row versions remain until cleanup, and the WAL and any filesystem snapshots hold earlier states | A plain `VACUUM` makes space reusable for new rows but usually does not return it to the OS; `VACUUM FULL` or `CLUSTER` rewrite the table with an `ACCESS EXCLUSIVE` lock and extra disk[^vacuum]. Neither is a secure erase: WAL, snapshots, and freed pages are copies |
| Replicas | Lag, and their own backups | Delete follows replication |
| Caches | Held until expiry or invalidation | Invalidate by key; a TTL bounds leftovers only if refills are protected, as described below. See [freshness and invalidation](/system/learn/freshness-and-invalidation/) |
| Search indexes, derived tables, feature stores | Computed from the source | Delete by id or rebuild from cleaned data. See [raw events and derived views](/system/learn/raw-events-and-derived-views/) |
| Event logs and streams | Append-only, often retained for replay | Expire, compact, or shred (below) |
| Exports, analytics, vendor systems | Outside your database | Track as data-flow edges and propagate deletes |
| Backups and archives | Immutable by design | Age out; handle restore (below) |

Soft deletion, a flag that hides a row, is a good safety layer against accidental deletes and is one of the defenses in Google's data-integrity approach.[^sre] It is also retention: the data is still there. Give soft-deleted data a short, enforced lifetime and then hard delete it.

## Deleted data that comes back

Firing a delete at each store is not the same as the data staying deleted. Two paths bring it back while the delete is still in progress:

- **Stale refills.** A cache TTL alone does not bound a leftover. A reader fetches the row, the row is deleted and the cache entry invalidated, and then the slow reader writes its old copy into the cache with a fresh TTL. A delayed refill can extend the life of the very value you removed. Cache fills need a freshness protocol, such as a version or generation check, or a lease on the key, so a fill based on a read from before the delete is refused.
- **In-flight and replayed writes.** A request that began before the delete, a retry, a message in a queue, or a replay of an old event can recreate the record by id after the delete has run. A projection that rebuilds from old events can do the same.

The defense is to make the deletion a durable fact, not an action. Record an authoritative, persistent **deletion marker** or generation number for the subject, and have every writer, consumer, and projection check it, refusing writes that carry an older generation. Stop or fence the producers for the subject, or place a barrier that drains in-flight work, before the deletes run. Then **verify each copy**, for example by querying the database, replicas, caches, indexes, and downstream views for the subject, instead of trusting that the delete commands succeeded.

<figure class="lesson-figure" tabindex="0" aria-label="Where one deletion request must reach">
  <a href="/images/lessons/operations/deletion-copies-map.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/deletion-copies-map.svg" width="960" height="540" loading="lazy" alt="A deletion request recorded in a ledger fans out to six places: the primary database, replicas, caches, indexes and derived views, logs and streams, and backups and archives, each with its own way of removing data. A note says a restore or a late write can bring deleted data back, so keep a persistent deletion marker, verify each copy, and reapply the ledger after a restore." />
  </a>
  <figcaption>Figure 1. A deletion is finished only when each copy has an owner and a mechanism.</figcaption>
</figure>

## Immutable logs and crypto-shredding

Event logs and backups are built so records cannot change, which conflicts with erasing one person's data.[^ddia1] DDIA notes that how this interacts with data protection rules is not settled, and that regulations do not say which architectures comply.[^ddia1] One technique is **crypto-shredding**: store the data encrypted under a key, and to delete it, destroy the key.[^ddia2] Its limits matter:

- The key store must be mutable and deletable, and key backups must be destroyed too, or the data is still readable.
- You decide up front which data shares a key, because you can shred all of it or none of it.[^ddia2]
- Ciphertext still exists, and may be weakened by future cryptanalysis or by copies of the key. Treat it as a risk reduction, not proof of removal.

## Backups and the re-delete problem

If you delete a customer's data on Monday and restore Sunday's backup on Wednesday, the customer's data is back. The safeguard is a **deletion ledger** that survives restores: it records which subjects were deleted and when. The ledger is itself a store of sensitive information, so keep it minimal: a pseudonymous subject identifier, not the person's name or contact details, and a timestamp; control who can read it; and retain it for as long as any copy that could be restored still contains the data, which means the longest actual retention of any backup, archive, or snapshot. After any restore, whether disaster recovery or a [restore drill](/system/learn/backups-and-restore-drills/), replay the ledger before the system serves users or feeds downstream consumers. Without that rule, restores quietly undo deletions. Streams are similar: a [replay or rebuild](/system/learn/replay-and-rebuild/) from old events must skip or re-apply deletions.

It is tempting to say that with 30-day backup retention (an illustrative figure) a deletion finishes everywhere within 30 days. That does not follow in general. Other copies, such as replica backups, snapshots, exports, and archives, may be kept longer than the nominal setting. A physical backup taken after the delete can still carry the old dead row versions and WAL that contain the data. An incremental backup chain may keep an old full backup alive until every dependent increment expires. So do not derive an erasure deadline from the retention setting alone. Inventory the real retention of each copy and chain, and state separately when the data becomes logically inaccessible, because the ledger is re-applied and access is restricted, and when the last physical copy is destroyed. Those can be different dates, and the policy should say which one it promises.

Per-tenant isolation makes this simpler. If each tenant's data is separable, you can delete or restore a tenant as a unit; see [tenant boundaries](/system/learn/tenant-boundaries/).

<details class="knowledge-check">
<summary>A user's account is deleted from the primary database. List three other places their data may still exist, and what happens if you restore last week's backup.</summary>

Examples: replicas and caches, a search index or analytics table, an event stream, and older backups. Restoring last week's backup brings the account back unless the deletion is recorded in a minimal, access-controlled ledger that is replayed after the restore and before the system serves traffic. And a late write or a delayed cache refill can recreate the account even without a restore, unless a persistent deletion marker is checked by writers and fills.

</details>

**Takeaway:** minimize what you keep, give each copy an owner and a deletion mechanism, make the deletion a durable marker that writers, fills, and replays respect, verify each copy, use crypto-shredding with its limits for immutable stores, and replay a minimal ledger after any restore. Do not infer an erasure deadline from a backup retention setting alone.

## References

[^ddia1]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (O'Reilly, 2026), ch. 1, regulation and data minimization, printed pp. 24-25 (PDF pp. 48-49). Rights of erasure versus immutable logs and derived data; the open question of which architectures comply; data minimization. DDIA PDF offset is printed plus 24. This lesson makes no compliance claim.
[^ddia2]: Kleppmann and Riccomini, Designing Data-Intensive Applications, 2nd ed., on immutability, deletion, and crypto-shredding, printed p. 512 (PDF p. 536). Truly deleting data is hard because copies live in many places; crypto-shredding by forgetting an encryption key; mutable key storage; deciding key scope in advance.
[^vacuum]: PostgreSQL Global Development Group, ["Routine Vacuuming"](https://www.postgresql.org/docs/current/routine-vacuuming.html), PostgreSQL current documentation, read as fetched. Plain `VACUUM` marks dead row versions' space for reuse but usually does not return it to the operating system; `VACUUM FULL` rewrites the table with an `ACCESS EXCLUSIVE` lock and needs extra disk space; `CLUSTER` also rewrites. That WAL, snapshots, and freed pages are also copies is this lesson's inference, not a statement on that page.
[^sre]: Betsy Beyer et al., Site Reliability Engineering, ch. 26, ["Data Integrity"](https://sre.google/sre-book/data-integrity/), read as fetched. Soft deletion as one layer of defense against accidental deletion, alongside backups and early detection. The expiry-after-soft-delete advice, the deletion ledger, the stale-refill and resurrection analysis, the deletion-marker design, and the backup-retention qualifications are this lesson's own design reasoning.
