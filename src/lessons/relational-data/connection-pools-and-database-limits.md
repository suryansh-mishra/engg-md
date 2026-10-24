---
title: "Connection pools and database limits"
subtitle: "A pool limits how many requests use the database at once. It does not make the database bigger."
description: "Why applications pool database connections, how pool sizes across instances add up against server limits, what transaction pooling in PgBouncer breaks, and how to reason about queues instead of formulas."
readingTime: "6 min"
---

Opening a database connection takes time and holds server resources while it stays open. Applications therefore keep a small set of open connections and lend them to requests. That set is a connection pool.

A pool is a concurrency limit and a queue, not extra database capacity.

## What a pool does

A request borrows a connection, runs one transaction or a few statements, and returns it. If every connection is busy, the next request waits. Two effects follow:

- The pool **caps** how many statements one application process can have running on the database at once, which protects the database from a burst.
- The pool **adds a wait**. Time spent waiting for a connection is part of request latency, even though the database has not yet seen the query. This is the queueing described in [Concurrency and capacity](/system/learn/concurrency-and-capacity/).

A request that holds a connection while it calls another service, waits on a user, or waits on a lock keeps that connection unavailable to others. Keep connection-holding work short, as in [Transaction boundaries](/system/learn/transaction-boundaries/).

## The server has its own limit

PostgreSQL's `max_connections` sets the maximum number of concurrent connections. It is fixed at server start, defaults to a modest value, and the setting sizes shared resources, so raising it is not free. Some slots are reserved for administrative use.[^pg-conn]

The arithmetic surprises people. With illustrative numbers, 12 instances each keeping a pool of up to 10 connections can open 120 together, which exceeds a limit of 100 even though each pool looks small. Every deploy, autoscaling event, or extra service adds to the total.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/relational-data/pools-and-limits.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/relational-data/pools-and-limits.svg" width="960" height="540" loading="lazy" alt="Three application instances, each with its own connection pool and request queue, connect through an optional proxy to one database server with a server-wide connection limit. A note says total connections are instances times pool size plus other clients, and must fit under the limit." />
  </a>
  <figcaption>Pool sizes of every instance add up against one server-wide limit. The pool controls concurrency, not capacity.</figcaption>
</figure>

## Bigger is not faster

More concurrent queries do not mean more throughput once the database is limited by CPU, disk, or locks. Beyond that point, extra connections add contention and move the queue inside the database. When a pool is exhausted, first ask why connections are held so long: slow queries, lock waits, idle-in-transaction sessions, or remote calls.

There is no universal pool-size formula. The right size depends on query cost, hardware, and what else shares the server. Find it by load-testing realistic data and watching queue wait and database saturation, as in [Bottlenecks and load tests](/system/learn/bottlenecks-and-load-tests/). The PostgreSQL documentation on Serializable isolation advises controlling the number of active connections, using a pool if needed, as an important performance consideration that matters even more on a busy system using Serializable transactions.[^pg-iso]

Set a **timeout on waiting for a connection**, so a request fails visibly instead of piling up. An unbounded queue turns overload into growing latency.

## External poolers and their trade-offs

When many instances would open too many server connections, a separate pooler such as PgBouncer can sit in between, multiplexing many client connections over fewer server connections.[^pgb-features] Its modes are:

- **Session:** a server connection belongs to a client for its whole session.
- **Transaction:** a server connection is assigned only for one transaction.
- **Statement:** a server connection is assigned per statement, which rules out multi-statement transactions.

Transaction pooling uses server connections most efficiently, but a client may get a different server connection for each transaction. Session-state features then break or need care: `SET`, `LISTEN`, session-level advisory locks, `WITH HOLD` cursors, some temporary tables, and protocol-level prepared statements unless configured.[^pgb-features]

PgBouncer has its own limits: a pool size of server connections per user and database pair, a separate limit on client connections, and a `query_wait_timeout` that disconnects clients queued too long.[^pgb-config] Confirm defaults for your version. They are separate from the database's own limit.

## Watch the right signals

Pool wait time, in-use versus idle connections, connection errors, and database-side active sessions show whether the pool, the database, or the code holding connections is the limit. Percentiles, as in [Latency, throughput, and percentiles](/system/learn/latency-throughput-and-percentiles/), show the user-facing effect.

<details class="knowledge-check">
<summary>Requests queue for connections and latency rises. A colleague proposes doubling the pool size. What do you check first?</summary>

Check whether the database itself is saturated, and why connections are held so long. If the database is already at its limits, a larger pool only adds contention. Also check that the combined pool sizes across instances stay under the server's connection limit.

</details>

## Take it with you

A pool bounds concurrency and creates a queue. Add up every pool against the server limit, keep connection-holding work short, and size by measurement, not by formula.

## References

[^pg-conn]: PostgreSQL documentation (current docs, version 18), "19.3. Connections and Authentication": `max_connections` (set at server start, default typically 100, sizes shared resources, reserved slots). https://www.postgresql.org/docs/current/runtime-config-connection.html
[^pg-iso]: PostgreSQL documentation (current docs, version 18), "13.2. Transaction Isolation," Serializable isolation level: control the number of active connections, using a pool if needed. https://www.postgresql.org/docs/current/transaction-iso.html
[^pgb-features]: PgBouncer documentation, "Features": pooling modes (session, transaction, statement) and the session features that transaction pooling breaks. https://www.pgbouncer.org/features.html
[^pgb-config]: PgBouncer documentation, "Configuration": `default_pool_size`, `max_client_conn`, `query_wait_timeout`. https://www.pgbouncer.org/config.html
