---
title: "Dynamo: availability and reconciliation"
subtitle: "A guided reading of Amazon's 2007 paper: always-writable storage, vector clocks, sloppy quorums, and the operational lessons that followed."
description: "A reading guide to the 2007 Dynamo paper: what workload it was built for, how versions and vector clocks work, why R+W>N is not strong consistency in a sloppy quorum, and what the paper learned running it."
readingTime: "14 min"
---

The core course already has a case study of Dynamo's design: [Amazon Dynamo](/system/learn/case-amazon-dynamo/). This reading has a different job. It is a route through the paper itself: what to read in what order, how to run its version-reconciliation example by hand, and which parts of the "Experiences" section are the most transferable.

## The source and what was read

Giuseppe DeCandia, Deniz Hastorun, Madan Jampani, Gunavardhan Kakulapati, Avinash Lakshman, Alex Pilchin, Swaminathan Sivasubramanian, Peter Vosshall and Werner Vogels, ["Dynamo: Amazon's Highly Available Key-value Store,"](https://www.allthingsdistributed.com/files/amazon-dynamo-sosp2007.pdf) SOSP '07, October 14–17, 2007, Stevenson, Washington. I read the full 15-page PDF from the author-hosted copy, retrieved 2026-10-23 UTC. That copy shows two printed page sequences; I cite PDF page numbers with both printed numbers in parentheses where they matter. Section numbers are the paper's.[^source]

Footnotes record what the paper says. Paragraphs marked **Our analysis** are mine. This is the 2007 internal Amazon system, not the DynamoDB service. The paper itself says Dynamo was for Amazon's internal use, in a non-hostile environment, at the scale of a few hundred nodes per instance, and it does not describe what any later Amazon product does.[^assume]

## The workload and the problem

Dynamo targets services that store small binary objects, usually under 1 MB, by key. It offers no transactions across items and no isolation, only single-key updates. The paper's premise is that for these services, high availability is worth a weaker consistency, and the design goal is an "always writeable" store: writes should not be rejected just because some replicas are unreachable. Service-level targets are stated at the 99.9th percentile, not the mean.[^assume]

**Our analysis.** "Always writeable" is a goal with bounds, not a promise about every failure. The paper's §4.6 says that with W set to 1 a write is rejected only if all nodes are unavailable, but that most production services used a higher W for durability; each higher W needs that many reachable nodes, including hinted stand-ins, with enough capacity to take the write. So the bound is the configured W, reachable fallback nodes and their resources, not any possible partition.[^w1]

**Our analysis.** The key sentence is the trade, not the technique. Every mechanism below, from sloppy quorums to vector clocks, exists so that a write can be accepted now and the disagreement dealt with later.

## Suggested reading order

1. **§2.1–§2.3** (PDF pp. 2–3): assumptions, SLAs, and the design considerations, including the decision to make conflict resolution the application's problem.
2. **§4.1–§4.3** (PDF pp. 5–6): the get/put interface with its context value, consistent-hash partitioning and replication.
3. **§4.4** with Figure 3 (PDF pp. 6–7): data versioning. Work the example by hand, as in the trace below.
4. **§4.5–§4.7** (PDF pp. 7–8): coordinating get and put, sloppy quorum with hinted handoff, and Merkle-tree anti-entropy.
5. **§6** (PDF pp. 10–14): the production lessons. This is the part most worth reading slowly.
6. §4.8–§4.9 and §5 (PDF pp. 8–10), after the above, for membership and the implementation.

## The mechanism

**Operations and versions.** `get(key)` returns either one object or a list of conflicting versions, plus an opaque context. `put(key, context, object)` carries the context from an earlier read back in. Each modification becomes a new immutable version. When a new version descends from an older one, the system itself discards the older one, which the paper calls syntactic reconciliation. When two versions have diverged, the client must merge them, which it calls semantic reconciliation.[^api]

**Vector clocks.** A clock is a list of (node, counter) pairs, one per version. The paper's test, as I read it: if the counters on the first clock are all less than or equal to those on the second, the first is an ancestor and can be forgotten; otherwise the two are treated as in conflict and reconciled. Applied literally to one ordered pair, that test only answers "is the first an ancestor of the second?", so the check has to be run in both directions to tell "second is an ancestor of the first" from a true conflict.[^vc]

**Bounded clocks.** The paper limits clock size. Each pair also carries a timestamp of the last update by that node, and when the clock reaches a threshold (it says "say 10") the oldest pair is removed. The paper states plainly that this "can lead to inefficiencies in reconciliation as the descendant relationships cannot be derived accurately," and that the problem had not surfaced in production, so it was not thoroughly investigated.[^trunc]

**Our analysis.** After truncation a clock is no longer a complete causal history. A missing pair can make an ancestor look unrelated to a descendant, so the "both directions" table below is exact only for untrimmed clocks. The safe reading of a trimmed clock is "possibly more concurrent versions than really exist," not "causality was preserved."

**Our analysis.** I find it clearer to ask both questions explicitly. Is A ≤ B? Is B ≤ A? "Yes, no" means A is an ancestor of B; "no, yes" the reverse; "yes, yes" means equal; "no, no" means concurrent. Concurrent versions are not ordered by any property of the clocks, so a library that picks one by some other rule, such as a timestamp, is making a policy choice, not reading causality. The paper's own list of reconciliation styles includes exactly that policy: a "last write wins" mode based on physical timestamps, used for session information.[^modes] The [Lamport reading](/system/reading/lamport-time-clocks/) makes the same point about timestamps versus causality.

**Reads and writes.** Any node can receive a request, but the coordinator is typically the first of the top N nodes in the key's preference list. For a put, the coordinator makes the new vector clock, writes locally and sends the version to the N highest-ranked reachable nodes; with at least W−1 replies the write succeeds. For a get, it asks those nodes and waits for R responses, returns all versions it considers causally unrelated, and the reconciled result is written back.[^getput]

**Sloppy quorum and hinted handoff.** Dynamo does not insist on the same N nodes. Operations go to the first N healthy nodes in the preference list, which may not be the first N on the ring. If a node is down, its replica is sent to another node with a hint naming the intended owner, and the stand-in delivers it when the owner returns. Merkle-tree comparison of key ranges is a separate anti-entropy mechanism for permanent differences.[^sloppy]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/paper-dynamo-reconcile.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/paper-dynamo-reconcile.svg" width="960" height="540" loading="lazy" alt="Five version boxes with arrows: D1 with clock Sx 1 leads to D2 with Sx 2. D2 leads to D3 with Sx 2 and Sy 1, and to D4 with Sx 2 and Sz 1. D3 and D4 both lead to D5 with Sx 3, Sy 1 and Sz 1. Below, a table checks each pair of clocks in both directions. D3 and D4 fail both checks, so they are concurrent. A callout notes that R plus W greater than N alone is not strong consistency in a sloppy quorum." />
  </a>
  <figcaption>An original redrawing of the version history in the paper's Figure 3, with the two-direction comparison made explicit. The quorum callout is my analysis, not a figure from the paper.</figcaption>
</figure>

## A worked trace and a failure case

**Version trace.** The paper's example runs as follows. Node Sx handles a first write, giving D1 with [(Sx,1)], and a second, giving D2 with [(Sx,2)]. A write based on D2 is then handled by Sy, giving D3 with [(Sx,2),(Sy,1)]. A different client also reads D2 and writes through Sz, giving D4 with [(Sx,2),(Sz,1)]. Compare D3 with D4 in both directions. D3's Sy counter is 1 but D4 has no Sy entry, so D3 ≤ D4 fails. D4's Sz counter is 1 and D3 has none, so D4 ≤ D3 fails. They are concurrent, so a read returns both with a context that summarizes both clocks, [(Sx,2),(Sy,1),(Sz,1)]. If the client merges them and Sx coordinates the write, the result is D5 with [(Sx,3),(Sy,1),(Sz,1)], which is at least as large as both parents and so supersedes them.[^fig3] For the shopping cart, the paper says this merge means an add is never lost but a deleted item can resurface.[^cart]

**Failure case: why R+W>N is not enough.** The paper says that setting R + W > N gives a "quorum-like" system.[^quorumlike] Take N=3, R=2, W=2 (the common configuration the paper reports) with the key's top three nodes A, B and C.

**Our analysis.** Suppose a partition separates A from B and C. A coordinates a write. Because B and C are unreachable, the sloppy quorum sends hinted replicas to the next healthy nodes, D and E, and A plus D acknowledge, so W=2 is met. A client on the other side reads via B and C, which both respond, so R=2 is met, but neither has the new version. The sets {A, D} and {B, C} do not overlap, so R+W>N was true but guaranteed nothing. Even without a partition, two concurrent writes through different coordinators produce divergent versions, as in D3 and D4. The paper does not claim linearizable reads; it describes eventual consistency, where a put can return before all replicas have the update and a later get can miss it.[^eventual]

## What §6 teaches

- **Configurations differ by use.** Services use business-logic reconciliation, timestamp-based last-write-wins, or a read-heavy configuration with R=1 and W=N. The common (N,R,W) is (3,2,2). The paper warns that low R and W raise inconsistency risk and shorten durability's safety margin, since a write can be acknowledged while stored on few nodes.[^modes]
- **Percentiles and durability trade-offs.** A write buffer in memory cut the 99.9th-percentile latency by about a factor of five, at the price that a crash can lose buffered writes; the paper mitigates this by having one replica do a durable write.[^buffer]
- **Divergence was rare, and mostly not from failures.** Over 24 hours the shopping cart saw one version for 99.94% of requests, two for 0.00057%, and so on. The paper attributes growth in divergent versions mostly to concurrent writers, often automated clients, not to failures.[^diverge]
- **The first partitioning scheme hurt operations.** With random tokens per node, adding a node meant scanning stores on other nodes, bootstrapping was slow, Merkle trees had to be recalculated, and archiving was awkward. The paper moves to fixed-size partitions assigned to nodes (its strategy 3), which can be transferred as files but need coordination on membership changes.[^parts]
- **Coordination and background work.** Client-driven coordination cut the reported 99.9th-percentile read latency from 68.9 ms to 30.4 ms in the paper's Table 2, and an admission controller limits background tasks like replica synchronization so they do not harm foreground requests.[^coord]

## Limits and cautions

- The paper reports its own production experience in 2007 on a few hundred homogeneous nodes with a full-membership gossip model, and says scaling that to tens of thousands of nodes is not trivial.[^limits]
- Reported numbers, such as 99.9995% of requests returning successfully without timing out and no data-loss event, are the authors' own statements about their deployment at that time.[^limits]
- Pushing conflict resolution to developers is a deliberate choice, and the paper says some analysis is needed to pick the right mechanism.[^limits]
- **Our analysis.** Do not carry its vocabulary to other systems without checking. DynamoDB, Cassandra and Riak each have their own APIs and guarantees; learn from this paper the questions to ask, such as what a successful write means and how conflicts are detected, and not the answers. Every figure quoted above (percentiles, version counts, latencies, the 99.9995% success rate) is a 2007 measurement of Amazon's own deployment, not a current benchmark.

## How this connects to the core course

[Amazon Dynamo](/system/learn/case-amazon-dynamo/) is the course's own walk-through of the design. For the ring and its token problems, see [Range, hash and consistent hashing](/system/learn/range-hash-and-consistent-hashing/) and [Rebalancing and data movement](/system/learn/rebalancing-and-data-movement/). The clock comparison is the practical form of [Clocks and causality](/system/learn/clocks-and-causality/), the read-side effects are in [Replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/), and merging by application rule is taken further in [Collaboration and conflict resolution](/system/learn/collaboration-and-conflict-resolution/).

<details class="knowledge-check">
<summary>Knowledge check: comparing two clocks</summary>

An object has one version with clock [(Sx,3),(Sy,1)] and another with [(Sx,2),(Sy,2)]. Which is the ancestor of the other, and what should Dynamo do on a read? Separately, with N=3, R=2 and W=2, can a client always read its latest acknowledged write?

**Answer:** Neither is an ancestor. The first has a larger Sx counter and the second a larger Sy counter, so both "at most" checks fail and the versions are concurrent, assuming neither clock has been truncated. A read returns both with their context so that the client can reconcile them. If the clocks had been trimmed at the paper's size threshold, a missing pair could hide a real ancestor relationship. And no: in the paper's sloppy quorum the nodes that acknowledged the write need not overlap the nodes that answer a later read, and concurrent writes can create divergent versions anyway, so R+W>N alone does not guarantee that.
</details>

**Takeaway:** Dynamo accepts writes under failure, within the limits of its configured W and reachable nodes, and pays with versions: vector clocks tell you which versions are ordered and which are concurrent (less reliably once trimmed), but a sloppy quorum means R+W>N does not make reads strongly consistent, and the application must reconcile what remains.

## References

[^source]: DeCandia et al., ["Dynamo: Amazon's Highly Available Key-value Store,"](https://www.allthingsdistributed.com/files/amazon-dynamo-sosp2007.pdf) SOSP '07, Stevenson, WA, October 14–17, 2007 (conference line, PDF p. 1). The extracted pages show two printed numberings: PDF p. 6 prints as 200 and 210, PDF p. 7 as 201 and 211, PDF p. 12 as 206 and 216, and PDF p. 14 as 208 and 218. I read all pages through the conclusion; references and acknowledgements were not read in detail.
[^assume]: Dynamo paper, §2.1–§2.2, PDF p. 2: key-value blobs, typically under 1 MB; no isolation and only single-key updates; internal use in a non-hostile environment; an initial scale of hundreds of nodes; SLAs at the 99.9th percentile. The "always writeable" phrase appears in §2.3 (PDF p. 3).
[^api]: Dynamo paper, §4.1, PDF p. 5, and §4.4, PDF pp. 6–7: `get` returns one object or a list of conflicting versions with a context, `put` takes the context, new versions are immutable, and syntactic versus semantic reconciliation.
[^vc]: Dynamo paper, §4.4, PDF p. 6 (printed 200 and 210): a vector clock is a list of (node, counter) pairs, and the ancestor test is stated in terms of counters less than or equal to all of the second clock's. The both-directions framing is my restatement.
[^trunc]: Dynamo paper, §4.4, PDF p. 7 (printed 201 and 211): the clock-size concern, the per-pair timestamp, removal of the oldest pair at a threshold (for example 10), "descendant relationships cannot be derived accurately," and the problem not surfacing in production. The consequence I draw about misreading ancestors as concurrent is our inference from that sentence.
[^modes]: Dynamo paper, §6, PDF p. 10 (printed 204 and 214): the three usage patterns, including timestamp-based "last write wins" for session information, and R=1, W=N for read-heavy services; PDF p. 11, which gives (3,2,2) as the common configuration and the risk of low R and W.
[^getput]: Dynamo paper, §4.5, PDF pp. 7–8: the coordinator and preference list, W−1 responses for a put, waiting for R responses on a get, returning causally unrelated versions, and writing back the reconciled version.
[^sloppy]: Dynamo paper, §4.6, PDF p. 8: sloppy quorum, hinted handoff, and the hint stored in a separate local database; §4.7, PDF p. 8: Merkle-tree anti-entropy.
[^w1]: Dynamo paper, §4.6, PDF p. 8: W = 1 means a write is accepted as long as one node has durably written it, so it is rejected only if all nodes are unavailable, "however, in practice, most Amazon services in production set a higher W." The capacity and reachability conditions for higher W are our reading.
[^fig3]: Dynamo paper, §4.4 and Figure 3, PDF p. 7 (printed 201 and 211): D1 through D5 and their clocks as given. The step-by-step comparison of D3 and D4 is my working of the paper's statement that there is no causal relation between them.
[^cart]: Dynamo paper, §4.4, PDF p. 6: the shopping-cart merge, "add to cart" never lost, and deleted items able to resurface.
[^quorumlike]: Dynamo paper, §4.5, PDF p. 7: "Setting R + W > N yields a quorum-like system." The paper does not claim strong consistency from this; the example that follows in this guide is my own.
[^eventual]: Dynamo paper, §4.4, PDF p. 6: Dynamo provides eventual consistency, a put may return before all replicas have the update, and a subsequent get may return an object without the latest updates.
[^buffer]: Dynamo paper, §6.1, PDF p. 11 (printed 205 and 215): the in-memory write buffer, the roughly fivefold reduction in 99.9th-percentile latency, the durability trade, and the durable write by one replica.
[^diverge]: Dynamo paper, §6.3, PDF p. 13 (printed 207 and 217): the 24-hour version counts and the attribution to concurrent writers such as busy robots.
[^parts]: Dynamo paper, §6.2, PDF p. 12 (printed 206 and 216) and PDF p. 13: strategy 1's problems and strategy 3's benefits and its coordination cost.
[^coord]: Dynamo paper, §6.4, PDF pp. 13–14, Table 2 (printed 208 and 218): the 68.9 ms and 30.4 ms 99.9th-percentile read latencies; §6.5, PDF p. 14: background tasks and the admission controller.
[^limits]: Dynamo paper, §6.6, PDF p. 14: the 99.9995% successful-response figure, no data-loss event to date, exposing reconciliation to developers, and the full-membership model's limits at much larger scale.
