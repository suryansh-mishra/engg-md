---
title: "Collection contracts and unmodifiable views"
subtitle: "A collection type is a promise about ordering, duplicates, nulls and failure, and 'unmodifiable' can mean a private copy, a read-only window onto someone else's data, or something in between."
description: "Choose a Java collection by its contract, tell snapshots from views from fixed-size wrappers with executed tests, avoid the remove(int) versus remove(Object) trap, and use Java 21 sequenced methods."
readingTime: "13 min"
---

Every design in this course stores things in lists, sets and maps. Picking one by habit, "I always use `ArrayList`", hides decisions about order, duplicates, `null` and who may change the contents. This lesson reads the promises each type makes, and then spends most of its time on the most confusing promise of all: what "unmodifiable" means when it is handed across a class boundary.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/collection-contracts-and-unmodifiable-views.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/collection-contracts-and-unmodifiable-views.svg" width="960" height="540" loading="lazy" alt="A source ArrayList a, b with three derived objects: List.copyOf produces an independent snapshot that stays a, b after c is added to the source; Collections.unmodifiableList produces a read-only view that shows a, b, c and throws on add; Arrays.asList over an array produces a fixed-size list where set writes through to the array and add throws. Below is an eight-row table mapping requirements to collection types." /></a>
  <figcaption>Figure 1. Three things all called "read-only": a snapshot, a view and a fixed-size window. The source list is changed after each is made.</figcaption>
</figure>

## What a collection promises

The `Collection` interface describes a group of elements, and its subinterfaces add rules: a `List` keeps positions and allows duplicates, a `Set` rejects duplicates, a `Map` associates keys with values, a `Queue` or `Deque` orders removal. The API documentation also says some operations are *optional*: a collection that does not support one is "specified to throw `UnsupportedOperationException`".[^collection-api] That is a legitimate behaviour, not a bug. It means that a method returning `List<String>` does not tell you whether you may call `add` on it. The documentation of the method has to.

Generics such as `List<String>` ("a list whose elements are strings") are covered in [generics, bounds and type erasure](/java-lld/generics-bounds-and-type-erasure/); here you only need to read them.

## Snapshot, view, wrapper

Three tools produce something you cannot modify, and they differ in the one way that matters for design: *what happens when the original changes*. The helper class in the example puts them side by side:

```java
public static List<String> snapshot(List<String> source)   { return List.copyOf(source); }
public static List<String> readOnlyView(List<String> source) { return Collections.unmodifiableList(source); }
public static List<String> fixedSizeOver(String[] array)   { return java.util.Arrays.asList(array); }
```

**A snapshot** is an independent copy. `List.copyOf` is documented to return "an unmodifiable List containing the elements of the given Collection, in its iteration order", and "if the given Collection is subsequently modified, the returned List will not reflect such modifications".[^list-api] It also rejects `null` elements. Calling any mutator on it throws `UnsupportedOperationException`.

**A view** is a window onto the original. The `Collection` documentation defines view collections as ones that "do not store elements, but instead rely on a backing collection to store the actual elements", and says "any changes made to the backing collection are visible in the view collection". An *unmodifiable view* adds that its mutators throw, giving "read-only access to the backing collection". The documentation presents that as useful for giving users read access to an internal collection.[^collection-api] `Collections.unmodifiableList` is the standard example.

The test runs both on the same source:

```java
List<String> source = new ArrayList<>(List.of("a", "b"));
List<String> snapshot = CollectionFacts.snapshot(source);
List<String> view = CollectionFacts.readOnlyView(source);
source.add("c");
assertEquals(List.of("a", "b"), snapshot);          // unchanged
assertEquals(List.of("a", "b", "c"), view);         // the change shows through
assertThrows(UnsupportedOperationException.class, () -> view.add("x"));
assertThrows(UnsupportedOperationException.class, () -> snapshot.add("x"));
```

Both reject `add`. Only the snapshot keeps its contents. Why does it matter? Suppose a class returns `Collections.unmodifiableList(items)` from a getter. The caller cannot damage the list, but it can *watch* it change while iterating, which can surprise code that assumed the list was stable. And the owner's internal `ArrayList` is still mutable and shared. This is the defensive-copy question from [encapsulation, immutability and defensive copies](/java-lld/encapsulation-immutability-and-defensive-copies/). Return a snapshot when the caller should see a stable value; return a view when you deliberately want a live read-only window and have documented that it changes.

**A fixed-size wrapper** is a third thing. `Arrays.asList(array)` is documented as "a fixed-size list backed by the specified array", where "changes made to the array will be visible in the returned list, and changes made to the list will be visible in the array".[^arrays-api] The test asserts that `fixed.set(0, "z")` changes `array[0]`, and that `fixed.add("c")` throws `UnsupportedOperationException`. This is neither unmodifiable nor resizable. It is a trap for anyone who expects `asList` to be "a normal list".

### Unmodifiable does not mean immutable

The documentation is blunt: "An unmodifiable collection is not necessarily immutable. If the contained elements are mutable, the entire collection is clearly mutable". It adds that a collection of only immutable elements "can be considered effectively immutable".[^collection-api] A `List.copyOf` of `StringBuilder` objects still changes whenever someone appends to one of them. Combine the snapshot with immutable element types, such as records, strings or enums ([records, enums and sealed types](/java-lld/records-enums-and-sealed-types/)), to get real immutability.

### Nulls

The immutable factories reject `null`: the `List` documentation says "attempts to create them with null elements result in NullPointerException".[^list-api] The test asserts `List.of("a", null)` throws `NullPointerException`, and so does `List.copyOf` of a list containing a `null`. Other collections vary: some allow `null` elements and some do not, and the interface documentation states that "some implementations prohibit null elements".[^list-api] For design, avoid `null` in collections entirely; use an explicit absent value or leave the item out.

## The `remove` overload trap

`List` has two methods named `remove`: `remove(int index)` removes the element at a position, and `remove(Object o)` removes the first element equal to `o`.[^list-api] With a `List<Integer>` and a primitive `int` argument, Java picks the position version; with an `Integer` object it picks the equality version. The helper makes both explicit, and the test shows the difference on `[10, 1, 2, 3]`:

```java
assertEquals(List.of(10, 2, 3), CollectionFacts.removeByPosition(numbers, 1));            // removed index 1, the value 1
assertEquals(List.of(10, 2, 3), CollectionFacts.removeByValue(numbers, Integer.valueOf(1)));
assertEquals(List.of(1, 2, 3),  CollectionFacts.removeByValue(numbers, Integer.valueOf(10)));
```

Here index 1 and value 1 happen to coincide in the first two lines, which is exactly why this bug survives casual testing; the third line removes by value 10, which sits at index 0. If the list were `[5, 6, 7]`, `remove(1)` would remove the `6` while `remove(Integer.valueOf(1))` would do nothing. The helpers copy first, because `List.of` is unmodifiable; the copy is a mutable `ArrayList`. Make the intent visible: name the method and pass an `Integer` or an index variable called `index`.

## Java 21 sequenced collections

Java 21 added `SequencedCollection`, which `List` and `Deque` extend: `getFirst()`, `getLast()` and `reversed()`. The documentation describes `reversed` as providing a reverse-ordered *view* of the collection.[^seq-api] The test confirms it is live:

```java
List<String> items = new ArrayList<>(List.of("a", "b", "c"));
List<String> reversed = CollectionFacts.reversedView(items);   // [c, b, a]
items.add("d");
assertEquals("d", reversed.getFirst());                        // the view followed the change
assertThrows(NoSuchElementException.class, () -> new ArrayList<String>().getFirst());
```

Before Java 21 you wrote `list.get(list.size() - 1)`. The new methods read better, and `getFirst()` on an empty list throws `NoSuchElementException` as the test asserts. They exist only on Java 21 and later, which the project pins ([Java 21 baseline and project layout](/java-lld/java-21-baseline-and-project-layout/)).

## Choosing a type by requirement

The next eight tests in the file each state a requirement and assert the property that makes the chosen type correct. Read them as the table below.

| Requirement | Type | Contract asserted |
| --- | --- | --- |
| Keep arrival order, allow duplicates | `ArrayList` | `[open, pay, pay]` stays as added |
| No duplicates, keep arrival order | `LinkedHashSet` | `add` returns `false` for a duplicate; order is `[b, a]` |
| Look up by key | `HashMap` | `put` returns the previous value (`null` first, then `3`); a missing key reads as `null` |
| Keys in sorted order | `TreeMap` | keys iterate `a, b, c` |
| Last in, first out | `ArrayDeque` | `push`/`pop`; `pop` on empty throws `NoSuchElementException` |
| First in, first out | `ArrayDeque` as a queue | `poll` on empty gives `null`; `remove` on empty throws |
| Predictable map order | `LinkedHashMap` | keys iterate `z, a`, the insertion order |
| Fixed reference table | `Map.of` | `put` throws `UnsupportedOperationException` |

The `Deque` documentation says deques can serve as LIFO stacks and "this interface should be used in preference to the legacy Stack class".[^deque-api] Notice that `ArrayDeque` appears twice with different methods: `push`/`pop` for the stack role and `offer`/`poll`/`peek` for the queue role. The queue methods come in two flavours: ones that report failure with a special value (`poll` returns `null` when empty) and ones that throw (`remove` throws). That is a contract choice worth knowing, and [queues, deques and priority queues](/java-lld/queues-deques-and-priority-queues/) covers it fully. The hash and sorted choices are explained in [hash tables and mutable keys](/java-lld/hash-tables-and-mutable-keys/) and [ordering, comparators and sorted collections](/java-lld/ordering-comparators-and-sorted-collections/).

## Failure traces

1. **Leaked internal list:** a getter returns the field itself; a caller clears it. Return a snapshot or an unmodifiable view.
2. **View mistaken for snapshot:** a method returns `unmodifiableList(items)`, a caller stores it as "the order at checkout time", and later orders appear in it.
3. **`Arrays.asList` surprise:** `add` throws `UnsupportedOperationException`, and `set` quietly overwrites the caller's array.
4. **`remove(1)` bug:** meant "remove the item with id 1", removed position 1.
5. **Null in an immutable factory:** `List.of(first, maybeNull)` crashes with `NullPointerException` in production on a rare path.

## Edge cases

- `List.copyOf` of a collection that is already an unmodifiable list "will generally not create a copy", per an implementation note; do not depend on whether you get a new object, and do not use identity to compare collections.[^list-api]
- `Collections.unmodifiableList` over a list that someone else still mutates is effectively a live view; unmodifiability applies to *your* handle only.
- The immutable factory lists are "value-based": do not synchronize on them or rely on their identity.[^list-api]
- A sublist, reversed list or map `entrySet` is a view; the unmodifiable rule says views derived from an unmodifiable collection must be unmodifiable too.[^collection-api]
- Iteration while modifying has its own contract; see [access order, iteration and fail-fast iterators](/java-lld/access-order-iteration-and-fail-fast-iterators/).

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Return `List.copyOf` | Stable result; safe to share | Copy per call; element mutability remains | Result should not change under the caller |
| Return `unmodifiableList` | No copy; always current | Caller sees concurrent change; the owner remains mutable | Deliberate live read access, documented |
| Return the field | Cheapest | Anyone can break invariants | Private use only |
| `Arrays.asList` | Cheap list over an array | Fixed size; writes through to the array | Short-lived adapter, never stored |
| Immutable factories | Clear intent, no `null` | Cannot add, no `null`s | Constants and fixtures |

## Exercise: a reviewed inventory API

Write `Inventory` with `private final List<String> skus = new ArrayList<>()`, methods `add(String)`, `snapshot()` and `liveView()`, and tests. `add` rejects `null` and duplicates by returning whether the list changed.

Acceptance criteria: tests proving that a snapshot taken before `add("z")` does not contain `z` and a live view does; that both reject modification; that `add(null)` throws `NullPointerException` with a message naming the argument; and a short paragraph choosing which getter a billing report should call, and why.

<details class="knowledge-check">
<summary>Check your answers</summary>

`add` can be `Objects.requireNonNull(sku, "sku")` followed by `if (skus.contains(sku)) return false; skus.add(sku); return true;`. A `LinkedHashSet` would give the duplicate rule for free, which is a good alternative worth mentioning, but the exercise specifies a list. `snapshot()` returns `List.copyOf(skus)` and `liveView()` returns `Collections.unmodifiableList(skus)`.

Tests: take `before = inv.snapshot()` and `view = inv.liveView()`, then `inv.add("z")`; assert `before` lacks `z` and `view` contains it; `assertThrows(UnsupportedOperationException.class, ...)` on `add` for both.

A billing report should use `snapshot()`: it needs a consistent list for the duration of a calculation, and a live view could change halfway through a loop. A progress dashboard that always wants the current state could reasonably use the live view, provided the documentation says it changes.

Typical mistakes: returning `Collections.unmodifiableList(new ArrayList<>(skus))` and calling it a view (it is a snapshot with extra steps), and forgetting that `List.copyOf` throws on `null` elements.

</details>

**Takeaway:** Pick a collection for the promise it makes about order, duplicates, nulls and failure. "Unmodifiable" can mean a snapshot, a live read-only view or a fixed-size wrapper, and only the snapshot of immutable elements is truly stable.

Evidence: [CollectionFacts.java](/examples/java-lld/src/main/java/lld/m03/collectioncontractsandunmodifiableviews/CollectionFacts.java), [the test](/examples/java-lld/src/test/java/lld/m03/collectioncontractsandunmodifiableviews/CollectionContractsAndUnmodifiableViewsTest.java). Run `mvn -Dtest='lld.m03.collectioncontractsandunmodifiableviews.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 12 tests, 0 failures. The exercise, the "`[5, 6, 7]`" remark and the `copyOf` implementation note were not run. Related: [text I/O, charsets and resource ownership](/java-lld/text-io-charsets-and-resource-ownership/), next [hash tables and mutable keys](/java-lld/hash-tables-and-mutable-keys/).

## References

[^collection-api]: Oracle, [Java SE 21 API, `java.util.Collection`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Collection.html), as retrieved: "View Collections", "Unmodifiable Collections" (an unmodifiable collection is not necessarily immutable) and "Unmodifiable View Collections".
[^list-api]: Oracle, [Java SE 21 API, `java.util.List`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/List.html), as retrieved: "Unmodifiable Lists" (the `List.of`/`List.copyOf` characteristics, including null rejection and value-based), `List.copyOf` with its implementation note, `remove(int)` and `remove(Object)`.
[^arrays-api]: Oracle, [Java SE 21 API, `java.util.Arrays.asList`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Arrays.html), as retrieved: a fixed-size list backed by the specified array, with write-through in both directions.
[^seq-api]: Oracle, [Java SE 21 API, `java.util.SequencedCollection`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/SequencedCollection.html), as retrieved: `getFirst`, `getLast` and `reversed`, a reverse-ordered view.
[^deque-api]: Oracle, [Java SE 21 API, `java.util.Deque`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Deque.html), as retrieved: deques as LIFO stacks, preferred over the legacy `Stack` class.
