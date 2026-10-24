---
title: "Gossip, discovery, and the control plane"
subtitle: "Cluster-wide facts can live in a small consistent store or spread by gossip, and the two fail in different ways."
description: "Learn how gossip spreads membership news with probabilistic convergence, why service discovery often tolerates stale data, and when control-plane metadata needs a consensus-backed store."
readingTime: "7 min"
---

A cluster needs shared facts: which nodes are alive, where a service runs, which node leads a shard. There are two broad ways to spread them. Ask a small, strongly consistent store, which gives a trustworthy answer or none, or let nodes pass the news to each other, which keeps answering but only converges probabilistically.

## Gossip: random peers, repeated rounds

In **gossip**, each node periodically picks a few random peers (the **fanout**, a configurable number) and exchanges recent information with them. A node that learns something new passes it on in later rounds. Petrov borrows epidemic terms: a node holding an update to spread is *infective*, one that has not seen it is *susceptible*, and one that has stopped relaying is *removed*. Nodes stop after losing interest, for example after receiving the same news enough times.[^petrov-gossip]

<figure class="lesson-figure" tabindex="0" aria-label="Table showing one possible gossip run across eight nodes">
  <a href="/images/lessons/coordination/gossip-spread-rounds.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/coordination/gossip-spread-rounds.svg" width="960" height="540" loading="lazy" alt="Table with one row per round and one column per node, A to H. Round 0: only A has the update. Round 1: C learns it from A, 2 nodes know it. Round 2: F and B learn it, 4 nodes know it. Round 3: D, G and E learn it, while C's message to F is a duplicate, so 7 nodes know it. Round 4: H learns it from D, so all 8 know it. Messages sent in each round are listed beside each row." />
  </a>
  <figcaption>Figure 1. One possible run with fanout 1. Which peers are chosen is random, so another run would differ.</figcaption>
</figure>

In the run above, the count grows 1, 2, 4, 7, 8. Perfect doubling would finish in three rounds, but in round 3 node C picked F, which already knew, so one message was wasted, and H was left until round 4. That waste is **redundancy**, and Petrov says it is crucial to how gossip works: random choice means overlap, and overlap is what lets the news survive lost messages. Gossip is often praised for needing about log N rounds for N nodes, at the price of duplicate messages.[^petrov-gossip]

The guarantee is weak and probabilistic. Petrov describes gossip's consistency as *convergent*: nodes are more likely to agree about older events than recent ones. Because messages take random, varied paths, news can still arrive when some links fail, as long as nodes are connected indirectly. Gossip needs no coordinator and no global list of recipients, so it suits clusters where nodes join and leave often.[^petrov-gossip]

## Failure detection feeds membership

Deciding that a node is down is a separate step from telling everyone. SWIM-style detection does not need every node to watch every other. If P1's ping to P2 gets no reply, P1 asks several random members to probe P2 and forward any acknowledgement, which accounts for both direct and indirect reachability.[^petrov-swim] The result is a *suspicion*, not proof, as in [Leader election and failure detection](/system/learn/leader-election-and-failure-detection/). Spreading it is a dissemination problem that gossip can handle.

## Discovery and the control plane

**Service discovery** answers "which addresses serve this service right now?" Instances register their endpoints in a service registry, and callers look them up. ZooKeeper, etcd, and Consul are often used for this, but DDIA calls consensus for discovery "often overkill": discovery generally does not need linearizability, and speed and availability matter more, since without it everything stops. Clients therefore usually cache entries. A client that cannot connect bypasses the cache, retries with the latest value, and updates the cache; entries can also expire through a TTL, as DNS-based discovery does.[^ddia-coord] The stale-entry problem is then handled by retries, as in [Load balancing and health checks](/system/learn/load-balancing-and-health-checks/).

The **control plane** is the part of a system that records and changes cluster-wide decisions, such as configuration, membership, and shard assignments. The **data plane** is the part that serves the actual requests. A coordination service suits the control plane's small, slow-changing facts. DDIA notes it can run on a fixed set of three or five nodes however large the cluster is, and the data is typically things like "this node leads shard 7", changing over minutes or hours, not thousands of times per second.[^ddia-coord] etcd's own documentation describes the trade-off: it stores metadata consistently and fault-tolerantly for systems that will not tolerate split-brain and will sacrifice availability to avoid it.[^etcd]

| | Consensus-backed store | Gossip |
|---|---|---|
| Typical facts | Leader, locks, shard assignments, configuration | Membership news, liveness hints |
| Agreement | Consistent answers through a majority | Probabilistic convergence |
| Without a majority | Cannot make progress | Spreads among reachable nodes, with no agreement guarantee |

Choose by the cost of being wrong. A stale membership entry costs a retry. Two nodes both believing they hold a lock needs a consistent store and [fencing](/system/learn/leases-and-fencing-tokens/).

<details class="knowledge-check">
<summary>Why not store a service's live instance list only in a consensus-backed store and have every request read it?</summary>

A request path that reads it synchronously would stall whenever the store lacks a majority, and discovery rarely needs linearizable reads. Clients can cache the list and refresh it, and a client with a stale entry retries after a failed connection.

</details>

**Takeaway:** Gossip spreads facts by redundant random rounds and gives eventual, probabilistic convergence. Consensus-backed stores give agreement for small, slow-changing control-plane data, and may refuse to answer. Match each fact to the guarantee it needs.

## References

[^petrov-gossip]: Alex Petrov, Database Internals (O'Reilly, 2019), ch. 12 "Gossip Dissemination" and "Gossip Mechanics," printed pp. 250-251 (PDF pp. 270-271). Infective, susceptible, and removed states; fanout; redundancy; loss of interest; convergent consistency; robustness via random paths; spreading in about log N rounds; duplicates as a cost.
[^petrov-swim]: Petrov, Database Internals, ch. 9 "Outsourced Heartbeats," printed pp. 198-199 (PDF pp. 218-219). SWIM probes an unresponsive peer through random members and needs only a subset of peers.
[^ddia-coord]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 10, "Allocating work to nodes" and "Service discovery," printed pp. 439-440 (PDF pp. 463-464). A fixed set of three or five coordination nodes; slow-changing data; discovery often does not need consensus or linearizability; caching, retry, and TTL; ZooKeeper observers.
[^etcd]: etcd v3.5 documentation, "etcd versus other key-value stores," as fetched during authoring. etcd is a consistent key-value store for configuration, service discovery, and coordination; it targets systems that will not tolerate split-brain and sacrifice availability to avoid it. Product behavior may change.
