---
title: "Rebalancing and data movement"
subtitle: "Adding a node means copying data under live traffic, then telling every router who owns what."
description: "How fixed shard counts, hash-range splits, and chunk migration move data between nodes, why rebalancing is risky under load, and how request routing and cutover fit in."
readingTime: "7 min"
---

Rebalancing moves shards between nodes so that load and data stay even after nodes are added, removed, or overloaded. The data copy is slow, traffic keeps arriving while it runs, and every router must eventually agree on the new owner.

## Move whole shards, not keys

A widely used scheme is to create many more shards than nodes up front and assign several to each node. A key maps to a shard by something like `hash(key) % number_of_shards`, and a separate table records which node holds which shard. Adding a node then means reassigning some whole shards to it. The key-to-shard rule never changes, only the shard-to-node table does.[^ddia-fixed]

Take 12 shards on 3 nodes, four each. Adding a fourth node means each node gives up one shard, so 3 of 12 move, a quarter of the data if shards are equal in size. Compare that with 75% of keys remapping under `hash % N` in the previous lesson.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/fixed-shards-rebalance.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/fixed-shards-rebalance.svg" width="960" height="540" loading="lazy" alt="Twelve shards on three nodes, four each, become three each on four nodes after shards s4, s8, and s12 move to the new node." />
  </a>
  <figcaption>Whole shards move; which key lives in which shard does not change.</figcaption>
</figure>

The transfer is not instant, so the old assignment keeps serving reads and writes while data is copied.[^ddia-fixed] The limits are explicit:

- You cannot have more nodes than shards.
- If the original count was wrong, resharding is expensive: it splits every shard and rewrites it, using extra disk space, and some systems cannot do it during writes.
- Shards that are too big make rebalancing and recovery costly; too small adds overhead. Hard to tune when the dataset size varies a lot.[^ddia-fixed]

## Split instead of fixing the count

If the shard count cannot be predicted, hash-range or key-range schemes let shards split when too big or too hot, at the cost of an expensive split. Splitting a hot shard happens exactly when it is least able to afford the work.[^ddia-range-split] MongoDB works this way: data is divided into chunks of shard-key ranges, and a balancer migrates chunks between shards. A shard takes part in only one chunk migration at a time, and range deletion of migrated data can be slow and resource-intensive.[^mongo]

## Automatic or manual?

Automation reduces routine work and lets some cloud databases adapt to load in minutes. But rebalancing is expensive: it reroutes requests and moves a lot of data, which can overload the network or the nodes and hurt other requests. If the system is near maximum write throughput, a shard split may not keep up with incoming writes.[^ddia-auto]

The sharper danger is automation tied to failure detection. If an overloaded node is slow, peers may conclude it is dead and move its load away, which loads the rest further and may cause them to be falsely suspected too. DDIA notes a human in the loop is slower but avoids surprises, and is useful before a known traffic spike. Some systems, such as Couchbase and Riak, suggest an assignment that an administrator must commit.[^ddia-auto]

## Who knows the new map?

During and after a move, requests must reach the right node. DDIA lists three approaches: clients contact any node, which forwards; a shard-aware routing tier; or clients that know the assignment directly. All three face the same questions: who decides placement and how is that decider fault-tolerant without split brain, how do routers learn of changes, and what happens during the *cutover* when the new node has taken over but requests to the old node are still in flight?[^ddia-route] Many systems keep the authoritative mapping in a coordination service such as ZooKeeper or etcd; MongoDB uses its own config servers and `mongos` routers.[^ddia-route]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/shard-cutover-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/shard-cutover-trace.svg" width="960" height="540" loading="lazy" alt="Three stages of moving shard s4 from node A to node B: copy while A keeps serving, cutover where B has taken over but requests to A may be in flight, and settled. A panel lists the questions every cutover must answer." />
  </a>
  <figcaption>One shard move in three stages. The cutover is where the open routing questions bite; the figure does not prescribe how a given system answers them.</figcaption>
</figure>

<details class="knowledge-check">
<summary>A cluster is at 95% of its write capacity and one node is slow. Why is "let the system rebalance automatically" a risky answer?</summary>

Rebalancing adds copy traffic to a system with no headroom, and splits may not keep up with writes. If peers misread slowness as death and move load away, the remaining nodes get worse and can be falsely suspected too. Add capacity first, or rebalance manually during a quiet period.

</details>

## Take it with you

Treat rebalancing as a production operation with its own load: pick a shard count with room to grow, move whole shards where you can, and keep a clear rule for who owns the shard-to-node map and when a move is committed.

## References

[^ddia-fixed]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 7 "Fixed number of shards," printed pp. 259–261 (PDF pp. 283–285). Supports the shard-to-node table, whole-shard moves, the old assignment serving during transfer, and the sizing limits. The 12-shard arithmetic is my own.
[^ddia-range-split]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 7 "Sharding by hash range" and key-range sharding, printed pp. 257 and 261 (PDF pp. 281 and 285). Supports splitting on size or load and its expense.
[^mongo]: MongoDB Manual, "Sharding" (chunks, balancer, and chunk migrations). https://www.mongodb.com/docs/manual/sharding/
[^ddia-auto]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 7 "Operations: Automatic Versus Manual Rebalancing," printed pp. 264–265 (PDF pp. 288–289). Supports the costs of automatic rebalancing, the failure-detection cascade, and manual or approve-first alternatives.
[^ddia-route]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 7 "Request Routing," printed pp. 265–267 (PDF pp. 289–291). Supports the three routing approaches, the coordinator and cutover questions, and coordination services.
