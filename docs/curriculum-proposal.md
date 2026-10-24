# Curriculum proposal: learn the request, then change the system

**Finalized structure; content production is staged.** The canonical
`src/data/learning-path.ts` defines 16 sections and 155 lesson titles in
prerequisite order. The site distinguishes authored files from unwritten topics;
authorship alone is not independent technical review. The original 18-module /
200-title inventory and its unwritten routes are preserved at `/system/legacy/`.

## What the current title map suggests

The coverage is broad, but some prerequisites arrive after their applications.
Sharding and IDs appear before the distributed-systems foundations; database
internals are partly mixed into introductory SQL; product-specific algorithms
sit beside foundational concepts without always making the dependency clear.
DNS, TLS, connection pools, delivery semantics, transactional outboxes, and change
data capture do not have obvious standalone lessons. This is an assessment of
the title inventory, not a claim about unseen lesson bodies.

The new organizing rule is **observe a system, name a constraint, introduce one
mechanism, then examine its failure modes**. Every module should finish with a
small design decision or exercise. Large case studies should reuse concepts,
not become the first explanation of them.

## Proposed learning order

| Stage | Module | Why it belongs here |
| --- | --- | --- |
| Core 01 | Request to result | Follow a request; work versus waiting; reads, writes, and commit; timeouts and unknown outcomes; one application and one database. DNS/TCP/TLS/HTTP are linked one-paragraph references, not curriculum lessons. |
| Core 02 | Define and measure the promise | Functional requirements, invariants, latency percentiles, throughput, concurrency, capacity estimates, SLOs, cost, and explicit assumptions. |
| Core 03 | Design the interface and trust boundary | Resource/API design, validation, authentication vs authorization, tenant boundaries, pagination, encoding, versioning, and compatibility. |
| Core 04 | Make one database correct and useful | Data models, keys, constraints, indexes, query plans, transactions, isolation, locking, and connection-pool limits. Leave engine implementation for later. |
| Core 05 | Reuse work safely | HTTP caching, application caching, database page caches, TTLs, eviction, invalidation, stampedes, and concurrency. Distinguish freshness from speed. |
| Core 06 | Add machines deliberately | Vertical/horizontal scaling, stateless application tiers, load balancing, replication, consistency expectations, partitioning, hot keys, IDs, and rebalancing. |
| Core 07 | Handle incomplete work and partial failure | Deadlines, retries, backoff, idempotency, queues vs logs, delivery semantics, transactional outbox, deduplication, dead letters, and backpressure. |
| Core 08 | Coordinate shared state | Failure models, clocks/causality, leases and fencing, leader election, quorums, consensus, distributed transactions, and sagas. Build on the earlier failure model. |
| Deep dive 09 | Understand the storage engine | Pages/files, B-trees, WAL/recovery, buffer management, LSM trees, compaction/amplification, checksums, and object-storage internals. |
| Specialization 10 | Process events and measure a system | CDC, stream processing, event time/windows, late data, replay, batch vs streaming, sketches, and meaningful aggregation. |
| Specialization 11 | Retrieve and rank information | Inverted indexes, ranking, relevance evaluation, index updates, autocomplete, vector search, and hybrid retrieval. |
| Specialization 12 | Deliver realtime and social experiences | Polling/SSE/WebSockets, fanout, unread state, feeds, graphs, reactions, and presence. |
| Specialization 13 | Find, match, and recommend | Spatial indexing, geofencing, matching, candidate generation, ranking, and seen-item filtering. |
| Specialization 14 | Move media and synchronize files | Uploads, object storage, CDNs, transcoding, streaming, chunking, versioned metadata, and sync conflicts. |
| Operations 15 | Run and change the system | Traces/metrics/logs, overload, deployment and schema safety, security/abuse, retention, backup verification, incidents, and disaster recovery. |
| Application 16 | Design and critique complete systems | Service/product designs and engineering case studies, each with stated requirements, alternatives, failure analysis, and evidence. |

Security and operations are recurring concerns, not topics postponed until stage 15.
The dedicated module consolidates them after learners can understand the mechanisms.
Case-study excerpts and small builds should also accompany earlier modules.

## Content to add or make explicit

- **A write lifecycle:** acknowledgment, commit, durability settings, and an unknown outcome after a lost response.
- **Resource limits:** request queues, connection pools, saturation, cancellation, bounded concurrency, and load shedding.
- **Data evolution:** backward/forward compatibility, schema changes, migrations, and rollout ordering.
- **Cross-system correctness:** dual-write failure, outbox/CDC, delivery guarantees, deduplication, sagas, and repair.
- **Verification:** query plans, realistic load tests, fault injection, restore drills, and reading actual traces.
- **Decision boundaries:** when not to add a cache, queue, shard, distributed lock, or separate service.

Some existing lessons may already contain these ideas. Check their intended scope
before treating this as net-new coverage.

## One lesson contract

1. Start with one concrete question and explicit assumptions.
2. Define technical vocabulary at the point where it becomes useful.
3. Trace a worked example with original, captioned images.
4. Use a table only when it clarifies a distinction or decision.
5. Show the failure boundary, not only the happy path.
6. Finish with retrieval questions, a small exercise, and a next-step dependency.
7. Cite specific claims; label invented measurements and design choices as examples.

Avoid arbitrary word counts, infrastructure shopping lists, and decorative diagrams.
Keep optional detail separate from the essential argument.

## Published section 1

1. Follow one request.
2. What a server does while it waits.
3. Reads, writes, and commit.
4. Timeouts and unknown outcomes.
5. One application, one database.

The protocol notes live at `/notebook/dns/`, `/notebook/tcp/`, `/notebook/tls/`,
and `/notebook/http/`. Discover them through links in the lessons, not curriculum
entries. Short openings, plain technical statements, and original diagrams replace
extended scene-setting. Inline citations retain exact source and book-page details.

## Book responsibilities

| Supplied book | Primary curriculum responsibility |
| --- | --- |
| Alex Petrov, Database Internals | Storage layouts, indexing, WAL/recovery, LSM engines, and coordination mechanisms. |
| Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications | Data models, compatibility, transactions, replication, partitioning, distributed correctness, and data processing. |
| Roberto Vitillo, Understanding Distributed Systems | Communication, partial failure, concurrency, reliability, coordination, and service operations. |
| Alex Xu, System Design Interview: An Insider's Guide, second edition | Requirements, capacity estimates, incremental scaling, and complete-system design tradeoffs. |
| Alex Xu and Sahn Lam, System Design Interview: An Insider's Guide, Volume 2 | Geo systems, delivery/analytics pipelines, reservations, object storage, payments, and deeper product designs. |

All five books inform the course where pertinent, not every individual lesson.
Book footnotes identify actually verified locations in the supplied edition/PDF;
never substitute remembered pagination. Official technology documentation and
primary engineering reports support implementation details and case studies.
All new lesson prose is authored/finalized by Claude Sonnet 5.5 with high effort.

## Reference and structure review

- **Fanout:** inspected public previews for [caching](https://fanout.sh/system/archive/caching-layers.md)
  and [notifications](https://fanout.sh/system/archive/notification-system-design.md). Useful
  structural ideas: a concrete scenario, named promises, a comparison table,
  and stepwise failure analysis. No protected lesson bodies were accessed.
- **Hello Interview:** inspected its [public introduction](https://www.hellointerview.com/learn/system-design/in-a-hurry/introduction). Useful ideas:
  connect fundamentals to practical problems, explain tradeoffs, and check
  understanding instead of encouraging answer memorization.
- **ByteByteGo:** inspected its [public single-server/scaling introduction](https://bytebytego.com/courses/system-design-interview/scale-from-zero-to-millions-of-users) and
  the supplied first-volume opening. Useful idea: evolve a small system
  incrementally. Do not copy its prose, examples, or artwork.
- **Technical foundation:** the supplied Vitillo communication chapters,
  Petrov's DBMS architecture section, and the Kleppmann/Riccomini edition's
  network-failure section were checked for the pilot. Official PostgreSQL,
  MDN, and Amazon references support specific implementation/protocol claims.
- **Remaining books and technology-specific sources:** use them where a
  later lesson actually needs them. Do not cite unread material or attach
  the entire reading list to every lesson.

This is a proposed dependency structure, not a completed one-to-one remapping
of the 200 existing titles. A finalized topic in the manifest is not a claim
that its content is authored, source-checked, or independently reviewed.
