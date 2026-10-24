---
title: "Partition keys and hot spots"
subtitle: "The key that decides where data lives also decides which queries stay cheap and which node melts."
description: "How a partition key controls data placement and query cost, what makes a key skewed or monotonic, and why hashing alone does not fix a hot key."
readingTime: "7 min"
---

A partition key decides which shard holds a record. All records with the same key land together, so the key controls which lookups touch one shard, which touch all of them, and whether load spreads evenly or piles onto a single node.[^ddia-pros]

## What the key costs you

Finding a record is fast if you know its shard and an inefficient search across all shards if you do not. The scheme is also hard to change later. A write that must update related records in several shards needs a distributed transaction, which is usually much slower than a single-node transaction.[^ddia-pros] MongoDB's docs likewise say queries that include the shard key can target specific shards, while others are broadcast to all shards, and that you should consider your most common queries when picking one.[^mongo-key]

Sharding is also optional. If a single machine can handle your data and write volume, DDIA says it is often better to avoid it. If the problem is read throughput, read scaling from the previous lessons may suffice.[^ddia-pros]

## Three properties of a key

MongoDB's guidance names three:

- **Cardinality.** A low-cardinality key limits how many chunks, and so effective shards, there can be. A key with seven distinct values cannot use more than seven.
- **Frequency.** If a few values dominate, the chunks holding them become bottlenecks and may be indivisible.
- **Monotonic growth.** A key that only increases sends every new insert to the shard holding the top of the range.[^mongo-key]

High cardinality alone does not guarantee even distribution.[^mongo-key] DDIA gives the same pattern for timestamp keys: with one shard per month, all current writes go to this month's shard, while a prefix such as a sensor ID spreads the writes but turns a multi-sensor time-range query into one query per sensor.[^ddia-skew]

## A worked example

A ticketing service stores orders. A flash sale sends 100,000 writes in a minute to one event. Five shards, illustrative numbers.

| Key | Writes per shard (thousands) | Cost |
| --- | --- | --- |
| `event_id` | 100, 0, 0, 0, 0 | One hot shard; other four idle |
| `order_id` | 20, 20, 20, 20, 20 | Fetching all orders for the event asks every shard |
| `event_id` + suffix 0 to 4 | Depends on placement | Reads must combine five keys |

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/hot-key-shard-load.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/hot-key-shard-load.svg" width="960" height="540" loading="lazy" alt="Three bar charts of write load across five shards. Keyed by event id, one shard has 100 thousand writes and the rest zero. Keyed by order id, each has 20 thousand. Keyed by event id plus a suffix, one possible placement gives 40, 20, 20, 20, and 0 thousand." />
  </a>
  <figcaption>Spreading a hot key trades write balance for read fan-in, and placement still matters.</figcaption>
</figure>

The third row is the technique DDIA describes: append a random number to a known-hot key so writes divide across several keys. Reads must then read every sub-key and combine them, the read volume per shard is not reduced, and you need bookkeeping to track which keys are split.[^ddia-hot]

## Hashing does not cure a hot key

Hashing a key spreads *different* keys evenly. It cannot split *one* key, because all its writes hash to the same place. DDIA states that consistent hashing makes keys uniformly distributed but not the actual load: a celebrity post can still overload one server.[^ddia-hot]

Even with the suffix trick, placement is probabilistic. If five sub-keys land independently and uniformly on five shards, I compute that on average about 3.4 shards receive any of them (5 × (1 − (4/5)⁵)), so some collide. Treat that figure as my own illustration under those assumptions, not as a measurement. Other options include giving a hot key a dedicated shard, which range or hash-range schemes allow, though it may need manual or automated detection. Hot keys also change over time, and some are hot for reads rather than writes, which needs a different remedy.[^ddia-hot]

<details class="knowledge-check">
<summary>A team shards by <code>user_id</code> using a good hash function, and one account generates 40% of the traffic. Why did hashing not help, and what are two options?</summary>

Hashing spreads distinct keys, but all traffic for that one user_id still hits one shard. Options: give it a dedicated shard or machine, or split its keys by a suffix and accept read fan-in and bookkeeping. Which fits depends on whether the load is reads or writes.

</details>

## Take it with you

Choose a partition key from your actual queries and load, not from the schema. Check cardinality, frequency, and monotonic growth, and plan for the one key that gets far more traffic than the rest.

## References

[^ddia-pros]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 7 "Pros and Cons of Sharding," printed p. 253 (PDF p. 277). Supports the partition key, the cost of cross-shard access, difficulty of changing the scheme, distributed transactions, and avoiding sharding if one node suffices.
[^ddia-skew]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 7 "Sharding of Key-Value Data" and "Sharding by Key Range," printed pp. 255–257 (PDF pp. 279–281). Supports skew, hot shards and keys, and the timestamp hot spot with a sensor-ID prefix.
[^ddia-hot]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 7 "Skewed Workloads and Relieving Hot Spots," printed pp. 263–264 (PDF pp. 287–288). Supports consistent hashing not equalizing load, dedicated hot-key shards, random-suffix splitting with read fan-in and bookkeeping, and load changing over time.
[^mongo-key]: MongoDB Manual, "Choose a Shard Key," and "Sharding" (query routing and targeted versus broadcast operations). Supports cardinality, frequency, monotonic change, and query targeting. https://www.mongodb.com/docs/manual/core/sharding-choose-a-shard-key/ and https://www.mongodb.com/docs/manual/sharding/
