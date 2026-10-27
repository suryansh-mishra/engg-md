---
title: "Fakes, stubs and seams without mock sprawl"
subtitle: "Put a narrow interface where the outside world starts, then test the outcome with a small working fake instead of scripting every call."
description: "Compare an interaction-scripted test with fake-based state tests on the same reminder service: the script breaks on a behaviour-preserving refactor and misses a real date bug, while the fakes survive the refactor and catch the bug."
readingTime: "13 min"
---

A test double is any object you substitute for a real collaborator so a unit can be tested without the database, the mail server or the payment provider. The trouble starts when every collaborator in every test is replaced by a framework-generated mock that records each call and asserts the order. Such tests pin *how* the code works instead of *what* it achieves, so they fail when you refactor and they stay green when behaviour is wrong. This lesson takes one small feature, a reminder service for overdue invoices, and tests it twice: once with scripted interactions and once with a stub and two fakes. Then it changes the implementation in two ways and shows which style notices what.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/fakes-stubs-and-seams-without-mock-sprawl.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/fakes-stubs-and-seams-without-mock-sprawl.svg" width="960" height="540" loading="lazy" alt="Diagram of ReminderService with two seams, InvoiceStore and Mailer, each with a production implementation and a test implementation. Below, a two-by-two grid shows interaction-scripted and state-based tests against two events: a behaviour-preserving refactor and an off-by-one date bug. The scripted test fails on the refactor and misses the bug; the fake-based test passes the refactor and catches the bug." /></a>
  <figcaption>Figure 1. Two seams, two test styles, two code changes. The scripted style gives the wrong answer in both rows: red when nothing is wrong, green when something is.</figcaption>
</figure>

## The vocabulary, precisely

Martin Fowler's short note on *Test Double*, crediting Gerard Meszaros, sorts the kinds apart.[^double] **Dummy** objects are passed around but never used. **Fakes** have working implementations but take a shortcut that makes them unsuitable for production, such as an in-memory database. **Stubs** provide canned answers to the calls made during a test. **Spies** are stubs that also record how they were called, such as an email service that counts messages. **Mocks** are pre-programmed with expectations that form a specification of the calls they should receive, and they fail if an unexpected call arrives or an expected one does not.

His longer article *Mocks Aren't Stubs* draws the sharper line that matters for design: *state verification* asserts on the state of the unit and its collaborators after the exercise, while *behaviour verification* asserts that particular calls were made. It also names two schools, classical testers, who use real objects when practical and doubles when awkward, and mockist testers, who use mocks for every collaborator with interesting behaviour.[^mocks] Fowler calls the choice between the schools difficult to answer with confidence, says he personally has stayed classical because he is concerned about coupling tests to implementation, and credits mockists with a real design motive: each mocked collaboration tends to become a role interface. This lesson does not try to settle that debate. It shows, on one executable example, when the interaction style is brittle and when a fake is worth writing.

## Seams: where the outside world starts

A **seam**, in the informal sense used here, is a place where you can substitute behaviour without editing the code under test. In Java the simplest seam is an interface that the service receives through its constructor. `ReminderService` needs exactly two things from outside: invoices and a way to send mail, and a clock for "today". So there are two narrow interfaces and one injected `Clock`.

```java
public interface InvoiceStore {
    /** Unpaid invoices due strictly before {@code today}, ordered by id. */
    List<Invoice> findOverdue(LocalDate today);
    void save(Invoice invoice);
}

public interface Mailer {
    void send(String to, String subject, String body);   // throws MailFailure when delivery fails
}
```

Narrow is the point. Two methods on the store are the whole need of the feature, so there is little to fake. A wide repository interface with twenty methods forces every double to implement or stub them all, which is the real source of mock sprawl. The previous lessons on [minimal interfaces](/java-lld/public-api-surface-and-minimal-interfaces/) apply directly: the interface a consumer needs is smaller than the interface a provider offers.

## The service and the rules

`ReminderService.remindOverdue()` asks the store for overdue invoices, skips any that already have three reminders, sends mail, and records a reminder only when the send succeeded. Three rules are testable: a paid invoice is never overdue, an invoice due today is not yet overdue (the store's query is strict, `isBefore(today)`), and a failed send for one invoice must neither stop the others nor count as a reminder. The method returns how many reminders were actually sent. `Invoice` is an immutable record, and `withReminderSent()` returns a new one, so the store saves a new value instead of mutating shared state.

## Fakes with real behaviour

`InMemoryInvoiceStore` is a **fake**: a `TreeMap` keyed by id, where `findOverdue` really filters unpaid invoices due strictly before the given date and `save` really upserts. `FakeMailer` records delivered messages and can be told `failFor(address)`, in which case it throws `MailFailure` just as a real adapter would. They are small, but they carry the behaviours the feature depends on, and that matters in the next section. They are not thread-safe, and the Javadoc says so; a fake only needs to be correct for the tests that use it.

A state-based test then reads like a specification:

```java
Outcome outcome = runWithFakes(factory, null);
assertEquals(2, outcome.sent());
assertEquals(List.of(1, 3, 0, 0, 3), outcome.remindersAfter(),
    "i1 and i2 reminded; paid i3, due-today i4 and capped i5 untouched");
```

The fixtures are five invoices chosen so each rule has a witness: i1 and i2 are overdue and under the cap, i3 is paid, i4 is due today, and i5 is overdue but already at three reminders. The test asserts the resulting reminder counts and which addresses received mail. Nothing in it mentions which method was called first.

## Where the scripted style breaks

For comparison, the test class also contains a hand-rolled "mock": a `ScriptedStore` and `ScriptedMailer` that append every call to a shared log, plus an expected script: `findOverdue`, `send:a`, `save:i1`, `send:b`, `save:i2`. (Hand-rolled to keep the lesson dependency-free; a mocking framework produces the same dynamics with more convenience.) The script passes on `ReminderService`, the implementation it was written against.

Now apply a **behaviour-preserving refactor**. `BatchingReminderService` sends all the mail first and saves the successes in a second pass. Its observable outcome is identical: the same mails, the same recorded reminders, the same return value, and the state-based test is unchanged and green on both. But the call order is now `findOverdue`, `send:a`, `send:b`, `save:i1`, `save:i2`, so the scripted test goes red. Nothing is wrong, yet someone must now update the script. Repeated across a codebase, that is the cost people mean by "tests that break whenever you refactor", and it trains teams to tolerate red builds.

The opposite failure is worse. The test `OffByOneService` models a real bug: it queries `findOverdue(today.plusDays(1))`. The scripted store returns its canned list regardless of the argument, and the script only checks that `findOverdue` was called, so the interaction test stays green. The fake store really filters by date, so the due-today invoice i4 is wrongly reminded and the state-based test catches it. This is the central argument for fakes: the fake *implements* "overdue", so a wrong argument changes the outcome, while a canned answer cannot notice.

## Stubs still have a place

Not every test needs a fake. `stubForASingleFailurePathNeedsNoRecordingAtAll` uses a lambda for the one-method `Mailer`: it throws `MailFailure` for every call. The service must send zero reminders and record none. A stub is the right size here, because the question is narrow and the answer is a state assertion. Another good use is a collaborator that is hard to produce, such as a clock: `Clock.fixed(...)` is a stub supplied by the JDK, and the injected clock is why none of these tests depend on today's date.

## Choosing a double

| Situation | Use | Why |
| --- | --- | --- |
| Collaborator has queries or upserts the feature relies on | Fake | Behaviour is exercised, wrong arguments change the result |
| One narrow answer or failure is needed | Stub (often a lambda) | Smallest thing that answers the question |
| The interaction *is* the contract, e.g. an event must be published exactly once | Spy or mock for that one check | The effect is only visible as a call |
| Parameter is required but irrelevant | Dummy | Keeps the signature honest |
| Real collaborator is cheap and deterministic | The real one | Fewer moving parts |

Fakes have a price: they must be correct enough to trust. A fake whose behaviour drifts from the real implementation gives false confidence. The cure appears in the next module: a **contract test** that runs the same assertions against both the fake and the real adapter, so that drift fails a test. See the [repositories lesson](/java-lld/repositories-aggregates-and-persistence-ports/), where two implementations pass one suite. Until a contract test exists, treat a fake as a hypothesis.

## When not to introduce a seam

A seam costs an interface, a constructor parameter and a second implementation. Do not put one in front of pure, deterministic logic such as formatting or arithmetic: just call it. Do not wrap a collaborator you cannot reason about, such as a third-party client with twenty methods, behind an interface mirroring all twenty; define the two methods *you* need and adapt. And be suspicious when the number of seams in a class grows past three or four: the class probably does too much.

## Exercise

Add a rule to `ReminderService`: no reminder is sent to the same address twice in one run (two invoices for one customer produce one mail).

1. Write the fixture and a state-based test using `InMemoryInvoiceStore` and `FakeMailer`; assert delivered addresses and each invoice's `remindersSent`.
2. Decide and document whether both invoices count as reminded.
3. Implement it in `ReminderService`, then refactor to the batching form and confirm the same test passes unchanged.
4. Write one interaction test for the same rule and note, in a comment, which refactor would break it.

**Acceptance criteria:** the state-based test never refers to call order; both implementations pass it; the interaction test is clearly labelled as the brittle comparison.

<details class="knowledge-check">
<summary>Why did the scripted test fail on the refactor and pass on the date bug, and what did the fakes do differently?</summary>

The scripted test asserts the exact sequence of calls, so reordering sends and saves breaks it even though the outcome is identical. It also never checks that the date argument is right and its store returns a canned list whatever it is asked, so a service that queries for tomorrow still produces the same call log. The in-memory fake store implements the overdue rule, so the wrong date changes which invoices are reminded, and the state assertions fail. Fakes verify outcomes, so they survive refactoring and notice wrong behaviour.

For the exercise: the de-duplicating rule is asserted on delivered addresses and counts, so it passes on both service versions without change; the interaction test breaks on the batching refactor because it fixes the order of calls.

</details>

**Takeaway:** put narrow seams where the outside world starts, use a small working fake for collaborators whose behaviour matters, a lambda stub for one failure path, and keep interaction checks for the few cases where the call itself is the contract.

Evidence: [ReminderService.java](/examples/java-lld/src/main/java/lld/m06/fakesstubsandseamswithoutmocksprawl/ReminderService.java), [BatchingReminderService.java](/examples/java-lld/src/main/java/lld/m06/fakesstubsandseamswithoutmocksprawl/BatchingReminderService.java), [InMemoryInvoiceStore.java](/examples/java-lld/src/main/java/lld/m06/fakesstubsandseamswithoutmocksprawl/InMemoryInvoiceStore.java), [FakeMailer.java](/examples/java-lld/src/main/java/lld/m06/fakesstubsandseamswithoutmocksprawl/FakeMailer.java), [FakeVersusMockStyleTest.java](/examples/java-lld/src/test/java/lld/m06/fakesstubsandseamswithoutmocksprawl/FakeVersusMockStyleTest.java). Run `mvn -Dtest='lld.m06.fakesstubsandseamswithoutmocksprawl.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 6 tests, 0 failures. Related: [testing boundaries and a practical test portfolio](/deployments/testing-boundaries-and-a-practical-test-portfolio/), [unit, integration, contract and end-to-end tests](/deployments/unit-integration-contract-and-end-to-end-tests/).

## References

[^double]: Martin Fowler, [Test Double](https://martinfowler.com/bliki/TestDouble.html): definitions of dummy, fake, stub, spy and mock, credited to Gerard Meszaros.
[^mocks]: Martin Fowler, [Mocks Aren't Stubs](https://martinfowler.com/articles/mocksArentStubs.html): state verification versus behaviour verification, and the classical and mockist styles of test-driven development.
