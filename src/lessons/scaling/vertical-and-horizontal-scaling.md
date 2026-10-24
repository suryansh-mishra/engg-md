---
title: "Vertical and horizontal scaling"
subtitle: "Add capacity to one machine, or spread work over many, and know what each costs."
description: "What scaling up and scaling out change, why neither is free, and how to find the bottleneck before choosing, with a worked capacity and failure example."
readingTime: "6 min"
---

Vertical scaling gives one machine more CPU, memory, or disk. Horizontal scaling divides work across more machines. The first keeps the system simple until it hits a ceiling; the second removes the ceiling but adds routing, state, and coordination problems.

## Scaling up: one bigger machine

Scaling up means moving to a machine with more cores, RAM, or storage. Threads in one process share memory, so the application barely changes. Two limits follow. Cost tends to grow faster than linearly, and bottlenecks mean a machine with twice the hardware is unlikely to handle twice the load.[^ddia-vertical] A practical maximum also exists, set by available hardware.[^mongo-scale] And one big server is a single point of failure: it offers no failover or redundancy.[^xu-scale]

## Scaling out: more machines

Scaling out, called shared-nothing in the literature, gives each node its own CPU, RAM, and disk, with coordination done in software over a network. Capacity can follow load, hardware can be cheap, and nodes can sit in several datacenters for fault tolerance. The price is that stateful data needs explicit sharding and you inherit the complexity of distributed systems.[^ddia-vertical] A call over a network can fail or be slow, and troubleshooting gets harder.[^ddia-distributed] MongoDB's own documentation states the same trade: cost may fall, while infrastructure and maintenance complexity rise.[^mongo-scale]

For a stateless web tier, a load balancer is the usual first step. It reroutes traffic if a server goes offline and lets you add servers to the pool.[^xu-lb]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/scale-up-vs-scale-out.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/scale-up-vs-scale-out.svg" width="960" height="540" loading="lazy" alt="Two panels. Scale up: clients send requests to one larger 16-core server whose failure stops the service. Scale out: clients go to a load balancer in front of four 4-core app servers that share one database; if one app server fails, three remain." />
  </a>
  <figcaption>Scaling out the app tier does not scale the database behind it.</figcaption>
</figure>

## Find the bottleneck first

Take a transcript-export service. These numbers are illustrative and assumed for the example. At peak it receives 40 exports per second, and each costs 0.2 CPU-seconds to render. That is 40 × 0.2 = 8 cores of work. The database is nearly idle.

| Option | Capacity | Utilization at peak | After one failure |
| --- | --- | --- | --- |
| One 16-core server | 16 cores | 50% | Outage |
| Four 4-core servers | 16 cores | 50% | 3 × 4 = 12 cores, about 67% |

Both layouts have the same headroom, but only the second survives losing a node. It does so only because the work is stateless; how to keep it so is the next lesson. If the real limit were the database, adding app servers would add nothing, and you would need partitioning or replication instead. Measure first: [Bottlenecks and load tests](/system/learn/bottlenecks-and-load-tests/) covers how.

## Do not plan too far ahead

An architecture that suits one level of load is unlikely to cope with ten times that load, so expect to revisit it on each order of magnitude. Planning more than about one order of magnitude ahead is usually not worth it. There is no generic scalable architecture, and if a single-machine database does the job, it is probably preferable to a complicated distributed setup.[^ddia-principles] This is why capacity estimates matter: see [Back-of-the-envelope estimates](/system/learn/back-of-the-envelope-estimates/).

<details class="knowledge-check">
<summary>A service's single 16-core server shows 50% CPU at peak. A teammate says to buy a second identical server "for scale". What is the better question to ask first?</summary>

Ask what the second server is for. If the goal is headroom, 50% may already suffice. If the goal is surviving a machine failure, a second server helps only if requests can reach either one and its state is not trapped on one machine. If the limit is elsewhere, such as the database, a second app server changes little.

</details>

## Take it with you

Scale up while one machine suffices and the risk is acceptable. Scale out when you need more than one machine can give or need to survive losing one, and accept the routing, state, and failure handling that comes with it. Locate the bottleneck before spending on either.

## References

[^ddia-vertical]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 2 "Shared-Memory, Shared-Disk, and Shared-Nothing Architectures," printed p. 51 (PDF p. 75). Supports vertical scaling cost and load limits, shared-nothing scaling out, and its sharding and distributed-systems costs.
[^ddia-principles]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 2 "Principles for Scalability," printed p. 52 (PDF p. 76). Supports no one-size-fits-all architecture, rethinking per order of magnitude, and preferring a single-machine database if sufficient.
[^ddia-distributed]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 1 "Distributed Versus Single-Node Systems" and "Problems with Distributed Systems," printed pp. 19–20 (PDF pp. 43–44). Supports reasons for distribution and the network failure and troubleshooting downsides.
[^mongo-scale]: MongoDB Manual, "Sharding" (intro on vertical and horizontal scaling). Supports the practical maximum of vertical scaling and the complexity trade-off of horizontal scaling. https://www.mongodb.com/docs/manual/sharding/
[^xu-scale]: Xu, A., *System Design Interview: An Insider's Guide* (2nd ed., supplied PDF), Ch. 1 "Vertical scaling vs horizontal scaling," PDF p. 9 (printed page numbers are not reliably visible in the supplied copy). Supports the hard limit and lack of failover or redundancy of vertical scaling.
[^xu-lb]: Xu, *System Design Interview*, Ch. 1 "Load balancer," PDF pp. 9–10. Supports traffic rerouting on server failure and adding servers to the pool.
