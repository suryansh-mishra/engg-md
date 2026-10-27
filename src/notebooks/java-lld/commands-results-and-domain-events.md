---
title: "Commands, results and domain events"
subtitle: "Model what a caller asks for, what the model answers, and what it announces afterward, keeping refusals, state changes and notifications separate."
description: "Build a reservation that accepts or rejects commands with sealed result values, records one domain event per accepted change, takes time as an argument, and shows what a failed event publication must not do."
readingTime: "12 min"
---

A model that only has getters and setters leaves the rules to its callers. A model that has operations has to say three things about each: what was requested, what the answer was, and what other parts of the system should learn as a result. These are three different concepts and they are easiest to get right when they are three different kinds of value.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/commands-results-and-domain-events.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/commands-results-and-domain-events.svg" width="960" height="540" loading="lazy" alt="A caller sends confirm through a service to a Reservation; accepted commands change state and record an event, rejected commands return a reason, and the service publishes pending events afterward." /></a>
  <figcaption>Figure 1. Command in, typed result back, events out after the state change; a failed publish keeps the state and reports the undelivered events.</figcaption>
</figure>

## Three things an operation involves

A **command** is a request to change state: confirm this reservation, cancel it. It can be refused. A **result** is the immediate answer to the requester: accepted with the new status, or rejected with a reason. A **domain event** is a fact about something that has already happened: the reservation was confirmed at this instant. Events are named in the past tense because they cannot be refused. By the time someone hears one, it is history.

The distinction matters because each has a different audience and a different failure mode. The requester needs to know whether to try something else. Interested parties, such as a notifier or a report, need to learn about accepted changes only. And neither should be confused with an exception, which in this design means the caller made a programming mistake.

Fowler's complaint about the **anemic domain model** is relevant here: objects with plenty of structure but almost no behavior, where service classes carry all the domain logic.[^anemic] The reservation below keeps its rules on the object that owns its state and uses a service only to coordinate with the outside world.

## Expected refusals are values

Suppose a hold has expired and the user clicks "confirm" anyway. That is not an exceptional event; it is an ordinary outcome of waiting too long. Modeling it as an exception forces every caller into `try`/`catch` and makes it easy to forget one. A sealed result type makes the possibilities visible to the compiler:

```java
public sealed interface CommandResult {
    record Accepted(Reservation.Status status) implements CommandResult { }
    record Rejected(Reason reason) implements CommandResult { }
    enum Reason { ALREADY_FINISHED, HOLD_EXPIRED, NOT_YET_DUE, NOT_HELD }
}
```

A caller that switches on `CommandResult` must handle both cases, and a rejection carries a machine-readable reason rather than a message to parse. Programming errors are still exceptions: a null time or a negative seat count is a bug in the caller, not a business outcome, so `Reservation.hold` throws `IllegalArgumentException` for those. The line between the two is: if a correct caller can legitimately cause it, return a value; if only a buggy caller can, throw.

## The aggregate records events

The `Reservation` has four statuses, HELD, CONFIRMED, CANCELLED and EXPIRED, and may leave HELD exactly once. Each accepted command changes the status and appends one event to a pending list; each rejected command changes nothing and appends nothing.

```java
public CommandResult confirm(Instant now) {
    if (status != Status.HELD) {
        return new Rejected(Reason.ALREADY_FINISHED);
    }
    if (!now.isBefore(expiresAt)) {
        return new Rejected(Reason.HOLD_EXPIRED);
    }
    status = Status.CONFIRMED;
    pending.add(new ReservationEvent.Confirmed(id, now));
    return new Accepted(status);
}
```

The events themselves are a sealed hierarchy of immutable records: `Held`, `Confirmed`, `Cancelled`, `Expired`. Because they are immutable they can be handed to any thread or stored without copying. `pullEvents()` returns the recorded events and clears the list, which transfers responsibility for delivering them to the caller.

Notice that `confirm` takes the current time as a parameter and never reads a clock. The `expireIfDue(now)` method is also separate on purpose: a late confirmation is rejected with `HOLD_EXPIRED` and does not quietly expire the hold, because deciding to expire is the job of a sweeper that runs on its own schedule. Passing time in makes every boundary testable exactly: the test confirms at `T0.plus(HOLD)`, the first instant at which the hold is over, and asserts the rejection.

## The service injects a clock and publishes after the change

Where does "now" come from in production? A thin application service owns a `java.time.Clock`. The JDK describes the purpose of that abstraction as allowing alternate clocks to be plugged in rather than calling the static current-time methods, which simplifies testing, and `Clock.fixed` exists for tests that need a constant instant.[^clock]

```java
public CommandResult confirm(Reservation reservation) {
    CommandResult result = reservation.confirm(clock.instant());
    publishPending(reservation);
    return result;
}
```

The order is deliberate: the state change happens first, then events leave the aggregate. The test for this uses a fixed clock and a list as the publisher and asserts the published `Confirmed` event carries exactly the fixed instant.

## A failure trace: the publisher goes down

What should happen if the message broker is unavailable after the reservation was confirmed? Two tempting answers are both wrong.

1. **Undo the confirmation.** Then the reservation is held while a customer was already told it was accepted, or the undo itself fails. The state change was valid; rolling it back because of a notification problem couples unrelated concerns.
2. **Swallow the exception.** Then the confirmation exists but nobody downstream will ever hear about it, and there is no record that anything went wrong.

The service does neither. In the test `failedPublishKeepsStateAndReturnsUndeliveredEvents`, the publisher throws on `Confirmed`:

1. `hold` recorded `Held`; `confirm` recorded `Confirmed`. Two pending events.
2. `publishPending` pulls them and publishes `Held` successfully.
3. Publishing `Confirmed` throws a `RuntimeException`.
4. The service throws `PublishFailedException` with the original exception as cause and with the undelivered list, here only `Confirmed`.
5. The reservation status is still CONFIRMED, and the caller can retry delivery with exactly the events that did not go out.

This is honest about a limit: the undelivered events live in an exception object in memory. If the process dies right then, they are lost. A durable design stores events in the same transaction as the state change and delivers them afterward, often called an outbox; the [persistence material](/system/learn/transaction-boundaries/) on transaction boundaries is where that belongs. This lesson's code shows the in-process contract and does not claim it survives a crash.

## Edge cases to decide

- **Event ordering.** A list preserves the order events were recorded, and the test asserts `Held` precedes `Confirmed`. Consumers can rely on order per reservation, not across reservations.
- **Duplicates on retry.** Redelivering an event means consumers may see it twice, so consumers need to be idempotent or the event needs an identifier they can deduplicate on. The events here carry the reservation id and time but no unique event id; a real system would add one.
- **Draining.** `pullEvents` clears the list, so two callers calling it concurrently would split the events. The class is single-owner by contract.
- **Exceptions in subscribers.** The service stops at the first failure and reports the remaining events. Continuing past a failure is a policy choice that depends on whether later events depend on earlier ones.

## Choosing the shape of an outcome

| Approach | Gain | Cost | Prefer when |
| --- | --- | --- | --- |
| Exception for every refusal | Short signatures | Easy to ignore; control flow by `catch` | Refusal is truly exceptional |
| `boolean` return | Simple | Loses the reason | One possible reason |
| Sealed result with reason | Exhaustive handling, typed reasons | More types | Several expected refusals |
| Domain events pulled from aggregate | Decouples reactions from the rule | Delivery is a new problem | Others must react to changes |
| Call listeners inside the method | Immediate | Aggregate blocks on subscribers, failure muddles state | Rarely; see [observer](/java-lld/observer-and-event-listeners/) |

## When not to use events and results

For a small object with two operations and one caller, returning `void` and throwing on invalid use is enough, and events add machinery that nobody consumes. Do not publish events for every field change; publish the facts that other parts of the system need to react to. Do not turn programming errors into result values either, because a `Rejected(NULL_ARGUMENT)` hides a bug that should fail loudly.

## Exercise

Model a `Coupon` with statuses ISSUED, REDEEMED, EXPIRED and commands `redeem(now, orderId)` and `expireIfDue(now)`.

1. Return a sealed `CommandResult` with at least three rejection reasons.
2. Record one event per accepted command and none for rejections.
3. Write a service with an injected `Clock` and a publisher; test publishing failure so the state is kept and the undelivered events are returned.
4. Test the boundary instant exactly (expiry time itself is expired).

**Acceptance criteria:** the aggregate never calls `Instant.now()` or `System.currentTimeMillis()`; every rejection test asserts the status and the event list are unchanged; the publish-failure test asserts which events were undelivered.

<details class="knowledge-check">
<summary>Why is a late confirmation a Rejected value rather than an exception, and why does a publish failure not roll back the reservation?</summary>

A correct caller can legitimately confirm too late, so it is an expected business outcome and is returned as `Rejected(HOLD_EXPIRED)`, leaving state and events unchanged; exceptions are for programming errors such as null arguments. The confirmation was valid and already happened, and rolling it back for a notification problem would couple unrelated concerns, so the service keeps the state, throws `PublishFailedException` carrying the undelivered events, and leaves redelivery to the caller. The events are only in memory, so this does not survive a crash without an outbox.

For the exercise: the coupon boundary test redeems at exactly the expiry instant and expects a rejection, and the publish failure test expects the redeemed status plus a one-element undelivered list.

</details>

**Takeaway:** return refusals as typed values, record one past-tense event per accepted change, pass time in, publish after the state changes, and be explicit about what is lost if delivery fails.

Evidence: [Reservation.java](/examples/java-lld/src/main/java/lld/m04/commandsresultsanddomainevents/Reservation.java), [CommandResult.java](/examples/java-lld/src/main/java/lld/m04/commandsresultsanddomainevents/CommandResult.java), [ReservationEvent.java](/examples/java-lld/src/main/java/lld/m04/commandsresultsanddomainevents/ReservationEvent.java), [ReservationService.java](/examples/java-lld/src/main/java/lld/m04/commandsresultsanddomainevents/ReservationService.java). Run `mvn -Dtest='lld.m04.commandsresultsanddomainevents.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 8 tests, 0 failures. Related: [design a ticket booking system](/system/learn/design-a-ticket-booking-system/), [errors and retry contracts](/system/learn/errors-and-retry-contracts/).

## References

[^anemic]: Martin Fowler, [Anemic Domain Model](https://martinfowler.com/bliki/AnemicDomainModel.html): the basic symptom is domain objects with little behavior while service objects capture all the domain logic.
[^clock]: JDK 21 API, [`java.time.Clock`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/Clock.html): the primary purpose of the abstraction is to allow alternate clocks to be plugged in as and when required, which can simplify testing; `Clock.fixed` is described as mainly for testing.
