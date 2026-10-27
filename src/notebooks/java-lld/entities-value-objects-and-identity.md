---
title: "Entities, value objects and identity"
subtitle: "Decide whether two objects with the same data are the same thing, then make equals, hashCode and mutability agree with that decision."
description: "Separate entities, which keep identity while attributes change, from value objects, which are defined by their components, and see how field-based equality on a mutable object loses it inside a HashSet."
readingTime: "11 min"
---

Every model has to answer a question that sounds trivial: when are two objects the same? Java gives you two answers for free. `==` compares references, and a record's generated `equals` compares every component. Neither is automatically right for a domain concept, and choosing the wrong one produces bugs that look like the collection is broken rather than the model.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/entities-value-objects-and-identity.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/entities-value-objects-and-identity.svg" width="960" height="540" loading="lazy" alt="A Customer entity keeps its id while attributes change, an Address value is replaced rather than mutated, and a three-step HashSet trace shows a name-keyed object becoming unfindable after a rename." /></a>
  <figcaption>Figure 1. Entity equality uses an immutable id; value equality uses normalized components; equality over a mutable field strands the object in the wrong hash bucket.</figcaption>
</figure>

## Two kinds of sameness

An **entity** is something that persists through change. Customer "c-1" is still customer "c-1" after she changes her name and moves house. What makes her the same customer is her **identity**, a value that is assigned once and never changes. A **value object** has no such continuity. The address "1 High Street, Leeds, LS1 4AB" is interchangeable with any other object holding those same components, and if the address changes you do not have the same address with different contents; you have a different address.

Martin Fowler's description of value objects makes the practical consequence explicit: they are compared by their contents, and they should be immutable, because mutating one that is shared causes an aliasing bug where a change made in one place silently changes it in another.[^fowler-vo] That rule is why the two kinds of object get different Java shapes.

| | Entity | Value object |
| --- | --- | --- |
| Same when | Identifiers are equal | All components are equal |
| Attributes | May change over time | Never change; make a new one |
| Typical Java | Final class, `equals`/`hashCode` on the id only | Record with a normalizing compact constructor |
| Example here | `Customer`, `Order` | `Address`, `CustomerId`, `OrderId` |
| Safe as a map key | Yes, if the key is the id | Yes |

## Modeling it in Java

The value object is a record. Its compact constructor does two jobs: it rejects invalid input, and it normalizes, so that "same address" is decided in exactly one place.[^records]

```java
public record Address(String street, String city, String postcode) {
    public Address {
        street = requireText(street, "street");
        city = requireText(city, "city");
        postcode = requireText(postcode, "postcode").toUpperCase(Locale.ROOT).replace(" ", "");
    }
}
```

Because of the normalization, `"ls1 4ab"` and `"LS1 4AB"` produce equal addresses, and the record's generated `equals` and `hashCode` are correct without any hand-written code. A record is also shallowly immutable: its fields are final, but if a component were a mutable list, the list could still change. All three components here are strings, which are immutable, so the shallow guarantee is enough.[^record-api]

The identifier is also a value object, and giving it its own type is cheap insurance:

```java
public record CustomerId(String value) { /* non-blank, no surrounding whitespace */ }
public record OrderId(String value) { /* same rule, different type */ }
```

A method that takes a `CustomerId` cannot be handed an `OrderId` by mistake, even though both wrap strings. The compiler becomes a check on the model.

The entity is a class, and its equality is the identifier and nothing else:

```java
public final class Customer {
    private final CustomerId id;
    private String name;
    private Address address;
    // rename and moveTo mutate name and address, never id

    @Override public boolean equals(Object other) {
        return other instanceof Customer that && id.equals(that.id);
    }
    @Override public int hashCode() { return id.hashCode(); }
}
```

An `Order` stores a `CustomerId`, not a `Customer`. That is a deliberate, small first step toward the ownership boundaries of the [aggregates lesson](/java-lld/aggregates-and-ownership/): an order refers to the customer by identity and does not own a second copy of her mutable attributes.

The identifier is supplied by the caller at construction. If the identifier were produced by a database on first save, a new `Customer` would have no id yet, and `equals` would need a special case for "not yet saved" objects. Assigning the id at creation removes that case, at the price of having to generate unique ids before storage is involved.

## A failure trace: equality on a mutable field

The wrong choice is to define customer equality on the name, because the name looks like the thing that distinguishes customers. The `demo` package contains that class, and the test reproduces the failure step by step:

1. Create `NameKeyedCustomer("Asha")`, whose `hashCode` is derived from the name, and add it to a `HashSet`. It lands in the bucket for the hash of "Asha".
2. Rename the same object to "Asha K". Its hash code is now different, but the set does not know, so the object stays in the old bucket.
3. Ask `set.contains(customer)` with the very same reference. The set computes the new hash, looks in the new bucket, and finds nothing. The answer is `false`.
4. `set.size()` is still 1, so the object is neither gone nor findable.

The `Object` contract says why this is a violation: the hash code must stay the same across calls only if the information used in `equals` is not modified, and equal objects must have equal hash codes.[^object] A mutable field in `equals` breaks the first half in practice, because the field is allowed to change after the object has been placed in a hash-based collection. No exception is thrown. The set just stops being reliable.

The opposite mistake is also in the demo. A record with an `id` and a `name` compares both, so `original.withName("Asha K")` is not equal to `original`. For an entity that is wrong: it is the same customer with a new name. A record is the right tool for a value, and the wrong default for an entity just because it is short.

## Edge cases to decide deliberately

- **Equality across subclasses.** `Customer` is final, so `instanceof` is safe. With a hierarchy you would need to decide whether a subclass instance can equal a parent instance, and the contract requires symmetry; making the class final removes the question.
- **Identifier normalization.** `CustomerId` rejects padded text instead of trimming it, so `"c-1 "` is an error, not a second silently different id. Choose between rejecting and normalizing per type: addresses normalize because humans type them; ids reject because machines should send them correctly.
- **Records with mutable components.** A record holding a `List` is only shallowly immutable. Copy with `List.copyOf` in the compact constructor, or the "value" can change under its holder.
- **Display data.** `toString` on `Customer` prints the id only, so logs do not leak the address.

## When not to use this distinction

Do not build entity machinery around a type that has no lifecycle. A temporary pair of coordinates used inside one method does not need an identifier, a typed id, or a normalizing constructor. A plain record, or even two local variables, is correct. Conversely, do not wrap every string in a record: typed ids pay off where several identifier types flow through the same methods and can be confused, and not where there is a single `String` parameter whose meaning is obvious.

| Choice | Benefit | Cost | Prefer when |
| --- | --- | --- | --- |
| Entity equal by id | Stable in sets and maps across edits | Two instances with one id but different attributes are "equal" | The object has a lifecycle |
| Entity equal by fields | Short to write | Breaks hash collections on mutation | Never for mutable state |
| Reference equality only | No contract to get wrong | Two loads of one row are two objects | Objects are never reloaded or compared |
| Record value object | Correct equality, immutable | Changes mean a new object | The concept is a measurement or description |
| Typed id record | Compiler prevents mix-ups | More small types | Several id kinds exist |

Equality is a statement about the business, not about Java. If the business says two registrations with the same email are the same account, then email is the identity, and the code should say so in one place.

## Exercise

Model a library `Member` (identity: membership number, mutable: display name, contact address) and a `Loan` that refers to a member and a `BookCopyId`.

1. Make `MemberId` and `BookCopyId` separate record types and prove with a test that two ids with the same text are not interchangeable in a method signature (the test can use `assertNotEquals` on the two records, which are different classes).
2. Make `Member` equal by id, and write a test that renames the member after adding it to a `HashSet` and still finds it.
3. Add a deliberately wrong `NameKeyedMember` in a `demo` package and a test that shows `contains` returning `false` after a rename.

**Acceptance criteria:** the correct test and the broken test both pass; no `equals` includes a field that has a mutator; the loan stores ids rather than member objects; and the address value normalizes at least one input difference.

<details class="knowledge-check">
<summary>Why does renaming a name-keyed object make set.contains return false for the same reference, and what makes Customer immune?</summary>

The set filed the object under the hash of its old name. After the rename the hash code is different, so the lookup goes to another bucket and misses; the entry is still counted in `size()`. `Customer` computes `hashCode` from the immutable `CustomerId`, which cannot change, so renaming or moving the customer never moves it between buckets.

For the exercise: the correct `Member` passes the rename-then-contains test because its hash comes from `MemberId`; `NameKeyedMember` fails it for the same reason as the demo; `Loan` keeps `MemberId` so a member's mutable attributes have one owner.

</details>

**Takeaway:** ask "is a changed copy the same thing?" before writing `equals`. If yes, it is an entity and equality is its immutable id; if no, it is a value and a record with a normalizing constructor is the natural form.

Evidence: [Customer.java](/examples/java-lld/src/main/java/lld/m04/entitiesvalueobjectsandidentity/Customer.java), [Address.java](/examples/java-lld/src/main/java/lld/m04/entitiesvalueobjectsandidentity/Address.java), [CustomerId.java](/examples/java-lld/src/main/java/lld/m04/entitiesvalueobjectsandidentity/CustomerId.java) and the broken [FieldEqualityCustomers.java](/examples/java-lld/src/main/java/lld/m04/entitiesvalueobjectsandidentity/demo/FieldEqualityCustomers.java). Run `mvn -Dtest='lld.m04.entitiesvalueobjectsandidentity.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 8 tests, 0 failures. Related: [hash tables and mutable keys](/java-lld/hash-tables-and-mutable-keys/), next lesson [invariants and illegal states](/java-lld/invariants-and-illegal-states/).

## References

[^fowler-vo]: Martin Fowler, [Value Object](https://martinfowler.com/bliki/ValueObject.html): value objects are compared by value rather than identity, and to avoid aliasing bugs they should be immutable; changing a value means creating a new object.
[^records]: OpenJDK, [JEP 395: Records](https://openjdk.org/jeps/395): the compact canonical constructor is the place to validate and normalize parameters before the fields are assigned.
[^record-api]: JDK 21 API, [`java.lang.Record`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Record.html): a record is a shallowly immutable, transparent carrier for a fixed set of values.
[^object]: JDK 21 API, [`Object.hashCode`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Object.html#hashCode()): the hash code must be consistent while the information used in `equals` is unmodified, and equal objects must produce equal hash codes.
