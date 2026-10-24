---
title: "Case study: Amazon Dynamo"
subtitle: "The 2007 paper trades strict consistency for a write-availability goal, then adds separate mechanisms for each failure it creates."
description: "A reading of the 2007 Dynamo paper: consistent hashing with virtual nodes, vector clocks and application-side merging, sloppy quorums with hinted handoff, Merkle-tree repair, and why none of it is a linearizability guarantee."
readingTime: "11 min"
---

A shopping cart should accept an add or remove even while machines and networks fail. The 2007 Dynamo paper gets there by allowing replicas to diverge, recording how versions are related, and making the application resolve conflicts it cannot avoid.

## What the paper reports

The paper, "Dynamo: Amazon's Highly Available Key-value Store" by DeCandia and colleagues, was presented at SOSP in October 2007. It describes Amazon's internal store, built for services that need only primary-key access, such as carts, session state, and best-seller lists. It is not DynamoDB, the later managed service, and this lesson makes no claim about that product.[^intro]

The requirement driving the design was that a cart should accept additions and removals even amid network and server failures. The paper says replication that coordinates synchronously gives strong consistency but makes data unavailable in some failure cases, so Dynamo chose optimistic replication. Updates propagate in the background, so the store is eventually consistent, conflicts can occur, and the system must decide when and who resolves them. To avoid rejecting a write because of a conflicting update, Dynamo pushes conflict resolution to reads. The paper states this as its target: a store where updates are not turned away because of failures or concurrent writes. The application chooses the policy, for example merging cart versions, or leaves a simple rule such as "last write wins" to the store.[^design] That is a conflict-handling goal. Section "Reads and writes" below shows that a write still needs a minimum number of replica acknowledgements. The paper also says it runs in a single administrative domain with trusted nodes.[^discussion]

## Interface and placement

The interface has two operations. `get(key)` returns either one object or a list of conflicting versions together with a *context*. `put(key, context, object)` writes replicas, and the opaque context carries version metadata. Keys and values are opaque bytes; there is no query language.[^interface]

Placement uses consistent hashing. A key's hash is a position on a ring, and the first node clockwise owns it. Each physical node holds several positions, called *virtual nodes* or tokens, which spreads the load of a failed or added node across many neighbors and lets stronger machines take more tokens. A key is stored on its coordinator and the next N−1 nodes clockwise. The *preference list* for a key holds more than N nodes and skips positions so that it names only distinct physical hosts.[^placement] See [Range, hash, and consistent hashing](/system/learn/range-hash-and-consistent-hashing/) and [Rebalancing and data movement](/system/learn/rebalancing-and-data-movement/).

## Versions: detecting concurrency, not resolving it

Every modification creates a new immutable version. A *vector clock*, a list of (node, counter) pairs, is attached to each version. Compare two clocks A and B in both directions, treating a missing node as counter 0. If A and B are equal, they describe the same causal version. If every counter in A is at most the matching counter in B, and at least one is smaller, A is an ancestor of B and can be dropped. If the same holds with B and A swapped, B is the ancestor and A the descendant. If neither clock is at or below the other, the versions are concurrent, and a read returns both with their clocks so the client can reconcile them and write a merged version. The paper states the ancestor test and says the versions are otherwise in conflict; the two-direction check is our statement of how to apply it.[^versions]

Figure 1 uses an illustrative cart in the paper's notation. One branch removes a pen and another, unaware of that removal, adds a mug. The clocks show the branches are concurrent. They do not say which change should win.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/case-dynamo-cart-versions.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/case-dynamo-cart-versions.svg" width="960" height="540" loading="lazy" alt="Version graph for an illustrative cart. V1 with clock Sx 1 leads to V2 with Sx 2 and cart book and pen. From V2, V3 handled by Sy removes the pen, and V4 handled by Sz adds a mug. They are concurrent. A union merge V5 with clock Sx 3, Sy 1, Sz 1 holds book, pen and mug, so the deleted pen reappears." />
  </a>
  <figcaption>Figure 1. Vector clocks flag concurrent versions. The merge rule is business logic, and a union merge can resurrect a deletion.</figcaption>
</figure>

The paper says merging carts means an "add to cart" is never lost, but deleted items can resurface.[^versions] That is the cost of choosing a union merge. Other merges, for example recording removals explicitly, are possible but are our suggestion, not the paper's design.

Vector clocks can grow when writes are coordinated by nodes outside the top N. Dynamo stores a timestamp with each pair and, once a threshold is reached (the paper's example is 10), drops the oldest pair. The paper notes this can make ancestry impossible to derive exactly, and that the problem had not surfaced in production.[^versions] See [Clocks and causality](/system/learn/clocks-and-causality/).

## Reads and writes: R, W, and the sloppy quorum

Any node may receive a request, and the coordinator is normally the first of the top N in the key's preference list, so a request arriving elsewhere is forwarded. R is the minimum number of replicas that must take part in a successful read and W the minimum for a write. The paper says setting R + W > N yields a quorum-like system, and that R and W are usually below N because latency follows the slowest of the R or W replicas. A put succeeds if W−1 replicas respond in addition to the coordinator's local write. A get collects versions from the highest-ranked reachable nodes, waits for R responses, and returns the causally unrelated versions.[^readwrite]

When nodes are down, Dynamo does not use a strict quorum. Reads and writes go to the first N *healthy* nodes in the preference list, which may include nodes outside the usual replica set. A copy sent to a stand-in carries a hint naming the intended owner. The stand-in keeps it in a separate local store, scans periodically, and delivers it when the owner returns, after which it may delete its copy.[^hinted]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/case-dynamo-sloppy-quorum.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/case-dynamo-sloppy-quorum.svg" width="960" height="540" loading="lazy" alt="Six nodes A to F in ring order. Key K maps to coordinator B. C is unreachable, so B sends the write with a hint for C to E, which acknowledges. The copy to D is still in flight. Later E would hand its copy to C. A box explains that with N 3, R 2 and W 2 a read of C and D can miss the write." />
  </a>
  <figcaption>Figure 2. A sloppy quorum keeps accepting writes, but the nodes that acknowledged a write may not be the nodes a later read contacts.</figcaption>
</figure>

This is where "R + W > N" stops being a proof of anything strong. The overlap argument assumes a fixed replica set. Figure 2 is an illustrative trace, not a reported incident. B and E acknowledge the write while C is down. C then recovers before E hands over its hint, and a later read contacts C and D. Both still hold the old value, so the read can miss a write that was acknowledged; the read does not come from the still-down C. The paper itself calls the arrangement quorum-like and eventually consistent. Treat it as a way to tune latency, durability, and staleness, not as linearizability; see [Consensus and quorums](/system/learn/consensus-and-quorums/), [Replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/), and [Consistency models](/system/learn/consistency-models/).[^petrov]

The setting W = 1 would accept a write as long as any one node durably stored it. The paper says most production services used a higher W for durability.[^hinted]

## Permanent failures and membership

Hinted handoff works when failures are short. If a stand-in is lost before it can return the copy, durability is at risk, so Dynamo adds *anti-entropy*: replicas compare Merkle trees, a hash tree over each key range, and descend only into branches whose hashes differ to find the out-of-sync keys. Each node keeps one tree per key range it hosts. Equal roots mean the compared ranges agree under the hash's assumptions; that is not a proof that the data is correct or authentic. Anti-entropy also needs a surviving source: it can copy a version that still exists on some reachable replica, and cannot recreate a version lost from every copy. The paper says the cost is recomputing trees when ranges change, and points to a refined partitioning scheme in its Section 6.2, which this lesson did not read.[^antientropy]

The paper treats a temporary outage as different from leaving the ring. Outages are often brief, so a suspected failure should not cause rebalancing. An administrator explicitly adds or removes nodes, the change and its issue time are persisted, and a gossip protocol, where each node contacts a random peer every second, spreads the history until the view converges.[^membership]

| Mechanism | Problem it addresses | What it does not give you |
| --- | --- | --- |
| Consistent hashing, virtual nodes | Incremental, even placement | Any ordering of writes |
| Vector clocks | Telling ancestors, descendants, and concurrent versions apart | A business merge rule |
| R and W | Waiting for a tunable number of replicas | Linearizability with changing or sloppy sets |
| Sloppy quorum, hinted handoff | Accepting writes while usual replicas are down | Durability if the stand-in is lost first |
| Merkle-tree anti-entropy | Finding and repairing divergence among surviving copies | A version lost from every copy, immediate convergence, or authenticity |
| Explicit membership, gossip | Membership without a central registry | Instant agreement on the ring |

## Observed, analyzed, and out of scope

The paper reports the mechanisms above. The following is our analysis: Dynamo's structure is the opposite of a single leader that serializes each key. That leader would give one order but could not accept writes on the wrong side of a partition. Dynamo accepts writes and pays with versions, merges, and repair. Neither is universally better; the paper's cart requirement favored accepting writes. Even so, a put succeeds only when W−1 replicas respond besides the coordinator, so the paper's write-availability target is not a promise that every request succeeds.

We read the paper's introduction, design considerations, and architecture sections only. We make no claims about its measured results, tuning experience, or its later sections.

<details class="knowledge-check">
<summary>Two clients modify a cart concurrently: one removes an item, one adds another. The store returns both versions on the next read. What did the vector clocks establish, and what did they leave undecided?</summary>

They established that neither version descends from the other, so both must be kept and shown to the reader. They did not decide whether the removed item stays removed. That is the application's merge rule, and a plain union will bring the item back.

</details>

**Takeaway:** Dynamo's design is a set of separate answers to separate failures. Version clocks detect conflict, merge rules resolve it, sloppy quorums widen which nodes can acknowledge a write, and anti-entropy repairs what the shortcuts leave behind. None of it replaces a consistency model.

## References

PDF positions below are the 1-based pages of the downloaded copy of the paper (16 pages). That copy prints two different page-number sequences, so each position gives the PDF page and the numbers visible on it, not a derived offset.

[^intro]: DeCandia, Hastorun, Jampani, Kakulapati, Lakshman, Pilchin, Sivasubramanian, Vosshall, and Vogels, ["Dynamo: Amazon's Highly Available Key-value Store,"](https://www.allthingsdistributed.com/files/amazon-dynamo-sosp2007.pdf) SOSP '07, October 14–17, 2007. Abstract and Section 1, PDF p. 1 (page shows 195 and 205): Amazon's service-oriented platform, carts and session state as primary-key workloads, the always-on goal, and the use of consistent hashing, versioning, quorum-like replication, and decentralized synchronization.
[^design]: Same paper, Section 2.3 "Design Considerations," PDF pp. 3–4 (pages show 197/207 and 198/208): synchronous replica coordination versus availability, optimistic replication, eventual consistency, resolving conflicts on reads, who resolves, and the always-writeable cart requirement.
[^discussion]: Same paper, Section 3.3 "Discussion," PDF p. 5 (page shows 199 and 209): always-writeable target and a single administrative domain with trusted nodes.
[^interface]: Same paper, Section 4.1 "System Interface," PDF p. 5 (199/209): `get` and `put` with an opaque context, opaque keys and values, and the MD5 key hash.
[^placement]: Same paper, Section 4.2 "Partitioning Algorithm," PDF pp. 5–6 (199/209 and 200/210), and Section 4.3 "Replication," PDF p. 6 (200/210): ring, virtual nodes, N replicas, and the preference list with distinct physical nodes.
[^versions]: Same paper, Section 4.4 "Data Versioning," PDF pp. 6–7 (200/210 and 201/211), including the cart example, syntactic versus semantic reconciliation, the statement that deleted items can resurface, vector clocks, the version-evolution example, and clock truncation with its threshold example of 10.
[^readwrite]: Same paper, Section 4.5 "Execution of get() and put() operations," PDF pp. 7–8 (201/211 and 202/212): coordinator selection, R and W, the R + W > N quorum-like statement, and the put and get procedures.
[^hinted]: Same paper, Section 4.6 "Handling Failures: Hinted Handoff," PDF p. 8 (202/212): sloppy quorum on the first N healthy nodes, hints and the local hint store, the W = 1 option, typical use of a higher W, and multi-datacenter preference lists.
[^antientropy]: Same paper, Section 4.7 "Handling permanent failures: Replica synchronization," PDF p. 8 (202/212): anti-entropy with Merkle trees per key range, and the recomputation cost when ranges change. Section 6.2 was not read.
[^membership]: Same paper, Section 4.8.1 "Ring Membership," PDF p. 8 (202/212): transient outages versus permanent departure, explicit administrator membership changes, persisted history, and gossip each second with a random peer.
[^petrov]: Alex Petrov, *Database Internals* (O'Reilly, 2019), Ch. 11 "Tunable Consistency" and "Quorums," printed pp. 235–236 (PDF pp. 255–256). Supports that R + W > N overlap with a fixed replica set does not by itself ensure monotonic reads or linearizability. This is a general quorum caveat, not part of the Dynamo paper.
