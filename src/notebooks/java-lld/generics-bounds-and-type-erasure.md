---
title: "Generics, bounds and type erasure"
subtitle: "Generics move type errors from run time to compile time, but only compile time: the type arguments are erased from the running program, and a raw reference can slip a wrong object past the checks."
description: "Write typed repositories and bounded generic methods, apply the producer-extends consumer-super wildcard rule, and reproduce heap pollution where a raw list accepts an Integer into a List<String> and the failure surfaces later as a ClassCastException."
readingTime: "13 min"
---

A `List` of what? Before generics, a Java list held `Object`, and every read needed a cast that the compiler could not check. Generics let you say `List<String>` and have the compiler reject `add(42)`. That promise is real but bounded, and the bound is where interview questions and production bugs live. This lesson writes generic classes and methods, explains bounds and wildcards, and then shows exactly how the promise leaks.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/generics-bounds-and-type-erasure.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/generics-bounds-and-type-erasure.svg" width="960" height="540" loading="lazy" alt="Three stages left to right. Source: Repository of ID and E extends Entity of ID, and a List of String. Compiled: type arguments erased to the bound or Object, with compiler-inserted casts at reads. Run time: both a list of strings and a list of integers have the same ArrayList class. Below: a raw List reference inserting an Integer into the list of strings succeeds silently, and the later get fails with ClassCastException at the compiler-inserted cast." /></a>
  <figcaption>Figure 1. The compiler checks types, erases them, and inserts casts where values are read. Anything that bypasses the check, such as a raw reference, fails later at the cast.</figcaption>
</figure>

## Type parameters

A generic type declares *type parameters* in angle brackets and uses them like ordinary types inside the body. The repository in the example is generic in two:

```java
public interface Repository<ID, E extends Entity<ID>> {
    void save(E entity);
    Optional<E> findById(ID id);
    List<E> findAll();
    boolean deleteById(ID id);
}
```

`ID` stands for the key type and `E` for the stored type. When a caller writes `Repository<String, Customer>` the compiler substitutes those. `Optional<E>` is a container that holds either one value or nothing, so `findById` can say "not found" without returning `null`. The `E extends Entity<ID>` part is a *bound*: it restricts which types can be used as `E`. Here `E` must be an `Entity` whose `id()` returns that same `ID` type, so `save` can read `entity.id()` and know it is a valid key. A bound can mention another type parameter, as this one does.

The implementation, `InMemoryRepository<ID, E extends Entity<ID>>`, keeps a private `LinkedHashMap<ID, E>` (a map that remembers insertion order, covered in [collection contracts and unmodifiable views](/java-lld/collection-contracts-and-unmodifiable-views/)). Three details follow the earlier lessons: `save` rejects `null` and a `null` id; saving a second entity with the same id *replaces* the first; and `findAll()` returns `new ArrayList<>(byId.values())`, a snapshot, not the internal collection.

The test uses a `record Customer(String id, String name) implements Entity<String>` and checks that saving `c1`, `c2` and then a replacement `c1` leaves two entries with the replacement found, that deleting `c2` returns `true` the first time and `false` the second, and that calling `clear()` on the list returned by `findAll()` leaves the repository's one entry intact.

## Generic methods and bounds

A method can have its own type parameters, declared before the return type:

```java
public static <T extends Comparable<? super T>> T max(List<? extends T> items) {
    if (items.isEmpty()) {
        throw new IllegalArgumentException("items must not be empty");
    }
    T best = items.get(0);
    for (T candidate : items) {
        if (candidate.compareTo(best) > 0) {
            best = candidate;
        }
    }
    return best;
}
```

The bound `T extends Comparable<? super T>` says: whatever `T` is, its values must be comparable to values of `T` (or of a supertype of `T`). `Comparable` is the interface with a `compareTo` method that orders values; you get a full treatment in [ordering, comparators and sorted collections](/java-lld/ordering-comparators-and-sorted-collections/). Because of the bound the compiler allows `candidate.compareTo(best)`. Without it, `T` is only known to be an `Object` and the call would not compile. The test calls `max` on strings, getting `"pear"` from apple, pear and fig, and on integers, getting 9, and checks that an empty list throws `IllegalArgumentException`.

The `?` symbols are **wildcards**, which come next.

## Invariance and the wildcard rule

Surprisingly, `List<Integer>` is *not* a subtype of `List<Number>`, even though `Integer` is a subtype of `Number`. I compiled this to check:

```text
error: incompatible types: List<Integer> cannot be converted to List<Number>
```

The reason is that a `List<Number>` would accept `add(3.5)`, which would corrupt the `List<Integer>` it really is. Java therefore treats parameterized types as *invariant*. Wildcards restore flexibility in a controlled direction:

- `List<? extends Number>` means "a list of some unknown subtype of `Number`". You can *read* elements as `Number`. You cannot add anything except `null`, because the compiler does not know which subtype is allowed.
- `List<? super Integer>` means "a list of some supertype of `Integer`". You can *add* an `Integer`. What you read back is only known to be an `Object`.

The Oracle tutorial states the rule through "in" and "out" variables: an "in" variable that serves up data is declared with an upper bounded wildcard (`extends`), an "out" variable that receives data uses a lower bounded wildcard (`super`), and a variable used both ways should have no wildcard.[^tut-wild] It adds that `List<? extends ...>` can be thought of as read-only, "but that is not a strict guarantee": you can still call `clear` or remove through the iterator. The mnemonic "producer extends, consumer super" restates it.

```java
public static <T> void copy(List<? extends T> source, List<? super T> target) {
    for (T item : source) {
        target.add(item);
    }
}
```

`source` only produces values, `target` only consumes them. The test copies a `List<Integer>` into both a `List<Number>` and a `List<Object>` and gets `[1, 2, 3]` in each, and `sum(List<? extends Number>)` of the integer list is `6.0`. With plain `List<T>` parameters, neither call would compile. The tutorial advises against wildcards in return types, since they push wildcard handling onto the caller.[^tut-wild]

## What erasure means

The compiler applies *type erasure*: it replaces type parameters with their bounds, or `Object` when unbounded, inserts casts where needed to keep type safety, and generates bridge methods to preserve polymorphism.[^tut-erasure] The specification defines it as a mapping where "the erasure of a parameterized type G<T1,...,Tn> is |G|" and the erasure of a type variable is the erasure of its leftmost bound.[^jls-erasure] So `List<String>` and `List<Integer>` both become plain `List` in the class files, and `Repository<ID, E extends Entity<ID>>` keeps only `Entity` where `E` was.

You can observe it:

```java
List<String> strings = new ArrayList<>();
List<Integer> integers = new ArrayList<>();
return strings.getClass() == integers.getClass();   // true
```

The test asserts `true`: at run time both objects are plain `ArrayList`, and nothing in the object records the element type.

Three restrictions follow from erasure, and I compiled each to confirm the first two plus the array case:

```text
error: Object cannot be safely cast to List<String>       (o instanceof List<String> strings)
error: generic array creation                              (return new T[2];)
```

You cannot test `instanceof` against a parameterized type, because at run time there is nothing to test; `List<?>` is allowed. You cannot create an array of a type variable. And you cannot use primitives as type arguments, so `List<int>` is illegal and you use `List<Integer>` and rely on boxing, which has its own costs in [primitives, strings, boxing and overflow](/java-lld/primitives-strings-boxing-and-overflow/). The tutorial lists these among its restrictions on generics.[^tut-restrict]

## Failure trace: heap pollution

The specification describes the leak: "It is possible that a variable of a parameterized type will refer to an object that is not of that parameterized type. This situation is known as heap pollution", and it "can only occur if the program performed some operation involving a raw type that would give rise to a compile-time unchecked warning".[^jls-heap] A *raw type* is a generic type used without type arguments.

`ErasureDemo.pollutedList()` does exactly that, with the warnings suppressed on purpose:

```java
@SuppressWarnings({"rawtypes", "unchecked"})
public static List<String> pollutedList() {
    List<String> strings = new ArrayList<>();
    List raw = strings;
    raw.add(Integer.valueOf(42));
    return strings;
}
```

1. `raw` and `strings` refer to the same list. Through `raw` the compiler checks nothing about elements, so `add(Integer)` compiles.
2. At run time the list is an `ArrayList` of objects; adding an `Integer` succeeds. No exception is thrown here.
3. The method returns the list typed as `List<String>`. Its size is 1, and the test asserts that.
4. Later, `firstElement(List<String> strings)` does `return strings.get(0)`. The compiler inserted a cast to `String` at this read, because the method's return type is `String`. The cast fails, and the test asserts `ClassCastException` from that call.

The failure appears in `firstElement`, which is correct code, far from the guilty insertion. That is what makes heap pollution expensive to debug. The defence is to treat every unchecked or raw-type warning as a bug until proven otherwise, never suppress it without a comment explaining why it is safe, and avoid raw types in new code. Note the exact exception type and the location of the cast are what I ran on JDK 21; the specification does not promise the cast is where a particular program fails, only that a reference of parameterized type may refer to an object that is not of that type.

## Edge cases

- **Static members cannot use the class's type parameters.** A static field of type `T` would be shared by every instantiation.[^tut-restrict]
- **Overloads that erase to the same signature**, such as `f(List<String>)` and `f(List<Integer>)`, do not compile as a pair.
- **Reifiable types.** A type whose run-time form carries all its information, like `String` or `List<?>`, can appear in `instanceof` and array creation; `List<String>` cannot.
- **Bridge methods.** The compiler adds synthetic methods so overriding still works after erasure; you rarely see them except in stack traces.
- **Immutable lists and `null`.** `List.of` rejects `null` elements, unlike `ArrayList`; generics say nothing about nullability.
- **Don't expose wildcard return types** from your own APIs; return `List<Customer>`, accept `List<? extends Customer>`.

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Generic class with bound | Reuse without casts; compile-time checks | Verbose declarations | Containers, repositories |
| Wildcard parameter | Accepts subtypes or supertypes safely | Harder to read; no `add` on `extends` lists | Methods that only read or only write |
| Concrete type, no generics | Simple signatures | Duplicated code per type | One or two known types |
| `Object` and casts | Maximum flexibility | Errors at run time | Avoid |
| Suppressing unchecked warnings | Interoperates with old code | Can hide heap pollution | Only with a short proof comment |

## Exercise: a bounded cache

Write `Cache<K, V extends Entity<K>>` with `put(V)`, `get(K)` returning `Optional<V>`, and a static helper `<T extends Comparable<? super T>> T min(List<? extends T>)`. Reuse `Entity` from the example.

Acceptance criteria: a test that putting two entities with the same key replaces; a test that `get` of a missing key returns `Optional.empty()`; a test of `min` on integers and on strings; and a test passing a `List<Integer>` to a `sum(List<? extends Number>)` helper you write. Then write a paragraph naming the line where a raw-type insertion into your cache's internal list would fail and where the symptom would appear.

<details class="knowledge-check">
<summary>Check your answers</summary>

`Cache` is the repository pattern with a `Map<K, V>` field; `put` replaces by `v.id()`, and `get` returns `Optional.ofNullable(map.get(key))`. `min` mirrors `max` with `< 0`, and throws on an empty list. The wildcard `sum` over a `List<Integer>` works because `List<Integer>` is a subtype of `List<? extends Number>`, even though it is not a subtype of `List<Number>`.

For the paragraph: if a raw reference to the internal list inserted a `String` into a `List<V>`, the insertion would succeed silently, because after erasure the list stores `Object`s. The failure would appear later, at the compiler-inserted cast where some method reads an element as `V` (for example `findAll().get(0).id()`), as a `ClassCastException` in code that looks correct. Keeping the list private and never creating a raw alias removes the possibility.

Common mistakes: declaring `min` with `T extends Comparable<T>` (it rejects types that inherit their `compareTo` from a parent type) and writing `List<Number> n = integers` (does not compile, as the experiment above shows).

</details>

**Takeaway:** Use generics and bounds to move type checking to compile time, `extends` for read-only inputs and `super` for write-only outputs, and remember that erasure removes the type arguments at run time. A raw type or unchecked cast can pollute a collection, and the failure surfaces later at a compiler-inserted cast.

Evidence: [Repository.java](/examples/java-lld/src/main/java/lld/m02/genericsboundsandtypeerasure/Repository.java), [InMemoryRepository.java](/examples/java-lld/src/main/java/lld/m02/genericsboundsandtypeerasure/InMemoryRepository.java), [GenericMethods.java](/examples/java-lld/src/main/java/lld/m02/genericsboundsandtypeerasure/GenericMethods.java), [ErasureDemo.java](/examples/java-lld/src/main/java/lld/m02/genericsboundsandtypeerasure/ErasureDemo.java), [the test](/examples/java-lld/src/test/java/lld/m02/genericsboundsandtypeerasure/GenericsBoundsAndTypeErasureTest.java). Run `mvn -Dtest='lld.m02.genericsboundsandtypeerasure.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 6 tests, 0 failures. The three compile errors quoted were produced by running `javac --release 21` on a scratch file. The overload-erasure, bridge-method and `Comparable<T>` remarks and the exercise were not run. Related: [records, enums and sealed types](/java-lld/records-enums-and-sealed-types/), next [exceptions and try-with-resources](/java-lld/exceptions-and-try-with-resources/).

## References

[^tut-wild]: Oracle, [The Java Tutorials, Guidelines for Wildcard Use](https://docs.oracle.com/javase/tutorial/java/generics/wildcardGuidelines.html), as retrieved: "in" variables use upper bounded wildcards, "out" variables use lower bounded wildcards, both-ways variables use no wildcard; avoid wildcard return types; `List<? extends ...>` is not a strict read-only guarantee. The tutorial was written for JDK 8; the generics rules quoted are unchanged for the use here, checked by the executed tests.
[^tut-erasure]: Oracle, [The Java Tutorials, Type Erasure](https://docs.oracle.com/javase/tutorial/java/generics/erasure.html), as retrieved: replace type parameters with bounds or `Object`, insert casts if necessary, generate bridge methods; no new classes are created for parameterized types.
[^jls-erasure]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html), §4.6 Type Erasure: erasure of a parameterized type `G<T1,...,Tn>` is `|G|`; erasure of a type variable is the erasure of its leftmost bound.
[^jls-heap]: Oracle, JLS SE 21, [§4.12.2 Variables of Reference Type](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html): the definition of heap pollution and the statement that it can only occur through operations involving a raw type that would give rise to an unchecked warning, or through array aliasing of non-reifiable element types.
[^tut-restrict]: Oracle, [The Java Tutorials, Restrictions on Generics](https://docs.oracle.com/javase/tutorial/java/generics/restrictions.html), as retrieved: no primitive type arguments, no instances of type parameters, no static fields of type-parameter type, no casts or `instanceof` with parameterized types, no arrays of parameterized types.
