---
title: "Access order, iteration and fail-fast iterators"
subtitle: "A LinkedHashMap in access order turns every read into a write, which is what makes an LRU cache cheap and also what makes iterating it while reading it fail."
description: "Build an LRU cache on LinkedHashMap, learn which calls count as an access, reproduce the ConcurrentModificationException that appears when iteration meets modification, and use Iterator.remove or removeIf instead."
readingTime: "15 min"
---

A cache that never forgets runs out of memory, and a cache that forgets at random is useless. The classic answer is to forget the entry that has gone longest without being used. Java can do this in about ten lines, because `LinkedHashMap` can keep entries in order of use. The same feature carries a surprise that shows up in a first code review: looking at an entry changes the map, and changing a collection while you loop over it fails. Both ideas, access order and fail-fast iteration, belong together, and this lesson covers each with executed tests.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/access-order-iteration-and-fail-fast-iterators.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/access-order-iteration-and-fail-fast-iterators.svg" width="960" height="540" loading="lazy" alt="Top: an LRU cache with capacity two. After put a, put b, get a, the order from eldest to newest is b, a; put c adds c, the eldest b is evicted and the order is a, c. Bottom left: a for-each loop over a list calling remove throws ConcurrentModificationException on the next step, while removing the second-to-last element ends the loop silently. Bottom right: safe patterns, Iterator.remove, removeIf and iterating over a copy." /></a>
  <figcaption>Figure 1. In access order, a read moves the entry to the newest end, so a get inside a loop modifies the map being iterated.</figcaption>
</figure>

## Three orders in one map family

A plain `HashMap` has no order guarantee: it "makes no guarantees as to the order of the map; in particular, it does not guarantee that the order will remain constant over time" ([hash tables and mutable keys](/java-lld/hash-tables-and-mutable-keys/)). `LinkedHashMap` adds a linked list through the entries so iteration has a defined order. The default is *insertion order*. A special constructor selects *access order*, "the order in which its entries were last accessed, from least-recently accessed to most-recently", and the documentation adds that "this kind of map is well-suited to building LRU caches".[^lhm-api] LRU means *least recently used*: when the cache is full, evict the entry that was used longest ago.

Which calls count as an access? The documentation lists them: `put`, `putIfAbsent`, `get`, `getOrDefault`, `compute`, `computeIfAbsent`, `computeIfPresent` and `merge` each "results in an access to the corresponding entry"; the `replace` methods count only if the value is replaced; and "no other methods generate entry accesses". Operations on the `keySet`, `values` and `entrySet` views "do not affect the encounter order of the backing map".[^lhm-api] So the cache's recency is driven by key-based reads and writes, not by iteration.

## An LRU cache in one class

`LruCache` extends `LinkedHashMap` and overrides one method:

```java
public final class LruCache<K, V> extends LinkedHashMap<K, V> {
    private final int capacity;

    public LruCache(int capacity) {
        super(16, 0.75f, true);                 // true = access order
        if (capacity < 1) throw new IllegalArgumentException("capacity must be positive: " + capacity);
        this.capacity = capacity;
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
        return size() > capacity;               // called after each insertion
    }
}
```

`removeEldestEntry` is a hook. The documentation says it "is invoked by put and putAll after inserting a new entry into the map" and that returning `true` removes the eldest entry, which for an access-ordered map is "the least recently accessed entry".[^lhm-api] The constructor arguments are initial capacity, load factor and the access-order flag (`true`). Returning `size() > capacity` evicts exactly when an insertion pushes the map one past its limit, so the size stays at `capacity`. The documentation's own sample uses the same shape.

The first test traces the behaviour with capacity 2:

```java
cache.put("a", 1);
cache.put("b", 2);
cache.get("a");      // a becomes the most recent
cache.put("c", 3);   // size 3 > 2: evict the eldest, which is now b
assertEquals(List.of("a", "c"), List.copyOf(cache.keySet()));
assertNull(cache.get("b"));
```

After the two puts the order from eldest to newest is `a, b`. The `get("a")` moves `a` to the newest end, giving `b, a`. Adding `c` gives `b, a, c`, the size exceeds the capacity, and the eldest, `b`, is removed. Without the `get`, `a` would have been evicted instead. That is the entire policy, and why access order is the right tool.

The second test shows that *overwriting* an existing key does not evict: after `put a, put b, put a=10` the size is still 2 and the order is `b, a`. The overwrite is an access, so `a` moves to the end, and no new entry was added, so the map did not grow. The third test rejects a capacity below 1, because a cache that can hold nothing is a bug rather than a feature.

### Design notes on this class

Extending `LinkedHashMap` is short, but it exposes the whole `Map` interface: any caller can `clear()` it, `putAll` into it, or iterate it. If a cache has stricter rules, such as statistics or expiry, wrap a map in a class that exposes only `get` and `put`. This is the composition-over-inheritance trade-off from [interfaces, inheritance and dynamic dispatch](/java-lld/interfaces-inheritance-and-dynamic-dispatch/). Also note the class comment: it is **not thread-safe**, and "even `get` mutates the structure". `LinkedHashMap` is documented as not synchronized, and the documentation suggests wrapping with `Collections.synchronizedMap` when needed.[^lhm-api] A concurrent LRU cache needs a lock held over every `get`; a read-write lock does not help, because reads write. (That last point follows from the documentation; I did not run a concurrent test.)

## Why a read can break a loop

The map documentation defines a *structural modification* as "any operation that adds or deletes one or more mappings or, in the case of access-ordered linked hash maps, affects iteration order", and then states: "In access-ordered linked hash maps, merely querying the map with get is a structural modification."[^lhm-api] In insertion order, changing the value of an existing key is not structural; in access order, a `get` is.

Iterators over the map's views are **fail-fast**: "if the map is structurally modified at any time after the iterator is created, in any way except through the iterator's own remove method, the iterator will throw a ConcurrentModificationException".[^lhm-api] Put the two together and you get the fourth test:

```java
assertThrows(ConcurrentModificationException.class, () -> {
    for (String key : cache.keySet()) {
        cache.get(key);     // a read is a structural modification in access order
    }
});
```

The loop reads each key from the same cache it is iterating. The first `get` reorders the map, and the next step of the loop throws. This code would run happily against an insertion-ordered map, which is why the bug is so surprising: someone changes the map's constructor flag and unrelated loops start failing. To walk a cache without disturbing it, copy first (`List.copyOf(cache.keySet())`, as the tests do) and iterate over the copy, or use the key views only for reading.

## Fail-fast iterators on lists

The same mechanism applies to every standard collection. `ArrayList` documents the same contract: its iterators "are fail-fast: if the list is structurally modified at any time after the iterator is created, in any way except through the iterator's own remove or add methods, the iterator will throw a ConcurrentModificationException".[^arraylist-api] A `for (x : list)` loop uses an iterator behind the scenes, so removing from the list inside it triggers the check. The fifth test removes `1` from `[1, 2, 3, 4]` on the first step and asserts the exception on the next one.

### The exception is a bug detector, not a guarantee

The documentation is careful here: "the fail-fast behavior of an iterator cannot be guaranteed ... Fail-fast iterators throw ConcurrentModificationException on a best-effort basis. Therefore, it would be wrong to write a program that depended on this exception for its correctness: the fail-fast behavior of iterators should be used only to detect bugs."[^arraylist-api] The sixth test shows a case where the exception does *not* happen:

```java
List<Integer> numbers = new ArrayList<>(List.of(1, 2, 3));
List<Integer> visited = new ArrayList<>();
for (Integer n : numbers) {
    visited.add(n);
    if (n == 2) numbers.remove(n);       // remove the second-to-last element
}
assertEquals(List.of(1, 2), visited);
```

No exception, and element `3` was silently never visited. Removing the second-to-last element leaves the list one shorter, so the loop's `hasNext()` check finds nothing more to do and stops before `next()` can detect the change. That explanation describes what I observed on this JDK 21 run; the test's comment marks it as an implementation quirk of `ArrayList`, not a guarantee, and the documentation promises nothing here. I have not read the JDK source for the mechanism, so treat the explanation as a hypothesis consistent with the observed output. The practical lesson stands regardless: code that removes inside a loop is wrong whether or not it throws, and a passing test proves nothing.

## The safe ways to change a collection while walking it

The documentation for `Iterator.remove` says it "removes from the underlying collection the last element returned by this iterator", can be called "only once per call to next()", and warns that "the behavior of an iterator is unspecified if the underlying collection is modified while the iteration is in progress in any way other than by calling this method".[^iterator-api] The seventh test removes the even numbers from `[1, 2, 3, 4]` two ways and asserts both give `[1, 3]`:

```java
for (Iterator<Integer> it = viaIterator.iterator(); it.hasNext(); ) {
    if (it.next() % 2 == 0) it.remove();
}
viaPredicate.removeIf(n -> n % 2 == 0);
```

`Collection.removeIf(predicate)` removes every element matching the predicate, where the predicate is a lambda as in [lambdas, functional interfaces and streams](/java-lld/lambdas-functional-interfaces-and-streams/). Prefer it when the rule is a simple condition; use `Iterator.remove` when you need other logic per element. A third option is to build a new collection holding only what you want to keep.

## Failure traces

1. **LRU read in a loop:** a monitoring loop calls `cache.get(key)` for each key in `cache.keySet()`. In access order it throws; in insertion order it does not, so a flag change breaks an unrelated feature.
2. **Remove in for-each:** a cleanup loop removes expired items and fails intermittently, depending on which element is removed.
3. **Silent skip:** removal of the second-to-last element passes review and tests, and a record is never processed.
4. **Concurrent threads:** two threads touch a `LinkedHashMap`; reads reorder the list while another thread writes. The result is undefined, not merely an exception.
5. **Cache growing without bound:** `removeEldestEntry` not overridden, so the map never evicts. The default "merely returns false".[^lhm-api]

## Edge cases

- `putAll` makes one access per mapping, in the order of the source's entry iteration.[^lhm-api]
- `removeEldestEntry` may modify the map directly, but then it must return `false`; "the effects of returning true after modifying the map from within this method are unspecified".[^lhm-api]
- Eviction runs after insertion, so the map briefly holds `capacity + 1` entries. Do not use an LRU map when a memory limit must never be exceeded, even briefly.
- Keys must still obey the mutable-key rule from [hash tables and mutable keys](/java-lld/hash-tables-and-mutable-keys/); an LRU map is still a hash map.
- Eviction counts entries, not bytes. If values vary widely in size, a count limit does not bound memory.
- Iterating over a `LinkedHashMap` is proportional to its size, not its capacity, unlike `HashMap`.[^lhm-api]

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| `LinkedHashMap` access order | Tiny LRU cache | Reads mutate; not thread-safe; exposes the full `Map` | Single-threaded or externally locked cache |
| Wrapper exposing only `get`/`put` | Controlled API, room for statistics | More code | Cache is a component with rules |
| Insertion order | Reads do not reorder; loops are safer | No recency eviction | Stable display order |
| Iterate over a copy | Safe from modification | Copy cost; may be stale | Diagnostics, snapshots |
| `Iterator.remove` / `removeIf` | In-place removal is well defined | Only removal, no addition | Filtering a collection |
| Build a new collection | No in-place change at all | Allocation | Result is a different shape |

## Exercise: review the cache

A teammate's `SessionCache` extends `LinkedHashMap` in access order with capacity 100 and has a method `logAll()` that iterates `entrySet()` and calls `get(key)` for each entry to "touch" it.

Acceptance criteria: a test that reproduces the exception with a capacity of 3; a corrected `logAll()` that does not disturb recency order; a test proving that, after the fix, the order from eldest to newest is unchanged by `logAll()`; and a paragraph naming two other places where an access-ordered map may surprise the team.

<details class="knowledge-check">
<summary>Check your answers</summary>

Reproduce with three puts and `for (String k : cache.keySet()) cache.get(k);`, asserting `ConcurrentModificationException`. The fix is to iterate the entries without calling `get`: `for (Map.Entry<K, V> e : entrySet()) log(e.getKey(), e.getValue())`, since operations on the views do not change the encounter order. Alternatively copy the keys first.

The order test: record `before = List.copyOf(cache.keySet())`, call `logAll()`, and assert `List.copyOf(cache.keySet())` equals `before`.

Surprises worth naming: `getOrDefault` and `computeIfAbsent` also count as accesses, so "peeking" with them changes recency; `putAll` makes one access per mapping; a debugger or toString-like helper that calls `get` reorders the cache; eviction runs after insert so size briefly exceeds capacity; and multiple threads need an exclusive lock even for reads.

Common wrong answers: replacing the loop with `ConcurrentHashMap` (which has no access order and no `removeEldestEntry`) and catching `ConcurrentModificationException` to continue, which hides a real defect, since the documentation says not to depend on the exception.

</details>

**Takeaway:** In an access-ordered `LinkedHashMap` a read is a structural modification, which gives you an LRU cache from `removeEldestEntry` and also a loop that fails if it reads while it iterates. Fail-fast is a best-effort bug detector, so remove with `Iterator.remove` or `removeIf`, never inside a plain for-each.

Evidence: [LruCache.java](/examples/java-lld/src/main/java/lld/m03/accessorderiterationandfailfastiterators/LruCache.java), [the test](/examples/java-lld/src/test/java/lld/m03/accessorderiterationandfailfastiterators/AccessOrderIterationAndFailFastIteratorsTest.java). Run `mvn -Dtest='lld.m03.accessorderiterationandfailfastiterators.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 7 tests, 0 failures. The second-to-last-element result is a JDK 21 observation that the API does not promise. The concurrent-thread claims, the exercise and the `ConcurrentHashMap` remark were not run. This is the last lesson in the collections module; the gate that tests it is the G1 diagnostic in [readiness gates and the senior/principal bar](/java-lld/readiness-gates-and-the-senior-principal-bar/). Related: [queues, deques and priority queues](/java-lld/queues-deques-and-priority-queues/), next [the scoring rubric](/java-lld/rubric-and-scoring/).

## References

[^lhm-api]: Oracle, [Java SE 21 API, `java.util.LinkedHashMap`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/LinkedHashMap.html), as retrieved: access-order constructor and which calls count as accesses, `removeEldestEntry`, structural modification in access order, fail-fast iterators, not synchronized, iteration cost.
[^arraylist-api]: Oracle, [Java SE 21 API, `java.util.ArrayList`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ArrayList.html), as retrieved: fail-fast iterators, best-effort, to be used only to detect bugs.
[^iterator-api]: Oracle, [Java SE 21 API, `java.util.Iterator`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Iterator.html), as retrieved: `remove` removes the last element returned, once per `next()`, and behaviour is unspecified under other modification.
