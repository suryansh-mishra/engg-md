---
title: "Failover and split brain"
subtitle: "Promote a follower when the leader fails, without losing acknowledged writes or ending up with two leaders."
description: "The steps of leader failover, why failure detection is only a guess, how asynchronous replication loses acknowledged writes, and how excluding old leaders and fencing tokens limit a stale leader."
readingTime: "7 min"
---

Failover replaces a failed leader by promoting a follower. It sounds mechanical, but each step rests on a guess: that the leader is really gone, that the chosen follower is current enough, and that the old leader will stay out of the way.

## The three steps

Automatic failover typically involves determining that the leader failed, choosing a new leader, and reconfiguring the system so clients and followers use it. If the old leader returns believing it is still the leader, the system must make it recognize the new one.[^ddia-failover]

**Detecting failure.** There is no foolproof way to tell what happened. Most systems use a timeout, such as 30 seconds, after which a silent node is assumed dead, but it may be crashed, slow, or merely unreachable, and no perfect failure detector exists.[^ddia-failover][^vitillo-fd] A long timeout prolongs the outage. A short one can promote during a load spike or network glitch, making a struggling system worse.[^ddia-failover]

**Choosing a leader.** The best candidate is usually the follower with the most up-to-date changes. With asynchronous replication, pick the one with the highest log position; with synchronous or semisynchronous replication, pick the follower the old leader waited for.[^ddia-failover-split] A position is not an election, though: getting the nodes to agree on one new leader is a consensus problem, and the candidate must be eligible, meaning it follows the old leader's write history.[^ddia-failover]

## A worked example

Assumptions: positions are log positions, and writes 119 and 120 never left the old leader's host. The old leader has acknowledged writes through 120. Follower 1 has durably received through 118 but replayed only through 116. Follower 2 has received and replayed through 117. Comparing replayed positions would pick follower 2 and drop write 118. Comparing received positions picks follower 1, which replays the log it already holds before promotion. PostgreSQL exposes these as separate values (`pg_last_wal_receive_lsn` and `pg_last_wal_replay_lsn`) and restores available WAL before failover.[^pg-standby]

The leader stops responding. After the timeout, follower 1 is promoted at epoch 8, a number that increases with every leadership change. Writes 119 and 120 were acknowledged to clients and durable on the old host's disk, but the cluster did not retain them, so the new leader lacks them. The usual outcome is that they are discarded when the old leader rejoins: writes believed committed did not survive the failover.[^ddia-failover]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/failover-timeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/failover-timeline.svg" width="960" height="540" loading="lazy" alt="A four-stage grid for an old leader, two followers, and a protected resource. Before: the leader acknowledged through 120, follower 1 received 118 and replayed 116, follower 2 received and replayed 117, and the resource has seen epoch 7. After the timeout, follower 1 replays 117 to 118 and is promoted at epoch 8, and its first epoch 8 write installs epoch 8 at the resource. When the old leader returns, its epoch 7 write to the resource is rejected, but the epoch check does not stop the old database writing its own disk. Writes 119 and 120 are lost." />
  </a>
  <figcaption>Promotion drops writes that never left the old host; an epoch check guards only the resource that performs it.</figcaption>
</figure>

Discarding can be worse than data loss when other systems depend on the database. DDIA describes a promoted follower whose autoincrement counter lagged, reusing primary keys that a separate cache store also used, which left the two inconsistent.[^ddia-failover]

## Split brain and fencing

Suppose the old leader was only paused, not dead. It resumes believing it leads, and clients that can still reach it keep sending writes, such as write 121. Two nodes believe they are leader: split brain. If both accept writes with no conflict resolution, data is likely to be lost or corrupted.[^ddia-failover]

Guarding against this takes two different protections:

- **Exclude the old leader.** Before the new leader accepts writes, make sure the old one cannot make progress. In a consensus-based database, the old leader cannot acknowledge a write as committed without a valid majority of durable acknowledgments, and the protocol's terms and log rules stop a stale majority from advancing, even if the old leader has not yet heard that it was replaced or voted out. An independently accepting, asynchronously replicated primary has no such protection: it must actually be isolated, by cutting off its network, storage access, or power (STONITH). Notifying it of the election is not enough. Isolation alone is weak: DDIA notes it does not stop delayed requests, nodes may shut each other down, and it can come too late.[^ddia-fence]
- **Fence shared resources.** A **fencing token** is a number that grows each time leadership or a lease is granted. The leader attaches it to its writes to a separate protected resource, which remembers the highest token seen and rejects lower ones. In the diagram, the resource accepts epoch 8 and then rejects write 121 at epoch 7.[^ddia-fence][^vitillo-lease]

The check protects only the resource that performs it. Two independent database disks are not a shared fenced store, so an epoch check cannot stop the old primary from writing to its own disk; exclusion has to come first. A check made only by the old leader before writing is not enough, since it can pause just after checking.[^vitillo-lease]

Fencing has limits:

- The resource must actually check tokens. If it cannot, you must design for occasionally having two leaders. Vitillo notes that two leaders performing the *same* idempotent operation do no harm, but idempotence only deduplicates one operation. It does not reconcile different competing writes from two leaders. There is no generic substitute for fencing.[^vitillo-lease]
- A lease with an expiry decides who may lead, but it does not by itself make external side effects, such as an email already sent, transactional.

## Choosing a policy

Because of these hazards, some teams prefer manual failover even when automation exists.[^ddia-failover-split] Automate when your recovery objective demands it and you can test detection thresholds, candidate selection, and exclusion and fencing; otherwise a human in the loop trades slower recovery for fewer surprising promotions.

<details class="knowledge-check">
<summary>The timeout is cut from 30 s to 3 s. What improves, what worsens, and does this remove split brain?</summary>

Recovery after a real crash is faster. False promotions during load spikes or network delays become more likely. It does not remove split brain; a promoted-too-early or merely paused leader is still possible, so excluding the old leader and fencing shared resources remain necessary.

</details>

## Take it with you

Failover is a decision under uncertainty. Pick the most current eligible follower by received position, accept that unreplicated acknowledged writes may disappear, exclude old leaders by consensus rules or real isolation (not just notification), and fence shared resources with tokens the receiver checks.

## References

[^ddia-failover]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 6 "Leader failure: Failover," printed pp. 204–205 (PDF pp. 228–229). Supports failover steps, timeout-based detection, discarded writes, the MySQL and Redis key-reuse incident, and split brain.
[^ddia-failover-split]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 6, printed p. 206 (PDF p. 230). Supports timeout trade-offs, fencing, manual failover, and choosing an up-to-date follower.
[^vitillo-fd]: Vitillo, R., *Understanding Distributed Systems* (edition and publisher not verified in the supplied copy), Ch. 7 "Failure detection," printed p. 58 (PDF p. 60, folio visible) for the timeout guess and the impossibility of a perfect failure detector, and the chapter-opening page, PDF p. 59 (no folio visible), for slow versus crashed versus dropped message.
[^vitillo-lease]: Vitillo, *Understanding Distributed Systems*, Ch. 9 "Practical considerations," printed pp. 68–70 (PDF pp. 70–72, folios visible). Supports leases via compare-and-swap with TTL, a stale leader still writing, the insufficiency of a check by the leader itself, fencing tokens checked by the downstream store, and preparing for occasional multiple leaders (same idempotent operation).
[^ddia-fence]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 9 "The Majority Rules" and "Distributed Locks and Leases," printed pp. 372–376 (PDF pp. 396–400). Supports quorum-based decisions (a node cannot decide alone), fencing off zombies, STONITH and its limits, and fencing tokens checked by the storage service.
[^pg-standby]: PostgreSQL documentation (current docs), "26.2" warm standby and "26.2.8. Synchronous Replication." Supports restoring available WAL before failover, the separate receive and replay LSN functions, and failing over to the best candidate when the primary is isolated from the remaining standbys. https://www.postgresql.org/docs/current/warm-standby.html
