---
title: "Replication, partitioning, and coordination"
subtitle: "etcd and Raft keep a small amount of critical state agreed on by a majority, which is a different job from spreading data over many machines, and a lease alone still cannot stop a paused holder."
description: "Why a consensus store exists, how Raft quorums, membership changes, linearizable reads and etcd leases work, why replication is not sharding, and why a lock needs a fencing token checked by the resource, with a runnable fencing simulation."
readingTime: "12 min"
---

A coordination store answers questions that must have **one answer**: who is the leader, which configuration is current, does this name exist. **etcd** is a strongly consistent key-value store built on the **Raft** consensus algorithm, and its documentation names leader election, distributed locks and machine liveness as typical uses; Kubernetes keeps cluster state in it.[^et-why] It is deliberately small and slow to scale out. If the data is large or hot, a consensus store is the wrong place for it.

Version note: etcd pages were read at `etcd.io/docs/latest` (some pages show a "last modified" date in 2026 and mention v3.7). The Raft algorithm claims are from the Raft paper. Anything under "This study's synthesis" is interpretation, and the simulation below is the author's own toy, not an etcd measurement.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/domain-etcd-raft-fencing.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/domain-etcd-raft-fencing.svg" width="960" height="540" loading="lazy" alt="Left: a five-member cluster split into a three-member majority that can commit and a two-member minority that cannot. Right: client A holds a lease with token 1, pauses, and later writes to storage; client B has token 2; the storage accepts token 2 and rejects the older token 1."/>
  </a>
  <figcaption>Left, quorum: only the side with a majority commits. Right, fencing: the resource, not the lease service, rejects the stale holder by its token.</figcaption>
</figure>

## Replication is not sharding

**Replication** keeps copies of the *same* data on several members so the data survives failures. **Sharding** splits *different* data across members so total capacity and throughput grow. They solve different, complementary problems, and a Raft group is replication only. Every member holds the whole keyspace, and a write must reach a majority, so adding members can raise fault tolerance up to a point and lowers write speed. The etcd FAQ says a cluster should probably have no more than seven members and that larger clusters hurt write performance because data must be replicated to more machines.[^et-faq] etcd also documents a default storage limit of 2 GiB, with 8 GiB suggested as a maximum, which is a reminder that it is a state store, not a database for bulk data.[^et-limits]

To scale beyond one group you partition the key space across many groups, each its own replicated unit. That is a separate design problem with its own failure modes, covered in [Replication and the log](/system/learn/replication-and-the-log/) and [Partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/).

## Quorums: why majorities, why odd sizes

In Raft as etcd uses it, a **quorum** is a majority: floor(n/2) + 1 members (other quorum systems define quorums differently). Any two majorities of the same group share at least one member, and that shared member is what carries knowledge from one decision to the next. The FAQ draws the practical consequence: an odd size is better, because adding a member to an odd-sized cluster does not improve failure tolerance.[^et-faq] The arithmetic, which is this study's own summary of that rule:

| Members | Quorum | Failures tolerated |
| --- | --- | --- |
| 3 | 2 | 1 |
| 4 | 3 | 1 |
| 5 | 3 | 2 |
| 7 | 4 | 3 |

Four members tolerate no more failures than three but need a larger quorum, so the fourth member adds acknowledgements without raising the failure tolerance (it can still help in other ways, such as spreading read load, so weigh it against that cost). During a partition, only the side holding a majority can elect a leader and commit; the minority side's leader steps down. etcd's failure documentation states that there is no split brain *within the cluster* because membership changes are approved by the current majority, and that when a majority of members is lost the cluster cannot accept writes until a majority returns.[^et-failures] Note the scope: this is about the consensus group's own state, not about every client that believed it was the leader a moment ago. That gap is the next section but one.

A newly elected Raft leader has a subtle rule. It cannot decide that an entry from an *earlier* term is committed merely because that entry is stored on a majority; it commits an entry from its own term, which then commits the earlier ones with it. The paper explains why with a scenario where such an entry can still be overwritten.[^rf-commit] You will not write this rule, but knowing it exists explains why a new leader begins by appending something of its own.

## Membership changes

Changing the member set is dangerous because the old and new configurations could each form a majority at the same time. The Raft paper's answer, **joint consensus**, requires agreement from a majority of the old *and* the new configuration during the transition, and it has each server use the latest configuration in its log whether or not it is committed. The paper shows that switching directly is unsafe because two disjoint majorities could exist.[^rf-config]

etcd's runtime configuration guide describes the operational side, and it is a simpler procedure than the paper's: a quorum must be available before a reconfiguration, and changes are made one member at a time, so this study does not claim etcd's documented procedure is the paper's joint consensus. A failed member that is not replaced reduces the cluster's failure tolerance.[^et-runtime] Its **learner** design adds a safety step: a learner member receives the log but does not vote and rejects client reads and writes, and it is promoted only after it has caught up. The design page motivates this with a new member that has an empty log and can overload the leader or cause an availability problem if it is counted toward quorum too early.[^et-learner] The point to carry away is that adding capacity to a replicated group is itself a consensus decision with its own failure window.

## Linearizable reads, and what a stale read costs

A **linearizable** read behaves as if it happened at one instant between the request and the response, so it never returns something older than a write that already completed. This is a property of a *single object* and real time. **Serializable** is a different word with a different meaning, a property of whole *transactions* being equivalent to some serial order; the two are often confused, and [Consistency models](/system/learn/consistency-models/) separates them.

etcd's guarantee page says reads are linearizable by default (and describes the overall guarantee as strict serializability for the key-value operations), while a read can be configured as `serializable`, which may return stale data in exchange for being answered by one member without confirmation from the quorum.[^et-guarantees] The Raft paper explains why the cheap read is not automatically safe. A leader that has just been deposed may not know it, so for a linearizable read the leader must have committed an entry in its own term and must exchange heartbeats with a majority before answering. Leases for reads depend on bounded clock error.[^rf-clients]

This study's synthesis: a stale read is a *choice with a price tag*. Use the default for decisions where freshness matters, and serializable reads for dashboards and caches where staleness is acceptable. Even a default read of "am I still the owner" is only true as of that read: it cannot authorize an external effect that happens later, because ownership can change in between. To act safely, put the ownership condition in the same transaction as the write that matters, or have the resource check a fencing token (below). Also note the guarantee page's caveats: the watch API is not covered by the same linearizability claim, and an operation that times out is *uncertain*. The client does not know whether it was applied.[^et-guarantees]

## Unknown outcomes: retry needs identity

The Raft paper says a client that times out after a leader crash may retry, which can execute the command twice unless commands carry unique serial numbers that the state machine uses to deduplicate.[^rf-clients] In etcd, the revision is a single increasing logical clock for the store, and a transaction that changes several keys gets one revision. Transactions that compare the value or revision you expect make a retried write conditional rather than blind.[^et-guarantees] That is not a dedup ledger: a value comparison can succeed by coincidence if the value went from X to Y and back to X (an ABA problem), and after intervening writes a retry cannot tell whether its own earlier attempt was applied. If you need that answer, store a unique request ID and result, or compare a revision, in the same transaction. See [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) for the general pattern.

## Leases, locks, and why a lease is not enough

An etcd **lease** has a time to live; keys attached to it are deleted when it expires or is revoked, and the client keeps it alive with keep-alive messages.[^et-api] Expiry follows time, so a client that stalls (a long garbage-collection pause, a suspended VM, a delayed packet) can continue to believe it holds a lease that the service already gave to someone else. The documented lock service says the lock is held until unlock or lease expiry, and that the returned key can be used in transactions to ensure updates happen only while holding ownership.[^et-lock]

Martin Kleppmann's article on distributed locking explains the hole precisely: checking the lock and then writing is not atomic, so a pause between the check and the write lets a former holder write after a new holder has started. The remedy is a **fencing token**, a number that increases with every grant. The lock service hands it to the holder, the holder sends it with every write, and the *resource* remembers the highest token it has accepted and rejects lower ones.[^kl-fencing] The resource's check, its update, and the new highest token must be atomic and durable together.

The simulation `domain-etcd-fencing.py` runs exactly that scenario with logical ticks instead of real time.[^ex-fence] Client A gets token 1 with a lease of 10 ticks and stalls. At tick 11 the lease has lapsed and B gets token 2 and writes. Then A wakes up and writes.

```text
fencing=False
  accept B token=2 value='written-by-B'
  accept A token=1 value='stale-write-by-A'
  final value: 'stale-write-by-A'

fencing=True
  accept B token=2 value='written-by-B'
  reject A token=1 (highest=2)
  final value: 'written-by-B'

fencing=True, A's write arrives before B has contacted the storage
  accept A token=1 value='stale-write-by-A'
  final value: 'stale-write-by-A'
```

Without a check, the stale holder's write wins. With a check, A is refused only after B's higher token has been installed at the resource. If A's write reaches the resource first (the last run), the resource has seen no higher token and accepts it: fencing rejects the old token after the newer epoch is installed, it does not by itself reject every expired lease before the new owner makes contact. The lease service cannot prevent A's late write either, because A's write never goes through it.

This study's synthesis, not an etcd statement: etcd's revision numbers increase, so the revision at which a lock key was created is a candidate token, and the lock documentation's suggestion to use the key in transactions is the mechanism for stores that can evaluate such a condition. Tokens must stay monotonic and never be reused. A snapshot restore starts a new logical cluster, and the etcd recovery page says clients may see revisions go back, offering `--bump-revision` so revisions do not decrease; a restored or recreated lock service therefore needs an explicit epoch or a bump, not blind reuse of create revisions.[^et-recovery] A resource that cannot compare tokens (an arbitrary file system, a third-party API) cannot be fenced this way; it needs some other safe atomic admission, such as serializing all writes through one component that checks ownership, and without one the lock is only an efficiency hint. Kleppmann makes the related point that Redlock has no facility for generating such a token.[^kl-fencing] Related: [Leases and fencing tokens](/system/learn/leases-and-fencing-tokens/) and [Failover and split brain](/system/learn/failover-and-split-brain/).

## Failure and tuning limits

- **Lost majority.** The cluster cannot accept writes until a majority returns; if a majority is permanently gone, an operator must run disaster recovery. When a leader is elected, etcd extends lease timeouts so server-side unavailability does not expire leases.[^et-failures]
- **Timeouts are tuned to latency.** The heartbeat interval and election timeout need adjusting across data centres or on slow disks, since both network and disk latency count toward the timeouts. Too short and you get spurious elections, too long and recovery is slow.[^et-tuning]
- **Leader change is visible.** The guarantees page warns that etcd may abort operations on leader election without telling clients, so every client needs deadlines and conditional writes.[^et-guarantees]
- **Not a scale-out store.** Writes go through one leader, and the size limits above apply.

## What to inspect

Which member is the leader and how often it changes; commit and apply latency and disk sync latency on members; the member list including learners and their catch-up; the revision of keys you use as owners; and in your application, whether every protected write carries a token or a conditional check.

<details class="knowledge-check">
<summary>A five-member cluster splits 3+2. A client talking to the 2-side asks for a `serializable` read, and another asks for a default read. What does each get, and what does a client with a lapsed lease do if the storage ignores tokens?</summary>

The 3-side keeps a quorum and a leader, so it commits writes. The 2-side cannot commit. The default (linearizable) read on the 2-side cannot be confirmed by a majority, so it should fail or time out rather than answer. The `serializable` read may be answered from that member's local state, which may be stale. A client whose lease lapsed during the split can still send a write to a storage system that does not check tokens, and it will be accepted: the lease has no authority over the resource. If the new owner B has already been granted token 2 and its write has registered that token at the storage, a fencing check rejects A's token 1; if A's write arrives before the storage has seen token 2, it is still accepted.

</details>

## Reading sequence

1. etcd, [API guarantees](https://etcd.io/docs/latest/learning/api_guarantees/), the whole page: linearizability, serializable reads, revision, the "operation completed" caveat, leader-election aborts.
2. Raft paper, [In Search of an Understandable Consensus Algorithm](https://raft.github.io/raft.pdf), §5.4.2 on committing old-term entries, §6 on membership, §8 on clients and read-only operations.
3. etcd, [runtime reconfiguration](https://etcd.io/docs/latest/op-guide/runtime-configuration/) and the [learner design](https://etcd.io/docs/latest/learning/design-learner/).
4. etcd, [FAQ](https://etcd.io/docs/latest/faq/) on cluster size and [failure modes](https://etcd.io/docs/latest/op-guide/failures/).
5. Martin Kleppmann, [How to do distributed locking](https://martin.kleppmann.com/2016/02/08/how-to-do-distributed-locking.html), the fencing-token section.
6. etcd, [concurrency API reference](https://etcd.io/docs/latest/dev-guide/api_concurrency_reference_v3/) for the lock service.
7. Then the course's [consensus and quorums](/system/learn/consensus-and-quorums/) and [leader election and failure detection](/system/learn/leader-election-and-failure-detection/), and the foundational papers in [Foundational papers](/system/reading/#foundational-papers).

## Take it with you

Consensus keeps a small decision unique across failures; it does not scale data and it does not control a client that has stopped paying attention. Pair every lease with a fencing token that the resource checks atomically (or another safe admission rule), and treat every timeout as unknown.

## References

[^et-why]: etcd documentation, "Why etcd?" and the introduction: typical patterns of leader election, distributed locks and liveness, and Kubernetes storing cluster state in etcd. https://etcd.io/docs/latest/learning/why/
[^et-faq]: etcd documentation, "FAQ": quorum, why odd cluster sizes, the advice of no more than seven members, and write cost of larger clusters. https://etcd.io/docs/latest/faq/ The table is this study's arithmetic from the majority rule.
[^et-limits]: etcd documentation, "System limits": default storage limit of 2 GiB, 8 GiB suggested maximum. https://etcd.io/docs/latest/dev-guide/limit/
[^et-failures]: etcd documentation, "Failure modes": majority failure, network partition and the statement about split brain, leases extended by a new leader. https://etcd.io/docs/latest/op-guide/failures/
[^rf-commit]: Diego Ongaro and John Ousterhout, "In Search of an Understandable Consensus Algorithm", §5.4.2: committing entries from previous terms. https://raft.github.io/raft.pdf
[^rf-config]: Ongaro and Ousterhout, Raft paper §6 "Cluster membership changes": joint consensus, using the latest configuration in the log, and why direct switching is unsafe. https://raft.github.io/raft.pdf
[^et-runtime]: etcd documentation, "Runtime reconfiguration": quorum requirement, one change at a time, effect of failed members. The paper's joint consensus (§6) and etcd's documented procedure are kept separate in the lesson; the etcd/raft library's internals were not read. https://etcd.io/docs/latest/op-guide/runtime-configuration/
[^et-recovery]: etcd documentation, "Disaster recovery" (v3.7 page): a restore creates a new logical cluster with new member and cluster IDs, clients may see revisions go back, and `--bump-revision` (with `--mark-compacted`) keeps revisions from decreasing. How that interacts with a particular lock-token design is this study's synthesis. https://etcd.io/docs/latest/op-guide/recovery/
[^et-learner]: etcd documentation, "Learner": non-voting members, rejected client requests, promotion after catching up, the new-member problem. https://etcd.io/docs/latest/learning/design-learner/
[^et-guarantees]: etcd documentation, "API guarantees": defaults, `serializable` reads, revision as a logical clock, watch, uncertain outcomes after timeouts, leader-election aborts. https://etcd.io/docs/latest/learning/api_guarantees/ The advice on when to use each read is this study's synthesis.
[^rf-clients]: Ongaro and Ousterhout, Raft paper §8 "Client interaction": unique serial numbers for retries, the start-of-term entry and heartbeat round for linearizable reads, lease reads depending on clock error. https://raft.github.io/raft.pdf
[^et-api]: etcd documentation, "etcd API": the Lease API with grant, keep-alive, revoke and key deletion on expiry. https://etcd.io/docs/latest/learning/api/
[^et-lock]: etcd documentation, "Lock service" in the concurrency API reference: held until unlock or lease expiry; key usable in transactions. https://etcd.io/docs/latest/dev-guide/api_concurrency_reference_v3/
[^kl-fencing]: Martin Kleppmann, "How to do distributed locking" (2016-02-08): the pause between check and write, fencing tokens checked by the storage, and the lack of a token in Redlock. https://martin.kleppmann.com/2016/02/08/how-to-do-distributed-locking.html
[^ex-fence]: Author's original simulation, [`domain-etcd-fencing.py`](/examples/engg-reading/domain-etcd-fencing.py), run with Python 3 on the author's machine. It models logical ticks and one storage; it is not etcd code or a measurement.
[^et-tuning]: etcd documentation, "Tuning": heartbeat interval, election timeout, and network and disk latency. https://etcd.io/docs/latest/tuning/
