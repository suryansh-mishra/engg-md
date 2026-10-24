---
title: "Replication and the log"
subtitle: "Followers copy a leader by applying its ordered log of changes, and when to acknowledge is a choice."
description: "How leader-based replication works, what the replication log contains, how synchronous and asynchronous replication differ in what an acknowledgment means, and why replication is not a backup."
readingTime: "7 min"
---

In leader-based replication, one node accepts writes and records each change in an ordered log. Followers apply that log in the same order. The questions that matter are what the log contains, how far behind each follower is, and when the leader tells the client the write succeeded.

## The mechanism

All writes go to the leader, which writes the data to local storage and sends the change to its followers as a replication log. Each follower applies writes in the same order the leader processed them. Clients may read from the leader or any follower, but writes are accepted only by the leader.[^ddia-single]

Take an order table. The leader logs three changes in order: 101 inserts an order, 102 updates its status, 103 deletes an item. Each follower has two positions: how far it has durably received the log into its own storage, and how far it has applied (replayed) entries to its data. Follower 1 has received 101 through 103 and applied through 102. Follower 2 has received and applied only 101.

The two lags differ. Follower 1 is one entry behind in applied data, but it holds every change in its own log and would replay 103 before serving, so promoting it loses nothing. Follower 2's missing entries never reached it, and those are the writes at risk. Here lag is counted in entries for simplicity. PostgreSQL compares log sequence numbers (LSNs), which are byte positions in the WAL: `pg_current_wal_lsn` on the primary, and `pg_last_wal_receive_lsn` and `pg_last_wal_replay_lsn` on a standby. A byte gap is not a time delay unless you also know the write rate.[^pg-standby]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/replication-log-positions.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/replication-log-positions.svg" width="960" height="540" loading="lazy" alt="A leader log with entries 101, 102, and 103. Follower 1, synchronous, has received all three and applied 101 and 102, so 103 is received but not yet applied. Follower 2, asynchronous, has received and applied only 101; 102 and 103 never reached it. If the leader is lost, follower 1 replays 103 and loses nothing, while promoting follower 2 loses 102 and 103." />
  </a>
  <figcaption>Each follower has a received prefix and an applied prefix of the same log; entries that were never received are what a leader loss can destroy.</figcaption>
</figure>

## What an acknowledgment promises

The leader can answer the client before or after followers confirm, and the answer means different things.

- **Asynchronous:** the leader sends the change but does not wait. If the leader is lost unrecoverably, writes not yet received by a surviving follower are lost, even though they were confirmed to the client. The leader keeps accepting writes even when every follower has fallen behind.[^ddia-single]
- **Synchronous:** the leader waits for a follower to confirm before reporting success. If that follower stops responding, writes cannot proceed. Making every follower synchronous would let any single outage halt the system, so databases commonly make one follower synchronous and the rest asynchronous, often called semisynchronous.[^ddia-single]

The stage the follower confirms matters. PostgreSQL's streaming replication is asynchronous by default, so committed transactions can be lost on primary failure in proportion to the delay at failover. With synchronous replication, `synchronous_commit = on` waits until the commit record is written to the standby's disk. `remote_write` waits only until the standby's operating system has it, a weaker guarantee. `remote_apply` waits until the commit is replayed and visible there. Which standbys count as synchronous is set by `synchronous_standby_names`.[^pg-standby] So the acknowledgment protects a write only up to the stage it confirms; read your database's exact semantics rather than assuming "replicated" means "durable everywhere".

## What the log contains

| Log type | Describes | Main trade-off |
| --- | --- | --- |
| Statement-based | The SQL statements run | Compact, but nondeterministic functions, ordering, and side effects can make replicas diverge |
| WAL shipping | Byte changes in disk blocks | Exact copy, but coupled to the storage format, so mixed versions often cannot replicate |
| Logical (row-based) | Row inserts, updates, deletes | Decoupled from the engine and easier for external consumers, at the cost of a separate log format |

All three are from the same source.[^ddia-log] Notice that a write-ahead log is first a crash-recovery mechanism on one node. Shipping it is one way to replicate; having a WAL is not the same as having replication.

## Adding a follower, and what replication is not

A new follower starts from a consistent snapshot tied to an exact position in the leader's log, then requests every change after that position until it catches up.[^ddia-setup] The leader must keep log entries until followers confirm them. If a follower is gone too long, the leader must either retain the log and risk running out of disk, or discard it and force a restore from a backup.[^ddia-outage]

Replication is not a backup. A replica reflects writes quickly; a backup holds old snapshots. An accidental delete is faithfully replicated to every follower.[^ddia-backup]

<details class="knowledge-check">
<summary>A leader has one synchronous follower (acknowledging after a durable write to its own log) and one asynchronous follower. It acknowledges write 103, then its disk is destroyed. Which writes might be lost, and what should decide which follower to promote?</summary>

The synchronous follower holds 103 in its log, so it can replay 103 before serving even if it had not applied it yet. The asynchronous follower may never have received 103, so promoting it can lose an acknowledged write. Compare durable received positions, not only applied ones. Promote only a follower that shares the leader's history, through a safe election as covered in [failover and split brain](/system/learn/failover-and-split-brain/).

</details>

## Take it with you

A follower holds a received prefix and an applied prefix of the leader's log. The acknowledgment stage you wait for decides whether a leader loss can destroy confirmed writes, and replication still needs backups.

## References

[^ddia-single]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 6 "Single-Leader Replication" and "Synchronous Versus Asynchronous Replication," printed pp. 199–201 (PDF pp. 223–225). Supports leader and follower roles, the replication log, asynchronous loss of unreplicated acknowledged writes, and semisynchronous replication.
[^ddia-backup]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 6 "Backups and Replication," printed p. 198 (PDF p. 222). Supports replicas versus backups and deletions propagating to replicas.
[^ddia-setup]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 6 "Setting Up New Followers," printed p. 202 (PDF p. 226). Supports snapshot plus log position and catch-up.
[^ddia-outage]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 6 "Handling Node Outages," printed p. 204 (PDF p. 228). Supports log retention versus restoring a long-absent follower.
[^ddia-log]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 6 "Implementation of Replication Logs," printed pp. 206–208 (PDF pp. 230–232). Supports statement-based, WAL shipping, and logical log trade-offs.
[^pg-standby]: PostgreSQL documentation (current docs), "26.2. Log-Shipping Standby Servers," including streaming replication, synchronous replication, and monitoring. Supports asynchronous default, loss proportional to delay, the `synchronous_commit` levels (`on`, `remote_write`, `remote_apply`), `synchronous_standby_names`, and the separate WAL LSN functions for current, received, and replayed positions. https://www.postgresql.org/docs/current/warm-standby.html
