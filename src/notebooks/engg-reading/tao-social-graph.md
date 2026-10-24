---
title: "Facebook TAO: serving the social graph"
subtitle: "A 2013 paper shows how a fixed object-and-association API, a two-level cache and per-region MySQL turned a read-dominated graph workload into something cacheable, at the price of freshness."
description: "A guided reading of the USENIX ATC 2013 TAO paper: why Facebook replaced lookaside memcache for graph data, the object and association API, leaders and followers, the master and slave regions, the actual consistency and failure mechanisms, and what the paper does not claim."
readingTime: "11 min"
---

A feed page asks for hundreds of small facts: who is friends with whom, who liked what, how many comments. Each is cheap, but together they are a graph workload that is overwhelmingly reads. The TAO paper describes how Facebook shaped an API, a cache hierarchy and a replication design around that one workload. The consistency section is the part worth reading slowly, because it says exactly which promises exist and which do not.

## What was published

"TAO: Facebook's Distributed Data Store for the Social Graph" was written by Nathan Bronson and fourteen other Facebook engineers and presented at the 2013 USENIX Annual Technical Conference. I read the PDF (USENIX pages 49 to 60) and the conference page. The system description, the workload numbers and the performance numbers are Facebook's own, from 2013.[^tao-id]

## The hardship: a lookaside cache that did not fit graphs

Before TAO, web servers read and wrote MySQL directly and used memcache as a lookaside cache. Section 2.1 names three problems. Edge lists were inefficient to cache: a list stored as one value has to be fetched and rewritten as a whole. Control logic ran in the clients, which makes thundering herds on popular items hard to prevent. And read-after-write consistency was expensive, because writes went to a master database and replicated asynchronously to replicas.[^tao-problems] These map to [cache-aside and write patterns](/system/learn/cache-aside-and-write-patterns/), [stampedes and concurrent fills](/system/learn/stampedes-and-concurrent-fills/) and [replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/).

Section 2.2 states TAO's goals: read-optimized, and favoring efficiency and availability over consistency, with a rendering model that checks privacy at view time. The paper's introduction reports the scale: a billion reads per second, millions of writes per second and many petabytes of data.[^tao-goal]

## The API is the workload

TAO does not offer a general graph query language. Section 3 describes two kinds of data. *Objects* are typed nodes with a 64-bit id and key-value fields. *Associations* are typed directed edges, identified by (source id, association type, destination id), with a time and optional data; between two objects there is at most one association of a given type. Some association types have an *inverse*, and TAO keeps the pair in sync.[^tao-model]

The query set is deliberately small: fetch an object; get specific associations; count associations; list associations in descending time order with a limit; and list by time range. Association lists are ordered by time because the common request is "the most recent N." The paper notes that there is no compare-and-set for objects, because it would be less useful under eventual consistency.[^tao-api] The workload analysis in section 7 backs the design: reads are 99.8% of requests, most edge queries return empty results, and query frequency and node connectivity have long tails.[^tao-work] [Social graphs and edge storage](/system/learn/social-graphs-and-edge-storage/) covers the data-modeling side.

## The mechanism: shards, tiers and regions

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-tao-graph.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-tao-graph.svg" width="960" height="540" loading="lazy" alt="A slave region and a master region, with a client, follower tiers, a slave leader, a master leader and databases. Numbered arrows show a write forwarded to the master and a replication stream carrying invalidations back. A panel traces an invented friend-edge write and two different failure cases: a possibly incomplete two-edge write, and a stale read after a successful write." />
  </a>
  <figcaption>An original sketch of the write path in section 4.5 and the failure cases in section 6. The friend-edge trace is invented for illustration.</figcaption>
</figure>

**Storage.** Data is divided into logical shards, each contained in a logical database, and database servers are responsible for one or more shards. The paper says shards far outnumber servers and that the shard-to-server mapping is tuned to balance load, so the mapping is not fixed. An object id embeds its shard id, and the object stays on that logical shard for life. An association is stored on the shard of its source id, so every association query can be answered by one server. The paper adds that two ids are unlikely to map to the same server unless they were explicitly colocated at creation time; that is a statement about placement odds, not a promise about physical hosts.[^tao-store]

**Caching.** Cache servers implement the full API and sit between clients and MySQL. They fill on demand and evict by least recently used. Because they understand what they store, they can answer queries they have not seen: a cached count of zero is enough to answer a range query. To avoid very large tiers, the cache is split into one leader tier and several follower tiers. Clients talk only to their nearest follower tier. Followers send read misses and writes to a leader, and within a region's leader tier each shard is hosted by one leader. That single leader gives a natural place to serialize writes to the shard and prevent concurrent overlapping queries from reaching the database. Each region has its own leader tier, so a slave region has a local leader per shard too, but the leader in the shard's master region is the one that orders its writes.[^tao-tiers]

**Regions.** The graph is too connected to partition by region, so each region holds a full copy. Writes go to the master region for that shard; read misses are served from the local region's database, so read latency does not depend on inter-region latency. The master region is chosen per shard and can switch when a database fails. Cache invalidations and refills are embedded in the database replication stream, so they arrive only after the slave database has the data.[^tao-geo]

## The consistency mechanisms, exactly

Section 6.1 says that in normal operation TAO is *eventually consistent*: after a write, TAO guarantees eventual delivery of an invalidation or refill to all tiers, and once external inputs have quiesced for a sufficient period all copies reflect all successful writes. Replication lag is usually under one second.[^tao-cons] "Eventually" is not a hard time bound: the paper reports typical lag and measured percentiles, but a guaranteed delay limit would need further assumptions about message delivery and progress that the guarantee does not state. It then gives narrower guarantees:

- **Read-after-write within a tier**, in normal operation (at most one failure on a request's path). The master leader returns a changeset, which is passed through the slave leader to the follower that originated the write, so that follower is updated synchronously. Version numbers let a follower ignore stale invalidations that arrive later.
- **A rare time-travel case.** In a slave region, if a changed entry is evicted and reloaded before the slave database has applied the update, a client can see a value go back in time within one follower tier. The paper says this is rare in practice.
- **Critical reads.** A read can be marked critical and is then proxied to the master region, which the paper suggests for authentication so that lag does not allow stale credentials.

The paper explicitly does not provide strong consistency to clients. It says the master database is a consistent source of truth because writes are synchronous to MySQL, and uses that for the small set of requests that need more.[^tao-cons]

## Worked failure trace

Follow the invented friend-edge write in the diagram.

1. A client writes through its follower tier, which forwards the write to the local leader. The local leader forwards it to the leader in the master region, which writes MySQL.
2. The association has an inverse. The inverse edge lives on a different shard, so the tier member that receives the write asks the member hosting that shard to create the inverse edge, and only then writes the forward edge. The paper says TAO does not provide atomicity between the two updates. If a failure occurs between them, one edge may exist without its pair; the paper calls these hanging associations and says an asynchronous job schedules repair. (It words the case as a forward edge without an inverse, although its described order writes the inverse first; this lesson says only that one edge of the pair may be missing.)[^tao-inverse] This is a failed or incomplete write, not a stale view: the integrity of the pair has to be repaired.
3. The changeset returns to the originating follower. The user who made the change sees it in that tier. Other tiers wait for the refill that travels with replication.
4. Now take a *successful* write and suppose the user's primary follower is marked down. Clients have a primary and a backup follower tier, and requests go to the backup. The paper warns that failing over between tiers may violate read-after-write consistency if the read reaches the backup before the write's refill or invalidation.[^tao-fail]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-tao-stale-read-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-tao-stale-read-trace.svg" width="960" height="540" loading="lazy" alt="A sequence across client, primary follower tier, master region and backup follower tier: a write succeeds, the primary tier is marked down, and a read at the backup tier returns the old value before the refill arrives." />
  </a>
  <figcaption>Step 4 as a sequence: the write succeeded and only the reader's view is stale until the refill or invalidation arrives. The sequence is an original sketch.</figcaption>
</figure>

These two cases differ. In step 2 the write itself may be incomplete, and the data needs repair. In step 4 the write succeeded and only the reader's view may be stale. The design accepts staleness deliberately: the stated goal is to keep rendering the site even if the data is stale, and the paper gives no hard bound on how long. This is the practical shape of [consistency models](/system/learn/consistency-models/) in a production system, and [cache failure and database fallback](/system/learn/cache-failure-and-database-fallback/) covers the fallback side.

## Measurements, with their limits

Section 8 reports, over a 2013 sample: an overall read hit rate of 96.4%; a 90-day failed-query fraction of 4.9 × 10⁻⁶, with a caveat that dependent queries and correlated failures complicate interpretation; and slave storage servers lagging their master by under one second for 85% of the tracing window, under three seconds 99% of the time and under ten seconds 99.8% of the time.[^tao-perf] Section 7's workload sample was 6.5 million requests over 40 days. These are measurements of one company's deployment at one time, and should not be treated as current benchmarks or generalized to other graph stores.

## Tradeoffs and what the paper does not establish

- **Narrow API for a specific read-heavy workload.** The design exploits the fixed query set and time-ordered lists. It is not a statement about arbitrary graph queries; the paper says TAO does not support an advanced graph-processing API.[^tao-related]
- **Hot spots remain.** Section 5 describes shard cloning, client-side caching for hot items and special handling for objects with more than 6,000 associations of one type. These are mitigations added after observing real skew; see [partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/).[^tao-hot]
- **Not a recipe for strong consistency.** Writes that fail during a master switch are reported to the client as failed and are not retried, so applications must handle them.[^tao-geo]

## Take it with you

- Fit the API to the workload: a small, fixed query set made caching and sharding tractable.
- Put one cache leader per shard in each region in front of the database; the master region's leader orders writes and suppresses herds.
- State consistency per path: eventual by default, read-after-write within a tier in normal operation, critical reads to the master.
- Plan the failure case for every convenience: failover between tiers can show stale data after a successful write, and non-atomic inverse-edge updates can leave pairs that need repair.

<details class="knowledge-check">
<summary>After a successful write, a user immediately reloads and does not see it. Using only what the TAO paper says, name ways that could happen even though the write succeeded.</summary>

First, the client's primary follower tier may be unavailable, so the request goes to a backup tier. If the read reaches it before the refill or invalidation for the write, read-after-write consistency can be violated, as the paper describes. Second, TAO is eventually consistent across tiers and regions: followers outside the originating tier learn of the write through invalidations and refills that travel with replication, so a read from another tier can briefly return older data. (A rarer case: in a slave region an entry can be evicted and reloaded from a slave database that has not applied the update, making a value appear to go back in time.) In all of these the write itself succeeded and only the view is stale; the paper gives no hard bound on how long. This differs from a failure between the two edge writes of an inverse pair, where one edge may be missing and the pair needs repair. Reads the application cannot tolerate being stale can be marked critical and go to the master region.

</details>

## References

[^tao-id]: Nathan Bronson, Zach Amsden, George Cabrera, Prasad Chakka, Peter Dimov, Hui Ding, Jack Ferris, Anthony Giardullo, Sachin Kulkarni, Harry Li, Mark Marchukov, Dmitri Petrov, Lovro Puzar, Yee Jiun Song and Venkat Venkataramani, "TAO: Facebook's Distributed Data Store for the Social Graph," *2013 USENIX Annual Technical Conference (USENIX ATC '13)*, pp. 49-60, front matter and abstract. Supports authorship, venue and the abstract's scale claims. PDF and conference page retrieved and read in full 2026-10-23. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf and https://www.usenix.org/conference/atc13/technical-sessions/presentation/bronson

[^tao-problems]: Same paper, §2.1 "Serving the Graph from Memcache," PDF pages 1 and 2 (USENIX pages 49 and 50). Supports the memcache lookaside arrangement and the three problems: inefficient edge lists, distributed control logic and expensive read-after-write consistency. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=2

[^tao-goal]: Same paper, abstract and §2.2 "TAO's Goal," PDF pages 1 and 2. Supports the read-optimized, availability-and-efficiency-over-consistency goal, per-view privacy checks and the billion-reads-per-second claim.

[^tao-model]: Same paper, §3.1 "Objects and Associations," PDF page 2, with Figure 1. Supports object and association definitions, at most one association of a given type between two objects and inverse association types. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=2

[^tao-api]: Same paper, §3.2 "Object API" and §3.3 "Association API," PDF page 3. Supports the query set, descending-time ordering and the absence of compare-and-set. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=3

[^tao-work]: Same paper, §7 "Production Workload," PDF pages 8 and 9, with Figure 3. Supports the 99.8% read share, mostly-empty edge queries, long-tailed distributions and the 6.5 million request, 40-day sample. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=8

[^tao-store]: Same paper, §4.1 "Storage Layer," PDF page 4. Supports logical shards contained in logical databases, many shards per server with a tunable shard-to-server mapping, shard ids embedded in object ids, objects bound to a shard for life, associations stored on the shard of their source id and the colocation remark. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=4

[^tao-tiers]: Same paper, §4.2 "Caching Layer" and §4.4 "Leaders and Followers," PDF pages 4 and 5. Supports cache semantics, tiers, leader and follower roles, one leader hosting each shard and leader protection of the database. Per-region leader tiers and the master-region leader ordering writes come from §4.5. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=5

[^tao-geo]: Same paper, §4.5 "Scaling Geographically," PDF pages 5 and 6, with Figure 2. Supports one full copy per region, master and slave regions chosen per shard, local read misses, forwarding of writes to the master, failed writes during master switches not being retried and embedding of invalidations in the replication stream. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=5

[^tao-cons]: Same paper, §6.1 "Consistency," PDF page 7. Supports eventual consistency (eventual delivery of invalidations or refills, convergence once inputs quiesce, with no stated hard bound), replication lag usually under one second, read-after-write within a tier under normal operation, version numbers, the rare time-travel case in slave regions, the master database as a consistent source of truth and critical reads. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=7

[^tao-inverse]: Same paper, §4.2 "Caching Layer," PDF page 4. Supports the inverse-association write across two shards, the absence of atomicity between the two updates, and asynchronous repair of hanging associations. The paper's wording is that the forward edge may exist without an inverse. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=4

[^tao-fail]: Same paper, §6.2 "Failure Detection and Handling," PDF pages 7 and 8. Supports the primary and backup follower tiers and the warning that failing over between tiers may violate read-after-write consistency. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=8

[^tao-perf]: Same paper, §8 "Performance," PDF pages 9 and 10. Supports the 96.4% hit rate, the 90-day failed-query fraction and its caveat, and the replication-lag percentiles. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=9

[^tao-related]: Same paper, §9 "Related Work," PDF page 10 and 11, "Graph processing" paragraph. Supports the statement that TAO does not currently support an advanced graph-processing API. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=11

[^tao-hot]: Same paper, §5.3 "Cache Sharding and Hot Spots" and §5.4 "High-Degree Objects," PDF pages 6 and 7. Supports shard cloning, client-side caching of hot items and the handling of objects with more than 6,000 associations of one type. https://www.usenix.org/system/files/conference/atc13/atc13-bronson.pdf#page=6
