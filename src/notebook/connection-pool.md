---
title: "Connection pool"
description: "A bounded set of reusable connections, not a way to get unlimited capacity."
---

A connection pool keeps a limited set of already-open connections, typically to a database or another service, and lends them to callers so each request does not pay for a new TCP and TLS handshake or a fresh login.[^redis] The limit is the point. When every connection is in use, callers wait, and they should give up after a timeout instead of waiting forever. A larger pool is not more capacity: the server has its own ceiling, such as PostgreSQL's `max_connections`, and a small pool often performs better than a large one.[^pg] [^hikari] The pitfall is adding it up wrong. Each application instance has its own pool, so total connections are instances times pool size, and autoscaling the application can exhaust the database. Leaked connections, long transactions, and slow queries hold slots and show up as queueing in the application. See [connection pools and database limits](/system/learn/connection-pools-and-database-limits/).

[^redis]: Redis documentation, ["Connection pools and multiplexing"](https://redis.io/docs/latest/develop/clients/pools-and-muxing/): a pool reuses connections; a multiplexer shares one.
[^pg]: PostgreSQL documentation, ["Connections and Authentication"](https://www.postgresql.org/docs/current/runtime-config-connection.html), `max_connections` (default typically 100; it sizes shared resources; some slots are reserved).
[^hikari]: HikariCP project wiki, ["About Pool Sizing"](https://github.com/brettwooldridge/HikariCP/wiki/About-Pool-Sizing): small pools; threads wait on the pool; sizing is a heuristic to test.
