---
title: "Repositories, aggregates and persistence ports"
subtitle: "Let the domain own a small storage interface that loads and saves whole aggregates, then prove two differently shaped implementations satisfy one contract."
description: "Define a CartRepository port in domain terms, keep invariants in an immutable Cart aggregate root, implement it twice (a ConcurrentHashMap store and a table-shaped row mapper), and run one shared contract suite against both, including replace-on-save, isolation, delete and null handling, while being explicit that neither is a database."
readingTime: "14 min"
---

A persistence port is a promise the domain makes to itself: "somewhere there is a place to put carts and get them back". The domain states that promise in its own vocabulary (carts, not rows), and each storage technology adapts to it, not the other way around. The payoff is practical rather than philosophical. Domain code and its tests run without a database; a second implementation that has to satisfy the same promise *finds the promises you forgot to write down*; and when the storage technology changes, the part that needs rewriting is one adapter.

This lesson builds the smallest honest version: one aggregate, one port, two implementations, one contract suite. It also draws the boundary clearly. Nothing here is a database. The in-memory store and the table-shaped store are simulations that exist to test the port's contract, and the cross-call atomicity a real store would add is the subject of the next three lessons.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/repositories-aggregates-and-persistence-ports.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/repositories-aggregates-and-persistence-ports.svg" width="960" height="540" loading="lazy" alt="Layered diagram. Top: CartService depends only on the CartRepository port, which has findById, save and delete in domain terms. Middle: the Cart aggregate root enforces at most 10 lines, one line per SKU and positive quantities. Bottom: two adapters, InMemoryCartRepository holding the immutable Cart in a ConcurrentHashMap and TableBackedCartRepository mapping it to cart and cart_line rows with an ordinal column. A banner shows one abstract CartRepositoryContract suite of nine tests run against both adapters, giving 9 and 10 passing tests." /></a>
  <figcaption>Figure 1. The domain owns the port; adapters conform to it; one contract suite is the definition of "conforms".</figcaption>
</figure>

## The aggregate: where the invariants live

Martin Fowler describes a DDD aggregate as a cluster of domain objects treated as a single unit, with one object as the aggregate root: references from outside should go only to the root, which can then ensure the integrity of the whole. He adds that aggregates are the basic element of transfer of data storage, that you request to load or save whole aggregates, and that transactions should not cross aggregate boundaries.[^aggregate] That last sentence is the design pressure behind this lesson. If the unit of loading and saving is the aggregate, then the port can be tiny, and the unit of atomic change is also the aggregate.

```java
public record Cart(String id, List<CartLine> lines) {
    public static final int MAX_LINES = 10;

    public Cart {
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) throw new IllegalArgumentException("id must not be blank");
        lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
        if (lines.size() > MAX_LINES) throw new IllegalArgumentException("a cart holds at most " + MAX_LINES + " lines");
        // one line per SKU, checked with a Set
    }
    public Cart withItem(String sku, int quantity) { ... }   // returns a new Cart
}
```

The invariants (at most ten lines, one line per SKU, positive quantities in `CartLine`) are enforced in the constructor, so every `Cart` that exists is valid, no matter which repository produced it. `List.copyOf` returns an unmodifiable list.[^list] "Changing" a cart produces a new cart, which the caller then saves as a whole. This matters for repositories: because the aggregate enforces its own rules, a storage adapter never needs to re-validate, and a buggy adapter cannot construct an invalid cart because the constructor refuses. The domain's rules cannot be bypassed by storage code, so they are not duplicated in it.

## The port: small, in domain terms, with a written contract

```java
public interface CartRepository {
    Optional<Cart> findById(String id);
    void save(Cart cart);
    boolean delete(String id);
}
```

Three methods, whole aggregates in and out, no query language, no connection object, no checked storage exception. Absence is an `Optional`, in line with the earlier lesson on [preconditions, nulls and Optional](/java-lld/preconditions-nulls-and-optional/): an unknown id is an ordinary answer, not an error. The Javadoc states the contract in prose that the test suite will make executable:

- `findById` returns an empty `Optional` for an unknown id;
- `save` inserts or *fully replaces* the aggregate, so lines removed from the cart disappear from storage;
- a loaded aggregate equals what was saved;
- nothing the caller holds can change stored state;
- arguments must be non-null;
- implementations are thread-safe per call and provide **no cross-call atomicity**.

That last bullet is deliberately negative. `CartService.addItem` loads, modifies and saves, and the Javadoc says in so many words that this is not atomic across concurrent callers. Two callers adding items to the same cart can overwrite each other. The port does not hide that; lesson 11.03 on [conditional updates, versioning and locks](/java-lld/conditional-updates-versioning-and-locks/) is where it is solved, and the repository's job here is to not *pretend* it is already solved.

## Two implementations, deliberately different in shape

**Implementation 1** stores the immutable aggregate itself in a `ConcurrentHashMap`:

```java
private final ConcurrentMap<String, Cart> carts = new ConcurrentHashMap<>();
public void save(Cart cart) { carts.put(Objects.requireNonNull(cart, "cart").id(), cart); }
```

`ConcurrentHashMap` is a thread-safe hash table: retrievals do not lock, they reflect the results of the most recently completed update operations, and an insertion has a happens-before relationship with a later retrieval of that key.[^chm] The same documentation warns that aggregate operations are not necessarily atomic with respect to the map as a whole, which is exactly why the port promises per-call safety and nothing more. Because `Cart` is immutable, storing the object and handing it back is safe: callers cannot reach in and edit it.

**Implementation 2** is shaped like relational storage. A `cart` "table" holds ids, and a `cart_line` "table" holds rows of cart id, ordinal, SKU and quantity. Saving deletes the cart's previous line rows before inserting the new ones, loading sorts by the ordinal column and rebuilds a `Cart`. Every method is `synchronized`. The Javadoc says plainly that this is an in-memory simulation of row mapping, with no durability and no transactions; its purpose is to prove the port can be satisfied by a differently shaped store and that "save replaces all lines" really does require deleting rows the aggregate dropped. A genuine SQL adapter would do the same mapping through JDBC, but nothing in this lesson executed any SQL.

The second implementation is where the port earns its keep. A line's *position* has to be stored (the ordinal) because the domain says lines are ordered and the contract says the loaded aggregate equals what was saved. A key-value store gets that free; a table does not. If you had only written the in-memory version, you would not know the port implied it.

## One contract suite, run against both

JUnit lets an abstract test class supply `@Test` methods that subclasses inherit; the documentation states that test methods are inherited from superclasses unless overridden under Java's visibility rules.[^junit] So the suite is written once:

```java
abstract class CartRepositoryContract {
    abstract CartRepository newRepository();
    @Test void savedAggregateComesBackEqualIncludingLineOrder() { ... }
    ...
}
class InMemoryCartRepositoryTest extends CartRepositoryContract {
    CartRepository newRepository() { return new InMemoryCartRepository(); }
}
```

The nine contract tests cover: an unknown id is absent (not an exception); a saved aggregate comes back equal *including line order*; an empty cart is still a cart; save replaces the whole aggregate so dropped lines disappear; aggregates are isolated from each other; `delete` reports whether something was removed and leaves no leftovers for a later save of the same id; a loaded aggregate cannot be used to mutate stored state; nulls are rejected; and a `CartService` built on the port behaves identically on every implementation. `TableBackedCartRepositoryTest` adds one implementation-specific test, that no orphan line rows survive a replace or a delete, using a package-visible `lineRowCount()` hook. That test belongs outside the contract because "line rows" are a detail of that adapter, not of the port.

The counts therefore are 9 tests for the in-memory implementation and 10 for the table-backed one, 19 in total, and every one of them runs against real objects in this JVM.

## What a contract suite does and does not tell you

It tells you the implementations agree on the behaviour you wrote down. It does not tell you the behaviour is *complete*. A real database adapter needs the same suite, run against a real database, plus tests for things the simulations cannot exhibit: constraint violations, connection loss, a timeout whose outcome is unknown, serialization failures and retry. Here is the honest scope: this suite proves the port's *logical* contract is implementable two ways; it does not exercise durability, isolation or crashes, which no in-JVM fake can. Keep that distinction in mind whenever someone says "we test against the in-memory repository, so persistence is covered".

## Trade-offs

| Decision | Benefit | Cost |
| --- | --- | --- |
| Whole-aggregate load and save | Tiny port; one unit of change | Large aggregates make every save heavy |
| Immutable aggregate | Safe sharing, easy fake | Every change allocates a new value |
| Port in domain terms | Domain code has no storage dependency | An adapter must translate, including ordering and nulls |
| One contract suite for all adapters | Differences surface as failing tests | Contract must be maintained as the port evolves |
| Fake in tests, real store in integration tests | Fast domain tests | A fake can drift from the real store unless both run the contract |

When not to do this: if the application is a thin CRUD layer over tables and the "domain" is column validation, a port per aggregate adds ceremony without a second implementation to justify it. And a repository interface is not a transaction manager: if one use case must change two aggregates atomically, the port is the wrong place to hide that, and the answer is a deliberate transaction boundary or a different design, as the following lessons explain.

## Exercise

Add a third operation, `List<Cart> findBySku(String sku)`, to the port.

1. Write its contract first: ordering of results, what an unknown SKU returns, and whether the result is a snapshot.
2. Add contract tests and make both implementations pass.
3. State what each implementation costs (full scan versus an index) and what a real database would need.
4. Decide whether the method belongs in the port or in a separate read-model interface, and defend it in two sentences.

**Acceptance criteria:** the new tests live in `CartRepositoryContract`; implementation-specific checks stay in the subclass; no test claims to exercise a database.

<details class="knowledge-check">
<summary>Why run one contract suite against both implementations, and what does it still not prove?</summary>

The shared suite turns the port's Javadoc into executable behaviour, so a second, differently shaped implementation exposes assumptions the first hid: the table-shaped store must persist line order with an ordinal and must delete dropped rows on a replacing save. It does not prove durability, isolation, crash behaviour or concurrent read-modify-write safety, because both implementations are in-process simulations and the port itself promises no cross-call atomicity.

For the exercise: write the `findBySku` contract (ordering, empty result, snapshot semantics) before the code, run it on both adapters, and note that an in-memory scan and an indexed query have different costs the contract does not capture.

</details>

**Takeaway:** keep the storage interface small and in domain terms, put invariants in the aggregate, write the port's contract as tests that every implementation must pass, and remember that passing it in memory says nothing about durability or concurrency.

Evidence: [Cart.java](/examples/java-lld/src/main/java/lld/m11/repositoriesaggregatesandpersistenceports/Cart.java), [CartRepository.java](/examples/java-lld/src/main/java/lld/m11/repositoriesaggregatesandpersistenceports/CartRepository.java), [InMemoryCartRepository.java](/examples/java-lld/src/main/java/lld/m11/repositoriesaggregatesandpersistenceports/InMemoryCartRepository.java), [TableBackedCartRepository.java](/examples/java-lld/src/main/java/lld/m11/repositoriesaggregatesandpersistenceports/TableBackedCartRepository.java), [CartRepositoryContract.java](/examples/java-lld/src/test/java/lld/m11/repositoriesaggregatesandpersistenceports/CartRepositoryContract.java). Run `mvn -Dtest='lld.m11.repositoriesaggregatesandpersistenceports.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 19 tests (9 + 10), 0 failures. Related: [aggregates and ownership](/java-lld/aggregates-and-ownership/), [transaction boundaries](/system/learn/transaction-boundaries/).

## References

[^aggregate]: Martin Fowler, [DDD Aggregate](https://martinfowler.com/bliki/DDD_Aggregate.html): a cluster of domain objects treated as a unit with a root through which outside references go; aggregates are the unit of loading and saving; transactions should not cross aggregate boundaries.
[^list]: Oracle, [List (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/List.html): `List.copyOf` returns an unmodifiable list.
[^chm]: Oracle, [ConcurrentHashMap (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html): full concurrency of retrievals, no locking for reads, happens-before from an insertion to a later retrieval, and aggregate operations not atomic for the map as a whole.
[^junit]: JUnit, [Writing tests: test classes and methods (6.1.3)](https://docs.junit.org/6.1.3/writing-tests/test-classes-and-methods.html): test methods and fields are inherited from superclasses unless overridden under the language's visibility rules.
