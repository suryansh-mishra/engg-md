---
title: "Replica lag and read guarantees"
subtitle: "Reads from a follower can be stale, so decide which guarantee each read needs."
description: "How replication lag shows up as read-your-writes, monotonic-read, and consistent-prefix anomalies, which techniques fix each, and why a quorum rule is not a blanket guarantee."
readingTime: "7 min"
---

Reading from an asynchronous follower can return old data. Adding followers to absorb read traffic works only if the application knows which reads can tolerate that staleness and which cannot.

## Why lag exists

In a read-scaling design, writes go to the leader and reads are spread across followers. DDIA says this realistically works only with asynchronous replication, since making every follower synchronous would let one outage block all writes. Synchronous standbys are possible for a small chosen set, at a cost in commit latency and availability. An asynchronous follower may be behind with no fixed limit: normally a fraction of a second, but seconds or minutes near capacity or during network trouble.[^ddia-lag]

## Three anomalies, one example

A user posts a comment. The write goes to the leader; reads go to a random follower. Follower B is behind, and follower A has caught up.

1. The user reloads and reads from B. Their own comment is missing. This violates **read-your-writes**.
2. They reload again, reach A, and see it.
3. They reload once more, reach B, and it vanishes. This violates **monotonic reads**: time appears to go backward.[^ddia-lag-anomalies]

A third anomaly involves several writers. If a question and its answer live on different shards and replicate at different speeds, a reader can see the answer before the question. **Consistent prefix reads** rule that out by showing writes in the order they happened.[^ddia-lag-anomalies]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/replica-lag-reads.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/replica-lag-reads.svg" width="960" height="540" loading="lazy" alt="Three lanes for a leader and two followers on a time axis. Follower B gains the comment last. Read 1 hits B and misses the user's own comment, read 2 hits A and shows it, and read 3 hits B and shows nothing again." />
  </a>
  <figcaption>The same user sees the comment missing, present, then missing, depending on which follower answers.</figcaption>
</figure>

## Fixes, matched to the guarantee

| Guarantee | Meaning | Technique |
| --- | --- | --- |
| Read-your-writes | You see your own updates | Read recently changed data from the leader; or remember the position of your last write and serve only from a replica that has reached it |
| Monotonic reads | Later reads are not older than earlier ones | Route one user to the same replica; on any replacement, require the new replica to have reached at least the last position the user read, and wait or fail rather than silently read older data |
| Consistent prefix | Related writes appear in order | Put causally related writes in one ordered stream (for example, the same shard) and apply that stream in order on every replica |

Sticky routing alone is not enough: when the chosen replica fails and the user is rerouted to an older one, reads go backward. Placing related writes on one shard is likewise not enough without ordered application.[^ddia-lag-anomalies]

The position can be a log sequence number or a clock timestamp, and a clock timestamp makes clock synchronization critical. Position checks also assume the replica applies the same log history and still contains your write; if a failover discarded that write (see the next lesson), a stored position proves nothing. Multiple devices and regions make remembering and routing harder.[^ddia-lag-anomalies] A database with stronger replica guarantees avoids patching them in application code; pretending replication is synchronous when it is asynchronous causes trouble later.[^ddia-lag-fix] PostgreSQL's `remote_apply` is one version: a commit waits until the synchronous standbys named in `synchronous_standby_names` have replayed it. That makes reads fresh on those standbys only, not on an arbitrary load-balanced follower, and a commit may never complete if a required standby fails.[^pg-standby]

## Quorums are not a shortcut

In a leaderless system with N replicas, W write acknowledgments, and R read responses, W + R > N means the replica set that acknowledged a completed write and the set a read contacts share at least one replica, assuming fixed membership.[^petrov-quorum] That is an overlap of sets, not a guarantee about values: the reader must still tell versions apart, and concurrent writes need a conflict rule.[^ddia-quorum]

Interleave a failed write. With N = 3, W = 2, R = 2, version 7 reaches replica 1, then the write fails to reach a second replica and reports failure. Replica 1 keeps version 7, because a write that reached fewer than W replicas is not rolled back. A read of replicas {1, 2} returns version 7; a later read of {2, 3} returns version 6. The overlap condition concerns completed writes, so it was not violated, yet the value alternated.[^petrov-quorum][^ddia-quorum] DDIA lists further edge cases and advises against treating W and R as absolute guarantees; the coordination section's consensus and quorums lessons, not yet written, cover quorum protocols properly. For now, never read "W + R > N" as "linearizable" or as a value guarantee.

<details class="knowledge-check">
<summary>A profile page is read from followers. Which reads must go to the leader, or to a replica at least as new as a stored position?</summary>

Anything the user just changed and expects to see, such as their own profile edit. Other users' profile views can come from any follower. If many things are user-editable, track a position for recent writes instead of sending everything to the leader.

</details>

## Take it with you

Name the guarantee each read needs, route reads to satisfy it, and monitor lag. Do not rely on quorum arithmetic alone.

## References

[^ddia-lag]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 6 "Problems with Replication Lag," printed p. 209 (PDF p. 233). Supports read scaling with followers, the book's statement that it realistically works only with asynchronous replication, eventual consistency, and unbounded lag.
[^ddia-lag-anomalies]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 6, printed pp. 210–214 (PDF pp. 234–238). Supports read-your-writes, monotonic reads, consistent prefix reads, and their techniques including LSN or timestamp tracking.
[^ddia-lag-fix]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 6 "Solutions for Replication Lag," printed pp. 214–215 (PDF pp. 238–239). Supports choosing stronger guarantees rather than pretending replication is synchronous.
[^ddia-quorum]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 6 "Using quorums for reading and writing" and "Understanding the limitations of quorum consistency," printed pp. 231–234 (PDF pp. 255–258). Supports W + R > N overlap, unrolled-back partial writes, and the listed edge cases.
[^petrov-quorum]: Petrov, A., *Database Internals* (O'Reilly, 2019), Ch. 11 "Tunable Consistency" and "Quorums," printed pp. 235–236 (PDF pp. 255–256). Supports R + W > N overlap and that quorum reads do not guarantee monotonicity with incomplete writes.
[^pg-standby]: PostgreSQL documentation (current docs), "26.2.8. Synchronous Replication." Supports `remote_apply` waiting for the named synchronous standbys to replay a commit, the "simple cases" causal-consistency remark, and commits possibly never completing if a synchronous standby crashes. https://www.postgresql.org/docs/current/warm-standby.html
