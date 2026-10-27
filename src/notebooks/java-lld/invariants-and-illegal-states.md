---
title: "Invariants and illegal states"
subtitle: "Move rules out of comments and into types, constructors and sealed hierarchies so that an invalid object cannot be built."
description: "Count the illegal states in a flag-based shipment, then replace it with a sealed hierarchy whose constructors enforce five invariants, and learn where a type-level rule is not enough."
readingTime: "12 min"
---

An **invariant** is a statement about an object that must be true whenever any other code can observe it. "A delivered shipment has a tracking number" is an invariant. The question this lesson asks is where such a statement should live: in a comment, in a validation method that callers are supposed to remember, or in the structure of the type so the violation cannot be expressed.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/invariants-and-illegal-states.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/invariants-and-illegal-states.svg" width="960" height="540" loading="lazy" alt="A grid of sixteen flag combinations with four legal, beside a sealed Shipment hierarchy where Created leads to Dispatched or Cancelled and Dispatched leads to Delivered." /></a>
  <figcaption>Figure 1. Sixteen shapes are representable with flags but only four are legal; one record per state makes the other twelve impossible to construct.</figcaption>
</figure>

## Counting the illegal states

Start with the model most people write first. A shipment has three booleans and an optional tracking number:

```java
public final class FlaggedShipment {
    public boolean dispatched;
    public boolean delivered;
    public boolean cancelled;
    public String trackingNumber;
}
```

Three booleans have 2³ = 8 combinations. Crossing them with "tracking number present or absent" gives 16 reachable shapes. The business describes only four: created (no flags, no tracking), dispatched (dispatched with tracking), delivered (dispatched and delivered with tracking), and cancelled (cancelled, no tracking). The other twelve are nonsense such as "delivered but never dispatched" or "cancelled and delivered". The class admits all sixteen, and the only thing standing between the code and a nonsense shipment is every caller's discipline. The demo's `isLegal` method writes the rules as a check after the fact, and a test enumerates all sixteen combinations and asserts that exactly four pass.

That count is the useful part. When a model has far more representable states than legal states, every method that touches it needs defensive checks, and a missing check is a latent bug that no test will find until someone sets the wrong combination.

## Make illegal states unrepresentable

The alternative is to give each legal state its own type that carries exactly the data that state can have. In Java 21 this is a sealed interface with a record per state:[^sealed]

```java
public sealed interface Shipment {
    record Created(String id) implements Shipment { /* id non-blank */ }

    record Dispatched(String id, String trackingNumber, Instant dispatchedAt)
            implements Shipment {
        public Dispatched { /* all three required, text non-blank */ }
        public Delivered deliver(Instant at) {
            return new Delivered(id, trackingNumber, dispatchedAt, at);
        }
    }

    record Delivered(String id, String trackingNumber,
                     Instant dispatchedAt, Instant deliveredAt) implements Shipment {
        public Delivered {
            // ... requireNonNull on each field
            if (deliveredAt.isBefore(dispatchedAt)) {
                throw new IllegalArgumentException("delivered before dispatch");
            }
        }
    }

    record Cancelled(String id, String reason) implements Shipment { /* reason non-blank */ }
}
```

Several invariants now hold by construction rather than by convention.

1. **Dispatched requires tracking.** There is no `Dispatched` without a `trackingNumber`, because the compact constructor rejects null and blank values.
2. **Delivery cannot precede dispatch.** `Delivered`'s constructor compares the two instants. Because `Delivered` is a public record, a caller that builds one directly meets the same check, which a test verifies.
3. **Cancellation needs a reason.** A cancelled shipment has no tracking field at all, so "cancelled with a tracking number" is not a shape the type can take.
4. **Transitions are methods on the state that allows them.** Only `Created` has `dispatch` and `cancel`; only `Dispatched` has `deliver`. Asking a `Delivered` to dispatch does not compile.
5. **Every state is handled.** Because the interface is sealed, a switch over a `Shipment` that omits a case is a compile error and needs no `default`.[^switch]

The fifth point is the maintenance payoff. When a fifth state is added to the permits list, every exhaustive switch in the codebase stops compiling until it handles the new case. With the flag model, a new flag would silently pass through every existing `if`.

## A failure trace

Here is how the flag model fails in a realistic sequence:

1. A support tool calls `setDelivered(true)` to correct a record, forgetting that the shipment was never dispatched. Nothing rejects it.
2. The reporting job computes `inTransit = dispatched && !delivered` and `done = delivered || cancelled`. For this shipment `inTransit` is false and `done` is true.
3. The billing job bills deliveries with `delivered && trackingNumber != null`, and the tracking number is `null`, so a "delivered" order is skipped by billing and counted by reporting.
4. The two jobs disagree about the same record, and neither throws.

In the sealed model step 1 cannot happen. To make a `Delivered`, a caller needs a `Dispatched`, which needs a tracking number. The support tool has to say what it means, "dispatch it with this number, then deliver it", and each step is checked.

## What types cannot enforce

Not every invariant fits in a type, and being honest about the boundary avoids false confidence.

- **Relations between objects.** "A tracking number is unique across shipments" cannot be expressed in one record; it needs a collection-level check or a database constraint. The relational lesson on [keys, constraints and invariants](/system/learn/keys-constraints-and-invariants/) covers where to put it.
- **Time and external facts.** The `Delivered` constructor compares two instants but cannot know whether the clock that produced them was right. Production code passes times in, as this code does, rather than reading the clock inside.
- **Deserialization and reflection.** Records are checked by their constructors, but a framework that fills fields by reflection can bypass them. Keep construction through the canonical constructor in code that you control.
- **Mutable components.** A record that holds a mutable collection can have that collection changed afterward, which violates the invariant the constructor established. Copy on the way in with `List.copyOf` or use immutable types.
- **Rules that change with context.** "Cancellation allowed only within 24 hours of creation" depends on a time, so it belongs in the operation that does the cancelling, as a refusal, not in the data type.

## Where to check: constructor, method or caller

| Place | What it protects | Cost | Use for |
| --- | --- | --- | --- |
| Compact constructor | Every instance, no matter who builds it | Cannot see other objects | Rules about one object's own fields |
| State-specific method | Legal transitions | More types and methods | Lifecycle with distinct data per state |
| Service or aggregate method | Rules across several objects, time, I/O | Callers can bypass if the objects are public | Cross-object rules |
| Caller validation | Nothing reliably | Duplicated, forgettable | Only for input parsing at the edge |
| Database constraint | Concurrent writers | A round trip | Uniqueness and referential rules |

## When not to do this

The sealed-record pattern has real costs. Four types and a switch are more code than four booleans, and if the data really has no state-specific fields, a plain `enum Status` with a transition table is simpler and clearer; the next lesson [state machines and legal transitions](/java-lld/state-machines-and-legal-transitions/) takes that approach. Use separate types when states carry different data, as `Cancelled` carries a reason and `Dispatched` carries a tracking number. If every state has the same fields, you have one record and a status field, and the legal-transition table is where the rules live. Also avoid sealing a hierarchy that an outside module must extend; sealing says the author controls the full set of cases.

## Exercise

Model a `Booking` that can be `Requested(guest, nights)`, `Confirmed(guest, nights, roomNumber)` or `Refused(guest, reason)`.

1. Write each as a record whose compact constructor enforces: nights between 1 and 30, room number positive, reason non-blank.
2. Put `confirm(int room)` and `refuse(String reason)` only on `Requested`.
3. Write a method `String summary(Booking b)` using a switch with no `default`, and show by adding a fourth state in a scratch copy that the switch stops compiling.
4. Write a flag-based version and a test that counts its illegal combinations.

**Acceptance criteria:** one test per invariant that fails if its check is removed; direct construction of an invalid `Confirmed` throws; `summary` has no default branch; and the flag count is stated in the test as a number, with the legal count next to it.

<details class="knowledge-check">
<summary>How many of the flag model's combinations are legal, and which invariant does the sealed model enforce by having no field at all?</summary>

Four of sixteen: created, dispatched, delivered and cancelled. Twelve nonsense combinations are representable. A cancelled shipment has no tracking-number field, so "cancelled with tracking" cannot exist, and only `Created` has `dispatch`, so a delivered shipment cannot be dispatched. Rules that need other objects or the clock, such as unique tracking numbers, still need a service or a database constraint.

For the exercise: the confirmed-booking constructor rejects room 0 and nights 31; the exhaustive switch fails to compile when `Waitlisted` is added to the permits list without a case.

</details>

**Takeaway:** count the states your fields allow and compare with the states the business allows; when the gap is large, replace flags with one type per state, enforce each object's own rules in its constructor, and keep cross-object rules in the operation that can see both.

Evidence: [Shipment.java](/examples/java-lld/src/main/java/lld/m04/invariantsandillegalstates/Shipment.java) and the weak [FlaggedShipment.java](/examples/java-lld/src/main/java/lld/m04/invariantsandillegalstates/demo/FlaggedShipment.java). Run `mvn -Dtest='lld.m04.invariantsandillegalstates.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 6 tests, 0 failures.

## References

[^sealed]: OpenJDK, [JEP 409: Sealed Classes](https://openjdk.org/jeps/409): a sealed type lists its permitted direct subtypes, and this supports exhaustive analysis of patterns so a switch over the type needs no `default`.
[^switch]: OpenJDK, [JEP 441: Pattern Matching for switch](https://openjdk.org/jeps/441), section on exhaustiveness: a switch expression over a sealed hierarchy must cover all permitted subtypes or it is a compile-time error. The test `invariant5` exercises the switch; the compile failure when a case is missing is a language rule cited here, not something the test suite reproduces.
