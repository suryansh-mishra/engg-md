---
title: "One application, one database"
subtitle: "The smallest design that works, what it lacks, and what to check first."
description: "Start from a browser, one application, and one PostgreSQL database; compare same-host and separate-host placement, name what this design does not protect against, and decide what to measure before adding anything."
readingTime: "6 min"
---

The smallest design that serves a request has three parts: a browser, one application, and one PostgreSQL database. Start here, and add a component only when you can name the problem it solves.

## The minimal topology

The browser speaks [HTTP](/notebook/http/) to the application. Only the application speaks SQL to the database and holds its credentials. The browser never connects to PostgreSQL. The application and database can share one host or run on two, and PostgreSQL accepts connections over TCP/IP in both cases.[^arch]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of two minimal placements">
  <a href="/images/lessons/foundations/minimal-topology.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the minimal topology diagram at full size">
    <img src="/images/lessons/foundations/minimal-topology.svg" alt="Two options side by side. Option A: a browser sends HTTP to an application, which sends SQL to PostgreSQL, with the application and PostgreSQL inside one host. Option B: the application runs on host 1 and PostgreSQL on host 2, connected by SQL over TCP/IP. The browser has no SQL and no credentials; the application holds the database credentials. A footer says neither option survives loss of the database host, and recovery depends on backups restored in a test." width="840" height="410" loading="lazy" />
  </a>
  <figcaption>Figure 1. Same host or separate hosts: the request path is the same, and the database credentials stay with the application.</figcaption>
</figure>

On one host, the database call stays on the machine, and there is one thing to run. On separate hosts, the application and database can be sized, restarted, and secured independently. The cost is that the application-to-database hop is now a network call. It can be slow, can time out, and can leave the same unknown outcome as in [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

## What this design does not give you

Neither placement protects against losing the database host. A log flush survives a crash and restart, as in [Reads, writes, and commit](/system/learn/reads-writes-and-commit/), but not the loss of the disk. Recovery then depends on a backup, and a backup that has never been restored in a test is not evidence you can recover. Moving the database to its own host does not add durability by itself. It changes what fails together.

## Check before you change

When requests are slow or failing, measure first. Only the `EXPLAIN` behavior in the first row is cited; the changes in the last column are common design options with trade-offs, stated as this course's reasoning, not as sourced facts.

| Symptom | Check first | Possible change and its cost |
| --- | --- | --- |
| One query is slow | `EXPLAIN` shows the plan the planner generates; `EXPLAIN ANALYZE` also runs the query and reports actual times, so use it carefully on writes.[^explain] | Add an index: faster reads, slower writes, more storage. |
| Slow even when queries are fast | Compare time in the database call with time in handler code (see [What a server does while it waits](/system/learn/server-work-and-waiting/)). | Optimize or offload CPU work. A thread or process can add parallel capacity only up to the available cores. |
| Requests queue while CPU is low | Count waiting requests, open connections, and any connection pool limit. | Raise limits or bound waiting. Larger limits push more load onto the database. |
| Callers see timeouts | Compare the timeout with observed latency percentiles and the caller's deadline. | Adjust timeouts and add bounded retries, which need an idempotency contract. |

These optional components each add something to run and something that can fail. As with the table, the descriptions are this course's design trade-offs, not attributed facts:

- **Cache:** reduces repeated database reads. It can serve stale data and needs an invalidation rule.
- **Queue:** moves slow work out of the request. The caller no longer learns the final result immediately.
- **Load balancer:** spreads requests across several application instances. It is another hop and another failure point, and the instances must not keep needed state in memory.

This is design reasoning, not a prescription. Add one only when a measurement points to the problem it addresses.

<details class="knowledge-check">
<summary>You move PostgreSQL to its own host. Does the system now survive losing the database disk? What new failure appears?</summary>

No. Placement does not add durability; only a restorable backup or another copy does. The new failure is the network call between the application and the database, which can time out with an unknown outcome.

</details>

**Takeaway:** begin with a browser, one application, and one database. Know what that design does not protect against, measure before changing it, and add a component only for a named problem. Retrace the whole path in [Follow one request](/system/learn/follow-one-request/).

## References

[^arch]: PostgreSQL documentation, ["Architectural Fundamentals," §1.2](https://www.postgresql.org/docs/current/tutorial-arch.html). Client and server roles; a web server as a database client; client and server on different hosts; communication over TCP/IP.
[^explain]: PostgreSQL documentation, ["EXPLAIN"](https://www.postgresql.org/docs/current/sql-explain.html), "Description" and the "Important" note, and ["Using EXPLAIN," §14.1](https://www.postgresql.org/docs/current/using-explain.html). `EXPLAIN` displays the execution plan the planner generates; with `ANALYZE` the statement is actually executed and actual run times are added, and a statement's side effects still happen. Wrapping `EXPLAIN ANALYZE` in `BEGIN` and `ROLLBACK` discards a write's effects.
