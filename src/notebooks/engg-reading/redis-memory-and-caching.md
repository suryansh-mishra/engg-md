---
title: "In-memory serving and caching"
subtitle: "Redis serves rich data structures from memory, which makes it fast and easy to misuse: memory is finite, replication is asynchronous, and a cache entry is not guaranteed to be the transactional latest."
description: "Why Redis exists, how its data structures, memory, expiry, eviction, replication and persistence work, what a failover can lose, and why a write-through cache does not give transactional freshness, with a MULTI/EXEC trace run on a local Redis 8.8.0."
readingTime: "11 min"
---

Redis keeps data in RAM and exposes **data structures**, not just key-to-bytes lookups: strings, hashes, lists, sets, sorted sets, streams. The point is that a network round trip to a server holding the structure is cheaper than rebuilding the answer, and the server keeps the structure maintained: `ZADD` updates a leaderboard that is already ordered, and a `ZRANGE` or `ZREVRANGE` reads the top ten. (Those are two commands; doing both atomically would need a transaction or a script.) Everything else in this study follows from two facts: memory is the scarce resource, and in a common deployment Redis is used as a cache or a derived view, with the authoritative copy in a database. That is the role this study chooses to examine, not something Redis itself requires; Redis can be configured as a primary store, and the persistence and replication sections show what that costs.

Version note: the Redis documentation was retrieved from `redis.io/docs/latest` on 2026-10-23 and does not show a single version string on the pages read. The `MULTI` trace was run by the author against a local `redis-server` 8.8.0 on loopback. Some documentation pages mention features newer than 8.8.0, so check your own server's `INFO server` before relying on a newer behavior.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/domain-redis-memory-replication.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/domain-redis-memory-replication.svg" width="960" height="540" loading="lazy" alt="A client write acknowledged by a Redis primary before an asynchronous replica receives it, the primary failing, and the replica being promoted without the acknowledged write; beside it a database that holds the committed value and a cache write that can arrive out of order." />
  </a>
  <figcaption>An acknowledged Redis write can exist only on the primary; if a replica that missed it is promoted, the write is gone from the cluster's view. A cache entry can also be behind the database.</figcaption>
</figure>

## Structures and what they cost

Choose the structure for the access pattern, then read each command's documented complexity. A sorted set is implemented with a skip list plus a hash table once it is large (small ones use a compact encoding), so adding is O(log N) and a range read is O(log N + M) for M returned elements, not O(log N) for any output size; many hash commands are O(1) while `HGETALL` is O(N).[^rd-types] Small hashes, lists, sets, and sorted sets use compact encodings, with thresholds you can configure, and the documentation advises representing objects as small hashes rather than one key per field because small hashes are encoded in very little space.[^rd-mem] On a local server, `OBJECT ENCODING` reported `embstr` for a short string and `listpack` for a two-field hash. For one key, `MEMORY USAGE` reports bytes including allocation overhead.[^rd-memusage]

A single command can also be the problem. The documentation notes that `KEYS` and `SMEMBERS` on large collections can block the server for seconds, while `SCAN`-family commands iterate in small steps with weaker guarantees, so elements may be returned more than once or be missed if they change during the scan.[^rd-scan]

## Memory: limits, overhead, and what eviction does

With `maxmemory` set, Redis evicts keys according to the policy: `noeviction` rejects writes that need memory, the `allkeys-*` policies choose among all keys, and the `volatile-*` policies only among keys with a TTL. LRU and LFU are approximated by sampling a number of keys controlled by `maxmemory-samples`.[^rd-evict] Three details matter:

- Replication and AOF buffers are not counted toward the `maxmemory` limit for eviction, and a large command can overshoot it.[^rd-evict]
- Freed memory is not always returned to the operating system, so resident set size can stay high even when the dataset shrinks.[^rd-mem]
- Per-key metadata for expiry has a cost, so a very large number of tiny keys, each with a TTL, is not free.[^rd-expire]

This study's synthesis: sizing a cache is three numbers, not one. They are dataset size, per-key overhead times key count, and fork or buffer headroom. Measure the last two on your own data with `INFO memory` and `MEMORY USAGE` instead of dividing bytes by value size.

## Expiry is not eviction

**Expiry** removes keys whose TTL has passed. Redis does this passively when a key is accessed and also with a periodic active pass that samples keys, so an expired key can linger in memory briefly. The expiry documentation says a replica does not expire keys independently; the primary synthesizes a `DEL` for it and its replicas, but a replica still holds the expiry times, so when it is promoted it can expire keys on its own.[^rd-expire] The replication documentation adds that a replica may briefly still hold keys that are logically expired because the primary's `DEL` has not arrived, and that it uses its own clock to report such a key as absent, but only for read operations that do not violate the consistency of the data set; physical removal still waits for the primary's `DEL`.[^rd-repl] **Eviction** removes live keys because memory is full. Watch `evicted_keys` and `expired_keys`, plus `keyspace_hits` and `keyspace_misses` in `INFO stats`, to tell the two apart.[^rd-evict] Read [TTL and eviction](/system/learn/ttl-and-eviction/) for the cache-policy view.

## Replication, WAIT, and what a failover can lose

A replica copies the primary's command stream asynchronously. The pair share a replication ID and an offset, so a reconnecting replica can ask for a partial resync from the backlog, and otherwise falls back to a full resync using an RDB snapshot.[^rd-repl] Because replication is asynchronous, the primary can answer a client before any replica has the write. `WAIT numreplicas timeout` blocks until that many replicas acknowledge the connection's earlier writes or the timeout passes, and it returns the number of replicas that did acknowledge in either case, so the client must compare the returned count with what it needed. A short count does not undo the `SET`; the write is applied on the primary regardless. Do not confuse this server-side `WAIT` timeout, which gives a count, with a network timeout where no reply arrives and the outcome is unknown. `WAIT` reduces the loss window, but the documentation states it does not make Redis a strongly consistent store, since failover is a best-effort promotion and can still choose a replica that missed the write.[^rd-wait] Redis Cluster's specification says the same about acknowledged writes: they can be lost, and when a partition heals the last failover wins.[^rd-cluster] Sentinel's configuration is "eventually consistent" across Sentinels.[^rd-sentinel]

The documentation also warns about a recovery mistake: if a primary restarts empty and replicas reconnect, they synchronize to the empty state and the data is wiped.[^rd-repl] Combined with persistence settings, that is the failure to rehearse.

## Persistence tradeoffs

**RDB** snapshots fork a child and write a point-in-time file using copy-on-write memory; they are compact and good for backups, but a crash loses everything since the last snapshot. **AOF** appends write commands, with `appendfsync always`, `everysec`, or `no`. With `everysec` a crash can lose about a second of writes. Since Redis 7.0 the AOF is multi-part, with rewrites to keep it compact. You can also disable persistence, which the documentation says is sometimes done for pure caches.[^rd-persist] Forking a large instance has a cost in latency and memory that you should measure on your own workload; this study does not quote a number.

## Transactions are not rollback

`MULTI` / `EXEC` runs queued commands sequentially without other clients' commands in between, but it has no rollback. A queueing error aborts the transaction, while an error at execution time leaves earlier and later commands applied.[^rd-tx] A trace on the local 8.8.0 server:

```text
MULTI
SET a 1            -> QUEUED
LPUSH a x          -> QUEUED
SET b 2            -> QUEUED
EXEC               -> 1) OK  2) WRONGTYPE ...  3) OK
GET a -> 1    GET b -> 2
```

The second command failed at execution time, yet `a` and `b` were both written. `WATCH` adds optimistic check-and-set, not multi-key rollback.[^rd-tx]

## A write-through cache is not the transactional latest

A cache write that follows a database commit can arrive late, out of order, or not at all. This is the study's own trace, not a Redis behavior:

| Step | Database | Cache |
| --- | --- | --- |
| Writer 1 commits `v=1` | 1 | (empty) |
| Writer 2 commits `v=2` | 2 | (empty) |
| Writer 2 writes cache | 2 | 2 |
| Writer 1's delayed cache write lands | 2 | **1** |

The cache now holds a value older than the database until a TTL expires or another write replaces it, so synchronous write-through narrows the window but does not guarantee the cache holds the latest committed state. Mitigations help only if they are enforced atomically: a version stamp does nothing unless the cache write itself refuses to replace a higher version (for example in a script or a `WATCH` transaction, or with a version floor), and deleting the key on write cannot stop a reader that read the old row before the delete from filling the cache afterwards. TTLs bound the damage. The core lessons cover the patterns: [cache-aside and write patterns](/system/learn/cache-aside-and-write-patterns/), [stampedes and concurrent fills](/system/learn/stampedes-and-concurrent-fills/), and [cache failure and database fallback](/system/learn/cache-failure-and-database-fallback/). For locks and fencing, see [replication, partitioning, and coordination](/system/reading/etcd-raft-and-coordination/).

## Limits and tradeoffs

- Memory is cost: RAM is expensive per byte, and a cache that cannot hold the working set only moves load to the database.
- Speed is not safety: asynchronous replication and everysec fsync buy latency with a loss window.
- A cache hides database problems until it fails; plan a cold-cache load test and [database fallback](/system/learn/cache-failure-and-database-fallback/).
- Rich commands can be O(N); one slow command delays others.

## What to inspect

`INFO memory`, `INFO stats` (`evicted_keys`, `expired_keys`, hits and misses), `INFO replication` for offsets, `MEMORY USAGE` and `OBJECT ENCODING` for specific keys, and `SCAN` in place of `KEYS` on large databases.

<details class="knowledge-check">
<summary>A primary acknowledges `SET`, then crashes before its replica receives it, and the replica is promoted. Where did the write go, and does `WAIT 1 100` before replying prevent it?</summary>

The write existed in the failed primary's memory, and may also be in its AOF or RDB file on disk if persistence was on, but the promoted replica does not have it, so clients talking to the new primary lose it unless the old copy is somehow recovered and reconciled. `WAIT 1 100` returns how many replicas acknowledged before the 100 ms timeout; if it returns 1 the loss is far less likely, and if it returns 0 the `SET` still stands on the primary and the client knows it is under-replicated. The documentation says even a replicated write can be lost because failover is best-effort. Use a database for writes that must not be lost.

</details>

## Reading sequence

1. Redis docs, [Key eviction](https://redis.io/docs/latest/develop/reference/eviction/) and [Expire](https://redis.io/docs/latest/commands/expire/), the sections on policies, sampling, and how expiry works.
2. [Replication](https://redis.io/docs/latest/operate/oss_and_stack/management/replication/) and [WAIT](https://redis.io/docs/latest/commands/wait/).
3. [Persistence](https://redis.io/docs/latest/operate/oss_and_stack/management/persistence/), the RDB and AOF advantages and disadvantages.
4. [Transactions](https://redis.io/docs/latest/develop/using-commands/transactions/), the errors-inside-a-transaction section.
5. [Memory optimization](https://redis.io/docs/latest/operate/oss_and_stack/management/optimization/memory-optimization/).
6. [Redis cluster specification](https://redis.io/docs/latest/operate/oss_and_stack/reference/cluster-spec/), the write safety section.

## Take it with you

Redis trades durability and consistency for memory-speed structures in its default replicated configuration. Know which of eviction, expiry, replication lag, and fsync policy can remove or lose data, and if you use it as a cache, keep the authoritative copy in a store that can say what committed.

## References

[^rd-types]: Redis documentation (latest, retrieved 2026-10-23), "Redis sorted sets" (implementation note: skip list plus hash table, O(log N) adds), "ZRANGE" (complexity O(log(N)+M) for M elements returned) and "Redis hashes" (per-command complexities such as O(1) `HGET` and O(N) `HGETALL`). The note that small sorted sets use a compact encoding is from the memory-optimization page below. https://redis.io/docs/latest/develop/data-types/sorted-sets/, https://redis.io/docs/latest/commands/zrange/ and https://redis.io/docs/latest/develop/data-types/hashes/
[^rd-mem]: Redis documentation, "Memory optimization": compact encodings for small aggregates with configurable thresholds, and freed memory not always returned to the OS. https://redis.io/docs/latest/operate/oss_and_stack/management/optimization/memory-optimization/
[^rd-memusage]: Redis documentation, "MEMORY USAGE": bytes for a key and value including administrative overhead. https://redis.io/docs/latest/commands/memory-usage/ The `OBJECT ENCODING` observations are the author's, from a local Redis 8.8.0.
[^rd-scan]: Redis documentation, "SCAN": incremental iteration, the blocking cost of `KEYS` and `SMEMBERS`, and the limited guarantees of scanning a changing collection. https://redis.io/docs/latest/commands/scan/
[^rd-evict]: Redis documentation, "Key eviction": `maxmemory`, the eviction policies, sampled approximate LRU and LFU, replication and AOF buffers not counted, command overshoot, and the `INFO` fields. https://redis.io/docs/latest/develop/reference/eviction/
[^rd-expire]: Redis documentation, "EXPIRE" (how Redis expires keys): passive and active expiry, a synthesized `DEL` sent to replicas and the AOF, replicas keeping expire times and a promoted replica expiring keys itself, and expire metadata cost. https://redis.io/docs/latest/commands/expire/
[^rd-repl]: Redis documentation, "Replication": asynchronous replication, replication ID and offset, partial and full resynchronization, the empty restarted primary wiping replicas, and "How Redis replication deals with expires on keys" (replicas wait for the primary's `DEL`, report logically expired keys as absent for reads that keep replication consistent, and expire independently after promotion). https://redis.io/docs/latest/operate/oss_and_stack/management/replication/#how-redis-replication-deals-with-expires-on-keys
[^rd-wait]: Redis documentation, "WAIT": returns the number of replicas that acknowledged both on success and on timeout (the client should compare it with what it required), and does not make Redis a strongly consistent store; failover promotion is best-effort. https://redis.io/docs/latest/commands/wait/
[^rd-cluster]: Redis documentation, "Redis cluster specification", the write safety section: asynchronous replication, lost acknowledged writes, and last failover wins. https://redis.io/docs/latest/operate/oss_and_stack/reference/cluster-spec/
[^rd-sentinel]: Redis documentation, "High availability with Redis Sentinel": configurations are eventually consistent across Sentinels. https://redis.io/docs/latest/operate/oss_and_stack/management/sentinel/
[^rd-persist]: Redis documentation, "Redis persistence": RDB snapshots by fork and copy-on-write, AOF `appendfsync` modes, about one second of loss at `everysec`, multi-part AOF since 7.0, and disabling persistence for caches. https://redis.io/docs/latest/operate/oss_and_stack/management/persistence/
[^rd-tx]: Redis documentation, "Transactions": sequential isolated execution, no rollback, queueing versus execution errors, and `WATCH`. The trace shown is the author's, from a local Redis 8.8.0. https://redis.io/docs/latest/develop/using-commands/transactions/
