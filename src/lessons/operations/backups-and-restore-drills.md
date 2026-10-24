---
title: "Backups and restore drills"
subtitle: "A backup is only as good as the last time you restored from it, with the application and its keys."
description: "Learn what a recoverable PostgreSQL backup needs, why replicas and untested archives are not enough, and how restore drills measure real recovery point and recovery time."
readingTime: "8 min"
---

People do not want backups, they want restores. A backup that has never been restored is a hope that a set of files, a log archive, and a set of keys will come together under pressure. This lesson covers what a recoverable backup contains, why replication does not replace it, and how a restore drill turns a hope into a measurement.[^sre]

## Replication is not a backup

A replica reflects writes from the primary quickly. A backup stores an older state you can return to. If someone deletes rows by mistake or a bug writes wrong values, replication carries those semantic changes to every replica, so you need an earlier copy.[^ddia] Physical corruption is different: a damaged page on one machine does not necessarily replicate, because replication ships WAL records rather than copying the disk, but a bad write or delete that is logged does. Google's data-integrity chapter states it bluntly: replication and redundancy are not recoverability.[^sre] The two are complementary: backups help set up new replicas, and archiving the replication log can be part of a backup process.[^ddia] A replica in the same account, region, or credential domain as the primary also shares many of its failure causes.

| Mechanism | Protects against | Does not protect against |
|---|---|---|
| Replica | Loss of one machine or zone | Bad deletes and bad deploys, which replicate; also shared-environment failures |
| Snapshot or base backup | Going back to a past state | Anything newer than the snapshot, unless the log is also kept |
| Log archive on top of a base backup | Recovering to a chosen moment between snapshots | A gap in the log, or a lost or unreadable key |
| Backup in a separate account or system | Loss or compromise of the primary environment | Backups that were never restored |

## What PostgreSQL needs for point-in-time recovery

In PostgreSQL, **continuous archiving** pairs a file-level base backup with the write-ahead log (WAL). The files of a base backup are copied while the server runs, so the copy is internally inconsistent; replaying the WAL generated from the backup's start through its end is what brings it to a consistent state. A file-level copy without that required WAL may not be recoverable at all. The simplest way to guarantee it is to take it with the backup: `pg_basebackup` can include the WAL needed to start the copy standalone, and its default method streams the WAL while the backup runs. The `fetch` method instead collects it at the end and fails if the source recycled it in the meantime, and `none` leaves you dependent on the archive.[^basebackup] Point-in-time recovery is a further step: to continue replaying past the end of the backup you need a continuous sequence of archived WAL extending from the backup start through your target.[^archiving] A gap breaks the chain at that point. WAL alone is not a backup, and a base backup alone gets you only to its own end. See [WAL and crash recovery](/system/learn/wal-and-crash-recovery/) and [replication and the log](/system/learn/replication-and-the-log/).

Several details decide whether the chain holds:

- **Archive success must be honest.** The archive command must return success only when the file is safely stored, because the server then recycles it, and it should refuse to overwrite an existing archive file. PostgreSQL can attempt to archive a file again, for example after a crash before it durably recorded success. If the existing archive file has identical contents and is fully persisted, returning success is correct, and an idempotent retry of the same file is not a permanent error. If the existing file differs, the command must fail, never overwrite.[^archiving]
- **WAL retention cuts both ways.** A replication slot is per consumer and keeps the WAL that consumer may still need, from its `restart_lsn` forward, so the oldest requirement among slots sets what is kept; it is not defined by bytes that every standby has received over the network, since receiving is not the same as durably flushing or applying. Retention can fill the primary's disk, so `max_slot_wal_keep_size` limits it, though it is applied at checkpoint time, so it is not an instantaneous hard cap on disk use, and once a slot falls behind that limit the consumer may be unable to continue and must be resynced from a new base backup. A standby or a backup that depends on slot-retained WAL is therefore only as safe as that cap.[^warm]
- **Timelines.** After an archive recovery completes, a new timeline begins, and history files plus the target timeline setting decide which branch you recover.[^archiving]
- **Keep the archive that the base backup needs.** The PostgreSQL docs say that if you use the archive for backup, you must retain the files needed to recover from at least the latest base backup, even if standbys no longer need them.[^warm] That is a minimum. If you keep older base backups or advertise older point-in-time targets, cleanup must retain the complete WAL and timeline history files for every retained base backup and every target you promise, starting from the oldest required start and covering the relevant timelines, or those older restore points break. This lesson's extension to older backups is its own reasoning.
- **Protect the archive.** Archived WAL contains effectively all your data, so it needs the same access controls as the database.[^archiving]

Plain `pg_dump` is a logical dump and cannot be used for continuous archiving.[^archiving] It can still be a useful extra copy.

## Verification has layers

`pg_verifybackup` checks a backup against the manifest the server wrote, and can catch many storage problems and user errors. The documentation also says it cannot include every check a running server makes, and that you should still perform test restores and verify that the databases work and contain the right data.[^verify] A drill adds the layers that tools cannot see:

1. **Restore in isolation**, on a separate host and network, so it cannot reach production dependencies or send real emails.
2. **Check application consistency.** Start the service against the restored data and run business checks: row counts, recent orders, referential links. Whether the database starts is not enough.
3. **Recover credentials and keys.** If the backup is encrypted, or the app needs secrets and certificates, prove the keys are retrievable without the production system.
4. **Time everything.**

<figure class="lesson-figure" tabindex="0" aria-label="Restore drill chain">
  <a href="/images/lessons/operations/restore-drill-chain.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/restore-drill-chain.svg" width="960" height="540" loading="lazy" alt="Four steps: base backup with its required WAL and a manifest, unbroken WAL archive for point-in-time recovery, isolated restore, and verification with timing of the application, keys, and credentials. Two panels below say a replica is not a backup and that configured recovery targets should be compared with measured values." />
  </a>
  <figcaption>Figure 1. The drill checks the whole chain, from backup to a working application.</figcaption>
</figure>

## Configured versus measured

The **recovery point objective** (RPO) is how much recent data you may lose, and the **recovery time objective** (RTO) is how long you may take to be working again. These are targets you configure on paper. A drill gives measured values: the newest committed data you actually recovered, and the elapsed time from the start of the incident to an application that serves real queries. Compare them, and treat any gap as a defect with an owner. A multitenant system may also support restoring one tenant's shard without affecting others.[^ddia2] See [tenant boundaries](/system/learn/tenant-boundaries/).

Schedule drills and automate them, because untested backups fail quietly and recovery procedures decay as systems change.[^sre] Google's chapter also describes layered defenses, such as soft deletion, backups, and early detection, rather than trusting one mechanism.[^sre] Drills pair naturally with [disaster recovery and failover drills](/system/learn/disaster-recovery-and-failover-drills/).

<details class="knowledge-check">
<summary>A team says its backups are verified because <code>pg_verifybackup</code> passes nightly and a replica exists in another zone. What is still unproven?</summary>

That the data can be restored into a working application: the verification tool does not cover everything a running server needs, the replica copies logical bad writes and deletions (semantic corruption, unlike some physical page damage), and nobody has checked the WAL chain, the keys, or the recovery time. Do an isolated restore and measure it.

</details>

**Takeaway:** a base backup needs its WAL to be recoverable at all, and point-in-time recovery needs an unbroken log chain on top; store both separately from the primary, and prove them by restoring in isolation and checking the application, keys, and timing against your targets.

## References

[^sre]: Betsy Beyer et al., Site Reliability Engineering, ch. 26, ["Data Integrity: What You Read Is What You Wrote"](https://sre.google/sre-book/data-integrity/), read as fetched. Replication and redundancy are not recoverability; replication can propagate corrupt data or an errant delete; backups versus archives and the view that people want restores; layered defenses including soft deletion, backups, and early detection; recovery is only known by actually recovering, so automate recovery tests.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (O'Reilly, 2026), "Backups and Replication," printed p. 198 (PDF p. 222), and a closing passage on restoring from backups to find breakage before data is lost, printed p. 577 (PDF p. 601). DDIA PDF offset is printed plus 24.
[^ddia2]: Kleppmann and Riccomini, Designing Data-Intensive Applications, 2nd ed., "Per-tenant backup and restore," printed p. 254 (PDF p. 278).
[^archiving]: PostgreSQL Global Development Group, ["Continuous Archiving and Point-in-Time Recovery"](https://www.postgresql.org/docs/current/continuous-archiving.html), PostgreSQL current documentation, read as fetched. Internal inconsistency of a file-level backup corrected by log replay; a continuous sequence of WAL back to the base backup start; `pg_dump` not usable for continuous archiving; archive command success, not overwriting existing files, and returning success for a re-archived file with identical, fully persisted contents but failure for different contents; protecting archived WAL; new timelines after archive recovery and timeline history. The page banner also showed a release-candidate notice for the next version.
[^basebackup]: PostgreSQL, ["pg_basebackup"](https://www.postgresql.org/docs/current/app-pgbasebackup.html), `--wal-method`, read as fetched. `fetch`, `stream`, and `none` methods; unless `none` is used the output can start a postmaster without consulting the WAL archive; `fetch` fails if required WAL was recycled before transfer; `stream` uses a second connection. That `stream` is the default is from the same page's option list as read.
[^warm]: PostgreSQL, ["Log-Shipping Standby Servers"](https://www.postgresql.org/docs/current/warm-standby.html), replication slots and archive cleanup, read as fetched; and ["Replication"](https://www.postgresql.org/docs/current/runtime-config-replication.html) (`max_slot_wal_keep_size`) and ["pg_replication_slots"](https://www.postgresql.org/docs/current/view-pg-replication-slots.html) (`restart_lsn`), read as fetched. Slots retain WAL known to be needed and can fill `pg_wal`; `restart_lsn` is the oldest WAL a slot's consumer might still need; once a slot falls behind `max_slot_wal_keep_size` (checked at checkpoint time) the standby may be unable to continue; the page says that when the archive is used for backup, files needed to recover from at least the latest base backup must be retained, and extending that to every retained base backup and advertised PITR target is this lesson's own synthesis. The receipt-versus-flush distinction is this lesson's own wording.
[^verify]: PostgreSQL, ["pg_verifybackup"](https://www.postgresql.org/docs/current/app-pgverifybackup.html), read as fetched. Checks a `pg_basebackup` backup against its manifest; does not and cannot include every check a running server performs; test restores are still needed. The restore-drill layers and the RPO/RTO comparison in this lesson are its own synthesis.
