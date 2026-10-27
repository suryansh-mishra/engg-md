---
title: "Identity, equality and hashCode"
subtitle: "Three questions, three tools: is it the same object, does it have the same value, and which bucket should a hash table search. Hash-based collections need all three to agree."
description: "Define == identity, equals value equality and the hashCode contract, build a correct normalized Sku value class, and reproduce two real failures: equals without a matching hashCode, and a mutable key that disappears from a HashSet."
readingTime: "12 min"
---

Two `Sku` objects with the code `"AB-1"` are two objects. Whether they are *the same thing* is a decision, and Java gives you three separate tools to express it. Mix them up and a `HashSet` quietly stops finding items you put in it. This lesson separates the three, states the rules the Java documentation sets for `equals` and `hashCode`, and shows two bugs that come from breaking them.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/identity-equality-and-hashcode.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/identity-equality-and-hashcode.svg" width="960" height="540" loading="lazy" alt="Top: two Sku objects in separate heap boxes, joined by a double arrow labelled equals true but with a crossed identity arrow labelled == false. Bottom-left: a hash table lookup that goes to bucket 5, where BrokenSku was stored under serial 1 but is searched under serial 2, so it finds nothing. Bottom-right: MutableKey stored in bucket 3 under label before, then renamed, so lookup goes to bucket 7 and misses." /></a>
  <figcaption>Figure 1. A hash lookup goes to a bucket first and compares with `equals` second. If the hash changes or disagrees with `equals`, the lookup never reaches the right bucket.</figcaption>
</figure>

## Three questions

**Identity** asks whether two references point at the same object. The `==` operator on references answers it: true only if both are `null` or both refer to the same object.[^jls-eq] It cannot be overridden, and for two objects built by two `new` expressions it is always false.

**Equality** asks whether two objects represent the same value. The method `equals(Object)` answers it. The default implementation inherited from `Object` is identity, "the most discriminating possible equivalence relation on objects", true only when the references are the same.[^object] For a value class you override it.

**The hash code** is an `int` that a hash table uses to pick a bucket to search. `hashCode()` produces it. It exists "for the benefit of hash tables such as those provided by HashMap".[^object] It is not an identity, not a unique id, and not a checksum.

## The rules the documentation sets

For `equals`, the documentation says the method implements an equivalence relation on non-null references. It must be:

- **reflexive**: `x.equals(x)` is true;
- **symmetric**: `x.equals(y)` is true if and only if `y.equals(x)` is;
- **transitive**: if `x.equals(y)` and `y.equals(z)`, then `x.equals(z)`;
- **consistent**: repeated calls return the same answer provided nothing used in the comparison changes;
- and `x.equals(null)` is false.[^object]

For `hashCode`, the contract has two parts that matter here. It must return the same integer on repeated calls during one execution "provided no information used in equals comparisons on the object is modified". And "if two objects are equal according to the equals method, then calling the hashCode method on each of the two objects must produce the same integer result". The converse is not required: unequal objects may share a hash code, though distinct values "may improve the performance of hash tables".[^object] The API note on `equals` adds the practical rule: it is generally necessary to override `hashCode` whenever you override `equals`.

In short: **equal objects must have equal hash codes, and the hash code must not change while the object is in a hash table.** Everything in this lesson is a way of breaking one of those two clauses.

## A correct value class

`Sku` models a stock-keeping code. Two codes are equal if they have the same text after trimming and upper-casing, so `"ab-1"` and `" AB-1 "` are the same product.

```java
public final class Sku {
    private final String code;

    public Sku(String code) {
        Objects.requireNonNull(code, "code");
        String normalized = code.strip().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("sku code must not be blank");
        }
        this.code = normalized;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) { return true; }
        if (!(other instanceof Sku that)) { return false; }
        return code.equals(that.code);
    }

    @Override
    public int hashCode() { return code.hashCode(); }
}
```

Reading the pieces:

- **Normalize once, in the constructor.** Equality then compares the stored, normalized text, and both `equals` and `hashCode` use the same field, so they cannot drift apart. `Locale.ROOT` makes the case conversion independent of the machine's language settings; without it, in a Turkish locale `"i"` upper-cases to a dotted capital letter and the same input could normalize differently on two machines.
- **`this == other` first** is a cheap shortcut for reflexivity.
- **`other instanceof Sku that`** is a *pattern match*: it tests the type and, when true, binds the variable `that` already typed as `Sku`. It is false for `null`, which gives the `equals(null)` rule for free.
- **The class is `final`.** With a non-final class, a subclass could add a field and override `equals`, and then `parent.equals(child)` could be true while `child.equals(parent)` is false, violating symmetry. Making the class final, or using a record as in [records, enums and sealed types](/java-lld/records-enums-and-sealed-types/), removes that case. This inheritance trap is not demonstrated in the example code.

The tests confirm each rule: two instances that are not the same object are equal and share a hash code, a `HashSet` finds an equal but distinct instance and refuses to add it twice, and `equals` is reflexive, symmetric, false for `null` and false for a `String` with the same letters.

## Failure 1: `equals` without a matching `hashCode`

`BrokenSku` overrides `equals` to compare the code but gives each instance a hash code from a serial counter.

1. Two `BrokenSku("AB-1")` objects are created. Their serials are different, say 1 and 2.
2. `a.equals(b)` is true, as expected.
3. `stock.add(a)` puts `a` in the bucket chosen by `hashCode()` = 1.
4. `stock.contains(b)` computes `b.hashCode()` = 2, goes to a different bucket, and finds nothing. `contains` returns `false`, though an *equal* element is in the set.

The test `equalsWithoutAMatchingHashCodeLosesTheEntry` asserts `equals` is true and `contains` is false in the same method. I made the failure deterministic with a serial number. If you simply forget `hashCode`, `Object`'s default is "as far as is reasonably practical" distinct for distinct objects,[^object] so the failure is the same in practice but a hash collision could hide it on a lucky run. That is the worst way to find the bug: it passes sometimes.

## Failure 2: a key that moves after insertion

`MutableKey` has consistent `equals` and `hashCode`, but both read a `label` field that has a `rename` method.

1. `keys.add(key)` stores the key in the bucket for the hash of `"before"`.
2. `key.rename("after")` changes the label. Its hash code now maps to a different bucket, and nothing told the set.
3. `keys.contains(key)` searches the "after" bucket and misses.
4. `keys.add(key)` returns `true`, because as far as the set can tell the key is absent, and the set now holds the same object twice; its size is 2.

This is why the `Set` documentation says "great care must be exercised if mutable objects are used as set elements", and the `Map` documentation likewise: behaviour "is not specified if the value of an object is changed in a manner that affects equals comparisons while the object is a key".[^mapset] The cure is to make keys immutable, as in `Sku`, or at least to never mutate a field used by `equals` while the object is in a hash-based collection. [Hash tables and mutable keys](/java-lld/hash-tables-and-mutable-keys/) opens the table up and shows the same failure at bucket level.

## Edge cases

- **Which fields.** Compare exactly the fields that define the value. Including a timestamp or counter in `equals` makes equal-looking objects unequal; leaving one out makes unequal objects equal.
- **`null` fields** need `Objects.equals(a, b)` and `Objects.hash(...)`; a bare `a.equals(b)` throws when `a` is `null`.
- **Floating point and arrays.** Compare `double` fields with `Double.compare`, not `==`, to handle NaN; arrays inside a value need `Arrays.equals`, which is a trap covered with records.
- **Cost.** `hashCode` runs on every lookup; hashing a large mutable list on each call is slow, and caching it is only safe for immutable objects.
- **`compareTo` is a third relation.** A sorted set uses `compareTo`, not `equals`; if the two disagree, a `TreeSet` and a `HashSet` can hold different sets of the same elements. [Ordering, comparators and sorted collections](/java-lld/ordering-comparators-and-sorted-collections/) shows a `BigDecimal` example.
- **Identity can be the right answer.** An entity such as an account is often equal to another only if it has the same id, not the same balance; [entities, value objects and identity](/java-lld/entities-value-objects-and-identity/) makes the modelling choice.

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Value equality over immutable fields | Collections behave predictably | Must keep fields immutable | Keys, money, ids, codes |
| Default identity equality | Nothing to write | Two equal-looking objects differ | Objects with unique lifecycle and no value meaning |
| Equality by id only | Stable while other fields change | Two stale copies are "equal" | Entities with identity |
| Mutable fields in `equals` | Convenient | Keys vanish from hash collections | Avoid |

## Exercise: write a key and break it

Write `RoomKey(String building, int floor, int number)` as a final class with a validating constructor (building non-blank, floor and number non-negative), `equals`, `hashCode` and `toString`. Put it in a `HashMap` as the key for an occupant name.

Acceptance criteria: a test that two separately built equal keys find the same map entry; a test that a key with a different floor does not; a test of reflexivity, symmetry and `equals(null)`; one test that proves equal keys have equal hash codes; and a short paragraph answering: if `RoomKey` had a `setFloor` method, what would go wrong after `map.put(key, "Ada")` followed by `key.setFloor(3)`?

<details class="knowledge-check">
<summary>Check your answers</summary>

Use `Objects.hash(building, floor, number)` or an equivalent that combines all three fields, and compare all three in `equals`, after a `this == other` shortcut and an `instanceof RoomKey that` test. Normalise the building (for example `strip()`) in the constructor, as `Sku` does, so the stored value is what both methods read.

For the paragraph: after `put`, the entry sits in the bucket for the hash of floor 2. Calling `setFloor(3)` changes the hash and the equality, but the entry does not move. `map.get(key)` now looks in the floor-3 bucket and returns `null`; the entry is still in the map and still counted by `size()`, so you cannot find it, remove it by key, or even tell from `get` that it exists. A second `put(key, "Bob")` would add a second entry. The fix is to remove `setFloor` and create a new `RoomKey` when the floor changes.

A common mistake is writing `hashCode` from fewer fields than `equals` uses; that is still legal, only slower. The opposite, using a field in `hashCode` that `equals` ignores, breaks the contract.

</details>

**Takeaway:** `==` is identity, `equals` is your definition of the same value, and `hashCode` is a search hint that must agree with `equals` and stay fixed while the object is in a hash table. Make keys immutable and compute both methods from the same fields.

Evidence: [Sku.java](/examples/java-lld/src/main/java/lld/m02/identityequalityandhashcode/Sku.java), [BrokenSku.java](/examples/java-lld/src/main/java/lld/m02/identityequalityandhashcode/BrokenSku.java), [MutableKey.java](/examples/java-lld/src/main/java/lld/m02/identityequalityandhashcode/MutableKey.java), [the test](/examples/java-lld/src/test/java/lld/m02/identityequalityandhashcode/IdentityEqualityAndHashCodeTest.java). Run `mvn -Dtest='lld.m02.identityequalityandhashcode.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 5 tests, 0 failures. The Turkish-locale remark and the subclass-symmetry remark are explanations, not executed examples. Related: [values, references and the heap](/java-lld/values-references-and-the-heap/), next [records, enums and sealed types](/java-lld/records-enums-and-sealed-types/).

## References

[^jls-eq]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html), §15.21.3 Reference Equality Operators, as retrieved: the result of `==` is true if the operand values are both null or both refer to the same object or array.
[^object]: Oracle, [Java SE 21 API, `java.lang.Object`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Object.html), `equals(Object)` and `hashCode()`, as retrieved: the `equals` equivalence-relation rules and API note on overriding `hashCode`; the three-part general contract of `hashCode`, including "If two objects are equal according to the equals method, then calling the hashCode method on each of the two objects must produce the same integer result."
[^mapset]: Oracle, Java SE 21 API, [`java.util.Map`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.html) and [`java.util.Set`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Set.html): "great care must be exercised if mutable objects are used as map keys. The behavior of a map is not specified if the value of an object is changed in a manner that affects equals comparisons while the object is a key in the map", and the matching note for set elements, as retrieved.
