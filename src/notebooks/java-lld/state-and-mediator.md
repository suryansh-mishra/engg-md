---
title: "State and mediator"
subtitle: "Replace flag-and-branch lifecycles with one object per state, then centralize many-to-many conversation in a mediator, and trace the concurrency and re-entrancy failures each one invites."
description: "Model a shipment lifecycle as a sealed hierarchy of state records whose operations return the next state, contrast it with a boolean-flag version that reaches an impossible combination, and build a chat-room mediator that delivers outside its lock, reports failing receivers, applies veto policies and bounds re-entrant posts."
readingTime: "17 min"
---

**State** and **Mediator** both tame objects that talk to each other, in different directions. State is about one object whose permitted operations depend on where it is in its life. Mediator is about *many* objects that would otherwise reference each other directly. Refactoring.Guru defines State as letting an object alter its behavior when its internal state changes, so that it appears to change its class, and Mediator as restricting direct communication between objects so they collaborate only through a mediator.[^rg-state][^rg-med] Both are easy to describe and easy to get subtly wrong: a state machine needs a rule for what an illegal call does to the object, and a mediator needs a rule for what happens when a participant fails, leaves, or answers while it is being called. The code in this lesson answers each of those questions and a test pins every answer.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/state-and-mediator.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/state-and-mediator.svg" width="960" height="540" loading="lazy" alt="Left: a state diagram of a shipment with states Created, Packed, Shipped, Delivered and Cancelled; allowed transitions are pack, ship with a tracking number, deliver and cancel from Created or Packed; every other operation is refused with IllegalTransitionException and leaves the state unchanged. Right: a chat room mediator box with three participants that each know only the room; the room takes a snapshot under its lock, delivers outside the lock, reports failures per receiver, consults veto policies and stops re-entrant posts at depth eight." /></a>
  <figcaption>Figure 1. Left: five state objects, each allowing a few operations, all others refused. Right: peers talk to the room only; the room delivers on a snapshot and bounds replies.</figcaption>
</figure>

## State: one object per lifecycle stage

A shipment goes through *created*, *packed*, *shipped* and *delivered*, and can be cancelled before it ships. The four operations are `pack`, `ship`, `deliver` and `cancel`, and each is legal in only some states. The usual first version tracks the stage with booleans. `demo/FlagShipment` is that version:

```java
public void pack() {
    if (cancelled) {
        throw new IllegalStateException("cancelled");
    }
    packed = true;
}

public void ship() {
    if (!packed || cancelled) {
        throw new IllegalStateException("cannot ship");
    }
    shipped = true;
}

public void cancel() {
    cancelled = true;
}
```

Three booleans can express eight combinations, but this flag version models only four meaningful ones (created, packed, shipped, cancelled), so half of what it can express is invalid. `cancel` forgot to check `shipped`, so `pack(); ship(); cancel();` ends with both `shipped` and `cancelled` true, which `impossible()` reports (`flagVersionCanReachAnImpossibleCombination`). Every new operation has to re-derive the legal combinations from the flags, which is the "bulky state machine conditionals" Refactoring.Guru describes.[^rg-state] The State pattern makes the same machine explicit. Each state is a separate type, and the *type* says what is allowed.

### Sealed states with default refusal

`ShipmentState` is a sealed interface with one record per state. Its operations have a default implementation that refuses:

```java
default ShipmentState pack() {
    throw refuse("pack");
}

default ShipmentState ship(String trackingNumber) {
    throw refuse("ship");
}
```

and each state overrides only what it permits. `Created` overrides `pack` and `cancel`, `Packed` overrides `ship` and `cancel`, `Shipped` overrides `deliver`, and `Delivered` and `Cancelled` override nothing, so they refuse everything. Two design choices matter here. First, **each operation returns the next state** instead of mutating the context. A state is a small immutable record, it never touches the context, and an operation that throws cannot leave the context half changed. Second, **the default is refusal**. A state that forgets an override fails closed. Because the interface is `sealed` with an explicit `permits` list, a new state must be added to that list, and the JLS rule that a sealed interface's direct subtypes are all known when it is declared lets readers and tools enumerate them.[^jls-sealed] Compare [records, enums and sealed types](/java-lld/records-enums-and-sealed-types/).

`Shipped` is a record that carries data: `Shipped(String trackingNumber)`. The tracking number exists only in that state, which is something the flag version cannot express without a nullable field that is "meaningful only if `shipped`". `Packed.ship` validates it (`null` or blank gives `IllegalArgumentException("tracking number is required to ship")`) before creating the new state.

### The context decides when the state changes

`Shipment` is the context. It owns the current state and replaces it only after the state has accepted the call:

```java
public synchronized void ship(String trackingNumber) {
    state = state.ship(trackingNumber);
}
```

If `state.ship` throws, the assignment never happens, so the state is unchanged. Refactoring.Guru notes that, in this pattern, state objects may be aware of each other and initiate transitions, and that the transitions may be set by the context, by the states, or by the client.[^rg-state] This design chooses *states return their successor* as the middle ground: states encode the transition table, and only the context stores the result. The test `illegalOperationsAreRefusedAndLeaveTheStateUnchanged` shows the full contract. Calling `ship("T")` on a new shipment throws `IllegalTransitionException` with the message `ship is not allowed in state CREATED`. After `pack` and `ship`, `cancel` is refused and the state is still `SHIPPED`; after `deliver`, `pack` is refused and the state is still `DELIVERED`. `invalidArgumentLeavesThePackedStateInPlace` adds that a blank or `null` tracking number raises `IllegalArgumentException` and leaves the state `PACKED`, so the caller can retry with a good number or cancel. The two exception types carry different meanings: a refused *operation* is a state problem, a bad *argument* is a caller problem, and the caller should handle them differently. See [state machines and legal transitions](/java-lld/state-machines-and-legal-transitions/) for transition tables and [table-driven and state machine tests](/java-lld/table-driven-and-state-machine-tests/) for exhaustive checking.

### Failure: two threads ship the same package

Every method on `Shipment` is `synchronized`, which turns the check and the replacement into one atomic step. Without that, two threads could both read `Packed`, both compute `Shipped`, and both report success, so the package would be shipped twice with two tracking numbers. `ofTwoConcurrentShipCallsExactlyOneSucceeds` starts two threads behind a latch, each calling `ship` with a different number, and asserts exactly one success and one `IllegalTransitionException`. The monitor gives mutual exclusion and also makes the new state visible to the next caller, as explained in [synchronized, monitors and visibility](/java-lld/synchronized-monitors-and-visibility/). The state objects need no locking, because they are immutable. What the lock cannot do is order *callers*: which thread wins is unspecified, so the loser must treat the refusal as a normal outcome.

### When State is the wrong tool

Refactoring.Guru says the pattern can be overkill if a state machine has only a few states or rarely changes.[^rg-state] Two states and one transition are a boolean. The pattern also costs more types, and the whole transition table is spread over several files; a single `enum` plus a transition map is easier to read and to test as a table. Choose separate state objects when states carry their own data, or behavior differs a lot between states. State, Strategy and Bridge have very similar structures, all based on delegation, but they solve different problems.[^rg-state] The difference: strategies are chosen by the client and almost never know each other, while states represent progress and cause transitions.

## Mediator: peers that know only the room

A different problem: participants in a chat. If each participant keeps references to the others, every join and leave touches every peer, and a rule such as "no shouting" has to be repeated in each. The mediator is a single object that owns the membership and the delivery rules. `Participant` is the peer interface, deliberately tiny:

```java
public interface Participant {
    String name();

    void receive(String from, String text);
}
```

A participant never sees another participant, only the room. `ChatRoom.post(sender, text)` delivers to everyone except the sender, and `direct(sender, to, text)` delivers to one member. In `roomDeliversToEveryoneButTheSenderAndDirectGoesToOne`, `ann` posts `hi` and `bob` and `cy` receive it; `bob` sends `psst` to `cy` only, and `ann`'s inbox stays empty. Joining twice under one name and posting from a stranger both raise `IllegalArgumentException`. Refactoring.Guru's contrast with Observer is a useful check: a mediator removes direct connections between senders and receivers, while observers let receivers subscribe to a subject dynamically.[^rg-med] A room that knows who is *in* it and decides who gets what is a mediator; a topic with listeners is an Observer ([observer and event listeners](/java-lld/observer-and-event-listeners/)).

### Policies keep the room from growing a branch per rule

The room consults a list of `MessagePolicy` objects before delivering. Each returns an `Optional<String>` reason to refuse. `policiesLiveOutsideTheRoomAndCanVetoBeforeDelivery` uses a no-shouting policy as a lambda: `post("ann", "HELLO")` returns a `Delivery` whose `vetoed()` is `Optional.of("shouting")` and delivers nothing, while `hello` is delivered to `bob`. This is the guard against what Refactoring.Guru calls the pattern's main cost: over time a mediator can evolve into a God Object.[^rg-med] A mediator that contains every rule grows with every feature. A mediator that delegates rules to small policy objects stays small and each rule is testable alone.

### Delivery outside the lock

The key design choice is in `deliver`:

```java
List<Participant> snapshot;
synchronized (this) {
    if (!members.containsKey(sender)) {
        throw new IllegalArgumentException("not in the room: " + sender);
    }
    snapshot = new ArrayList<>(members.values());
}
```

Membership is read and copied under the room's monitor, and the delivery loop runs afterwards without it. The reason is that `receive` is *foreign code*: it may take time, block, throw, or call back into the room. Calling it while holding the monitor invites deadlock if the receiver waits on another thread that needs the room, and iterating the live member map would raise `ConcurrentModificationException` the moment a receiver calls `leave`. Delivering on a snapshot removes both. The same rule, never call foreign code under a lock, appears in [synchronized, monitors and visibility](/java-lld/synchronized-monitors-and-visibility/). The trade is that a participant who left *during* delivery still receives the in-flight message, because it was in the snapshot. That is a stated guarantee, not an accident, and the test shows it: a `quitter` that calls `leave` inside `receive` is listed in the first `Delivery` and is absent from the second.

### A failing receiver does not stop the others

Each `receive` call is wrapped, and a `RuntimeException` is recorded under the receiver's name in `Delivery.failed` while delivery continues. `aFailingReceiverIsReportedAndDoesNotStopTheOthers` puts a participant named `bad` that throws `IllegalStateException("inbox full")` between `ann` and `cy`: `cy` still gets the message, `delivered` is `[cy]`, and `failed.get("bad")` carries the exception. The sender sees the partial result and can decide what to do. The alternative, letting the first exception abort the loop, would make one broken peer deafen everyone after it in the map order. `Delivery` is a record that copies its collections with `List.copyOf` and `Map.copyOf`, so the caller cannot change a returned report. Only `RuntimeException` is caught; an `Error` such as `OutOfMemoryError` propagates, as it should.

### Failure: peers answer each other forever

Delivery outside the lock allows replies, and replies allow loops. If `echo` answers every message by posting to the room and `echo2` does the same, each post triggers another, forever. The room tracks nesting depth per thread, using a `ThreadLocal`, whose values are independent per thread.[^jdk-tl] At depth `MAX_DEPTH` (8) it throws `IllegalStateException`:

```java
if (depth.get() >= MAX_DEPTH) {
    throw new IllegalStateException("mediator re-entrancy limit of " + MAX_DEPTH + " reached");
}
```

The counter is decremented in a `finally` block, and the thread-local value is removed when it reaches zero so that pooled threads do not keep a stale entry. In the test the echo chain stops: `echoes.get()` is between 1 and `MAX_DEPTH`. One subtlety is worth knowing: the exception is thrown *inside* a receiver's `receive` call, so the enclosing delivery catches it as that receiver's failure and records it in `failed`. The loop stops, and the evidence is in the report of the outer call, not an exception at the top. The bound limits the damage but does not fix the design; an echo participant is a bug in the participant, and the room only protects itself.

## State or mediator

| Question | State | Mediator |
|---|---|---|
| What it controls | One object's allowed operations over time | Interactions among many objects |
| Who changes | The context replaces its state | Members join, leave and send |
| Failure to design for | Illegal operation; concurrent transitions | Failing receiver; re-entrant sends; leaving mid-delivery |
| Concurrency tool | One monitor around check and replace | Monitor for membership, snapshot for delivery |
| Pattern cost | More types; table spread over files | A central class that attracts every rule |
| Simpler alternative | An enum plus a transition map | Direct calls between two collaborators |

## When not to use them

- **Two states.** A boolean or an enum is clearer than a hierarchy.
- **A transition table that data should own.** If operations and states come from configuration, use a table.
- **Two collaborators.** A mediator between two objects is just a middle man; call directly.
- **Cross-process messaging.** The room here is in-memory; delivery guarantees across processes need queues and acknowledgements, a different design.
- **A mediator that is turning into the application.** If every new feature edits the room, split by responsibility or move rules to policies.

## Exercise

Extend both models and write the failing test first.

1. Add a `Returned` state reachable from `Delivered` with a `returnItem()` operation. List every file you changed and confirm that `Created`, `Packed` and `Shipped` still refuse `returnItem()` by default.
2. Add a test that walks every operation against every state and asserts the expected allowed or refused result as a table.
3. Add a `MessagePolicy` that limits a sender to three messages per room and write a test; decide where the counter lives and whether it needs synchronization, and say why.
4. Add a participant that throws from `receive` during a `direct` call and decide whether `direct` to a single failing receiver should throw or report; encode the decision in a test.

**Acceptance criteria:** every refused operation leaves the state observable and unchanged; the concurrency test uses a latch and a timeout instead of sleeps; no receiver is called while the room's monitor is held; and a test shows what happens to a message sent while a participant is leaving.

<details class="knowledge-check">
<summary>Why do states return their successor, and why does the room deliver on a snapshot outside its lock?</summary>

If a state returned the next state rather than mutating the context, a refused or invalid call throws before anything is assigned, so the context cannot be left half changed. The context replaces its state only after the state accepts, under one monitor, so exactly one of two concurrent `ship` calls succeeds and the other gets `IllegalTransitionException`.

The room delivers outside its lock because `receive` is foreign code. Holding the monitor while calling it risks deadlock and slow or blocking receivers stall all membership changes. Iterating the live map would also fail when a receiver calls `leave`. A snapshot avoids both, with the stated cost that a participant who leaves mid-delivery still receives the message being delivered.

The echo loop is stopped by a per-thread depth counter; the resulting exception is caught as that receiver's failure, so it shows up in the nested `Delivery.failed` map rather than at the top.

</details>

**Takeaway:** make illegal states unrepresentable with one immutable object per state and refuse by default, and make a mediator safe by delivering on a snapshot outside its lock, reporting failures per receiver, and bounding re-entrancy.

Evidence: [ShipmentState.java](/examples/java-lld/src/main/java/lld/m05/stateandmediator/ShipmentState.java), [Shipment.java](/examples/java-lld/src/main/java/lld/m05/stateandmediator/Shipment.java), [Participant.java](/examples/java-lld/src/main/java/lld/m05/stateandmediator/Participant.java), [MessagePolicy.java](/examples/java-lld/src/main/java/lld/m05/stateandmediator/MessagePolicy.java), [ChatRoom.java](/examples/java-lld/src/main/java/lld/m05/stateandmediator/ChatRoom.java), [FlagShipment.java](/examples/java-lld/src/main/java/lld/m05/stateandmediator/demo/FlagShipment.java), [StateAndMediatorTest.java](/examples/java-lld/src/test/java/lld/m05/stateandmediator/StateAndMediatorTest.java). Run `mvn -Dtest='lld.m05.stateandmediator.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 58 test executions, 0 failures; the concurrent shipment-transition test runs 50 times. Related: previous lesson [template method and the cost of inheritance](/java-lld/template-method-and-inheritance-cost/), next [memento, flyweight, interpreter and pattern coverage](/java-lld/memento-flyweight-interpreter-and-pattern-coverage/), [invariants and illegal states](/java-lld/invariants-and-illegal-states/), [interruption, cancellation and timeouts](/java-lld/interruption-cancellation-and-timeouts/).

## References

[^rg-state]: Refactoring.Guru, [State](https://refactoring.guru/design-patterns/state): intent; relation to finite-state machines; difference from Strategy (states may know each other and start transitions); applicability and pros and cons, including "overkill if a state machine has only a few states or rarely changes"; similar structure of Bridge, State and Strategy. Secondary source; read in full.
[^rg-med]: Refactoring.Guru, [Mediator](https://refactoring.guru/design-patterns/mediator): intent; problem; applicability; pros and cons including "over time a mediator can evolve into a God Object"; comparison with Chain of Responsibility, Command and Observer. Secondary source; read in full.
[^jls-sealed]: Oracle, [The Java Language Specification, Java SE 21, §9.1.1.4 sealed and non-sealed Interfaces](https://docs.oracle.com/javase/specs/jls/se21/html/jls-9.html#jls-9.1.1.4): a sealed interface is for cases where all direct subclasses and subinterfaces are known when it is declared. Primary source; section read.
[^jdk-tl]: Oracle, [java.lang.ThreadLocal, Java SE 21 API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/ThreadLocal.html): each thread that accesses the variable has its own, independently initialized copy. Primary source; class description read.
