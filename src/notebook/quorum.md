---
title: "Quorum"
description: "A required set of replicas chosen so the quorums that must meet do overlap; useful, but not the same as linearizability."
---

A quorum is a subset of a fixed set of N replicas whose participation an operation requires, chosen so that the groups that must meet do overlap. With majority quorums, any two majorities share a member. A read/write quorum family needs only that every read quorum meets every write quorum: with R reads and W writes over N replicas, W + R > N suffices, and R = 1 with W = N is valid even though two reads can be disjoint. Overlap guarantees only that a read set includes a replica that took part in an acknowledged write; it does not say which value to return, which needs versions or an ordering, and it assumes replicas are a fixed set, not a sloppy quorum on stand-in nodes.[^dynamo] Intersection alone is not linearizability: concurrent writes, partial failures, and delayed repair can still expose stale reads.[^ddia] Raft adds terms and an election restriction on top of majority overlap.[^raft] The pitfall is concluding "R + W > N means strongly consistent". See [consensus and quorums](/system/learn/consensus-and-quorums/) and [consistency](/notebook/consistency/).

[^dynamo]: G. DeCandia et al., ["Dynamo: Amazon's Highly Available Key-value Store"](https://www.allthingsdistributed.com/files/amazon-dynamo-sosp2007.pdf), SOSP 2007, §4.5 (R + W > N) and §4.6 (sloppy quorum, hinted handoff).
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 10, "Linearizability" and leaderless replication, printed pp. 412-413 (PDF pp. 436-437): with w + r > n, linearizability is not guaranteed.
[^raft]: D. Ongaro and J. Ousterhout, ["In Search of an Understandable Consensus Algorithm"](https://raft.github.io/raft.pdf), §5.4.1 (election restriction).
