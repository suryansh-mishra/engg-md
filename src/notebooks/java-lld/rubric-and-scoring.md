---
title: "The scoring rubric"
subtitle: "Seven dimensions, each scored 0 to 4 against written anchors, three of them critical and four faults fatal, so that a pass is a rule applied to evidence rather than a feeling."
description: "The complete LLD scoring rubric with anchors for every dimension, the critical dimensions, the four fatal faults, the pass and senior rules in exact integer arithmetic, and worked scorecards run through a small tested implementation."
readingTime: "15 min"
---

A mock interview you score by impression teaches you very little. You remember the one clever idea and forget that the code did not handle a boundary, or you remember the embarrassing minute and ignore a sound design. A rubric fixes that by making you write down, per dimension, what you actually saw. This lesson is the complete scoring system used by the readiness gates in [readiness gates and the senior/principal bar](/java-lld/readiness-gates-and-the-senior-principal-bar/). Nothing here refers to material elsewhere: the anchors, the rules and the worked examples are all on this page, and the rules are also implemented as a small tested Java class.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/rubric-and-scoring.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/rubric-and-scoring.svg" width="960" height="540" loading="lazy" alt="Seven dimension bars scored 0 to 4: requirements and scope, domain model and invariants (critical), API and contracts, code correctness and Java fluency (critical), concurrency and failure (critical), testing, trade-offs and communication. A decision flow below: fatal fault caps total at 14; any dimension under 2 fails; any critical dimension under 3 fails; total at least 21 passes; total at least 24 plus an unprompted production-boundary statement is the senior bar." /></a>
  <figcaption>Figure 1. Score each dimension from evidence, then apply four checks in order: fatal faults, the floor of 2, the critical floor of 3, and the total.</figcaption>
</figure>

## How to score

Score during or immediately after a timed attempt, using your transcript (see [timed mock protocol and time budgets](/java-lld/timed-mock-protocol-and-time-budgets/)) and the code you wrote. For each dimension, find the anchor that your evidence matches and write down the evidence: a line you said, a method you wrote, a test that passed. A score with no quoted evidence is a guess. Scores are integers from 0 to 4. The plan this course follows gives anchors for 0, 2 and 4; the **3 anchor** below is the course's definition of the pass bar, and the 1 anchor means "between 0 and 2, with a stated reason".[^plan]

## The seven dimensions and their anchors

| # | Dimension | 0 | 2 | 3 (pass bar) | 4 |
| --- | --- | --- | --- | --- | --- |
| 1 | **Requirements and scope** | Starts coding with no questions | Restates requirements; no non-goals | Non-goals stated; assumptions listed but not confirmed | Bounded scope, non-goals, assumptions checked with the interviewer |
| 2 | **Domain model and invariants** (critical) | Classes with no rules | Invariants named, some left unenforced | Every invariant named; each has an owner; tests cover most | Every invariant has an enforcing owner and a test |
| 3 | **API and contracts** | Ad hoc methods | Reasonable methods; failure behaviour vague | Small API; preconditions and failure results stated; thread-safety unstated | Minimal API; preconditions, results and thread-safety all stated |
| 4 | **Code correctness and Java fluency** (critical) | Does not compile, or core path wrong | Core path works; edge cases missed | Core path correct and idiomatic; one minor edge case missed | Core path correct, idiomatic, edge cases handled |
| 5 | **Concurrency and failure** (critical; read as "failure handling" if the design has no shared state) | Ignores shared state | Locks present; reasoning incomplete | Names the guard and what it protects; one gap in visibility or failure reasoning | Names the guard, the visibility edge and failure atomicity; tests an interleaving |
| 6 | **Testing** | None | Happy-path tests | Tests for invariants plus the main failure paths | Invariant, state-matrix and concurrency tests chosen deliberately |
| 7 | **Trade-offs and communication** | One option, no reasons | Options listed, consequences missing | Options with consequences; production boundary mentioned | Options, constraints, consequences and reversal conditions; clear production boundary |

A few notes on using the table. "Owner" in dimension 2 means the class or method that makes the rule true: a constructor that rejects bad input, a lock that guards a state change, a database constraint named as out of scope for the in-memory model. "Idiomatic" in dimension 4 means use of the language and library features covered in this module: immutable values, correct `equals` and `hashCode`, the right collection, resources closed. "Production boundary" in dimension 7 means a plain statement of what the in-memory design does not survive: a restart, a second process, a retry after a timeout. Those questions are the subject of the later boundary lessons, and are gated separately.

If your evidence straddles two anchors, take the lower one and write the reason; the point of the rubric is to find the first thing to fix, and generous rounding hides it.

## Critical dimensions

Three dimensions are marked critical: **domain model and invariants**, **code correctness and Java fluency**, and **concurrency and failure**. They are critical because a design that fails at any of them is unsafe to build on, however well it is explained: a model without enforced rules allows invalid states, code that is wrong gives wrong answers, and unacknowledged shared state gives answers that are wrong only sometimes. A critical dimension must score **3 or better** to pass. Every other dimension needs only a **floor of 2**.

## Fatal faults

Four faults cap the overall result regardless of the other scores. The cap is a mean of 2 (a total of 14 across seven dimensions), which is below the pass line:

1. **Core code that does not compile when time is called.** If the central path cannot compile when the time runs out, nothing you described is demonstrated.
2. **No invariants stated.** A model with no stated rules cannot be checked.
3. **Shared mutable state with no acknowledgement of concurrency.** Writing a class that several threads could touch without saying anything about it is an automatic cap; saying "single-threaded by design, because…" is acknowledgement.
4. **Money in `double`.** Binary floating point cannot represent most decimal fractions exactly, as the [primitives lesson](/java-lld/primitives-strings-boxing-and-overflow/) demonstrates with `0.1 + 0.2`.

Fatal faults are recorded separately from the scores. You do not lower a dimension to show one; you record the fault and the rule applies the cap.

## The rules, in exact arithmetic

The pass rule is: mean at least 3.0, no dimension below 2, and every critical dimension at 3 or better. The senior bar is: mean at least 3.3 *and* an unprompted statement of the production boundary.[^plan]

With seven dimensions the mean is the total divided by 7, and it is easy to get this wrong with decimals, so the code avoids them. A mean of at least 3.0 means a total of at least 21. A mean of at least 3.3 means `total × 10 ≥ 33 × 7 = 231`; a total of 23 gives `230`, which is just short (23 / 7 ≈ 3.29), and 24 gives `240`, which passes. So the senior total is **24 or more**, not 23. The implementation compares integers in a method called `meanAtLeast(total, tenths)`, and a parameterized test pins the boundary values:

```java
@CsvSource({"20,false,false", "21,true,false", "23,true,false", "24,true,true", "28,true,true"})
void meanThresholdsAreExactInIntegerArithmetic(int total, boolean atThree, boolean atThreePointThree) {
    assertEquals(atThree, Rubric.meanAtLeast(total, 30));
    assertEquals(atThreePointThree, Rubric.meanAtLeast(total, 33));
}
```

Each row is a total with the expected answers: 20 misses the pass line, 21 reaches it, 23 reaches it but not the senior mean, 24 reaches both. The scorecard type validates that all seven dimensions are present and each score is between 0 and 4, and the evaluator applies the four checks. The fatal-fault rule is `Math.min(total, 2 × 7)`.

## Worked scorecards

I ran these scorecards through the implementation. The order is requirements, model, API, code, concurrency, testing, trade-offs.

| Scores | Total | Result and reason |
| --- | --- | --- |
| 3, 3, 3, 3, 3, 3, 3 | 21 | Passes. Not senior: "senior bar needs mean 3.3 or better". |
| 3, 4, 3, **2**, 3, 4, 3 | 22 | **Fails.** Code is critical and scored 2. The high total does not help. |
| 4, 3, 3, 3, 3, **2**, 3 | 21 | Passes: mean exactly 3.0; testing at the floor of 2 is allowed. Not senior. |
| 4, 3, 4, 4, 3, 3, 3 | 24 | Passes. Senior only if an unprompted production-boundary statement was made. Without it: "senior bar needs an unprompted production-boundary statement". With it: senior. |
| 4, 4, 4, 4, 4, 4, 4 with money in `double` | 28 raw, 14 effective | **Fails**: "fatal fault caps the mean at 2.0" and "mean below 3.0 (total 14 of 28)". |

The second row is the one to remember. Mean thinking says 22 of 28 is a good result; the rubric says a critical dimension at 2 is a fail. The fifth row shows why a perfect score plus a fatal fault is not a pass: the cap is applied before the thresholds.

## Failure traces for scorers

1. **Halo effect:** a fluent explanation raises every score. Fix: score code from the code and tests, not from your narration.
2. **Scoring from memory:** you score the next day and remember intent rather than output. Score within minutes, from the saved transcript.
3. **Claimed tests:** you say "I would test X" and score testing as if X ran. Only tests that ran, or that you wrote and could have run, count; an intention is a 2 at best.
4. **Averaging away a critical failure:** a high total hides a 2 in concurrency. Check the critical floor before the total.
5. **Rounded generosity:** 23 becomes "close enough to 3.3". Use 24, because the integer rule exists to stop exactly this.
6. **Self-scoring bias:** your own anchors drift upward. The plan warns that a self-scored pass is evidence, not a guarantee, and recommends a second scorer.[^plan]

## Edge cases

- **No shared state at all.** Dimension 5 becomes "failure handling": scoring then rests on how invalid input, partial failure and retries are handled.
- **Two critical gaps.** Record both in the scorecard reasons; the evaluator lists each reason separately.
- **A fatal fault you fixed in time.** If the double-based money class was replaced before time ran out, the fault does not apply; if it was only *noticed*, it does.
- **An unprompted statement** means before the interviewer or your checklist asked. A statement made after a hint is a prompted one.
- **Different prompt, same rubric.** The rubric is the constant; compare scores across prompts only through the anchors, not through how hard the prompt felt.

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Integer thresholds | Exact, no rounding | Reader must see why 24 | Always |
| Three critical dimensions | Prevents a high mean hiding a dangerous gap | More ways to fail | Gates and readiness decisions |
| Fatal-fault cap | Matches how reviewers treat unforgivable mistakes | Harsh on a single slip | Final gates; for practice record faults and keep scoring |
| Quoted evidence per score | Reproducible, easier to review | Slower scoring | Always |
| A second scorer | Reduces self-bias | Needs another person | Gate attempts |
| Single overall impression | Fast | Not actionable | Never as a gate |

## Exercise: score an attempt

You observed a 45-minute mock for a meeting-room booking system. Your notes:

- Asked three clarifying questions and wrote two non-goals; did not confirm the assumptions with the interviewer.
- Named five invariants. Four have an enforcing method; three have a test.
- Public API of six methods. Preconditions documented on four; failure results documented; thread-safety never mentioned.
- Code compiled and the core booking path was correct. Back-to-back bookings (one ends exactly when the next starts) were rejected as overlapping, and the candidate did not notice.
- Used `synchronized` on `book`; named the lock and what it protects; could not say how a reader sees the latest state; no interleaving test.
- Happy-path test, one invariant test and one rejected-booking test.
- Compared a list scan against a sorted structure with consequences for each; said unprompted that a real system would store bookings in a database with a uniqueness rule.

Acceptance criteria: seven scores each with a quoted evidence line; the verdict from the rules; and the *single cheapest improvement* that would change the verdict.

<details class="knowledge-check">
<summary>Check your answers</summary>

A defensible scoring is requirements 3 (non-goals present, assumptions unconfirmed), model 3 (named, mostly enforced and tested), API 3 (preconditions and failures stated, thread-safety unstated), **code 2** (core path works, an edge case, the boundary condition, missed), concurrency 3 (guard named; visibility and test missing), testing 3, trade-offs 3 (options, consequences, an unprompted production boundary, no reversal conditions). Total 20. I ran this scorecard, 3, 3, 3, 2, 3, 3, 3, through the implementation: it fails with "mean below 3.0 (total 20 of 28)" and "Code correctness and Java fluency is critical and scored 2".

Two reasons fail it: the total is under 21 and a critical dimension is under 3. The cheapest improvement is the back-to-back booking case: handling the interval boundary correctly (`newStart < existingEnd && existingStart < newEnd`) raises code to 3, which makes the total 21 and clears the critical floor. I ran 3, 3, 3, 3, 3, 3, 3: it passes and is not senior. Scores one point either way are acceptable if your quoted evidence supports them; what must match is that code is critical and cannot be 3 while the boundary bug stands.

A weaker answer averages the scores to 2.86 and says "nearly a pass". That misses that the verdict is determined by two separate rules, and that the fix is a specific behaviour, not general effort.

</details>

**Takeaway:** Score seven dimensions from quoted evidence, check fatal faults, the floor of 2 and the critical floor of 3 before looking at the total, then compare the integer total with 21 for a pass and 24 plus an unprompted production boundary for the senior bar.

Evidence: [Dimension.java](/examples/java-lld/src/main/java/lld/m14/rubricandscoring/Dimension.java), [FatalFault.java](/examples/java-lld/src/main/java/lld/m14/rubricandscoring/FatalFault.java), [Rubric.java](/examples/java-lld/src/main/java/lld/m14/rubricandscoring/Rubric.java), [Scorecard.java](/examples/java-lld/src/main/java/lld/m14/rubricandscoring/Scorecard.java), [the test](/examples/java-lld/src/test/java/lld/m14/rubricandscoring/RubricAndScoringTest.java). Run `mvn -Dtest='lld.m14.rubricandscoring.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 12 tests (including 5 parameterized executions), 0 failures. The worked-scorecard table and the exercise verdicts came from a separate scratch program run against the same classes with `javac --release 21`, not from the test. The 3 and 1 anchors are this course's own interpretation, not part of the plan's published anchors. Related: [next, timed mock protocol and time budgets](/java-lld/timed-mock-protocol-and-time-budgets/), and the module before this one, [access order, iteration and fail-fast iterators](/java-lld/access-order-iteration-and-fail-fast-iterators/).

## References

[^plan]: This repository, `docs/java-lld-curriculum-plan.md`, §10.1 "Scoring rubric (0–4 per dimension)" (dimensions, 0, 2 and 4 anchors, fatal faults, pass and senior rules) and its note that readiness gates are proxies and self-scoring is biased. An internal course document, not an external source.
