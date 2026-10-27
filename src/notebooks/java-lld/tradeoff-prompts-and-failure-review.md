---
title: "Trade-off prompts and failure review"
subtitle: "Answer a trade-off in four parts: the option, the constraint that favours it, the consequence you accept and the condition that would reverse it. Then keep a failure log across mocks so recurring mistakes, not one-off slips, decide what you practise next."
description: "How to answer LLD trade-off prompts with option, constraint, consequence and reversal condition; ten prompts from the case studios with hidden reference answers; a sixteen-mode failure catalogue mapped to the rubric dimensions; a tested failure log that finds recurring modes and the weakest dimension; and a transcript review loop."
readingTime: "22 min"
---

"Why did you choose that?" is the most revealing question in a design conversation, and the weakest answers share a shape. "For thread safety." "It is cleaner." "It is the standard approach." Each is true of some design, and none helps the listener decide whether *this* choice was right for *this* problem. A strong answer is a small argument. It names what was chosen, the fact about the situation that makes it the better option, the cost you are knowingly paying, and what would have to change for you to choose differently. The last part is what turns a preference into engineering judgement, because it shows you know the edge of your own decision.

This lesson teaches that shape, gives you ten prompts to practise it on, and then widens the lens from one answer to a whole run of mocks. Individual mistakes are noise. The same mistake in three different mocks is a pattern, and a pattern is something you can practise away. The scoring that tells you *how bad* a mock was is in the [rubric](/java-lld/rubric-and-scoring/); this lesson is about finding the repeating cause.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/tradeoff-prompts-and-failure-review.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/tradeoff-prompts-and-failure-review.svg" width="960" height="540" loading="lazy" alt="Left: four stacked boxes for a trade-off answer: option, constraint, consequence and reversal condition, with a note that a reversal that repeats the constraint does not count. Right: a loop of five review steps, from listening to the recording to tagging failure modes, logging them per mock, finding modes that recur in at least two mocks, and practising the weakest dimension. A small table shows three mocks and a recurring check-then-act mode." /></a>
  <figcaption>Figure 1. A four-part answer for one decision, and a five-step loop that turns many mocks into one thing to practise.</figcaption>
</figure>

## The four-part answer

| Part | The question it answers | Weak version | Strong version |
| --- | --- | --- | --- |
| Option | What exactly did you choose? | "A lock" | "One lock per lot" |
| Constraint | Which fact about this situation favours it? | "Thread safety" | "Fewer than 500 spots and a single process" |
| Consequence | What cost do you accept? | "None" | "Unrelated levels contend on the same lock" |
| Reversal condition | What would make you choose otherwise? | "If it is slow" | "Profiling shows lock wait above 5% of request time" |

`TradeoffAnswer` is a record of those four strings, and its `missingParts()` method is a small, strict reviewer. It lists any part that is blank, and it has one more rule: a reversal condition that only repeats the constraint is flagged, because "what would change my mind" must name something that *changes*, not restate the starting position.

```java
public List<String> missingParts() {
    List<String> missing = new ArrayList<>();
    if (blank(option)) missing.add("option");
    if (blank(constraint)) missing.add("constraint");
    if (blank(consequence)) missing.add("consequence");
    if (blank(reversalCondition)) {
        missing.add("reversalCondition");
    } else if (normalized(reversalCondition).equals(normalized(constraint))) {
        missing.add("reversalCondition (repeats the constraint instead of naming what would change)");
    }
    return missing;
}
```

The test builds one complete answer, the one-lock-per-lot example in the table, and two defective ones. The first defective answer leaves the reversal blank and is reported as `reversalCondition`. The second answers "throughput" to the reversal when "Throughput" was already its constraint, and is reported as a repeat. The check is mechanical, so it is also limited: it cannot tell whether a reversal is *true*, only that one was given and that it is not a copy. Whether "profiling shows lock wait above 5%" is a sensible threshold for this system is a judgement the listener makes. What the structure guarantees is that you have said something falsifiable.

## What a good reversal condition looks like

A reversal condition is observable, specific and not already true. "Profiling shows lock wait above 5%" is observable. "If the system grows" is not, because it never says by how much or measured how. "If an operation must span two resources" is specific and structural: it points at a change in the *requirements*, and it implies the follow-on cost, which is lock ordering. A reversal that is already true is a contradiction, as when you choose the simple option and say you would switch "if it is too simple".

Good reversal conditions usually come from four families: a measurement crosses a threshold; a requirement is added; the deployment changes, from one process to several or from memory to a database; or a failure becomes costly. The [production-boundary habit](/java-lld/crash-recovery-and-partial-failure-in-lld/) is the same idea at the largest scale.

## Ten prompts

These ten prompts come from the case studios, which discuss each at greater length. Write your own four-part answer to each *before* opening the reference answer. Use one or two sentences per part. The reference answers are one defensible position, not the only one, and they follow the reasoning of the studios they come from.

**Prompt 1.** Per-resource lock or a global lock, as in [booking and holds](/java-lld/case-booking-and-holds/)?

<details class="tradeoff-answer">
<summary>Reference answer</summary>

**Option.** One lock per resource. **Constraint.** Every operation touches exactly one resource and many resources are unrelated, so there is no lock ordering to manage. **Consequence.** Unrelated resources proceed in parallel at almost no complexity cost. **Reverse when.** An operation must span two resources, which forces a consistent acquisition order and removes the simplicity advantage, or the deployment is so small that a single global lock is the simpler correct choice.

</details>

**Prompt 2.** What is safe to retry after a timeout, as in [payments and ledger](/java-lld/case-payments-and-ledger/)?

<details class="tradeoff-answer">
<summary>Reference answer</summary>

**Option.** Retry reads, and retry writes only with a stable token that the other side deduplicates, recorded before sending. **Constraint.** After a timeout the outcome is unknown: the request may never have arrived or may have succeeded with the reply lost. **Consequence.** The duplicate effect is prevented only if the receiver actually enforces the token; a retry with a fresh identifier can double the effect.[^stripe] **Reverse when.** The receiver offers no deduplication, in which case the sender should look up the outcome first instead of retrying blindly.

</details>

**Prompt 3.** Ledger entries or a mutable balance?

<details class="tradeoff-answer">
<summary>Reference answer</summary>

**Option.** Append-only balanced entries, with balances derived. **Constraint.** Money must be auditable, and a retried update must not apply twice. **Consequence.** Reads cost more, which is addressed by derived or snapshot balances, not by giving up the entries. **Reverse when.** The figure is a non-audited counter whose history has no value, such as a display metric, where a single number is enough.

</details>

**Prompt 4.** Pessimistic locks or an optimistic version number, as in [inventory reservations](/java-lld/case-inventory-reservations/)?

<details class="tradeoff-answer">
<summary>Reference answer</summary>

**Option.** Pessimistic locks. **Constraint.** Each critical section is a few in-memory integer operations, so the lock is held for nanoseconds and there is no retry loop to bound. **Consequence.** Simplicity now, and a design that would stall if the section grew. **Reverse when.** The work between read and write becomes long or would span a network or database round trip, when a version number and a conditional update, as in the [conditional updates lesson](/java-lld/conditional-updates-versioning-and-locks/), fit better.

</details>

**Prompt 5.** Should a request that is short on one line reserve the lines it can?

<details class="tradeoff-answer">
<summary>Reference answer</summary>

**Option.** All or nothing. **Constraint.** A retry of a half-fulfilled request is ambiguous, and the caller should not have to decide which items to keep. **Consequence.** A simple contract (the whole bundle is held, or nothing changed) at the price of refusing a request that could have been partly served. **Reverse when.** The product explicitly wants partial fulfilment, which should become a separate operation with its own result type that reports what was reserved.

</details>

**Prompt 6.** Why not use a read-write lock so cache hits proceed in parallel, as in the [in-memory cache](/java-lld/case-in-memory-cache/)?

<details class="tradeoff-answer">
<summary>Reference answer</summary>

**Option.** One lock around the access-ordered structure. **Constraint.** A hit changes the recency order, so a "read" is really a write and two threads under a shared read lock would race on the list. **Consequence.** Hits serialize, which costs little while the critical section is a few map operations. **Reverse when.** Profiling shows contention, at which point serve reads from a concurrent map and record accesses in a buffer replayed under a lock, accepting an approximate recency order.

</details>

**Prompt 7.** Why fail closed when the table is full, as in the [rate limiter](/java-lld/case-rate-limiter/)?

<details class="tradeoff-answer">
<summary>Reference answer</summary>

**Option.** Refuse requests from keys that cannot be tracked. **Constraint.** A flood of distinct active keys is when an attacker or a bug is generating load, and admitting untracked keys is an unbounded bypass. **Consequence.** The memory bound and the backend are protected, and a legitimate new caller may be refused during the flood. **Reverse when.** The endpoint is low-risk and read-only, where availability matters more than abuse control; then fail open, with a metric so the choice is visible.

</details>

**Prompt 8.** Should fixed-rate catch up after a stall or skip the missed triggers, as in the [job scheduler](/java-lld/case-job-scheduler/)?

<details class="tradeoff-answer">
<summary>Reference answer</summary>

**Option.** Catch up, following the documented fixed-rate contract. **Constraint.** The job accumulates something, such as a batch flush or a sample, so the count of runs matters. **Consequence.** After a long pause the job fires a burst of back-to-back runs that may overload what it touches. **Reverse when.** The job only cares about the latest state, such as a cache refresh, in which case skip the missed triggers or use a fixed delay, which avoids the question.

</details>

**Prompt 9.** Why a greedy settlement plan instead of the minimum number of transfers, as in [expense splitting](/java-lld/case-expense-splitting/)?

<details class="tradeoff-answer">
<summary>Reference answer</summary>

**Option.** A greedy, deterministic plan. **Constraint.** Finding the true minimum means searching for subsets of members whose balances sum to zero, which grows exponentially with group size, while the greedy plan is cheap and always zeroes everyone. **Consequence.** At most one fewer transfer than the number of people, not necessarily the fewest, so the claim tested is the weaker one. **Reverse when.** The product needs minimal transfers for small groups, where a size-limited exhaustive search is affordable.

</details>

**Prompt 10.** At-least-once or at-most-once delivery, as in [notification dispatch](/java-lld/case-notification-dispatch/)?

<details class="tradeoff-answer">
<summary>Reference answer</summary>

**Option.** At least once: retry, with a stable idempotency key per notification and channel. **Constraint.** A lost notification is worse than a repeated one for the messages in scope, and a lost reply cannot be told apart from a lost request. **Consequence.** Occasional duplicates, which the key removes only where the provider honors it. **Reverse when.** A duplicate is costly or annoying and a miss is harmless, as with a bulk marketing send, when at most once without retry fits; and when notifications must survive a restart, move the intent to a durable outbox.

</details>

## A catalogue of sixteen failure modes

A failure log needs a fixed vocabulary, or "I was disorganised" will appear in every entry and mean nothing. `FailureMode` lists sixteen specific, observable mistakes, each tied to one of the seven rubric dimensions in `Dimension`. The grouping is what lets a log point at a dimension to practise.

| Dimension | Failure mode | What you would see in the recording |
| --- | --- | --- |
| Requirements | `NO_NON_GOALS` | Scope stated with no boundary; extras creep in later |
| Requirements | `CODED_BEFORE_CLARIFYING` | Typing began before requirements and assumptions were agreed |
| Model (critical) | `INVARIANT_WITHOUT_OWNER` | An invariant is named but no type or method enforces it |
| Model (critical) | `ANEMIC_MODEL` | Entities hold data; one service holds every rule |
| API | `VAGUE_FAILURE_CONTRACT` | No statement of what happens on bad input or a taken resource |
| Code (critical) | `LEAKED_MUTABLE_STATE` | A getter or constructor shares a mutable collection |
| Code (critical) | `BROKEN_EQUALS_HASHCODE` | Equality and hashing disagree or use mutable fields |
| Code (critical) | `MONEY_AS_DOUBLE` | Currency held in floating point |
| Code (critical) | `WALL_CLOCK_IN_LOGIC` | Logic reads the system clock directly and cannot be tested |
| Code (critical) | `SWALLOWED_FAILURE` | An exception is caught and a success-shaped result returned |
| Concurrency (critical) | `CHECK_THEN_ACT` | A check and its action are separate, unguarded steps |
| Concurrency (critical) | `GUARD_NOT_NAMED` | Locks appear but the data each guards is never stated |
| Testing | `UNTESTED_INTERLEAVING` | Concurrency claimed correct, no forced-interleaving test |
| Testing | `HAPPY_PATH_ONLY_TESTS` | Invariants and illegal transitions untested |
| Trade-offs | `PATTERN_WITHOUT_CHANGE_AXIS` | A pattern applied with no named axis of change |
| Trade-offs | `SILENT_PRODUCTION_BOUNDARY` | Never says what changes with a database or several nodes |

Choose the *most specific* mode that fits. "Swallowed failure" is more useful than "bad error handling", because it tells you which habit to change. If two apply, log both. If none applies, that is information too: add a note and consider whether the catalogue is missing a case, but resist inventing a seventeenth mode after every mock.

Many of these have a home elsewhere in the course. `LEAKED_MUTABLE_STATE` and `BROKEN_EQUALS_HASHCODE` are the subject of [encapsulation and defensive copies](/java-lld/encapsulation-immutability-and-defensive-copies/) and [identity, equality and hashCode](/java-lld/identity-equality-and-hashcode/). `CHECK_THEN_ACT` is covered by [race conditions](/java-lld/race-conditions-check-then-act-and-read-modify-write/), and `UNTESTED_INTERLEAVING` by [testing concurrent code honestly](/java-lld/testing-concurrent-code-honestly/). Use that map when the log tells you what to practise.

## The failure log

`FailureLog` records, per mock, the set of modes that appeared. The unit is the mock, not the occurrence: a mode seen five times in one run counts once for that run, because what you want to learn is how many *different attempts* it spoiled.

```java
FailureLog log = new FailureLog()
        .record("mock-1", FailureMode.CHECK_THEN_ACT, FailureMode.NO_NON_GOALS, FailureMode.MONEY_AS_DOUBLE)
        .record("mock-2", FailureMode.CHECK_THEN_ACT, FailureMode.GUARD_NOT_NAMED)
        .record("mock-3", FailureMode.CHECK_THEN_ACT, FailureMode.GUARD_NOT_NAMED, FailureMode.NO_NON_GOALS);
```

Two queries do the work. `recurring(minMocks)` returns the modes seen in at least that many different mocks, most frequent first, with ties in catalogue order. `practiseNext(minMocks)` takes those recurring modes, counts them per dimension and returns the dimension with the most, and it throws `IllegalStateException` when nothing recurs, because "practise what?" has no answer without evidence. On the log above, the test asserts:

| Query | Result |
| --- | --- |
| `recurring(2)` | `CHECK_THEN_ACT`, `NO_NON_GOALS`, `GUARD_NOT_NAMED` |
| `recurring(3)` | `CHECK_THEN_ACT` |
| `practiseNext(2)` | `CONCURRENCY` |

Read the example the way a coach would. `MONEY_AS_DOUBLE` happened once and does not recur, yet it is a fatal fault in the rubric, so a single occurrence matters regardless of the threshold: treat any mode that triggers a fatal fault as recurring, and run `recurring(1)` to see everything once. `CHECK_THEN_ACT` appears in all three mocks and is the headline. Two of the three recurring modes belong to the concurrency dimension, which is why `practiseNext(2)` returns it, and the fix is specific: name the guard when you draw the shared state, and add a forced-interleaving test. The ties are decided inside the implementation, so when two dimensions have the same number of recurring modes do not rely on which one comes back; choose by the severity of the modes instead.

## The transcript review loop

1. **Re-listen, do not re-remember.** Play the recording at the pace of speech and stop at each rubric loss. Memory edits out the hesitations.
2. **Tag each loss with one catalogue mode.** Quote the minute and the sentence. "Minute 31: `balance` is a `double`" is evidence. "Money was weak" is not.
3. **Record the modes against the mock.** Give each mock an id that includes the date and prompt, so a later reader can find the recording.
4. **After two or more mocks, ask which modes recur.** Use `recurring(2)` as the default, `recurring(1)` for fatal faults, and `practiseNext(2)` for the dimension.
5. **Practise one dimension, then re-mock.** A drill, such as three trade-off answers in four parts or two forced-interleaving tests, and then a new mock on a different prompt. The loop closes only when the same mode fails to recur.

## A failure trace: the vague answer

A candidate chooses a `ConcurrentHashMap` for a seat table. Asked why, they answer: "It is thread-safe."

1. The option is "a concurrent map", which is stated.
2. The constraint is missing. Thread safety is a property of the class, not a fact about this problem.
3. The consequence is missing. The listener cannot tell whether the candidate knows that individual operations being safe does not make a check-then-put safe, and that is precisely the mistake in the `CHECK_THEN_ACT` entry.
4. No reversal condition was given.

Put through `TradeoffAnswer`, this is three missing parts. The log entry for the mock is `CHECK_THEN_ACT` if the code later does `containsKey` then `put`, and `GUARD_NOT_NAMED` if no one said what the map guards. A four-part replacement is: "A concurrent map with `putIfAbsent` for the claim (option), because many callers claim different seats and one claim must be atomic (constraint); I accept that compound actions over two structures still need a lock (consequence); and if a hold must update the map and an audit list together I would use one lock around both (reversal)." That answer is about a minute long and addresses all four.

## Edge cases and trade-offs

- **Fewer than three mocks.** With one mock, `recurring(2)` is empty and `practiseNext(2)` throws. Log anyway; use `recurring(1)` as a first look, and do not infer a pattern from one run.
- **A prompt with no real trade-off.** Say so, briefly: "There is one reasonable choice here, because..." An invented dilemma sounds worse than an honest one.
- **Two options with equal cost.** Name the tiebreaker, such as simplicity or testability. The tiebreaker is the constraint.
- **Over-fitting the log.** The log shows what *you* do under time pressure, not the quality of the prompts. If a mode recurs only on one kind of prompt, say so in your notes before drawing a general conclusion.

| Decision | Chosen here | Alternative | Deciding fact |
| --- | --- | --- | --- |
| Unit of the log | The mock | Each occurrence | You want to know how many attempts a mode spoiled |
| Vocabulary | Sixteen fixed modes | Free text | Free text cannot be counted |
| Threshold | At least two mocks, one for fatal faults | Always three | Three mocks is the readiness minimum, so two is a usable signal |
| Reversal rule | Must name something that changes | Any non-empty text | "Throughput" repeated is not a reversal |

## Exercise: ten answers and a failure log

Part 1. Write a four-part answer for each of the ten prompts above, on paper, before opening any reference answer. Then compare. For each prompt, mark which of your parts differ from the reference and whether the difference is a disagreement or an omission.

Part 2. Run three timed mocks as described in [the timed mock protocol](/java-lld/timed-mock-protocol-and-time-budgets/), each on a different studio prompt, on different days. After each, review the recording and log the failure modes.

Acceptance criteria:

- Ten written answers, each with all four parts and a reversal condition that names something that changes. Check each one against `TradeoffAnswer.missingParts()` in a scratch test, or by hand against the rules above.
- No reversal condition that restates its constraint, and at least four that name a measurable threshold or a new requirement.
- Three mock ids, each with the modes tagged and, for each tag, the minute and the quoted sentence.
- The output of `recurring(2)` and `recurring(1)` written out, and the result of `practiseNext(2)`, or a sentence on why nothing recurred.
- A one-paragraph plan: the dimension to practise, the drill, and the observation in the next mock that would show the mode is gone.

<details class="knowledge-check">
<summary>Why does the failure log count the number of mocks a mode appears in instead of the number of times it appears, and why is a single `MONEY_AS_DOUBLE` still worth acting on?</summary>

The log is looking for habits, and a habit shows up as the same mistake spoiling several separate attempts. If one mode appears six times in one mock, that is one bad attempt, and counting occurrences would let a single sloppy run outweigh two clean ones. Counting mocks answers "how often does this cost me?" Fatal faults are different because the rubric caps the whole score at 14 when they occur, so one occurrence of money in a `double` has already cost the mock regardless of how rarely it recurs. That is why the review uses `recurring(2)` to find habits, `recurring(1)` to see every single occurrence, and reads fatal faults separately from the recurrence count.

</details>

**Takeaway:** answer each trade-off with option, constraint, consequence and a reversal condition that names something that would change. Tag every rubric loss with one of sixteen specific failure modes, log them per mock, and let the modes that recur across mocks, not the memorable slips, choose what you practise next.

Evidence: source in [TradeoffAnswer.java](/examples/java-lld/src/main/java/lld/m14/tradeoffpromptsandfailurereview/TradeoffAnswer.java), [FailureMode.java](/examples/java-lld/src/main/java/lld/m14/tradeoffpromptsandfailurereview/FailureMode.java) and [FailureLog.java](/examples/java-lld/src/main/java/lld/m14/tradeoffpromptsandfailurereview/FailureLog.java); tests in [TradeoffPromptsAndFailureReviewTest.java](/examples/java-lld/src/test/java/lld/m14/tradeoffpromptsandfailurereview/TradeoffPromptsAndFailureReviewTest.java). Run `mvn -Dtest='lld.m14.tradeoffpromptsandfailurereview.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 13 invocations, 0 failures. Two of those test the answer shape and the log; the other eleven exercise the flawed design reviewed in the [readiness lesson](/java-lld/readiness-gates-and-the-senior-principal-bar/) and are deliberately not discussed here. The ten reference answers restate reasoning in the linked studios; they are the author's own and have not been independently reviewed.

## References

[^stripe]: Stripe, API Reference, [Idempotent requests](https://docs.stripe.com/api/idempotent_requests): a client generates an idempotency key that the server uses to recognise subsequent retries of the same request, so that after a connection error the request can be repeated without creating a second object or performing the update twice; keys should be unique with enough entropy to avoid collisions.
