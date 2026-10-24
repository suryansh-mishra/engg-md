---
title: "Range, hash, and consistent hashing"
subtitle: "Three ways to map a key to a shard, and what each one makes cheap or expensive."
description: "Compare key-range, hash, hash-range, and consistent-hash placement, work through why hash mod N moves most keys, and see what consistent hashing does and does not balance."
readingTime: "7 min"
---

A placement scheme is the function from partition key to shard. It decides whether range scans are cheap, whether neighbouring keys share a shard, and how much data moves when the cluster changes size.

## Range: keys stay in order

Key-range sharding gives each shard a contiguous range of keys. Range scans are easy because neighbouring keys sit together. The cost is skew: with a timestamp key, all current writes hit the newest range.[^ddia-range]

## Hash: neighbours scatter on purpose

A good hash function spreads even similar keys, such as consecutive timestamps, evenly across its output. Hash-range sharding assigns each shard a contiguous range of hash values and can split a shard when it grows or heats up. The price is that range queries over the partition key now touch every shard. If the key is composite and only its first column is the partition key, a range over later columns stays on one shard.[^ddia-hash]

Hash functions built into a programming language may give different results in different processes, so a sharding hash needs a stable, specified function.[^ddia-range]

## Why `hash % N` is a trap

Assign a key to node `hash % N` and every change to N remaps most keys. Take hash values 0 through 11 going from three nodes to four:

| hash | 0 | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 | 10 | 11 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| mod 3 | 0 | 1 | 2 | 0 | 1 | 2 | 0 | 1 | 2 | 0 | 1 | 2 |
| mod 4 | 0 | 1 | 2 | 3 | 0 | 1 | 2 | 3 | 0 | 1 | 2 | 3 |

Only hashes 0, 1, and 2 stay put: nine of twelve keys move, and the pattern repeats every twelve values, so about 75% in general. A fourth node should need only about a quarter of the data. DDIA and Xu both describe this reshuffle as the reason to avoid mod N.[^ddia-range][^xu-ring]

## Consistent hashing

DDIA defines a consistent hashing algorithm by two properties: roughly equal key counts per shard, and as few keys as possible moving when the shard count changes. The word "consistent" has nothing to do with replica or ACID consistency.[^ddia-ch]

The classic form places nodes and keys on a ring; a key belongs to the first node clockwise from its position. In the diagram, adding D at 55 takes keys 45 and 52 from C. Keys 5, 25, 65, and 90 stay.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/mod-n-vs-hash-ring.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/mod-n-vs-hash-ring.svg" width="960" height="540" loading="lazy" alt="Left: hash values 0 to 11 under mod 3 and mod 4, where nine of twelve change node. Right: a ring with nodes A, B, C and a new node D that takes only two of six sample keys from C." />
  </a>
  <figcaption>The same change moves 75% of keys under mod N but only the new node's arc on a ring.</figcaption>
</figure>

With only a few nodes, ring segments can be very uneven. Virtual nodes give each physical node many positions to smooth this out, and Xu's chapter presents them for that reason.[^xu-ring] Cassandra and ScyllaDB take a related approach, giving each node many ranges with random boundaries so imbalances tend to even out. DDIA also names rendezvous (highest random weight) and jump consistent hashing as alternatives, where a new node takes individual keys scattered across the others rather than ranges.[^ddia-ch]

## What it still does not balance

Evenly spread *keys* are not evenly spread *load*. DDIA states that consistent hashing does not make actual load uniform if some keys carry far more data or traffic. Xu's chapter claims consistent hashing mitigates hotspot keys; I follow DDIA and Vitillo instead: a single hot key still lands on one node whatever the placement function.[^ddia-hot][^vitillo]

| Scheme | Range scan on the key | Skew risk | Cost of adding a node |
| --- | --- | --- | --- |
| Key range | Cheap | Hot spots on nearby keys | Split a range |
| Hash mod N | Scattered | Low for distinct keys | Most keys move |
| Hash range | Scattered | Low for distinct keys | Split a hash range |
| Consistent hash | Scattered | Statistical, not guaranteed | Only a fraction moves |

<details class="knowledge-check">
<summary>An analytics team needs "all events for customer 7 between two dates" and also wants even write spread. Which placement fits?</summary>

A composite key whose partition key is the customer and whose second column is the timestamp, hashed on the customer. All of a customer's events share a shard, so the date range stays on one shard. The risk is that one very large customer becomes a hot key.

</details>

## Take it with you

Pick range placement when ordered scans matter and you can handle skew, hash placement when spread matters, and avoid `hash % N` for anything that will resize. A better placement function moves less data; it does not make a hot key cooler.

## References

[^ddia-range]: Kleppmann, M. and Riccomini, C., *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), Ch. 7 "Sharding by Key Range," "Sharding by Hash of Key," and the mod N discussion, printed pp. 256–259 (PDF pp. 280–283). Supports range scans, timestamp hot spots, language-default hashes differing across processes, and the mod N reshuffle when a fourth node is added to three; the twelve-key table and its 9-of-12 count are my own arithmetic.
[^ddia-hash]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 7 "Sharding by hash range," printed p. 261 (PDF p. 285). Supports hash ranges, splitting, inefficient range queries, and composite keys.
[^ddia-ch]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 7 "Consistent hashing," printed pp. 262–263 (PDF pp. 286–287). Supports the two properties, the naming caveat, random-boundary ranges per node, and rendezvous and jump hashing.
[^xu-ring]: Xu, A., *System Design Interview*, supplied PDF, Ch. 5 "Design Consistent Hashing," PDF pp. 72–83 (printed page numbers not reliably visible in the supplied copy). Supports the rehash problem, the ring, and virtual nodes.
[^ddia-hot]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., Ch. 7 "Skewed Workloads and Relieving Hot Spots," printed pp. 263–264 (PDF pp. 287–288). Supports uniform key distribution not meaning uniform load.
[^vitillo]: Vitillo, R., *Understanding Distributed Systems*, Ch. 13 "Partitioning," printed pp. 128–134 (PDF pp. 130–136; edition not verified). Supports range versus hash partitioning, mod N reshuffling, and splitting hot keys.
