---
title: "Case study: Instagram's early architecture"
subtitle: "A three-engineer team kept the request tier stateless and put each kind of state in a store chosen for it."
description: "A dated reading of Instagram Engineering's December 2011 stack description: stateless application servers, sharded PostgreSQL with replicas, Redis and Memcached, a task queue for slow work, and what the report does and does not show."
readingTime: "9 min"
---

A web request can be served by any of many identical application servers only if durable state lives somewhere else. Instagram Engineering's December 2011 stack description is a compact example of that split: most of the design effort goes into deciding where each kind of state lives and what its failure looks like.

## What was reported, and when

The article is dated December 2, 2011. It describes a service roughly one year after launch, with 14 million or more users, a team of three engineers, and over a hundred instances on a public cloud. The stated selection rules were to keep things very simple, not reinvent existing tools, and prefer proven technology.[^ig-intro]

Everything below is that 2011 arrangement, not a description of Instagram today. The article is a stack overview: it reports what was chosen and a few reasons, not failure rates, lag, or restore results.

## The request path

The article reports two stages of load balancing. Earlier, two web proxies shared traffic through round-robin DNS. Its stated downside: when a proxy had to be retired, clients kept resolving to it until DNS caught up. The later arrangement put a managed load balancer in front of three proxies, which could be swapped in and out and were removed from rotation when they failed a health check. TLS was terminated at the load balancer, which the article says reduced CPU load on the proxies.[^ig-lb]

Behind the proxies, the Django application ran on Gunicorn across more than 25 high-CPU instances, described as easy to scale horizontally because they were stateless. The workload was reported as CPU-bound rather than memory-bound.[^ig-app] "Stateless" here is a property of the server process, not of the product. The article lists sessions among the data kept in Redis, not on the application servers, which is consistent with any instance being able to serve any request.[^ig-data] See [Stateless services and session state](/system/learn/stateless-services-and-session-state/) and [Load balancing and health checks](/system/learn/load-balancing-and-health-checks/).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/case-instagram-2011-topology.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/case-instagram-2011-topology.svg" width="960" height="540" loading="lazy" alt="Left-to-right topology: clients, load balancer, three web proxies, and 25-plus stateless application servers. The application servers connect to a sharded relational database with 12 primaries and 12 replicas, an in-memory store for feeds, activity and sessions, and six cache servers. A dashed path leads from the application servers to a task queue and about 200 workers. A separate dashed line shows photo bytes served from object storage through a CDN." />
  </a>
  <figcaption>Figure 1. The stateless tier sits between cheap-to-replace front components and the stores that hold state. Counts are the article's December 2011 figures.</figcaption>
</figure>

## Where each kind of state lived

| State | Reported home | Reported reason or detail |
| --- | --- | --- |
| Users, photo metadata, tags | PostgreSQL, sharded | Main cluster of 12 large-memory instances with 12 replicas in another zone[^ig-data] |
| Photo bytes | Object storage, delivered by a CDN | Several terabytes stored; CDN helped load times for distant users[^ig-data] |
| Main feed, activity feed, sessions | Redis | All data must fit in memory; Occasionally sharded across a few instances per subsystem[^ig-data] |
| Cached reads | Memcached, 6 instances | Used for caching[^ig-data] |
| Geo search | PostgreSQL at first, then Solr | Moved once media records were sharded[^ig-data] |
| Slow work | Task queue | Sharing, real-time subscriber notices, feed fan-out[^ig-async] |

Each row answers a different question about the data, which is the part worth borrowing. Metadata needs queries and durability, so it sits in a relational store. Photo bytes are large objects that need no queries, so they sit in an object store behind a CDN. Feeds and sessions are read constantly, so they sit in memory.

## Three mechanisms and their costs

**Keeping the working set in memory.** The article says the cloud's network disks did not provide enough seeks per second, so the database working set had to fit in RAM, and several disks were combined in a software RAID for more I/O.[^ig-data] That describes the 2011 storage product, not a rule about disks. The cost is that a promoted replica starts with a cold cache; the authors describe a tool for copying which data was resident in memory on one machine so another could match it before failover.[^ig-data]

**Pooling connections.** The article says a connection pooler in front of PostgreSQL had a large performance effect, without saying why.[^ig-data] A plausible reading, which is our analysis, is that many application processes multiply the connections the database must hold, and a pooler caps that number. See [Connection pools and database limits](/system/learn/connection-pools-and-database-limits/).

**Moving slow work out of the request.** Sharing a photo to another service, notifying subscribers, and fanning a post out to followers' feeds ran through a queue with about 200 workers, so an upload could finish quickly.[^ig-async] The trade is that the work becomes delayed and can run more than once if a worker fails. The article does not discuss retry or duplicate handling. A design copying this shape needs tasks that tolerate repeats; see [Task queues and event logs](/system/learn/task-queues-and-event-logs/), [Idempotent consumers](/system/learn/idempotent-consumers/), and [Fan-out and delivery state](/system/learn/fanout-and-delivery-state/).

## Replication is not the whole recovery story

PostgreSQL ran as a primary with replicas using streaming replication, and frequent EBS snapshots served as backups. The authors froze the filesystem while snapshotting so that each snapshot was consistent. Redis replicas wrote their dumps to disk because dumping on the primary was reported as too expensive, and those dumps were backed up with snapshots; replicas accepted writes, which made online failover easy.[^ig-data]

Two controls are doing two jobs here. A replica shortens the time to resume service after a machine fails, but it also faithfully copies a bad write. A snapshot gives a restore point, but only if someone has restored from it. The article does not say whether restores were rehearsed, so that gap is a question to ask, not a defect to claim. See [Replication and the log](/system/learn/replication-and-the-log/); the GitLab case later in this section shows what an untested set of copies looks like.

## What is observed and what is analysis

The article reports the component list, the 2011 counts, the move from DNS rotation to a managed balancer, the stateless application tier, memory-sized database working sets, a queue for background work, and the simplicity principles.

The following is our analysis, not the article's. The design suits this size because one tier becomes horizontal and cheap, and the hard coordination problems are confined to a few stores. Adding servers changes the problem from capacity to distributing requests and handling unavailable instances.[^xu-scale] Sharding has the matching cost: a partition key decides where each record lives and where its queries go, and uneven or popular keys can overload one shard.[^xu-shard]

The report does not show the harder cases: a hot shard, user-visible replica lag, a cache outage sending load to the database, queue backlog, or resharding. A credible alternative at this team size is to hand more components to managed services. The report addresses that only for caching, where it says the managed option was no cheaper than running instances, and it says self-hosting had not been explored deeply. Both are 2011 cost judgments.[^ig-data][^ig-intro]

<details class="knowledge-check">
<summary>The article says the application tier grew from a few servers to over 25 and that this was easy. Before adding another 25, which other components should you check first, and why?</summary>

The shared stores that every new instance depends on: the relational database, which sees more connections unless pooling caps them, plus the in-memory stores, caches, and the task queue. The stateless tier scales by copying itself, but each copy sends more load to state that does not copy as easily.

</details>

**Takeaway:** the 2011 design is a map of state, not a list of products. Make the tier that holds no state easy to multiply, give each kind of state a store that fits its access pattern, and keep slow work off the request path. Treat the counts and cloud limits as a dated snapshot.

## References

[^ig-intro]: Instagram Engineering, ["What Powers Instagram: Hundreds of Instances, Dozens of Technologies,"](https://medium.com/instagram-engineering/what-powers-instagram-hundreds-of-instances-dozens-of-technologies-adf2e22da2ad) Medium, December 2, 2011; read in full on retrieval, 2026-10-24. Introduction and "OS / Hosting": 14 million+ users, three engineers, 100+ instances (see "Monitoring"), the three selection principles, and self-hosting not yet explored in depth. The date comes from the article's visible byline, not from a URL.
[^ig-lb]: Same article, "Load Balancing": DNS round-robin across two proxies and its decommissioning delay; later a managed load balancer in front of three swappable proxies with health checks; TLS terminated at the balancer.
[^ig-app]: Same article, "Application Servers": Django on over 25 high-CPU instances, stateless and easy to scale horizontally; CPU-bound workload; Gunicorn as the WSGI server.
[^ig-data]: Same article, "Data storage": sharded PostgreSQL with a 12-instance main cluster and 12 replicas in another zone; working set in memory because of network-disk seek limits; software RAID; vmtouch use for failover; connection pooling; streaming replication and frozen-filesystem snapshots; S3 and CDN; Redis for feeds, activity and sessions with replica-made dumps and writable replicas; Solr for geo search; six Memcached instances; managed cache not cheaper at the time.
[^ig-async]: Same article, "Task Queue & Push Notifications": a queue for sharing to other services and notifying real-time subscribers, about 200 workers, and feed fan-out run through the queue so uploads finish quickly.
[^xu-scale]: Alex Xu, *System Design Interview: An Insider's Guide*, second edition, supplied PDF, ch. 1, "Vertical versus horizontal scaling," supplied PDF p. 9 (no printed folio verified). Supports the general point that adding servers adds request distribution and unavailable-instance handling; it is not evidence about Instagram.
[^xu-shard]: Xu, *System Design Interview*, second edition, ch. 1, sharding key, resharding, hotspot, and join discussion, supplied PDF pp. 29–30 (no printed folio verified). Supports the general partition-key trade-off; the article does not describe Instagram's hot-shard behavior.
