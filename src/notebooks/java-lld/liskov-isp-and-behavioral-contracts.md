---
title: "Liskov substitution, interface segregation and behavioral contracts"
subtitle: "A subtype is correct only if every promise its supertype made still holds, so write the promises as an executable suite and run it against every implementation."
description: "Write a bounded FIFO contract as a reusable test suite, run it against two valid implementations and three deliberately broken ones, and split a fat store interface into narrow read and write roles."
readingTime: "13 min"
---

A Java class compiles as a subtype when its method signatures fit. That is a very weak check. A stack and a queue can both have a `put` and a `get`, and the compiler will let one stand in for the other; a program written for a queue still breaks. Liskov and Wing named the missing requirement precisely: properties provable about objects of the supertype should still be true for objects of the subtype.[^lw] The **Liskov substitution principle** (LSP) is that requirement applied to design. The **interface segregation principle** (ISP) is its companion: give each client the smallest role it needs, so that no implementation has to pretend to a capability it lacks. This lesson makes both testable.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/liskov-isp-and-behavioral-contracts.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/liskov-isp-and-behavioral-contracts.svg" width="960" height="540" loading="lazy" alt="One FifoContract suite feeding two valid implementations that pass and three violators that each fail one named check, beside a fat store interface split into Lookup and Registry roles." /></a>
  <figcaption>Figure 1. One contract suite, five implementations: two pass, three fail the check for the rule they break. A narrow Lookup role keeps read-only objects from faking a write method.</figcaption>
</figure>

## The contract is more than the signature

The type under test is a bounded first-in first-out buffer, `Fifo<E>`, with `offer`, `poll`, `size` and `capacity`. Its Javadoc states the contract, and the contract is what every subtype inherits:

- Invariant: `size` is always between zero and `capacity`, and `capacity` never changes.
- `offer(e)` rejects `null` with a `NullPointerException` and changes nothing. If there is room it appends the element and returns `true`. If the buffer is full it returns `false` and leaves the state unchanged. It is valid after any earlier sequence of calls.
- `poll()` returns the oldest accepted element or an empty `Optional`, and every accepted element comes back exactly once, in acceptance order.

Liskov and Wing break the substitution rule into the same ingredients: properties of a single state (invariants) and properties over sequences of states (history properties), plus what each method may assume and promise.[^lw] Put plainly, a subtype may accept more than the supertype did and promise more than it did, but may not demand more before a call or deliver less after it. Each of the violators below breaks exactly one clause, and in each case the signatures match perfectly.

## The contract as a reusable test suite

A prose contract is easy to misread. An executable one is not. `FifoContract` holds five named checks, each taking a factory `IntFunction<Fifo<String>>`, so the same assertions can be pointed at any implementation:

```java
CHECKS.put("offerToAFullBufferReturnsFalseAndChangesNothing", factory -> {
    Fifo<String> fifo = factory.apply(2);
    assertTrue(fifo.offer("a"));
    assertTrue(fifo.offer("b"));
    assertFalse(fifo.offer("c"));
    assertEquals(2, fifo.size());
    assertEquals(Optional.of("a"), fifo.poll());
    assertEquals(Optional.of("b"), fifo.poll());
});
```

The other checks cover oldest-first order, `size` staying within bounds and `capacity` staying constant, null rejection leaving the state alone, and offers remaining valid after polls with order surviving wrap-around. An abstract class, `FifoContractTest`, turns the map into JUnit dynamic tests through a `@TestFactory`, and a subclass only has to implement `create(int capacity)`. `ArrayRingFifoTest` returns an `ArrayRingFifo`, a fixed array used as a ring with a head index and a count. `LinkedFifoTest` returns a `LinkedFifo`, built on `ArrayDeque`. Each subclass runs all five checks and passes. A new implementation gets a complete conformance check for the price of three lines.

## Three subtypes that compile and are wrong

The suite is only trustworthy if it can fail, so three broken implementations live in a `demo` package and the test `ViolatorsAndRolesTest` asserts exactly which checks each one trips.

- **`LossyFifo` weakens a postcondition.** When full, it discards the oldest element and returns `true`. It fails `offerToAFullBufferReturnsFalseAndChangesNothing` and nothing else, because every other behavior is correct.
- **`StackFifo` breaks the history property.** It returns the newest element first. It passes the null and capacity checks and fails `acceptedElementsComeBackOldestFirst`. This is the stack-and-queue case from the paper, reproduced in twenty lines.
- **`SingleUseFifo` strengthens a precondition.** After the first `poll` it throws `IllegalStateException` on every `offer`. Callers were promised that an offer is valid after any history, and this subtype demands a history that has never polled. It fails exactly `offersAreValidAfterPollsAndOrderSurvivesWrapAround`.

A `validImplementationsFailNothing` test closes the loop by asserting that the two real implementations produce an empty failure list.

## A failure trace: the lossy buffer in a producer

A producer relies on the contract's backpressure signal: when `offer` returns `false` it waits and retries, so nothing is ever lost.

1. The producer is wired to a `LossyFifo` with capacity 2. Nothing in the types says it is lossy.
2. It offers `a`, `b` and then `c`. All three calls return `true`, so it concludes that all three were accepted.
3. Inside the buffer, `c` arrived while it was full, so `a` was dropped.
4. The consumer polls twice and receives `b` and `c`. Element `a` was lost.
5. No exception, no `false` and no log line: the producer's retry path never runs, and the only symptom is a missing record found later by a reconciliation job.

The fault is not in the producer. It used the supertype exactly as documented. The fault is in a subtype that returned a different answer than the supertype promised, and the only place that fault is cheaply visible is a conformance test run against that subtype.

## Optional operations and narrow roles

The Java collections framework has a famous, deliberate exception to "every method works". The `Collection` documentation marks some methods as optional and says that an implementation which does not support one should throw `UnsupportedOperationException`; the mutators are specified that way so unmodifiable collections can exist.[^coll] That is legal because it is written into the *supertype's* contract: callers of `Collection` are told in advance that a mutator may refuse. It is also the price of a wide interface, and callers cannot tell from the type whether `add` will work.

In your own design, prefer a narrower fix. The fat interface looks like this, with the read-only implementation faking half of it:

```java
public interface FatStore<K, V> { Optional<V> find(K key); void register(K key, V value); void remove(K key); }

public void register(K key, V value) { throw new UnsupportedOperationException("read-only"); }
```

The segregated version has a `Lookup` role with only `find`, and `Registry extends Lookup` adding `register` with a documented `IllegalStateException` on duplicates. `NameDirectory` needs only reads, so its constructor takes a `Lookup`; it works with the mutable `MapRegistry` and with the immutable `FrozenLookup`, and `FrozenLookup` has no write method to fake. The tests show the difference. `readerClientAcceptsBothMutableAndFrozenImplementations` passes both objects to the same client, `frozenLookupHasNoWriteRoleToFake` asserts that `FrozenLookup` is not a `Registry`, and `fatInterfaceMovesTheFailureFromCompileTimeToRunTime` shows the fat store compiling a `register` call and throwing `UnsupportedOperationException` when the call is made. ISP, stated informally, is that the type system should say what an object can do so the runtime does not have to.

## Trade-offs

| Question | One fat interface | Narrow role interfaces |
| --- | --- | --- |
| Number of types | One | One per role, plus composed ones |
| Read-only implementation | Throws on write methods | Has no write method |
| Where mismatches surface | At run time, on the call | At compile time, on assignment |
| Contract test cost | One suite, many optional branches | One suite per role |
| Risk | Callers guess which methods work | Interface sprawl and naming effort |
| Fits when | Capability varies rarely and the doc says so (`Collection`) | Clients clearly use different subsets |

## When not to apply these principles

Substitutability is not a license to enumerate every conceivable contract. A contract suite for a two-line value class is more code than the class. Do not segregate interfaces that every client uses in full; a `Fifo` split into `Offerable` and `Pollable` would add two names and no safety, since every real caller needs both and a buffer that can only be polled is not a buffer. Do not model a type hierarchy purely to share code: if a subtype has to throw, fake or ignore the parent's methods, it is a different thing and should use composition (the next lessons). Finally, a contract suite proves behavior only on the cases written down. It catches the three violators here; it does not prove an implementation correct under concurrency, large sizes or inputs the checks never offer.

## Exercise

Take `Fifo` and add a fourth implementation of your own, for example a `PriorityFifo` that always returns the smallest element first, then decide honestly whether it is a `Fifo`.

1. Run the five existing checks against it and record which fail.
2. Either change the contract (and justify why every client still works) or rename the type so it is not a `Fifo`.
3. Add one new check to the contract that your new implementation exposes a gap in, such as a duplicate element, and run it against all implementations.
4. Split a second interface of your own into two roles and show a client that needs only one.

**Acceptance criteria:** the contract suite fails against your implementation for a named reason; the decision (change contract or change type) is written next to the code; the new check passes for both existing valid implementations; and the client of the narrow role compiles against both an implementation that writes and one that cannot.

<details class="knowledge-check">
<summary>Why can a subtype with matching signatures still violate substitution, and why is a narrow interface safer than optional operations?</summary>

Signatures only guarantee that calls type-check. Substitution also requires that every property provable from the supertype's specification, its invariants, history properties, preconditions and postconditions, still holds, so `LossyFifo` (answers `true` when it dropped data), `StackFifo` (wrong order) and `SingleUseFifo` (new precondition) all compile and all fail the shared suite. A narrow interface moves the "can this object do that?" question to the compiler: a `FrozenLookup` has no `register` to call, whereas a fat interface with optional operations defers the same question to a run-time `UnsupportedOperationException`.

For the exercise: a priority-ordered buffer fails the oldest-first check, so either the contract is widened to "implementation-defined order" (which breaks callers that need FIFO) or the type is renamed.

</details>

**Takeaway:** write the supertype's promises as a suite that any implementation can inherit, keep roles narrow enough that nobody has to fake a method, and treat a throwing override as a design smell unless the supertype said it could.

Evidence: [Fifo.java](/examples/java-lld/src/main/java/lld/m05/liskovispandbehavioralcontracts/Fifo.java), [ArrayRingFifo.java](/examples/java-lld/src/main/java/lld/m05/liskovispandbehavioralcontracts/ArrayRingFifo.java), [LinkedFifo.java](/examples/java-lld/src/main/java/lld/m05/liskovispandbehavioralcontracts/LinkedFifo.java), [LossyFifo.java](/examples/java-lld/src/main/java/lld/m05/liskovispandbehavioralcontracts/demo/LossyFifo.java), [Lookup.java](/examples/java-lld/src/main/java/lld/m05/liskovispandbehavioralcontracts/Lookup.java), [Registry.java](/examples/java-lld/src/main/java/lld/m05/liskovispandbehavioralcontracts/Registry.java). Run `mvn -Dtest='lld.m05.liskovispandbehavioralcontracts.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 17 tests (including the dynamic contract checks), 0 failures. Related: previous lesson [the open-closed principle and extension points](/java-lld/ocp-and-extension-points/), next [dependency inversion and seams](/java-lld/dependency-inversion-and-seams/), [API contracts and validation](/system/learn/api-contracts-and-validation/).

## References

[^lw]: Barbara H. Liskov and Jeannette M. Wing, *A Behavioral Notion of Subtyping*, ACM TOPLAS 1994: the Subtype Requirement (properties provable about supertype objects should hold for subtype objects), the stack and queue example, and invariants and history properties. Read in the PDF text form.
[^coll]: Oracle, [`java.util.Collection` API documentation](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Collection.html): optional operations and `UnsupportedOperationException` for implementations that do not support a mutator. Read the class description.
