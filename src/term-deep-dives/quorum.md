---
title: "Quorum"
description: "Work out which read and write sets must meet, why a shared replica still needs versions, and how a partial write or a sloppy quorum breaks the usual R + W > N argument."
readingTime: "8 min"
---

A quorum is useful because it turns "enough replicas" into a checkable property: *every set that must meet does meet.* Everything else in this page is about what that property does not give you.

## What the arithmetic buys

Take N replicas. Writes wait for W of them and reads ask R of them. Every read set intersects every write set exactly when R + W > N, which the program below checks by brute force for every N up to 5. The condition is about sets, not about majorities. R = 1 with W = N is a valid family, because any single replica was in the write. W = 2 of 3 with R = 1 is not, since a read can land on the one replica that missed the write.[^deep-quorum-dynamo] Two reads, or two writes, may be disjoint in a valid family. The only requirement is the pairs that must meet.

Overlap is also a narrow promise. It says the read set contains **at least one replica that took part in an acknowledged write**. It does not say which answer is newest. The reader still has to compare versions and return the highest, and that only works if versions come from a durable order.[^deep-quorum-ddia-overlap] The program shows the failure: with {A: v1, B: v2, C: v2}, reading {A, B} returns v2 by version, but "take the first answer" returns v1.

## Where "R + W > N" stops

```python
replicas = {"A": (2, "new"), "B": (1, "old"), "C": (1, "old")}
first = read(replicas, {"A", "B"})
second = read(replicas, {"B", "C"})
assert first == (2, "new") and second == (1, "old")
```

This is N = 3, W = 2, R = 2, so R + W > N. But the write never reached two replicas; it reached one, and then the writer crashed. Nothing was acknowledged, so overlap promises nothing about it. Reader 1 asks {A, B} and sees the new value; reader 2 asks {B, C} afterward and sees the old one. The value was seen and then unseen, so the history is not linearizable.[^deep-quorum-ddia-lin] Writing back before replying removes the regression in this model: the reader installs the winning version on a **write-sized** set (here {A, B}), guarded so that no replica takes an older version over a newer one, and only then returns it. After that, {B, C} also sees v2. The write-back set must be W-sized, not R-sized: R + W > N does not imply R + R > N, and with N = 5, R = 2, W = 4 two reads can be disjoint. The program checks that case: repair on a 2-replica read set still lets {C, D} return v1, while a version-guarded write-back to 4 replicas leaves every 2-replica read set with v2 or newer. This fixes the illustrated model, not a complete protocol. Concurrent writers, lost messages, and replicas that fail during the write-back need ordering and retry rules that the model leaves out. Without a write-back or an ordered log, an unfinished write is left in a limbo that reads expose.

<figure class="lesson-figure">
  <a href="/images/terms/quorum.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/quorum.svg" width="960" height="440" loading="lazy" alt="Top: replica A holds version 2 while B and C hold version 1; a read of A and B sees version 2, then a later read of B and C sees version 1. Bottom: a write acknowledged on A and a stand-in D, and a read of B and C that misses both." /></a>
  <figcaption>Two ways overlap can be missing or misleading: a partial write seen and then unseen, and a sloppy write acknowledged on replicas the reader never asks.</figcaption>
</figure>

## Sloppy quorums break the premise

The arithmetic assumes the W replicas that acknowledged are among the N owners. A sloppy quorum lets stand-in nodes count when owners are unreachable, and later hands the data back ("hinted handoff").[^deep-quorum-dynamo-sloppy] In the figure, the write is acknowledged on A and a stand-in D. A reader asking {B, C} touches no replica that has v2 and returns v1. The formula says 2 + 2 > 3, but the sets that must meet are disjoint, so the premise is false. Handoff later repairs the owners (the program shows {B, C} returning v2 afterward). Until then, the quorum is not giving the guarantee you quoted.

```text
checked N<=5: every read set meets every write set exactly when R + W > N
overlap needs versions: by version (2, 'new') first answer (1, 'old')
partial write: read {A,B} -> (2, 'new') then read {B,C} -> (1, 'old')
N=5, R=2, W=4: reads can be disjoint: True
after write-back to {A,B}: read {B,C} -> (2, 'new')
N=5 R=2: R-sized repair, read {C,D} -> (1, 'old') | W=4 write-back, every read set >= v2: True
sloppy quorum: write acked on ['A', 'D'] read {B,C} -> (1, 'old')
after handoff to B: read {B,C} -> (2, 'new')
```

[quorum.py](/examples/terms/quorum.py) is a deterministic simulation over fixed replica dictionaries. It is not Dynamo, Cassandra, or Raft, and it does not model networks, concurrency, or time.

| Situation | Sets that must meet | Overlap holds? | Linearizable on its own? |
|---|---|---|---|
| Fixed owners, W + R > N, acked write | Read and write sets | Yes | No: needs versions and write-back or an ordered log |
| Partial write that never acked | None promised | Not applicable | No: reads can go backward |
| Sloppy quorum before handoff | Owners vs stand-ins | No | No |
| Majority quorum with terms (Raft) | Majorities plus election rule | Yes | Part of the protocol's design[^deep-quorum-raft] |

Majorities are one way to get overlap. Consensus protocols add more: terms, a log order, and a rule that only a candidate with an up-to-date log can win, so overlap yields a single agreed history. See [consensus and quorums](/system/learn/consensus-and-quorums/) for the mechanism and [Amazon Dynamo](/system/learn/case-amazon-dynamo/) for the leaderless side. For the guarantees being claimed, see [consistency](/notebook/consistency/).

<details class="knowledge-check">
<summary>A store with N = 5 uses W = 3 and R = 3 under fixed membership. A writer crashes after writing a new version to one replica. Can two later reads, in sequence, return the new value and then the old one?</summary>

Yes. The write was never acknowledged on W = 3 replicas, so overlap promises nothing for it. A first read set that includes that one replica returns the new version; a later read set of three that avoids it returns the old one. Linearizability would also need reads never to go backward. Once a completed read has returned the new version, it cannot be abandoned: before replying, that read must write it back, version-guarded, to a W-sized set (here 3 replicas) so every later 3-replica read meets a copy, or the system must use an ordered log. A write that no read has exposed can still be completed or discarded.

</details>

## Takeaway

A quorum guarantees that required sets share a replica. Choosing the right value needs versions, exposed writes need a W-sized write-back or a log, and stand-in nodes can quietly remove the overlap. "R + W > N" is a necessary ingredient of a stronger guarantee, not the guarantee.

## References

[^deep-quorum-dynamo]: G. DeCandia et al., ["Dynamo: Amazon's Highly Available Key-value Store"](https://www.allthingsdistributed.com/files/amazon-dynamo-sosp2007.pdf), SOSP 2007, §4.5. Supports R + W > N as the overlap condition and that R and W are tunable. The R = 1, W = N case and the brute-force check are this page's own derivation.
[^deep-quorum-dynamo-sloppy]: Same paper, §4.6, "Handling Failures: Hinted Handoff." Supports sloppy quorums using other nodes when owners are unreachable, with later handoff to the owners.
[^deep-quorum-ddia-overlap]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (2026), ch. 6, printed pp. 231–232 (PDF pp. 255–256), previously verified for the existing lessons. Supports quorum overlap and the need to resolve versions among the replies; this author did not re-read the book for this page.
[^deep-quorum-ddia-lin]: Same book, ch. 10, printed pp. 412–413 (PDF pp. 436–437). Supports that w + r > n does not by itself guarantee linearizability, including the problem of a partially complete write.
[^deep-quorum-raft]: D. Ongaro and J. Ousterhout, ["In Search of an Understandable Consensus Algorithm"](https://raft.github.io/raft.pdf), §5.4.1, "Election restriction." Supports a candidate needing an up-to-date log, so that a leader holds every committed entry.
