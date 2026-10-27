---
title: "Public API surface and minimal interfaces"
subtitle: "Every public method is a promise you keep for years, so expose the smallest interface that supports the use case, write its contract once, and hide the class behind it."
description: "Design a four-method seat-hold API: package-private implementation, a factory as the only entry point, immutable result values, exception types that mean different things, and a test that fails when the surface grows by accident."
readingTime: "13 min"
---

The **public API surface** of a Java library or module is everything a caller in another package can name: public and protected types, their public and protected members, and the exact behaviour those members promise. Callers will depend on all of it, including accidents. The cheapest way to keep a promise is not to make it, so the first design question for any component is what the smallest set of operations is that lets a caller do the job. The second question is where the contract for those operations is written down, because an interface whose rules live only in the implementer's head is a hope, not an API.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/public-api-surface-and-minimal-interfaces.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/public-api-surface-and-minimal-interfaces.svg" width="960" height="540" loading="lazy" alt="A caller outside the package reaches a four-method SeatDesk interface through a static factory; the package-private InMemorySeatDesk, its maps and the Hold mutators sit behind a dashed package boundary, and a table lists which exception each method family throws." /></a>
  <figcaption>Figure 1. Callers see one interface, one factory and immutable Hold snapshots; the class, its maps and its locking stay behind the package boundary, and the contract maps each failure to one exception type.</figcaption>
</figure>

## What the compiler lets you hide

Java gives you four access levels. The Java Language Specification says a top-level class or interface declared without an access modifier has package access, and a member declared without a modifier has package access too, so it can be reached only from code inside the same package.[^jls66] That default is the lever. A class you do not mark `public` cannot be named, extended, instantiated or cast to by outside code, and the compiler enforces that for you at every call site. Interface members are different: a method declared in an interface is implicitly public.[^jls9] So an interface is the natural unit of exposure, and a package-private class that implements it is the natural unit of hiding.

The design in the example module follows from those two rules. `SeatDesk` is a public interface with four methods. `InMemorySeatDesk` is `final` and package-private. `SeatDesks.inMemory(...)` is a static factory and is the only way to obtain an instance. A caller can write `SeatDesk desk = SeatDesks.inMemory(Set.of("A1", "A2"))` but cannot write `new InMemorySeatDesk(...)` or downcast to the concrete type, so no caller can come to depend on a field, a helper method or a synchronization detail that you may want to change next month.

```java
public interface SeatDesk {

    Hold hold(String seatId, String customerId);

    Hold confirm(String holdId);

    void release(String holdId);

    Optional<Hold> find(String holdId);
}
```

Four methods is not a rule; it is the size at which this use case fits. The exercise at the end asks you to stay at six or fewer for a different component. The useful habit is to count: when a fifth operation is proposed, someone has to argue that callers cannot already achieve it by composing the existing four.

## Methods that state their effect

Names are part of the contract. `hold` says a seat becomes reserved and returns evidence of it. `confirm` and `release` name transitions of a hold, not "update" or "process". `find` returns an `Optional` because "no such hold" is an ordinary answer to a query. The JDK documentation for `Optional` describes it as a type intended primarily for method return values where there is a clear need to represent "no result" and where `null` is likely to cause errors.[^optional] The next lesson, [preconditions, nulls and Optional](/java-lld/preconditions-nulls-and-optional/), covers that rule in detail; here the point is only that the signature already tells the caller which operations can come back empty.

Return types deserve the same care as names. `hold` returns a `Hold`, a record of four fields whose constructor rejects nulls. Records are shallowly immutable, and every component here is a `String` or an enum, so a `Hold` is genuinely immutable. A caller who keeps a `Hold` from before a `confirm` still holds the old `HELD` snapshot, and cannot change what the desk stores by mutating it. If the API returned the internal mutable hold object, any caller could flip its state and bypass `confirm`. Returning snapshots makes the interface the only way to change state, and it removes any need for defensive copying on every read.

## Writing the contract once

The contract belongs on the interface, because it must hold for every implementation, including the test fake you will write later. The Javadoc on `SeatDesk` states, for each method, what it requires and what each failure looks like:

- Every argument must be non-null (`NullPointerException`) and non-blank (`IllegalArgumentException`).
- `hold` on an unknown seat is an `IllegalArgumentException`; on a seat already held or confirmed it is a `SeatTakenException`; and a failed call changes nothing.
- `confirm` is legal only from `HELD`; any other state is an `IllegalStateException`; an unknown id is an `IllegalArgumentException`.
- `release` frees a held seat, is a no-op for an already released hold, and is an `IllegalStateException` for a confirmed one.
- `find` returns an empty `Optional` for an unknown id.

The split between exception types is deliberate. The JDK describes `IllegalArgumentException` as thrown to indicate that a method has been passed an illegal or inappropriate argument, and `IllegalStateException` as signalling that a method was invoked at an illegal or inappropriate time, when the environment or application is not in an appropriate state for the requested operation.[^iae] A blank seat id is the caller's mistake and will be wrong no matter when it is sent. A second `confirm` is wrong because of what happened earlier. `SeatTakenException` is a third kind: an expected business outcome that a caller is supposed to catch and handle by choosing another seat. It is unchecked because forcing a `throws` clause onto every call path would make the common case noisy; the Javadoc makes it visible instead.

Thread safety is part of the contract too. The interface says implementations must be safe to call from several threads, and the class states how: every method is `synchronized` on the instance, so each call is one atomic step. That statement is what allows the caller of `hold` to rely on exactly one winner for a contested seat.

## A failure trace: two callers, one seat

Suppose two request threads call `hold("A1", ...)` at the same moment. Inside `InMemorySeatDesk.hold`, the first thread acquires the monitor, checks that `A1` is not in `activeHoldBySeat`, creates `h-1`, records it in both maps and releases the monitor. The second thread then acquires the monitor, finds `A1` active, and throws `SeatTakenException("A1")` before touching either map. The test `exactlyOneOfManyConcurrentCallersWinsTheSameSeat` starts eight callers behind a `CountDownLatch`, waits on each future with a five-second bound, and asserts one winner and seven `SeatTakenException`s.

Now remove the `synchronized`. Both threads can pass the `containsKey` check before either writes, and both return a hold for the same seat: the classic check-then-act race. The interface contract still says "one winner", so the contract was right and the implementation was wrong. That is the value of stating the contract on the interface: the test is written against `SeatDesk`, and it will catch the regression in any implementation. A stress test like this does not prove the absence of races, because it samples schedules rather than enumerating them, but it fails a broken variant reliably enough to be a useful guard.

## Edge cases that decide the surface

Leaking the implementation shows up in unexpected ways. If `find` returned the live `Map` of holds, every caller would be able to remove entries. If `SeatDesks` returned `InMemorySeatDesk`, the next release could not rename it. If `Hold` exposed a public `setState`, `confirm` would no longer be the only gate. The test `publicSurfaceStaysAtFourMethodsAndHidesTheImplementation` uses reflection to count the interface's public methods and to assert that the runtime class is not public. It looks fussy, but it turns "the surface grew by accident" into a red build and forces a conscious decision in review.

Another edge is what happens on partial input. `hold` validates both arguments before reading any state, so a bad customer id cannot leave a half-created hold. Lesson [failure atomicity and exception guarantees](/java-lld/failure-atomicity-and-exception-guarantees/) generalizes that "validate, then mutate" order. Finally, consider evolution: once four methods are public, adding a fifth to a public interface can break implementers, which the deep-dive on [evolving an API without breaking callers](/java-lld/evolving-an-api-without-breaking-callers/) measures with real compilations. Starting small makes that conversation rare.

## Trade-offs

| Choice | Benefit | Cost |
| --- | --- | --- |
| Interface plus package-private class | Callers cannot depend on internals; implementations are swappable | One more type; the factory must be public |
| Static factory instead of public constructor | Can return a different class later without a breaking change | Slightly less discoverable than `new` |
| Immutable record results | No defensive copies; state changes only through the API | Each change allocates a new snapshot |
| Unchecked business exception | Common path stays readable | Callers must read the Javadoc to know to catch it |
| Four tiny methods | Small contract, small test matrix | Callers compose them; some combined operations take two calls |

When not to hide: a short-lived internal helper with a single caller in the same package does not need an interface. Extra indirection with one implementation and no test seam is cost without benefit. Use the interface when callers are in other packages, when you expect a second implementation (a fake, a database-backed version), or when the contract is the thing you are documenting.

## Exercise

Design a `ParkingLot` API for a studio of your choice with at most six public methods, a written contract, and a hidden implementation.

1. List the operations a caller needs, then delete any that can be composed from the others.
2. Write Javadoc on the interface naming, per method, the exceptions for null, blank or unknown input, for illegal state, and for the expected business failure.
3. Make the implementation package-private, expose it only through a static factory, and return immutable values.
4. Write a test that counts the interface's public methods and a test that two threads cannot both take the same space.

**Acceptance criteria:** no public constructor of the implementation exists; every method's failure modes appear in one place; mutating a returned value cannot change stored state; the concurrency test uses a latch and a bounded wait rather than `Thread.sleep`.

<details class="knowledge-check">
<summary>Why is the contract written on the interface, and what does each exception type tell the caller?</summary>

The contract on the interface applies to every implementation, so one contract-style test and one set of caller expectations cover the in-memory class, a test fake and any future database version. `NullPointerException` and `IllegalArgumentException` report a bad argument that will stay wrong, `IllegalStateException` reports a call made in the wrong lifecycle state, and `SeatTakenException` reports an expected business outcome the caller should handle. Keeping them distinct lets callers handle each case without parsing messages.

For the exercise: a hidden implementation, a factory and immutable results mean callers can only change state through the interface; the method-count test fails if someone adds a seventh method without a decision.

</details>

**Takeaway:** make each public method a deliberate promise: expose an interface, hide the class, return immutable values, write failure behaviour on the interface once, and let a test notice when the surface grows.

Evidence: [SeatDesk.java](/examples/java-lld/src/main/java/lld/m06/publicapisurfaceandminimalinterfaces/SeatDesk.java), [InMemorySeatDesk.java](/examples/java-lld/src/main/java/lld/m06/publicapisurfaceandminimalinterfaces/InMemorySeatDesk.java), [SeatDesks.java](/examples/java-lld/src/main/java/lld/m06/publicapisurfaceandminimalinterfaces/SeatDesks.java), [Hold.java](/examples/java-lld/src/main/java/lld/m06/publicapisurfaceandminimalinterfaces/Hold.java), [SeatDeskContractTest.java](/examples/java-lld/src/test/java/lld/m06/publicapisurfaceandminimalinterfaces/SeatDeskContractTest.java). Run `mvn -Dtest='lld.m06.publicapisurfaceandminimalinterfaces.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 6 tests, 0 failures. Related: [API contracts and validation](/system/learn/api-contracts-and-validation/), [testing boundaries](/deployments/testing-boundaries-and-a-practical-test-portfolio/).

## References

[^jls66]: Java Language Specification, SE 21, [§6.6.1 Determining Accessibility](https://docs.oracle.com/javase/specs/jls/se21/html/jls-6.html#jls-6.6.1): a top-level type or member declared without an access modifier has package access, and a member with package access is accessible only from within its package.
[^jls9]: Java Language Specification, SE 21, [Chapter 9 Interfaces](https://docs.oracle.com/javase/specs/jls/se21/html/jls-9.html): a method declared in an interface without an access modifier is implicitly public.
[^optional]: Oracle, [`java.util.Optional` (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Optional.html): intended primarily as a method return type where there is a clear need to represent "no result" and null is likely to cause errors.
[^iae]: Oracle, [`IllegalArgumentException`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/IllegalArgumentException.html) and [`IllegalStateException`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/IllegalStateException.html) (Java SE 21 API): the first signals an illegal or inappropriate argument; the second signals a method invoked at an illegal or inappropriate time.
