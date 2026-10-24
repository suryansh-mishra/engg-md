---
title: "Disaster recovery and failover drills"
subtitle: "Promoting a new primary is the easy half; making sure the old one cannot write is the hard half."
description: "Learn what a failover must do beyond promotion: exclude the old leader, account for lost acknowledged writes, repair the old node, and rehearse it all in drills that measure real data loss and downtime."
readingTime: "8 min"
---

A backup answers "can we get the data back?" Failover answers "who is allowed to write now?" Disaster recovery is the wider plan for losing a machine, a zone, or a whole region: where the system runs afterwards, how much data is lost, and who decides. The tempting design is a script that detects a dead primary and promotes a standby. The work is in the cases where the primary is not dead.

## Failover has three jobs

An automatic failover typically determines that the leader has failed, chooses a new leader, and reconfigures the system to use it.[^ddia] Each step has a catch:

- **Detection is a guess.** There is no foolproof way to tell a crash from a slow network, so most systems use a timeout. A node that stops answering is *suspected*, not proven dead.[^ddia][^petrov] See [leader election and failure detection](/system/learn/leader-election-and-failure-detection/).
- **Choosing a leader** is usually the replica with the most up-to-date changes, and getting nodes to agree on it is a consensus problem.[^ddia]
- **Reconfiguration** must also deal with the old leader, which may come back still believing it leads.[^ddia]

PostgreSQL does not itself detect primary failure; external tooling does. Its documentation says that after failover you need a mechanism to tell the old primary it is no longer primary, often called STONITH, so that both nodes do not act as primary, which can lead to data loss.[^pgfailover] A witness server can prevent some inappropriate failovers.[^pgfailover]

## Exclude the old leader

"Tell the old leader to stop" is not enough, because the message may never arrive. An isolated or paused primary can keep accepting writes from clients that can still reach it. A request to demote is a request, not a fence. The rule for a standalone asynchronously replicated primary, such as a PostgreSQL primary and standby, is that exclusion of the old primary must be **confirmed before the new primary admits writes**. Confirmation has to come from a party that does not depend on the old leader's cooperation, and there are several alternative ways to get it, any one of which can be enough if it is reliable and you can verify it:

- Power fencing: cut the node's power through a controller you can confirm.
- Network fencing: block it at a switch, firewall, or security group so clients and storage cannot reach it.
- Storage or credential fencing: revoke its access to the shared disk, volume, or credentials it uses to write.
- **Fencing tokens**: each leadership term gets a larger number, and a shared resource that every writer must go through remembers the highest token it has accepted and rejects anything lower.[^ddia] The rule is about the highest token seen, not about when a lease expires, and a leader whose lease timed out can still wake up and write.[^ddia3] Two limits matter. A token rejects 7 only after the resource has installed 8, so the new leader's term must reach the resource before the old leader's write does. And the token must be checked at the shared, authoritative resource. A token held by the new PostgreSQL copy does nothing to the old copy's local disk, which never consults it. See [leases and fencing tokens](/system/learn/leases-and-fencing-tokens/) and [failover and split brain](/system/learn/failover-and-split-brain/).

These are alternatives, not a stack that must all be present. Consensus-based systems are a separate case: a leader there can commit changes to the replicated state only with a quorum, so a stale leader cannot commit replicated state alone, and that safety comes from the quorum rather than an external fence. It does not cover effects outside the replicated state, which the paragraph after the figure addresses. A standalone asynchronous primary has no such quorum, which is why it needs the explicit exclusion above.

<figure class="lesson-figure" tabindex="0" aria-label="Fencing an old leader with tokens">
  <a href="/images/lessons/operations/fencing-old-leader.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/fencing-old-leader.svg" width="960" height="540" loading="lazy" alt="Sequence of three participants. The new leader writes with token 8 and the shared storage accepts, installing 8 as the highest seen. The old leader pauses, still believes it leads, and writes with token 7. Storage rejects it because the highest token seen is 8. A note says rejection happens only after 8 is installed at the shared resource, a token on a separate new copy does not guard the old copy's local disk, power, network, or storage fencing are alternatives, and a demotion message may never arrive." />
  </a>
  <figcaption>Figure 1. A shared resource that checks tokens rejects the stale writer; the old leader never needs to cooperate.</figcaption>
</figure>

Fencing protects only resources that check tokens or are otherwise cut off. It does not make an email, a payment, or a call to an outside system transactional, and those effects may already be out.

## What failover can lose

With asynchronous replication, the new leader may not have all the old leader's writes. The common outcome is that the old leader's unreplicated writes are discarded, so writes you believed committed were not durable.[^ddia] That is a measured quantity, not a surprise, if you test it: your actual RPO during a failure is the gap between the last acknowledged write and the last one on the promoted node.

Discarding writes is especially dangerous when other stores coordinate with the database. DDIA describes a GitHub incident where an out-of-date MySQL follower was promoted and reused auto-increment keys that also existed in Redis, causing some private data to be shown to the wrong users.[^ddia] Failing over a database means checking everything that holds keys, offsets, or caches derived from it.

| Step | Question to answer in a drill |
|---|---|
| Detect | How long until the failure is declared, and how often does it misfire? |
| Fence | Is exclusion of the old primary confirmed before the new primary admits writes? Prove it with a stale write, do not assume. |
| Promote | Which node is most current, and what was lost? |
| Reroute | Do clients, pools, and DNS caches reach the new primary? See [DNS](/notebook/dns/). |
| Repair | How is the old node reattached or rebuilt? |
| Verify | Do the application's invariants hold on the new primary? |

## Repair and rehearse

After failover the cluster has less redundancy. PostgreSQL calls this a degenerate state and notes that `pg_rewind` can speed up re-creating the standby.[^pgfailover] The old primary may have writes the new one never saw, so it must be rewound or rebuilt, never simply restarted. A successful `pg_rewind` leaves the target directory analogous to a base backup of the source, so the divergent changes are overwritten and no longer recoverable from it.[^rewind] Before rewinding, capture that divergent history, including the old primary's WAL past the divergence point, so the lost acknowledged writes can be reconciled by hand or by application logic. Effects that left the database, such as payments or emails triggered by those writes, may remain in the world even though the rows are gone, and need their own reconciliation.

A **failover drill** triggers the real mechanism on a schedule, with defined stop conditions. It is the only way to find that a runbook is stale, that a credential in the standby region expired, or that capacity there is too small. Regular planned switchovers also test the failover path.[^pgfailover] Measure detection time, time to accept writes, time until clients are healthy, and data lost, and compare them to your stated targets. Pair this with [backups and restore drills](/system/learn/backups-and-restore-drills/), since failover does not help when the data itself is damaged.

<details class="knowledge-check">
<summary>A standby is promoted and a monitoring system also messages the old primary to shut down. Why is that not sufficient, and what is?</summary>

The message can be lost, delayed, or ignored by an isolated or paused node, which may keep accepting writes, and a demotion request is not a fence. Get confirmed exclusion before the new primary admits writes: cut power, network, or storage access, or have a shared resource reject lower fencing tokens once the higher one is installed; any one reliable mechanism can do. Then verify by testing a stale write.

</details>

**Takeaway:** failover is detection, election, and confirmed exclusion of the old leader before the new one takes writes, with data loss measured rather than assumed and the old node's divergent history captured before it is rewound. Rehearse it, because only a drill shows how much you really lose and how long it takes.

## References

[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (O'Reilly, 2026), "Handling Node Outages" and failover, printed pp. 204-205 (PDF pp. 228-229). Failover steps; timeouts as detection; choosing the most up-to-date replica; the old leader believing it is still leader; discarded unreplicated writes under asynchronous replication; the GitHub incident; split brain. Fencing tokens as increasing numbers whose highest value the resource remembers, printed pp. 375-376 (PDF pp. 399-400). DDIA PDF offset is printed plus 24.
[^ddia3]: Kleppmann and Riccomini, Designing Data-Intensive Applications, 2nd ed., printed pp. 375-376 (PDF pp. 399-400). A client holding an expired lease may still act, which is why the resource must check the token. This lesson's statement that lease expiry alone is not exclusion follows from that passage.
[^petrov]: Alex Petrov, Database Internals (O'Reilly, 2019), failure detection, printed p. 199 (PDF p. 219; Petrov PDF offset is printed plus 20). Failure detectors report suspicion, not certainty, of a crash.
[^pgfailover]: PostgreSQL Global Development Group, ["Failover"](https://www.postgresql.org/docs/current/warm-standby-failover.html), PostgreSQL current documentation, read as fetched. External detection of primary failure; the need to tell the old primary it is no longer primary (STONITH) to avoid both acting as primary; witness servers; the degenerate state after failover; `pg_rewind`; planned switchovers testing the mechanism. The page banner also showed a release-candidate notice for the next version. The alternatives framing of power, network, and storage fencing, the token-installation and shared-resource limits, and the divergent-history capture advice are this lesson's own reasoning.
[^rewind]: PostgreSQL, ["pg_rewind"](https://www.postgresql.org/docs/current/app-pgrewind.html), read as fetched. Synchronizes a cluster with another copy after timelines diverge; after a successful rewind the target directory is analogous to a base backup of the source; the target needs WAL back to the point of divergence.
