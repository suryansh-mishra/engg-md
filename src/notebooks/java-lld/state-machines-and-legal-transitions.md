---
title: "State machines and legal transitions"
subtitle: "Write the lifecycle as data, a table of state, event and next state, so illegal moves are refused in one place and the diagram can be tested against the code."
description: "Model a retryable background job as five states and five events, compare a table-driven implementation with one method per event, and check both against an independent diagram over every state-event pair."
readingTime: "12 min"
---

Many objects have a lifecycle: an order is placed, paid, shipped and delivered; a job is queued, running and finished. The rules of that lifecycle are mostly "from this state, only these things may happen next". Writing them as scattered `if (status == ...)` checks works until the fourth or fifth state, at which point nobody can say which moves are legal without reading every method. This lesson makes the rules explicit and testable.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/state-machines-and-legal-transitions.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/state-machines-and-legal-transitions.svg" width="960" height="540" loading="lazy" alt="A job state diagram with five states and six transitions beside a five by five state-event grid with six declared cells." /></a>
  <figcaption>Figure 1. The same six edges as a diagram and as a table; the other nineteen state-event pairs are refused without changing state.</figcaption>
</figure>

## States, events and transitions

A **state** is a named situation an object can be in. An **event** is something that happens to it. A **transition** is the rule "in state S, on event E, move to state T", optionally with a **guard**, a condition that must also be true. The rules together form a finite state machine, and the usual way to show one is a diagram where states are nodes and transitions are arrows; the UML notation for it is a state machine diagram, which models discrete behavior through finite state transitions.[^uml-state] The [next lesson on sequence, state and package diagrams](/java-lld/sequence-state-and-package-diagrams/) covers how to draw one; this lesson is about what the code must do.

The example is a background job with five states and five events:

```
QUEUED   --START-->   RUNNING
QUEUED   --CANCEL-->  CANCELLED
RUNNING  --SUCCEED--> SUCCEEDED
RUNNING  --FAIL-->    FAILED
RUNNING  --CANCEL-->  CANCELLED
FAILED   --RETRY-->   QUEUED      [guard: attempts < maxAttempts]
```

Six transitions are legal out of 25 possible state-event pairs, so 19 are illegal. `SUCCEEDED` and `CANCELLED` are terminal: nothing leaves them. `FAILED` is almost terminal: only `RETRY` leaves it, and only while attempts remain. The guard matters because without it a job that always fails would be retried forever, and the bound is a property of the model rather than something each caller must remember.

## Implementation A: a transition table

The first implementation stores the legal moves as data in a nested `EnumMap`, keyed by state and then event. An `EnumMap` is a map specialized for enum keys, which makes it compact and iteration order predictable.[^enummap]

```java
private final Map<State, Map<Event, Transition>> table = new EnumMap<>(State.class);
// ...
table.get(State.QUEUED).put(Event.START, Transition.always(State.RUNNING));
table.get(State.FAILED).put(Event.RETRY,
        new Transition(State.QUEUED, used -> used < maxAttempts, "attempts exhausted"));

public void fire(Event event) {
    Transition transition = table.get(state).get(event);
    if (transition == null) {
        throw new IllegalTransitionException(state, event, "no such transition");
    }
    if (!transition.guard().test(attempts)) {
        throw new IllegalTransitionException(state, event, transition.guardDescription());
    }
    if (event == Event.START) {
        attempts++;
    }
    state = transition.to();
}
```

Three design points are worth stating. The method looks up and validates **before** changing anything, so a refused event leaves the job exactly as it was; there is no partial move to undo. The refusal is an exception that names the state, the event and the reason, which makes a bug report self-explanatory. And the legal moves are in one place, so adding a state means adding rows rather than hunting through methods.

## Implementation B: one method per event

The second implementation is the version most people write first:

```java
public void retry() {
    require(state == State.FAILED && attempts < maxAttempts, Event.RETRY);
    state = State.QUEUED;
}
```

It is short and perfectly readable for five states. Its weakness is that the rules about, say, which states can be cancelled are inside `cancel()`, and the rules about what leaves `FAILED` are inside `retry()`; to see the whole lifecycle you read five methods. For a table of ten states and twenty events, that distribution is where mistakes hide. Neither style is always right, and keeping both here lets a test prove they are the same machine.

## Testing against an independent diagram

A table is only as correct as its entries, so the tests do not trust it. They contain a separate encoding of the diagram above and check three things.

1. **Every state-event pair.** For each of the 25 pairs the test puts a job into the state, fires the event, and asserts that legal pairs succeed while illegal pairs throw `IllegalTransitionException` and leave the state unchanged.
2. **The edge set.** `declaredEvents(state)` returns the events the table declares for each state, and the test asserts that it equals the diagram's edge set exactly, so an extra undocumented transition is caught as well as a missing one.
3. **Equivalence with the method style.** For all 5⁶ = 15,625 sequences of six events, the test fires the same event at both implementations and asserts they either both refuse or both accept, and agree on state and attempt count after each step.

The last check is cheap here because the space is small and fully enumerable. It makes the refactor between styles safe, and it is the deterministic alternative to hoping a few hand-written examples cover the interesting paths.

## A failure trace: the missing guard

Consider what the guard prevents, using a job configured with `maxAttempts = 2`:

1. `START` moves QUEUED to RUNNING and counts attempt 1. `FAIL` moves to FAILED.
2. `RETRY` is allowed because 1 is below the limit of 2. The job is QUEUED again.
3. `START` makes attempt 2, and `FAIL` returns to FAILED.
4. `RETRY` is now refused: 2 is not below 2. The job stays FAILED with `attempts == 2`, and the exception message says "attempts exhausted".

If the guard were omitted, step 4 would succeed and the loop would repeat for as long as the work kept failing. The test `retryGuardStopsAfterMaxAttempts` asserts the exact state, the attempt count, and the reason. A second variant of this bug is checking after mutating: if `fire` set the state first and then evaluated the guard, a refused retry would leave the job QUEUED even though the caller saw an exception. The order in `fire` and the assertion that a refused event does not move the job are what prevent it.

## What the machine does not cover

The class says plainly that it is not thread-safe. `fire` reads the state, then writes the state and the attempt count; two threads firing events could both read QUEUED and both move to RUNNING, double counting an attempt. Real concurrent use needs either an external lock around each job, or an atomic compare-and-set of a state and version together. The machine here also does no work: starting a job does not run it. It records and validates the lifecycle, and the code that runs the work calls it. Side effects on transitions, such as sending a notification, belong in the caller after a successful `fire`, so a refused event never triggers them.

## Choosing a representation

| Option | Strength | Weakness | Prefer when |
| --- | --- | --- | --- |
| Table of (state, event) rows | Whole lifecycle visible; diff matches diagram | Indirection; guards are lambdas | Many states or events; diagram must match code |
| Method per event with `require` | Plain code, IDE navigation | Rules scattered across methods | Few states and a short, stable lifecycle |
| Sealed type per state | Illegal data states unrepresentable | More types | States carry different data (see [invariants](/java-lld/invariants-and-illegal-states/)) |
| State pattern (object per state) | Behavior varies per state | Many small classes | State changes what an operation *does* ([state and mediator](/java-lld/state-and-mediator/)) |
| One status string checked ad hoc | Nothing to learn | No single source of legality | Never beyond a throwaway script |

## When not to build a state machine

If an object has two states and one switch between them, a boolean is clearer than a table; the machine adds nothing the reader needs. If transitions are decided by a database or a workflow engine you already operate, mirror its definition instead of duplicating it. And a machine that grows a guard on nearly every edge is a sign that you are encoding business decisions in the lifecycle; move those decisions to the operation that fires the event.

## Exercise

Model an `Invoice` with states DRAFT, SENT, PAID, VOID and events SEND, PAY, VOID_IT, REOPEN (a SENT invoice may be reopened to DRAFT at most once).

1. Write the diagram as a map in the test first, independently of the implementation.
2. Implement it table-driven with a guard on REOPEN.
3. Write the all-pairs test, the edge-set test, and a test for the guard.
4. Add a second implementation, method per event, and an equivalence test over all sequences of length five.

**Acceptance criteria:** a refused event never changes state or counters; terminal states refuse every event; the edge-set test fails if you add an undeclared transition; and the equivalence test enumerates sequences rather than sampling them.

<details class="knowledge-check">
<summary>How many state-event pairs does the job have and how many are legal; why does a refused retry leave the job unchanged; and what does the equivalence test establish?</summary>

Five states times five events is 25 pairs; six are legal and 19 are illegal. `fire` validates the transition and the guard before assigning the new state, so an exception means nothing was modified. The equivalence test shows that the table and the method style agree on refusals, state and attempt count for every one of the 15,625 six-event sequences, so either implementation can replace the other without changing behavior; it does not prove the diagram is the right business rule, which is why the diagram is encoded separately in the tests.

For the exercise: a correct answer reopens at most once by counting reopens in the guard, and the edge-set test catches an extra `PAID --REOPEN--> DRAFT` entry.

</details>

**Takeaway:** treat the lifecycle as data, validate before mutating, encode the diagram independently in the tests, and choose a table or per-event methods by how many rules you need to see at once.

Evidence: [TableDrivenJob.java](/examples/java-lld/src/main/java/lld/m04/statemachinesandlegaltransitions/TableDrivenJob.java) and [MethodStyleJob.java](/examples/java-lld/src/main/java/lld/m04/statemachinesandlegaltransitions/MethodStyleJob.java). Run `mvn -Dtest='lld.m04.statemachinesandlegaltransitions.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 5 tests, 0 failures.

## References

[^uml-state]: uml-diagrams.org, [State machine diagrams](https://www.uml-diagrams.org/state-machine-diagrams.html): a state machine diagram shows discrete behavior of part of a system through finite state transitions. This is a secondary tutorial source, not the OMG specification.
[^enummap]: JDK 21 API, [`EnumMap`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/EnumMap.html): a specialized Map whose keys are of one enum type; like most collection implementations it is not synchronized.
