---
title: "Consensus and quorums"
subtitle: "Consensus gets nodes to agree on one outcome; a quorum is the overlap rule that makes it survivable."
description: "Learn what a consensus algorithm promises and assumes, how majority quorums intersect, why quorum reads and writes alone are not linearizable, and why Raft's committed log is not simply 'stored on a majority'."
readingTime: "8 min"
---

Several nodes must agree on one value, or one ordered log, even though some of them may crash and messages may be delayed. Doing this safely is **consensus**. A **quorum** is how many nodes must take part, chosen so that two decisions cannot both proceed without sharing a witness.

## What consensus promises, and assumes

In the usual formulation each node proposes a value and the algorithm decides one of them. It requires uniform agreement (no two nodes decide differently), integrity (no node decides twice), validity (the decided value was proposed by someone), and termination (every node that does not crash eventually decides). Termination is the liveness property; the other three are safety.[^consensus]

The FLP result says that in a fully asynchronous model, with no clocks or timeouts, no deterministic algorithm can guarantee that consensus terminates if even one node may crash. Agreement is not ruled out, and safety need not be sacrificed.[^consensus] Practical algorithms keep safety on every schedule and get termination only when timing is eventually well behaved (partial synchrony). Timeouts alone do not defeat FLP. Raft, for example, needs message delays well below its election timeout to keep a steady leader, plus a live, connected majority.[^raft] A randomized algorithm instead trades "terminates on every schedule" for "terminates with high probability".[^consensus] Paxos, Raft, Viewstamped Replication, and Zab assume crash-recovery faults with stable storage, not Byzantine behavior, and most expose a **replicated log**: an agreed sequence of entries that every node applies in order.[^consensus]

## Quorum arithmetic

With n replicas and a fixed membership, a write waits for w acknowledgments and a read asks r nodes. If w + r > n, any set of r nodes shares at least one node with any set of w nodes.[^quorum] That is set arithmetic about which nodes were contacted, nothing more. A **majority** is more than half of n, for example 3 of 5, and any two majorities overlap. A cluster of 2f + 1 nodes therefore keeps working with up to f failures: 3 nodes tolerate 1, 5 tolerate 2.

## Overlap is not linearizability

A common shortcut says: if w + r > n, reads see the latest write, so the system is linearizable. It is false in general. In the figure, n = 3, w = 3, r = 2, so the quorums overlap. But a write is still in flight when reader A hits the one replica that already has it and returns the new value. Reader B then starts, hits two replicas that do not have it yet, and returns the old value.[^notlin]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable timeline of three replicas and two readers showing a quorum read going backward">
  <a href="/images/lessons/coordination/quorum-not-linearizable.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/coordination/quorum-not-linearizable.svg" width="960" height="540" loading="lazy" alt="Timeline for three replicas R1, R2, R3 and a writer. A write of x=1 reaches R1 first, then R2, then R3, and completes only after all three acknowledge. Reader A reads R1 and R2 and returns 1. Reader B starts after A finished, reads R2 and R3, sees 0 twice, and returns 0. The note says overlap alone does not give linearizability." />
  </a>
  <figcaption>Figure 1. Reader B starts after reader A finishes but sees an older value, although w + r > n.</figcaption>
</figure>

Overlap means the read set includes a node that acknowledged a given write. It does not say that node still holds that write's value if later or concurrent writes have changed it, it does not order a read that is concurrent with a write, and a linearizable compare-and-set cannot be built from plain quorum reads and writes.[^notlin] Algorithms that do give linearizability add a protocol, such as a leader and a replicated log.

## Raft's committed log

Raft elects a leader for a **term**, a numbered period. Clients send commands to the leader, which appends them to its log and replicates them with AppendEntries messages. An entry is **committed**, and safe to apply, once the leader that created it has replicated it on a majority.[^raft]

A newly elected leader cannot infer commitment of an older-term entry from a replica count alone. The Raft paper's Figure 8 shows an older-term entry stored on a majority of servers that can still be overwritten by a later leader. So Raft never commits earlier-term entries by counting replicas. Once an entry from the leader's own term is committed that way, the earlier entries before it are committed indirectly.[^raft] An older entry may in fact already be committed, for example by its original leader, and committed entries are never lost: every later leader's log contains them. The new leader just cannot conclude that from the count.

Reads need care too, because a deposed leader may still answer from its own state. In the Raft dissertation's outline for linearizable reads without logging each one, the leader:[^readindex]

1. has committed an entry from its current term, such as the no-op each leader appends at the start of its term, so it knows the commit index;
2. records that commit index as the read point;
3. confirms it has not been superseded, by a round of heartbeats acknowledged by a majority, sent after the read arrived;
4. waits until its state machine has applied entries through the read point, then answers.

A heartbeat round alone is not enough without steps 1, 2 and 4. A majority round per read is not unavoidable: one round can serve a batch of reads, and a leader lease can replace step 3, but then safety depends on a bound on clock drift, and if the bound is violated the system can return arbitrarily stale data.[^readindex] etcd exposes the choice between linearizable reads, which go through Raft, and serializable reads, which can be stale.[^etcd]

<details class="knowledge-check">
<summary>In a 5-node cluster, a new leader finds an entry from an earlier term on 3 nodes, and it has not yet committed any entry from its own term. Can it conclude from that count that the entry is committed?</summary>

No. Raft does not commit earlier-term entries by counting replicas, and Figure 8 shows such an entry can still be overwritten. That does not mean it is uncommitted: its original leader may already have committed it, and then it is permanent. The new leader learns this safely by committing an entry from its own term, which commits everything before it.

</details>

**Takeaway:** quorums give overlap, consensus gives one agreed order, and neither is automatic linearizability. Raft's commit rule is tied to the leader's term, and linearizable reads need more than a majority heartbeat. Atomic commit across databases is a different problem, covered in [Distributed transactions and two-phase commit](/system/learn/distributed-transactions-and-two-phase-commit/).

## References

[^consensus]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 10, "Consensus" and "The Impossibility of Consensus," printed pp. 426-429 (PDF pp. 450-453), and printed pp. 432-433 and 435-436 (PDF pp. 456-457 and 459-460). The consensus family (Viewstamped Replication, Paxos, Raft, Zab); uniform agreement, integrity, validity, termination; FLP as a result about guaranteed termination for deterministic algorithms in the asynchronous model when a node may crash, with timeouts or randomness making consensus solvable; most systems expose a shared log with epoch or term numbers. The "partial synchrony" label and the "with high probability" wording for randomized algorithms are this lesson's summary of the cited results, not DDIA's wording.
[^quorum]: Kleppmann and Riccomini, DDIA 2nd ed., ch. 6, quorum reads and writes, printed pp. 231-232 (PDF pp. 255-256). n replicas, w write acknowledgments, r read responses; w + r > n means the sets overlap.
[^notlin]: Kleppmann and Riccomini, DDIA 2nd ed., ch. 10, printed pp. 412-413 (PDF pp. 436-437). Dynamo-style quorums are not linearizable even when w + r > n; the figure's n = 3, w = 3, r = 2 race; a linearizable compare-and-set cannot be implemented from quorum reads and writes alone.
[^raft]: Diego Ongaro and John Ousterhout, ["In Search of an Understandable Consensus Algorithm (Extended Version)"](https://raft.github.io/raft.pdf), sections 5.2 to 5.4, 5.6, and Figure 8. Terms; an entry from the leader's current term is committed once stored on a majority; a leader cannot immediately conclude an older-term entry is committed from a majority count, and Figure 8 shows it can still be overwritten; only current-term entries are committed by counting replicas, and earlier ones follow indirectly; Leader Completeness (committed entries are in every later leader's log); the timing requirement broadcastTime much less than electionTimeout much less than MTBF for a steady leader.
[^readindex]: Diego Ongaro, ["Consensus: Bridging Theory and Practice"](https://web.stanford.edu/~ouster/cgi-bin/papers/OngaroPhD.pdf) (Stanford PhD dissertation, 2014), section 6.4, printed pp. 72-74 (PDF pp. 90-92), and the Raft paper, section 8. Read-only queries bypassing the log need a current-term commit (the no-op), a saved readIndex, a majority heartbeat round, and the state machine applied through the readIndex; clock-based lease reads avoid messages but assume bounded clock drift and can return arbitrarily stale data if it is violated.
[^etcd]: etcd, ["API guarantees"](https://etcd.io/docs/v3.5/learning/api_guarantees/), v3.5 documentation, read as fetched. Linearizable reads go through Raft; serializable reads can return stale data. Product behavior may change between versions.
