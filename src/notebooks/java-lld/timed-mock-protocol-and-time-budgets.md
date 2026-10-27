---
title: "Timed mock protocol and time budgets"
subtitle: "Run a design mock against a clock. Six phases with fixed minute budgets for 45 and 60 minutes, a rule for what to cut when you are behind, four things you never cut, and a transcript that records every move so the review has evidence."
description: "A protocol for timed LLD mocks in Java 21: the 45- and 60-minute budgets for six phases, a monotonic clock, declared phases versus the clock, the first thing to cut in each phase, the four items that are never cut, a transcript format, a timing worksheet, and two scored mocks on studio prompts, backed by a small tested session model."
readingTime: "17 min"
---

Candidates rarely fail a design exercise because they cannot design. They fail because the clock is a participant they never planned for. A long, careful model leaves eleven minutes for code. A thorough API leaves no time to name the guard around shared state. A strong first half is wasted when the second half is a rushed, uncompilable sketch. The fix is not speed. It is a budget decided in advance, a visible comparison between where the clock says you should be and where you are, and a standing rule for what to drop. This lesson gives you that protocol and a small piece of tested code that applies it.

The protocol is this course's, not a claim about any employer's format. It pairs with the [scoring rubric](/java-lld/rubric-and-scoring/), which says how a finished mock is judged, and with the [design walkthrough protocol](/java-lld/the-design-walkthrough-protocol/), which says what each stage contains. This lesson is about when.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/timed-mock-protocol-and-time-budgets.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/timed-mock-protocol-and-time-budgets.svg" width="960" height="540" loading="lazy" alt="Two horizontal timelines, one for a 45 minute mock and one for 60 minutes, each split into six labelled phases with their end minutes. Below them, a comparison of a declared phase against the clock phase: a candidate still modelling at minute 20 is two phases behind. A strip lists four items that are never cut." /></a>
  <figcaption>Figure 1. The same six phases on two clocks. Compare the declared phase with the clock phase, cut by the phase's own rule, and never cut the four critical items.</figcaption>
</figure>

## The two budgets

Each phase ends at a fixed minute. The table is the budget as the code encodes it in `MockFormat`.

| Phase | 45-minute mock | 60-minute mock |
| --- | --- | --- |
| Clarify and scope | 0 to 5 | 0 to 6 |
| Model and invariants | 5 to 12 | 6 to 15 |
| API and states | 12 to 17 | 15 to 22 |
| Core code | 17 to 35 | 22 to 44 |
| Concurrency, failure and tests | 35 to 41 | 44 to 54 |
| Extensions and production boundary | 41 to 45 | 54 to 60 |

Read the shape, not only the numbers. Core code receives the largest block, 18 minutes of 45 and 22 of 60, because compiling code is the evidence the rubric weights most heavily. Clarifying is short on purpose: three requirements and three non-goals, assumptions stated aloud instead of debated. Concurrency and tests are a separate phase at the end of the code, not an afterthought squeezed into it, which is what keeps them from disappearing. The last phase is the shortest, yet it is where a senior answer shows its range, with two extensions and one sentence about the production boundary.

Do not pad the budget. The phase lengths add up to the total, and a test asserts it, so extra time given to one phase is always taken from another.

## The clock is a dependency

Time in a mock must come from a monotonic source. `System.nanoTime` is documented as usable only for measuring elapsed time, with an arbitrary origin and no relationship to wall-clock time, which is exactly the property you want when the question is "how many minutes have passed since I started".[^nano] `MockSession` therefore takes a `LongSupplier` of nanoseconds rather than reading the system clock itself:

```java
public MockSession(MockFormat format, LongSupplier nanoClock) {
    this.format = Objects.requireNonNull(format, "format");
    this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    this.startNanos = nanoClock.getAsLong();
}

public long elapsedMinutes() {
    return TimeUnit.NANOSECONDS.toMinutes(nanoClock.getAsLong() - startNanos);
}
```

In a real mock you pass `System::nanoTime`. In the test, an `AtomicLong` stands in for it, started at an arbitrary non-zero origin and advanced by whole minutes, so a 45-minute scenario runs in microseconds. This is the same seam that the [clocks lesson](/java-lld/clocks-as-dependencies-and-monotonic-time/) recommends for any code whose behaviour depends on time. A timer you cannot control cannot be tested, in a mock harness or in a design.

## Declared phase versus clock phase

The central idea is two numbers. The **clock phase** is where the budget says you should be, computed from elapsed minutes by `MockFormat.phaseAt`. The **declared phase** is where you say you are, set by `declare(Phase)` when you move on. Their difference is how far behind you are:

```java
public int phasesBehind() {
    int clock = clockPhase().map(Phase::ordinal).orElse(Phase.values().length - 1);
    return clock - declared.ordinal();
}

public Optional<String> advice() {
    if (phasesBehind() <= 0) {
        return Optional.empty();
    }
    return Optional.of(declared.cutIfLate());
}
```

Two details deserve attention. Once time is up the clock phase is the last phase, so a session that never left an early phase is reported as far behind rather than as having no problem. And advice comes from the phase you are *stuck in*, not the one the clock is in. If you are still modelling at minute 20 of a 45-minute mock, the clock phase is core code, you are two phases behind, and the advice is the cut for modelling, because modelling is where the minutes are going. The test `stillModellingAtMinuteTwentyIsTwoPhasesBehindAndToldToCutTheModel` pins this: declared `MODEL`, twenty minutes elapsed, `phasesBehind()` is 2 and `advice()` is `Phase.MODEL.cutIfLate()`.

A declared phase can only move forward. `declare` throws `IllegalArgumentException` if you try to return to an earlier phase, and each legal move is appended to the transcript as a line such as `5' CLARIFY -> MODEL`. Real conversations revisit earlier decisions, and an honest protocol must allow that. The convention of this lesson is to say the revisit aloud ("I am adding a non-goal"), keep it to one sentence, write it in the transcript margin, and not rewind the declared phase, so that the cost of the revisit stays visible in the minutes.

## What to cut, phase by phase

Each phase carries its own first cut. These are the strings that `Phase.cutIfLate()` returns, in the order of the phases.

| Phase | First thing to cut when late |
| --- | --- |
| Clarify | Shrink to three requirements and three non-goals; state assumptions aloud instead of debating them |
| Model | Write the invariants first; defer value objects you can name in one line |
| API | Keep only the methods the main flow needs; list the rest aloud as extensions |
| Core code | Code the happy path and one invariant check; leave secondary overloads as signatures |
| Concurrency and tests | Name the guard, write one invariant test and one forced interleaving; list the rest |
| Extensions and boundary | Say two extensions and one production-boundary sentence aloud |

The rule behind the table is that you cut breadth before depth, and you cut by *saying* instead of *writing*. Listing an extension aloud costs ten seconds and still earns the credit for noticing it. A second overload written out costs two minutes and earns none.

## What is never cut

`Phase.NEVER_CUT` holds four items, and a test asserts that there are exactly four and that money not in a double is among them.

1. **Invariants stated.** The rubric's fatal-fault list includes a design with no invariants, and the model dimension is critical.
2. **Core code compiles.** Code that does not compile at time is a fatal fault. A smaller program that compiles beats a larger one that does not.
3. **Shared state acknowledged with a named guard.** A design that never mentions what two callers could do to each other is capped by the fatal-fault rule, and concurrency is a critical dimension. The guard need not be elaborate. It must be named.
4. **Money not in `double`.** Use whole minor units. This costs nothing to do and costs the whole score to forget, as the [money lesson](/java-lld/money-minor-units-and-bigdecimal/) explains.

These four map directly onto the rubric's critical dimensions and fatal faults, which is why the budget protects them. When you are behind, everything else is negotiable and these are not.

## A failure trace: twenty minutes of modelling

Take a 45-minute mock on a booking prompt. The candidate is careful. They clarify in five minutes, then move into the model and begin a rich type hierarchy for resources, with a base class, two subtypes and a value object for every id.

1. **Minute 5.** `declare(MODEL)`. The transcript records `5' CLARIFY -> MODEL`.
2. **Minute 12.** The clock says model is over. The candidate is still drawing types. Declared `MODEL`, clock `API`: one phase behind, so the advice is "write the invariants first; defer value objects you can name in one line". Nobody is watching, so the advice is ignored.
3. **Minute 20.** The clock says core code. The candidate is still modelling: two phases behind. They finally write the invariants and move to the API at minute 22.
4. **Minute 22 to 35.** The core code phase, which was budgeted for 18 minutes from minute 17, now has 13. The concurrency phase begins with a half-written class and no guard named.

The cost was not the time itself but the cascade: less code, so no tests, so no named guard, so a failed critical dimension. The remedy is not to model faster. It is to act on the advice at minute 12, when the gap was one phase and the cut was small, by writing the invariants and naming the value objects in one line each. The point of `phasesBehind()` is to turn a vague feeling of being slow into a number at the moment it is cheap to act on.

## Edge cases and trade-offs

- **Finishing a phase early.** Declare the next phase and use the time, usually for code. Banking minutes for later helps only if the later phases are the ones that run short, which is the usual case.
- **The prompt is bigger than the time.** Shrink the scope in the first phase, aloud. Most of the cuts above are scope cuts made early, where they cost almost nothing.
- **Time is up.** `phaseAt` returns empty at the total, and `isOver` is true. Stop writing. Use the remaining seconds for the production-boundary sentence if you have not said it.
- **A recording instead of a person.** Without an interviewer you must be the one who calls the phase changes. Declare them aloud on the recording so the transcript can be reconstructed.

| Decision | Chosen here | Alternative | Deciding fact |
| --- | --- | --- | --- |
| Where the clock comes from | An injected nanosecond supplier | The system clock read inside the session | A fake supplier makes the protocol testable |
| What advice names | The phase you are stuck in | The phase the clock is in | The stuck phase is where the minutes are going |
| Allowed phase moves | Forward only | Free movement | Free movement hides the cost of a revisit |
| What is cut first | Breadth, by saying | Depth, by skipping tests | The critical dimensions are depth |

## The timing worksheet

Copy this onto paper before a mock and fill it in during and after. The "Cut taken" column is the entry that matters for review, because a cut written down is a decision and a cut that merely happened is a failure.

| Phase | Budget end | Declared at minute | Minutes behind | Cut taken | Never-cut items ready |
| --- | --- | --- | --- | --- | --- |
| Clarify | 5 or 6 | | | | Non-goals written |
| Model | 12 or 15 | | | | Invariants stated |
| API | 17 or 22 | | | | Failure contract stated |
| Core code | 35 or 44 | | | | Code compiles, money in minor units |
| Concurrency and tests | 41 or 54 | | | | Guard named |
| Extensions and boundary | 45 or 60 | | | | Boundary sentence said |

## Exercise: two timed mocks, scored

Run two mocks, one in the 45-minute format and one in the 60-minute format, each on a different [case studio](/java-lld/case-rate-limiter/) prompt that you have *not* reread in the past week, such as the [booking](/java-lld/case-booking-and-holds/) or [inventory](/java-lld/case-inventory-reservations/) prompt. Do not use the held-out prompts reserved for the readiness gate; they are covered in the [readiness lesson](/java-lld/readiness-gates-and-the-senior-principal-bar/).

Acceptance criteria:

- A timer running on a monotonic source, started at the first word of the prompt, and a visible budget table for the format in use.
- A transcript of every phase move in the form `minute' FROM -> TO`, produced during the mock and not reconstructed after.
- For every phase that ran over, one line in the worksheet naming the cut taken and the minute it was taken.
- All four never-cut items visibly present at the end, or the reason each is absent written as a failure.
- A score for each mock using the [rubric](/java-lld/rubric-and-scoring/), with each critical-dimension score justified by a quotation from your own transcript or code.
- One sentence comparing the two runs: which phase consumed the unplanned minutes, and what you will cut earlier next time.

<details class="knowledge-check">
<summary>It is minute 20 of a 45-minute mock and you are still in the model phase. How far behind are you, what does the protocol tell you to cut, and what must you not cut?</summary>

The clock puts minute 20 in core code, which is phase index 3. You are declared in model, index 1, so you are two phases behind. The advice comes from the phase you are stuck in: write the invariants first and defer value objects you can name in one line. That cut is breadth made by saying instead of writing. What you must not cut is the four items that the rubric's critical dimensions and fatal faults depend on: invariants stated, code that compiles, shared state acknowledged with a named guard, and money kept out of `double`. In practice you state the invariants now, name the remaining types in a line each, declare the API phase immediately, and accept that core code has about thirteen minutes instead of eighteen, which is a reason to cut secondary overloads and not the guard or the test.

</details>

**Takeaway:** decide the budget before the clock starts, compare your declared phase with the clock phase continuously, cut breadth by saying instead of writing, and never cut invariants, compiling code, a named guard or integer money. Record every phase move as you make it, because a transcript turns a bad mock into a specific fix.

Evidence: source in [MockFormat.java](/examples/java-lld/src/main/java/lld/m14/timedmockprotocolandtimebudgets/MockFormat.java), [Phase.java](/examples/java-lld/src/main/java/lld/m14/timedmockprotocolandtimebudgets/Phase.java) and [MockSession.java](/examples/java-lld/src/main/java/lld/m14/timedmockprotocolandtimebudgets/MockSession.java); tests in [TimedMockProtocolAndTimeBudgetsTest.java](/examples/java-lld/src/test/java/lld/m14/timedmockprotocolandtimebudgets/TimedMockProtocolAndTimeBudgetsTest.java). Run `mvn -Dtest='lld.m14.timedmockprotocolandtimebudgets.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 22 invocations, 0 failures. The worked 20-minute trace is the test's scenario; the surrounding commentary is the author's reading, not independent review.

## References

[^nano]: Oracle, Java SE 21 API, [`System.nanoTime`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime()): returns the current value of the running JVM's high-resolution time source in nanoseconds; it can only be used to measure elapsed time, is not related to any other notion of system or wall-clock time, and its value is relative to a fixed but arbitrary origin that may be in the future, so values may be negative.
