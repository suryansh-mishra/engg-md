---
title: "Ordering, comparators and sorted collections"
subtitle: "A sorted collection decides 'same element' with the comparator, not with equals, so an ordering that leaves ties makes a TreeSet or TreeMap silently drop real data."
description: "Build a total ordering with composed comparators for a leaderboard, observe how a tie-leaving comparator drops entries from sorted collections, see BigDecimal differ between HashSet and TreeSet, and avoid the subtraction-as-compare overflow bug."
readingTime: "13 min"
---

Sorting looks like a presentation concern: put things in order. Then you reach `TreeSet` and `TreeMap`, which use the ordering to decide whether two elements are the same, and the presentation concern becomes a data-integrity one. This lesson builds a leaderboard whose ordering is total, and then shows three ways an ordering that is *almost* right loses or misorders records.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/ordering-comparators-and-sorted-collections.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/ordering-comparators-and-sorted-collections.svg" width="960" height="540" loading="lazy" alt="Left: a chain of comparator steps, score descending, then earlier time, then player id, ranking five players lee, kim, alex, dana, max. Middle: a score-only comparator on a TreeSet collapses dana, alex and kim into one survivor so five entries become three. Right: BigDecimal 1.0 and 1.00 are two elements in a HashSet but one in a TreeSet, and an integer-subtraction comparator returns a negative number for 2147483647 versus minus ten while Integer.compare returns positive." /></a>
  <figcaption>Figure 1. A total ordering keeps every distinct entry. A comparator that leaves ties makes sorted collections treat different entries as the same.</figcaption>
</figure>

## Comparators and what they promise

A **comparator** is an object with one method, `compare(a, b)`, which returns a negative number if `a` sorts before `b`, zero if they tie, and a positive number if `a` sorts after. `Comparator` is a functional interface, so it can be written as a lambda or method reference ([lambdas, functional interfaces and streams](/java-lld/lambdas-functional-interfaces-and-streams/)). The documentation describes it as "a comparison function, which imposes a total ordering on some collection of objects".[^comparator-api] A *total* ordering means every pair is comparable and the result is consistent: if `a` sorts before `b` and `b` before `c`, then `a` sorts before `c`.

A type can also have a **natural ordering**, defined by implementing `Comparable` (its `compareTo` method). Strings and numbers have one. Your own classes get one only if you give it; usually passing an explicit comparator is clearer because the same objects can be sorted several ways.

Zero is the interesting result. Zero says "these two tie". Does a tie mean "these are the same element"? For `List.sort` it does not: the sort is stable, so tied elements keep their relative order, and `List.sort` is documented as "stable: this method must not reorder equal elements".[^list-sort] For sorted *sets* and *maps* it does mean the same element, and that is where the trouble starts.

## Building a total order

The leaderboard ranks entries by score, highest first, then by earlier achievement time, then by player ID:

```java
public record Entry(String playerId, int score, long achievedAtMillis) { ... }

public static final Comparator<Entry> RANKING = Comparator
        .comparingInt(Entry::score).reversed()
        .thenComparingLong(Entry::achievedAtMillis)
        .thenComparing(Entry::playerId);
```

`comparingInt(Entry::score)` builds a comparator that compares scores; `.reversed()` flips it so higher scores come first; each `thenComparing...` supplies a tie-break used only when the previous step returned zero. The `Comparator` interface provides all of these combinators.[^comparator-api] The final step, by `playerId`, is the one that matters most. With it, two *distinct* entries can never compare as zero as long as player IDs are unique, which makes the order total over the data.

The test data has five entries; three share a score of 90:

| Player | Score | Time |
| --- | --- | --- |
| dana | 90 | 500 |
| alex | 90 | 500 |
| kim | 90 | 100 |
| lee | 120 | 900 |
| max | 10 | 1 |

The ranking test asserts the order `lee, kim, alex, dana, max`. `lee` has the highest score. Among the three with 90, `kim` achieved it earliest (time 100), and `alex` and `dana` tie on both score and time, so the ID breaks it: `alex` before `dana`. A second test reverses the input and asserts that the ranked output is identical. That is the property to test for any ordering: *the result does not depend on the order you fed it in*. Without the ID tie-break, `alex` and `dana` would appear in whatever order they arrived, which is a flaky leaderboard.

## When the comparator leaves ties

Suppose a developer writes the shorter comparator, score only, and uses it for a `TreeSet`:

```java
Set<Entry> byScoreOnly = new TreeSet<>(Comparator.comparingInt(Entry::score));
byScoreOnly.addAll(ENTRIES);
assertEquals(3, byScoreOnly.size());   // five entries in, three out
```

Five entries go in and three come out, because `dana`, `alex` and `kim` all compare as zero and the set keeps only the first. The tree set "performs all element comparisons using its compareTo (or compare) method, so two elements that are deemed equal by this method are, from the standpoint of the set, equal".[^treeset-api] No exception, no warning. The same data in `HashSet` would keep five, because `Entry` is a record with value-based `equals`. The documentation spells out the consequence: if the ordering is inconsistent with equals, the sorted set "will behave 'strangely'" and "violate the general contract for set (or map), which is defined in terms of equals", although "the behavior of a set is well-defined even if its ordering is inconsistent with equals".[^comparator-api][^treeset-api] A comparator is **consistent with equals** when `compare(a, b) == 0` exactly when `a.equals(b)`.

The helper `naiveByScore` shows the map version of the same bug: using the score as a `TreeMap` key means each `put` for a repeated score overwrites the earlier player. Three entries again, not five. The fix is not to avoid `TreeMap`; it is to choose the key so that it is unique, or use a comparator with a full tie-break, as `RANKING` does (the test `treeSetWithATotalOrderKeepsEveryEntry` asserts that all five survive).

## When equals and compareTo disagree: `BigDecimal`

The library itself contains a case. `BigDecimal("1.0")` and `BigDecimal("1.00")` represent the same number with different *scale* (digits after the point). Its `equals` compares scale too, so `one.equals(oneAgain)` is false, while `compareTo` returns 0. The documentation warns that care must be exercised when using `BigDecimal` as `SortedMap` keys or `SortedSet` elements "since BigDecimal's natural ordering is inconsistent with equals", and that "2.0 is not equal to 2.00 when compared by this method".[^bigdecimal-api] The test puts both into each kind of set:

```java
Set<BigDecimal> hashed = new HashSet<>(List.of(one, oneAgain));   // size 2
Set<BigDecimal> sorted = new TreeSet<>(List.of(one, oneAgain));   // size 1
```

A hash set keeps two elements and a tree set keeps one, for the same input. If a design stores money in sorted collections, decide deliberately which equality you mean, and normalize scale (for example with `setScale`) before storing. The point here is that the collection type changes the answer.

## The subtraction bug

A tempting one-line comparator for integers is `a - b`. It is negative when `a < b`, zero when equal, positive otherwise, until it overflows. The test compares `Integer.MAX_VALUE` with `-10`:

```java
assertTrue(big > negative);
assertTrue(Leaderboard.brokenCompare(big, negative) < 0);   // MAX_VALUE - (-10) wraps to a negative number
assertTrue(Leaderboard.safeCompare(big, negative) > 0);     // Integer.compare gets it right
```

Integer arithmetic wraps silently on overflow, as the language specification states ([primitives, strings, boxing and overflow](/java-lld/primitives-strings-boxing-and-overflow/)), so `MAX_VALUE - (-10)` becomes a large negative number and the comparator claims the biggest int sorts *before* −10. A sort built on such a comparator misorders data only for extreme values, which is the worst kind of bug: it passes every ordinary test. Use `Integer.compare(a, b)` or the `Comparator.comparingInt` helper.

## Failure traces

1. **Score-only comparator in a set:** entries vanish, the leaderboard shows fewer rows than players.
2. **Unstable-looking output:** ties are left unresolved, and the order depends on input order. A test passes on one machine's iteration order and fails on another's.
3. **`BigDecimal` keys:** `1.0` and `1.00` look up each other in a `TreeMap` but not in a `HashMap`.
4. **Subtraction compare:** sorting breaks only for values near the integer limits.
5. **Mutable sort key:** an element's score changes while it sits in a `TreeSet`. Like the hash case in [hash tables and mutable keys](/java-lld/hash-tables-and-mutable-keys/), the tree is not reordered, so later lookups walk the wrong way. (I did not run this case; it follows from the same reasoning and is not documented as such.)

## Edge cases

- **`null`.** A natural ordering should throw `NullPointerException` for `compareTo(null)`; an explicit comparator may choose to accept `null` and still be consistent.[^comparable-api][^comparator-api]
- **Descending order.** Prefer `.reversed()` or `Comparator.reverseOrder()` over negating a comparison, which has its own overflow risk.
- **Cost.** `TreeSet` and `TreeMap` are documented with "guaranteed log(n) time cost for the basic operations".[^treeset-api] A hash set is faster on average but has no order.
- **Comparator consistency across calls.** A comparator that returns different answers for the same pair, because it reads mutable fields or the clock, breaks both sorting and sorted collections.
- **Natural ordering.** "It is strongly recommended (though not required) that natural orderings be consistent with equals."[^comparable-api]

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| `List.sort` with comparator | Stable; ties keep input order | Sorts a whole list, O(n log n) | One-off ranking |
| `TreeSet`/`TreeMap` | Always sorted; range queries | Logarithmic operations; comparator decides identity | Frequently updated sorted view |
| Full tie-break comparator | Total order; deterministic | One more field to compare | Any sorted collection |
| Score-only comparator | Short | Drops entries in sets and maps | Only for sorting a list where ties are fine |
| Hash collections | Fast average lookup | No order | Order not needed |
| `compareTo` consistent with equals | Sets and maps behave as documented | Must be maintained as fields change | Your own value types |

## Exercise: rank without losing anyone

A `Task(String id, int priority, long dueMillis)` list needs a queue view: highest priority first, then soonest due date.

Acceptance criteria: a comparator built with `Comparator` combinators; a test proving that two tasks with identical priority and due time are both retained in a `TreeSet`; a test proving the ranking does not change when the input is reversed; and a note on which field you used as the final tie-break and why.

<details class="knowledge-check">
<summary>Check your answers</summary>

`Comparator.comparingInt(Task::priority).reversed().thenComparingLong(Task::dueMillis).thenComparing(Task::id)`. The last step must be a field that is unique per task, which is `id`; without it, two tasks with identical priority and due time compare as zero and a `TreeSet` keeps only one.

Test one: add `new Task("a", 5, 100)` and `new Task("b", 5, 100)` to a `TreeSet` using the comparator and assert `size() == 2`. Test two: sort a list and its reverse with `List.sort` (or `stream().sorted(...)`) and assert the results are equal as lists.

A common wrong answer is to tie-break by object identity or hash code; those are not stable across runs and make ordering non-deterministic. Another is to compare `dueMillis` by subtraction, which can overflow for large values; use `Long.compare` or `thenComparingLong`.

If ids can repeat across tenants, the comparator needs `tenantId` as well, which is the general rule: the final key must be unique within the collection.

</details>

**Takeaway:** Sorted sets and maps use the comparator to decide which elements are the same. Give every comparator a final unique tie-break, never subtract to compare, and be deliberate with types like `BigDecimal` whose ordering and equality disagree.

Evidence: [Leaderboard.java](/examples/java-lld/src/main/java/lld/m03/orderingcomparatorsandsortedcollections/Leaderboard.java), [the test](/examples/java-lld/src/test/java/lld/m03/orderingcomparatorsandsortedcollections/OrderingComparatorsAndSortedCollectionsTest.java). Run `mvn -Dtest='lld.m03.orderingcomparatorsandsortedcollections.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 6 tests, 0 failures. The mutable-sort-key trace, the `HashSet`-keeps-five remark and the exercise were not run. Related: [hash tables and mutable keys](/java-lld/hash-tables-and-mutable-keys/), next [queues, deques and priority queues](/java-lld/queues-deques-and-priority-queues/).

## References

[^comparator-api]: Oracle, [Java SE 21 API, `java.util.Comparator`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Comparator.html), as retrieved: total ordering, "consistent with equals", the warning about sorted sets and maps with inconsistent orderings, null handling and the combinators `comparingInt`, `reversed` and `thenComparing`.
[^comparable-api]: Oracle, [Java SE 21 API, `java.lang.Comparable`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Comparable.html), as retrieved: `compareTo(null)` should throw `NullPointerException`; natural orderings are strongly recommended to be consistent with equals.
[^treeset-api]: Oracle, [Java SE 21 API, `java.util.TreeSet`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/TreeSet.html), as retrieved: guaranteed log(n) cost; the ordering must be consistent with equals for correct `Set` behaviour; behaviour is well defined otherwise but violates the `Set` contract.
[^list-sort]: Oracle, [Java SE 21 API, `java.util.List.sort`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/List.html), as retrieved: the sort is stable and must not reorder equal elements.
[^bigdecimal-api]: Oracle, [Java SE 21 API, `java.math.BigDecimal`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/math/BigDecimal.html), as retrieved: natural ordering inconsistent with equals; `equals` compares scale, so 2.0 is not equal to 2.00.
