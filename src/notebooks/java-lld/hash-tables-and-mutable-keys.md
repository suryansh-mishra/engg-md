---
title: "Hash tables and mutable keys"
subtitle: "A hash map finds a key by jumping to a bucket from its hash and then comparing with equals, so changing a key after insertion can make the entry exist but be impossible to find."
description: "Build a small separate-chaining hash table, read how bucket choice, collisions, load factor and resizing give amortized constant time, and watch a mutated key vanish from both the educational table and the JDK HashMap."
readingTime: "14 min"
---

Maps look up values by key in roughly constant time. This is the property that makes caches, indexes and registries practical, and it depends entirely on `hashCode` and `equals` behaving. You met those two methods in [identity, equality and hashCode](/java-lld/identity-equality-and-hashcode/). Here you see what a hash table does with them by reading a deliberately small implementation, then see the failure that every design reviewer looks for: a key that changes while it is stored.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/hash-tables-and-mutable-keys.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/hash-tables-and-mutable-keys.svg" width="960" height="540" loading="lazy" alt="A bucket array of sixteen slots with chains. A key's hash is spread, masked with bucket count minus one to choose bucket 5, then equals is checked along the chain. A second panel shows a key named draft stored in the bucket for draft; after it is renamed final, lookup of final goes to a different bucket and finds nothing, lookup of a new draft key goes to the old bucket but equals fails, and the entry is stranded. A resize panel shows sixteen buckets doubling to thirty-two when the thirteenth entry arrives." /></a>
  <figcaption>Figure 1. Find the bucket from the hash, then confirm with equals. Mutate the key and the entry is stranded in the wrong bucket.</figcaption>
</figure>

## How a lookup works

A **hash table** is an array of **buckets**. Each key is turned into an integer by `hashCode()`, and that integer chooses a bucket. Different keys can choose the same bucket, called a **collision**, so each bucket holds a short chain of entries and the table compares keys with `equals` to find the right one. `HashMap` is described as a "hash table based implementation of the Map interface" with "constant-time performance for the basic operations (get and put), assuming the hash function disperses the elements properly among the buckets".[^hashmap-api] The condition in that sentence is the whole story: constant time holds only if hashes spread well.

`MiniHashTable<K, V>` in the examples implements the same idea in about 140 lines, so you can read all of it. It is educational: it is not thread-safe, rejects `null` keys, and is not a replacement for the JDK class. The two key steps are:

```java
private static int spread(Object key) {
    int h = key.hashCode();
    return h ^ (h >>> 16);              // mix high bits into low bits
}
private static int indexFor(int hash, int bucketCount) {
    return hash & (bucketCount - 1);    // bucketCount is a power of two
}
```

The bucket count is always a power of two, so `hash & (bucketCount - 1)` keeps just the low bits, a fast way to take a remainder. Keeping only the low bits would ignore the high bits of the hash, so `spread` first folds the high half into the low half. (This mirrors the technique in the real `HashMap`, which I am describing from the educational code, not from the JDK source, which I did not read.) The lookup then walks the chain:

```java
for (Node<K, V> node = buckets[index]; node != null; node = node.next) {
    if (node.hash == hash && node.key.equals(key)) {   // cheap hash check first, equals second
        return node;
    }
}
```

`put` walks the same chain: if it finds an equal key it replaces the value and returns the previous value; otherwise it adds a new node at the head of the chain and returns `null`. The first test asserts `put("a", 1)` returns `null`, then `put("a", 2)` returns `1`, `get` returns `2`, `size` stays 1, `remove` returns `2`, and afterwards `get` returns `null`.

## Collisions and the cost of a bad hash

What if every key lands in the same bucket? The test defines `Colliding`, a record whose `hashCode` always returns 42. All five keys share one bucket, so `longestChain()` is 5, while `equals` (generated from the record's `id`) still tells them apart: `get(new Colliding(3))` finds `"v3"`. Removing one shrinks the chain to 4. The table is *correct* with a terrible hash, because `equals` decides identity. It is just no longer fast: a lookup is a walk down the whole chain. The `HashMap` documentation says the same: "using many keys with the same hashCode() is a sure way to slow down performance of any hash table", and it adds that when keys are `Comparable` the class "may use comparison order among keys to help break ties".[^hashmap-api] Correctness rides on `equals`; speed rides on `hashCode`.

This is why the contract from `Object` says equal objects must have equal hashes: if two equal keys hashed differently they would go to different buckets and the table could never find one with the other.[^object-api] Failing the contract the other way, equal keys with different hashes, is exactly the defect seeded in the review exercise in [trade-off prompts and failure review](/java-lld/tradeoff-prompts-and-failure-review/).

## Load factor and resizing

A table with 16 buckets and a million entries has chains averaging 60,000 long. The table avoids this by growing. The **load factor** is "a measure of how full the hash table is allowed to get before its capacity is automatically increased": when the number of entries exceeds the product of the load factor and the current capacity, "the hash table is rehashed ... so that the hash table has approximately twice the number of buckets", and the default load factor is 0.75.[^hashmap-api] `MiniHashTable` uses the same numbers, and the third test pins the exact moment:

```java
for (int i = 0; i < 12; i++) table.put(i, i * i);
assertEquals(16, table.bucketCount());   // 12 entries = 0.75 * 16: not yet exceeded
table.put(12, 144);
assertEquals(32, table.bucketCount());   // 13 > 12: doubled
```

Every entry is still found afterwards. A resize must re-place each node, because the bucket index depends on the bucket count. The example stores each node's hash so the resize does not call `hashCode` again.

### Why growth is still constant time on average

A single `put` that triggers a resize moves every node, so one insertion can be expensive. The claim "amortized constant time" is about the *average over many* insertions. The test counts total node moves while inserting 10,000 entries and asserts the count stays below two per insertion. The reasoning is a geometric series: resizes happen at 12, 24, 48, … entries, so the total moves are roughly `12 + 24 + 48 + … ≤ 2n`. I ran the test to confirm the bound for this table and this insertion pattern; the argument is the explanation and the test is an observation of one run. Do not read "O(1)" as "every operation takes the same time": the occasional resize shows up as a latency spike in a real service, which is why `HashMap`'s documentation suggests creating it with a sufficient capacity if you know how many mappings you will store.[^hashmap-api]

## The mutable-key failure

Now the part that bites. A key's bucket is computed at insertion. If the key then changes so that its `hashCode` changes, the entry sits in the *old* bucket while lookups go to the *new* one. The `Map` documentation names this: "great care must be exercised if mutable objects are used as map keys. The behavior of a map is not specified if the value of an object is changed in a manner that affects equals comparisons while the object is a key in the map."[^map-api] "Not specified" means anything may happen. The test shows what happens in practice, with a `Tag` class whose `equals` and `hashCode` both use a mutable `name`:

```java
Tag key = new Tag("draft");
table.put(key, "value");          // also put into a JDK HashMap
key.rename("final");
assertNull(table.get(key));       // lookup now hashes "final": wrong bucket
assertNull(jdk.get(key));         // the JDK HashMap behaves the same here
assertEquals(1, table.size());    // the entry is still stored, just unreachable
assertNull(jdk.get(new Tag("draft")));  // right bucket, but equals compares "draft" with "final"
```

Both containers lose the entry. It is not removed (size is still 1), so it also cannot be cleaned up by key and it keeps its value alive: a memory leak with no visible symptom. The last assertion is the subtle one. A *new* key with the original name goes to the right bucket but `equals` fails because the stored key now says `final`. A fifth test shows the damage is reversible only by restoring the old state: rename back to `draft` and `jdk.get(key)` finds the value again.

Because the behaviour is unspecified, these results are what this JDK 21 run produced, which is why I ran them against both our table and the real `HashMap` rather than quoting the documentation alone.

The design rule is simple: **keys must not change in any way that affects `equals` or `hashCode` while they are in a map or set.** The easiest way to obey it is to use immutable keys: strings, enums, numbers, and records whose components are themselves immutable ([records, enums and sealed types](/java-lld/records-enums-and-sealed-types/)). If an entity needs to be looked up by something that changes, key by a stable identifier, not by the changing attribute. The same rule applies to `HashSet` elements, since a set is built on a map.

## Failure traces

1. **Renamed key:** a cache keyed by a mutable `User` object; after `setEmail`, the cache never hits and never evicts.
2. **Hash from a mutable field in a set:** an element changes, `set.contains(element)` returns false while iteration still shows it.
3. **Constant `hashCode`:** correct, but lookups degrade toward a linear scan and become an easy denial-of-service shape with attacker-chosen keys.
4. **Equal keys with unequal hashes:** `put` of an equal key creates a second entry instead of replacing the first.
5. **Resize spikes:** a latency-sensitive path inserts the entry that triggers a large rehash.

## Edge cases

- `HashMap` permits `null` keys and values, per its documentation; `MiniHashTable` rejects null keys for simplicity, and immutable maps such as `Map.of` reject them.[^hashmap-api]
- Iteration order is not guaranteed and "does not guarantee that the order will remain constant over time" ([access order, iteration and fail-fast iterators](/java-lld/access-order-iteration-and-fail-fast-iterators/)).[^hashmap-api]
- Iteration cost is proportional to capacity plus size, so an oversized, mostly empty table makes iteration slow.[^hashmap-api]
- Changing the *value* for an existing key is not a structural modification.[^hashmap-api]
- `HashMap` is not synchronized. Concurrent writers need external synchronization or a concurrent map; see [data races and happens-before](/os/data-races-and-happens-before/).
- A `Comparable` tie-break helps only when keys are comparable; do not rely on it to fix a bad hash.

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Hash map | Constant expected lookup | No order; relies on good `hashCode` | Lookup by identity-like key |
| Larger initial capacity | Fewer resizes | More memory; slower iteration | Known entry count |
| Lower load factor | Shorter chains | More memory | Lookup-dominated, memory to spare |
| Immutable keys | Entry never stranded | Must create a new key to "change" one | Always |
| Key by stable ID | Attributes can change | Extra lookup to get the entity | Entities with changing fields |
| Sorted map instead | Ordered, no hash needed | Logarithmic time and an ordering | Range queries ([ordering and comparators](/java-lld/ordering-comparators-and-sorted-collections/)) |

## Exercise: spot the stranded entry

Given `Session(String userId, int hits)` with `equals` and `hashCode` over both fields, and a `Set<Session>` of active sessions, a bug report says "sessions never expire".

Acceptance criteria: a failing test with a plain `HashSet` that adds a session, increments `hits`, and shows `contains` is false while `size()` is 1; a fix that makes the test pass without making `hits` immutable; a sentence explaining why your fix removes the failure rather than hiding it; and a statement of the rule that, if followed, would have prevented the bug.

<details class="knowledge-check">
<summary>Check your answers</summary>

The failing test: `Session s = new Session("u1", 0); set.add(s); s.hits(s.hits() + 1); assertFalse(set.contains(s)); assertEquals(1, set.size());`. The hash included `hits`, which changed, so the entry is in the old bucket.

A fix that keeps `hits` mutable: define `equals` and `hashCode` over `userId` only, since the userId is the identity of a session. Then `hits` can change freely and `contains` stays true. An equally good alternative is to store sessions in a `Map<String, Session>` keyed by `userId`.

Why it removes the failure: the hash now depends only on a field that never changes while the object is in the set, so the bucket computed at insertion is the bucket computed at lookup. Changing `equals`/`hashCode` back-and-forth to "fix" the test, or rebuilding the set after every change, would hide it.

The rule: fields used by `equals` and `hashCode` must not change while the object is a key or set element. Prefer immutable keys.

</details>

**Takeaway:** A hash table finds the bucket from the hash and confirms with `equals`, grows by doubling to stay fast on average, and silently loses any entry whose key changes in a way that affects `equals` or `hashCode`. Use immutable keys.

Evidence: [MiniHashTable.java](/examples/java-lld/src/main/java/lld/m03/hashtablesandmutablekeys/MiniHashTable.java), [the test](/examples/java-lld/src/test/java/lld/m03/hashtablesandmutablekeys/HashTablesAndMutableKeysTest.java). Run `mvn -Dtest='lld.m03.hashtablesandmutablekeys.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 6 tests, 0 failures. The mutated-key outcome is unspecified behaviour observed on this JDK. The exercise, the failure-trace scenarios and the claim that the table mirrors the JDK's internal `spread` step were not run or checked against JDK source. Related: [collection contracts and unmodifiable views](/java-lld/collection-contracts-and-unmodifiable-views/), next [ordering, comparators and sorted collections](/java-lld/ordering-comparators-and-sorted-collections/).

## References

[^hashmap-api]: Oracle, [Java SE 21 API, `java.util.HashMap`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/HashMap.html), as retrieved: constant-time `get`/`put` given well-dispersed hashes, initial capacity and load factor (default 0.75), rehash to approximately twice the buckets, many keys with the same `hashCode()` degrade performance, `Comparable` tie-break, null keys and values permitted, no ordering guarantee, iteration cost, not synchronized.
[^map-api]: Oracle, [Java SE 21 API, `java.util.Map`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.html), as retrieved: the note that the behaviour of a map is not specified if a key's value changes in a way that affects `equals` comparisons.
[^object-api]: Oracle, [Java SE 21 API, `java.lang.Object.hashCode`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Object.html), as retrieved: equal objects must produce equal hash codes.
