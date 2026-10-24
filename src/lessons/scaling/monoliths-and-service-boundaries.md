---
title: "Monoliths and service boundaries"
subtitle: "A service boundary is a decision about who owns a capability, its data, and its failures."
description: "Judge whether to split a monolith by team ownership, data ownership, and operational cost, with no universal size or team-count threshold."
readingTime: "7 min"
---

A monolith is one deployable unit; a service boundary puts a network call and a separate release between two parts of a system. Splitting is justified by what the boundary buys in ownership, data, and operations, and by what it costs there too. There is no module count or team size at which it becomes correct.

## Why teams split

Vitillo describes the usual path: an application starts as a monolith, and as more feature teams contribute to one codebase, the components become coupled, teams step on each other, a change to one library requires redeploying the whole service, and rolling back a faulty build slows every team.[^vitillo-why] DDIA puts the point sharply: microservices are primarily a technical solution to a people problem, letting different teams progress without coordinating. In a small company with few teams they are likely unnecessary overhead.[^ddia-people]

The word "micro" misleads. Vitillo argues that a service that does very little creates more operational overhead than benefit.[^vitillo-why]

## Three lenses

**Ownership.** DDIA's definition has one team responsible for each service and each service having one well-defined purpose. Ask whether a single team can own a capability end to end, and whether cross-team coordination is the actual bottleneck. If the same people change both sides of a line every week, a network boundary will add cost without removing coordination.[^ddia-people]

**Data.** DDIA says each service usually has its own databases, because sharing one makes the database structure part of every service's API and lets one service's queries hurt another's performance.[^ddia-people] The price is on the other side: Vitillo notes the data model no longer lives in one store, atomic updates across stores are slow, expensive, and hard to get right, so the design usually has to accept eventual consistency.[^vitillo-cost] List the rules that cross the line before you draw it. Earlier lessons on keys and constraints and on transaction boundaries show what you give up when two tables stop sharing a transaction.

**Operations.** Each service needs its own deployment, scaling, logging, monitoring, and on-call.[^ddia-people] Vitillo adds that remote calls bring failure handling, that testing the integration of services is much harder than testing each alone, and that the team that builds a service typically carries its pager. He also notes that even a monolith talks to remote clients and third-party APIs, so some of these problems exist anyway at smaller scale.[^vitillo-cost]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/service-boundary-test.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/service-boundary-test.svg" width="960" height="540" loading="lazy" alt="One deployable with four modules and a shared database, then the same system with Notifications split into a separate service with its own store, connected by an API call that can fail. Below, the questions about ownership, data, and operations." />
  </a>
  <figcaption>The boundary adds a network call and removes the shared transaction.</figcaption>
</figure>

## A worked example

Assumptions: a store has one deployable with orders, payments, billing, and notifications. Illustrative, not a recommendation for any real system.

| Candidate | Ownership | Data | Operations | Reading |
| --- | --- | --- | --- | --- |
| Notifications | One team | Own message records; no rule that must commit with an order | Bursty email and push traffic; should not slow checkout | Reasonable split if the team can run a service |
| Orders and payments | Same team | "Paid exactly once" spans both tables in one transaction | Released together anyway | Keep together until the rule is redesigned |
| Billing | Separate team with its own audit and release rhythm | Reads customer data it does not own | Needs its own release cadence | Candidate, if customer data comes through an API or a copy that tolerates staleness |

Where the answer is unclear, there is a cheaper step. Vitillo says it is generally best to start with a monolith and split only for a good reason, because boundaries are easier to move inside a monolith until you find the right place; then peel off one service at a time. Starting service-first makes sense mainly if you already have the experience and the platform.[^vitillo-start]

Vitillo also says full adoption pays off only if its cost is amortized across dozens of development teams. Treat that as one author's judgment about cost, not a number to compare against; your own ownership, data, and operations answers matter more.[^vitillo-cost]

<details class="knowledge-check">
<summary>Two teams want to split a service, but both services would keep reading and writing the same tables. What have they actually gained?</summary>

Little. The database structure is still part of both services' interface, one's queries can still hurt the other, and the network call is added. Either give each side its own data and an API between them, or keep them together.

</details>

## Take it with you

Ask who owns it, what data and rules it carries, and what operating it separately costs. Split when the gains in those three are concrete and the costs are acceptable, not because of a count of teams or modules.

## References

[^vitillo-why]: Vitillo, R., *Understanding Distributed Systems*, Ch. 12 "Functional decomposition," §12.1 Microservices, printed pp. 103–104 (PDF pp. 105–106; edition not verified).
[^ddia-people]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 1 "Microservices and Serverless," printed pp. 21–22 (PDF pp. 45–46). Supports service ownership, per-service databases, the operating cost, and the "people problem" statement.
[^vitillo-cost]: Vitillo, *Understanding Distributed Systems*, Ch. 12 §12.1.2 Costs, printed pp. 106–108 (PDF pp. 108–110). Supports remote-call overhead, integration testing, on-call, eventual consistency, and the dozens-of-teams remark, which is the author's opinion.
[^vitillo-start]: Vitillo, *Understanding Distributed Systems*, Ch. 12 §12.1.3 Practical considerations, printed pp. 108–109 (PDF pp. 110–111).
