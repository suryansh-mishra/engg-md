---
title: "Readiness gates and the senior/principal bar"
subtitle: "Seven gates, G1 to G7, each with a task you can run, a pass rule that is checked by code, and the evidence you must keep. This lesson gives you the actual G1 questions, the G3 snippets, the G4 scenarios, the seeded-defect review for G7 and the difference between passing and being senior."
description: "The Java LLD readiness gates G1 to G7: twelve trap questions with a tested key, the G2 and G5 criteria, six G3 snippets, eight G4 scenarios with a hidden key, the G6 mock procedure with held-out prompts, a G7 review of a design with seven seeded defects and a hidden ranked solution, and what separates the senior and principal bar from a pass."
readingTime: "34 min"
---

A course can be finished without anything having been learned. Reading a lesson feels like understanding, because the explanation is clear while it is in front of you, and the feeling fades the moment the page is gone. A gate is the opposite of reading: a task with a pass rule that you do alone, with the page closed, and that you can fail. This lesson collects the seven gates of the Java LLD course in one place, so that "am I ready?" has an answer that does not depend on how confident you feel.

Two kinds of evidence sit behind each gate. Where a gate can be reduced to numbers, `GateEvaluator` encodes the pass rule as code and reports *every* unmet condition, not only the first, so a failing result shows the whole gap. Where a gate depends on judgement, such as whether a diagnosis is correct, the lesson says who judges and by what criteria. Keep the two apart in your mind. The evaluator checks that you did the things; it cannot check that you did them well. That is the job of the rubric and of a second scorer.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/readiness-gates-and-the-senior-principal-bar.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/readiness-gates-and-the-senior-principal-bar.svg" width="960" height="540" loading="lazy" alt="A ladder of seven gates. G1 after the foundations: a 30 minute build and ten of twelve traps. G2 after modelling: an unseen prompt with three non-goals, six enforced invariants and six contract tests. G3 after the memory model: five of six snippets diagnosed. G4 after the boundary lessons: seven of eight guarantors named. G5 after the studios: four timed studios with a mean of at least 3.0. G6 mocks: three mocks on different days with two passes. G7 optional: a review of seven seeded defects, five found and ranked, and a mock mean of 3.3. A side panel contrasts the pass bar with the senior and principal bar." /></a>
  <figcaption>Figure 1. The seven gates in order, with the pass rule of each, and what the optional senior bar adds.</figcaption>
</figure>

## The seven gates at a glance

| Gate | Taken after | Task | Pass rule (as `GateEvaluator` checks it) |
| --- | --- | --- | --- |
| G1 | Foundations | A 30-minute build, plus 12 trap questions | Build green and at least 10 of 12 correct |
| G2 | Modelling | An unseen non-studio prompt, 30 minutes | At least 3 non-goals, 6 invariants each with an enforcer, a state diagram, an API of at most 8 methods, 6 passing contract tests, and requirements, model and API each scored 3 or more |
| G3 | The memory model and concurrency | Six broken snippets, 10 minutes each | At least 5 of 6 diagnosed completely, and 2 deterministic fail-before, pass-after tests |
| G4 | Boundaries | Eight scenarios | At least 7 of 8 name the correct guarantor, and one in-memory design amended to a versioned write |
| G5 | The studios | Four timed studios of 60 minutes | Mean at least 3.0, no dimension below 2, core tests green at minute 60 in at least 3 |
| G6 | The mock phase | Three 45-minute mocks | Three different days within three weeks, three different prompts, at least 2 passes, overall mean at least 3.0, no fatal fault |
| G7 | Optional | Review of a flawed design, a mock and a note | At least 5 of 7 defects found and ranked, a mock mean of at least 3.3, at least 3 non-obvious failure modes, an evolution plan |

The gates are meant to be taken in order, and a failed gate is a reason to revisit the lessons before it, not a reason to retake it the next morning. A retake with the same material in your head measures memory of the questions.

## Rules that apply to every gate

1. **Closed book.** Notes on a page are allowed where a gate says so; the lesson text is not. The point is retrieval.
2. **Write down the evidence.** A pass without an artifact is a feeling. Keep the code, the diagram, the scorecard or the recording.
3. **A second scorer where judgement is involved.** G2, G5, G6 and G7 rely on the rubric. Score first alone, then have someone else score the same artifact without seeing your marks, and settle differences by quoting the rubric text. If nobody is available, score twice, a day apart.
4. **Fatal faults stay fatal.** The rubric caps the total at 14 for code that does not compile at time, for no stated invariants, for shared state with no acknowledgement and for money in a `double`. Treat a fatal fault as a failed attempt at any gate. The G6 evaluator rejects one explicitly; the others see it only through the capped total, so the habit has to be yours.

## G1: build and twelve traps

The build is a 30-minute task: an immutable value class, a sealed hierarchy with an exhaustive `switch`, a generic container, and your own tests, all compiling and green. The twelve trap questions are small experiments. Each has a method in `G1Traps` that runs the experiment and returns what actually happens, and the test `g1TrapAnswersMatchTheLessonKey` asserts every answer below, so the key is executed rather than asserted from memory.

Predict first. Write your twelve answers down, then open the key.

1. A `List<Integer>` containing 1 is added to a `HashSet`, and then the list is changed by adding 2. Does `set.contains(list)` find it, and how many entries does the set hold?
2. Is the runtime class of an `ArrayList<String>` the same object as that of an `ArrayList<Integer>`?
3. With `int[] b = a;` and then `b[0] = 9`, what is `a[0]` if it was `{1, 2}`?
4. A `PriorityQueue<Integer>` is built from 5, 1 and 4. In what order does repeated `poll()` return them?
5. A `TreeSet` compares strings ignoring case; a `HashSet` uses `equals`. After adding `"A"` and `"a"` to each, what are the sizes?
6. Two `Integer` variables are both autoboxed from 127. Is `==` true?
7. On a list `[10, 20, 30]`, `list.remove(1)` runs. What remains? Then `list.remove(Integer.valueOf(10))` runs. What remains?
8. Is `0.1 + 0.2 == 0.3`?
9. A method contains `try { return 1; } finally { return 2; }`. What does the caller receive?
10. What is `Math.abs(Integer.MIN_VALUE)`?
11. A record has one `int[]` component. Are two records over arrays with equal contents equal?
12. A list is wrapped with `Collections.unmodifiableList`, and the same list is copied with `List.copyOf`. The original then grows by one. How large are the view and the copy?

<details>
<summary>G1 answer key, with the reason for each</summary>

1. `contains=false,size=1`. The set filed the element under its old hash, and the changed list now hashes elsewhere. The entry is still there but unreachable by lookup. See [hash tables and mutable keys](/java-lld/hash-tables-and-mutable-keys/).
2. `true`. Generics are erased at run time, so both are plain `ArrayList`.
3. `9`. Both names refer to one array.
4. `[1, 4, 5]`. `poll` removes the smallest element each time. The order of *iteration* over a priority queue is unspecified, and the class documentation says so.[^pq]
5. `tree=1,hash=2`. The tree set treats the strings as equal under its comparator, so the second add is a no-op. This is the behaviour of an ordering that disagrees with `equals`, and it is documented.[^treeset]
6. `true`. `Integer.valueOf` caches the values from -128 to 127, and boxing uses it. Outside that range the answer is not guaranteed.[^integer]
7. `[10, 30]` and then `[30]`. `remove(int)` removes by index, and `remove(Object)` by value, and the literal `1` selects the first.
8. `false`. Neither 0.1 nor 0.2 has an exact binary representation, and their sum is not the double nearest 0.3. It is the reason money is held in whole minor units.
9. `2`. A `return` in `finally` replaces the earlier return, which is why such code is flagged.
10. `Integer.MIN_VALUE`, which is negative. The absolute value of the most negative `int` does not fit in an `int`, and `Math.abs` returns the argument unchanged. `Math.absExact` throws instead.[^abs]
11. `false`. A record's `equals` compares components with `Objects.equals`, and arrays use identity equality.[^record]
12. `view=2,snapshot=1`. The unmodifiable list is a read-only *view* of the original, and `List.copyOf` is a snapshot.

Scoring: 10 or more correct, with the *reason* for each, passes. If you got an answer right for the wrong reason, count it wrong. The reasons are the transferable part, because the next trap will not be one of these twelve.

</details>

To pass G1, call `GateEvaluator.g1(buildGreen, correctOfTwelve)`. It fails with "the 30-minute build is not green" or "only 8 of 12 trap questions correct, need 10", and it can report both at once.

## G2: an unseen prompt in 30 minutes

G2 tests the first half of every design conversation: scope, model and API. You are handed a prompt that is *not* one of the studios and produce, in 30 minutes, written scope with at least three non-goals, at least six invariants each tied to the type or method that enforces it, a state diagram, an API of at most eight methods, and at least six contract tests that pass. Then the artifact is scored on the rubric, and requirements, model and API must each reach 3.

The evaluator takes the pieces as separate arguments: the non-goal count, a map from each invariant to its enforcer, whether a state diagram exists, the number of API methods, the number of passing contract tests and a `Scorecard`. An invariant with a blank enforcer does not count, which is the whole point: "the balance never goes negative" with no owner is `INVARIANT_WITHOUT_OWNER` in the [failure catalogue](/java-lld/tradeoff-prompts-and-failure-review/), not an invariant.

A useful self-check before you score: for each invariant, point at one line of code that would have to change if the invariant were dropped. If you cannot, nothing enforces it.

## G3: six snippets

G3 gives you six small broken programs. For each, in at most ten minutes, you name the defect class, either a data race or a race condition, give the reason with a reference to the language specification or an API contract, write the fix, and name the happens-before edge that makes the fix work. For at least two of them you also write a deterministic test that fails before the fix and passes after it. The distinction matters: a *data race* is conflicting accesses to a variable with no happens-before ordering between them, as the Java language specification defines it, and a *race condition* is a logical error that depends on timing even when each access is individually synchronised.[^jls]

The six snippets are real classes in `G3Snippets`. Read the broken form without the answer and diagnose it before reading on.

| # | Broken form | What to find | Executed in a test? |
| --- | --- | --- | --- |
| 1 | `BrokenClaim`: `if (!claimed) { gap.pause(); claimed = true; return true; }` | A check and an act that can interleave | Yes: `s1_brokenClaimLetsBothCallersWinAndTheSynchronizedClaimLetsOne` |
| 2 | `BrokenCounter`: read the value, pause, write read plus one | A lost update | Yes: `s2_…` |
| 3 | A non-final field assigned in a constructor and published through a plain static field | Unsafe publication | No: the broken form is not run; a comment describes it, and the class shows only the final-field fix |
| 4 | A `boolean` stop flag read in a loop with no synchronisation | A missing volatile | The fixed worker only: `s4_aVolatileStopFlagEndsTheWorkerLoop` |
| 5 | `brokenTransfer`: lock `from`, then `to` | A lock-order cycle | Yes: `s5_…` |
| 6 | `BrokenWordCount`: `get`, then `put` on a `ConcurrentHashMap` | A compound action over a safe map | Yes: `s6_…` |

The `Gap` is how the races become repeatable. It is a hook placed between the read and the write; the test installs `Gap.rendezvous(millis)`, which holds two threads at that point on a `CyclicBarrier`, and production code uses `Gap.NONE`. Both threads are forced into the window instead of hoping the scheduler lands there, so the broken form fails every time. For the fixed forms the rendezvous cannot complete, because the lock keeps the second thread outside, and the barrier times out after the allowed wait and lets it continue.

```java
public static final class BrokenWordCount {
    private final Map<String, Integer> counts = new ConcurrentHashMap<>();
    // ...
    public void add(String word) {
        Integer current = counts.get(word);
        gap.pause();
        counts.put(word, current == null ? 1 : current + 1);
    }
}
```

Every individual call here is thread-safe. The defect is that `get` and `put` are two steps, so two threads can both read 0 and both write 1. The fix `counts.merge(word, 1, Integer::sum)` is one atomic operation: the `merge` documentation says the entire invocation is performed atomically, and that the remapping function should be short and simple because other updates to the same map may be blocked while it runs.[^merge] The edge is the one inside the map's own synchronisation. You are expected to name a *specific* edge, such as "unlock of the monitor happens-before every later lock of the same monitor" for snippet 1, or "a write to a volatile field happens-before every later read of that field" for snippet 4, both of which are stated in the memory-model chapter of the specification.[^jls] "It is thread safe" names no edge and earns nothing.

Two honest limits apply to snippets 3 and 4. A stale read of a non-final field, or a loop that never sees a non-volatile flag, depends on the compiler and the hardware, and no portable test can force it. The tests therefore show only the fix for snippet 4, and nothing at all for snippet 3. For those two, your diagnosis must lean on the written guarantee: the specification says that a thread that can only see a reference to an object after the object is completely initialised sees correctly initialised values of its final fields.[^jls] That is a *reason*, not an *experiment*, and the gate accepts it as one.

G3 is checked with `GateEvaluator.g3(diagnoses, deterministicTests)`. A `Diagnosis` counts only if its class is exactly `DATA_RACE` or `RACE_CONDITION` and its reason, fix and happens-before edge are all non-blank. This is a shape check: the code verifies completeness, and a correct diagnosis is judged by a second reader. Related lessons: [race conditions](/java-lld/race-conditions-check-then-act-and-read-modify-write/), [volatile, final fields and safe publication](/java-lld/volatile-final-fields-and-safe-publication/), [concurrent collections and compound actions](/java-lld/concurrent-collections-and-compound-actions/), [locks, conditions and lock ordering](/java-lld/locks-conditions-and-lock-ordering/) and [testing concurrent code honestly](/java-lld/testing-concurrent-code-honestly/).

## G4: who guarantees it?

G4 is about knowing where a guarantee comes from. For each scenario, name the guarantor: a **Java lock** (or an atomic operation), a **database constraint or conditional update**, an **idempotency key**, or **none**, meaning that nothing in the design protects it. The eight scenarios below are written for this lesson. They describe situations and do not correspond to code in the course examples, so there is nothing to run: the check is your reasoning and the key.

1. Two request threads in one JVM both try to claim the last seat in an in-memory map.
2. A coupon may be redeemed once per customer, but the service runs as two instances, each with its own in-memory set of used codes.
3. A client times out waiting for a payment response and sends the same request again.
4. The JVM is killed after an in-memory debit of account A and before the in-memory credit of account B.
5. Two administrators open the same profile form, edit different fields and save, and the second save overwrites the first.
6. A queue redelivers a "send receipt" message because the consumer crashed after sending but before acknowledging.
7. A background sweeper and a request handler in the same JVM both modify a list of holds.
8. Two instances both wake at 02:00 to run a nightly job that must run once.

<details>
<summary>G4 scenario key</summary>

1. **Java lock.** Everything is inside one process, so a lock or an atomic map operation on the claim is enough.
2. **Database constraint.** Each instance has a different copy of the set, so no Java lock can see the other's state. A unique key over customer and coupon in a shared store is the arbiter.
3. **Idempotency key.** The sender cannot know whether the first attempt happened, and it needs the receiver to recognise the retry. This depends on the receiver actually deduplicating; the retry with a fresh key repeats the effect.[^stripe] See [dedupe, outbox and side effects](/java-lld/dedupe-outbox-and-side-effects/).
4. **None.** Two in-memory objects have no atomicity across a crash, and a lock does not survive the process. What is needed is not a guarantor you have, but a design change: one durable transaction. See [crash recovery and partial failure](/java-lld/crash-recovery-and-partial-failure-in-lld/).
5. **Conditional update.** A version column and `UPDATE … WHERE version = ?` makes the second save fail visibly instead of silently overwriting. See [conditional updates, versioning and locks](/java-lld/conditional-updates-versioning-and-locks/).
6. **Idempotency key.** The consumer records the message id with the effect and skips a repeat. Note that "sent, then crashed before recording" can still repeat the send unless the send itself honours the key, which is the at-least-once trade-off.
7. **Java lock.** Same process, same list; one lock that both paths take.
8. **Conditional update.** The instances need one arbiter outside both: a row or a lease that exactly one instance can update. A Java lock in each instance cannot elect a winner between two processes.

Scoring: 7 or more correct passes. Count a scenario right only if you name the guarantor *and* say why the other three do not apply.

</details>

The second part of G4 is the amendment. Take one in-memory design you built earlier, for instance the booking claim from [the booking studio](/java-lld/case-booking-and-holds/), and amend it so that the state change is a versioned write: a stored `version` is read with the row, the update names the version it read, and a result of zero changed rows is reported to the caller as "someone else changed this first", never retried silently. The acceptance criteria are that the amended design shows the read, the conditional write, the zero-rows path and the decision of who retries, with the boundary between the in-process lock and the stored version drawn. You write this as a design sketch; there is no code for it in the course examples, and the course does not run a database. Evidence for G4 is therefore your written key and your written amendment, and a second reader.

`GateEvaluator.g4(correctGuarantors, versionedWriteAmendment)` fails with "only 6 of 8 guarantors correct, need 7" or "no in-memory design amended to a versioned write".

## G5: four studios

G5 asks for four 60-minute studios: one from the concurrency studios, one from each of the two groups of case studios in the plan, and a free choice. The pass rule is statistical on purpose: a mean of at least 3.0 across the four, no dimension below 2 in any of them, and core tests green at minute 60 in at least three. A single great studio and three scrapes would average out to a pass under the first rule alone, which is why the floor and the green-tests rule exist.

`g5` takes exactly four `StudioRun` records, each a scorecard and a flag for green tests at minute 60. The mean is compared with integers (`total * 10 < 30 * dimensions * runs`), because comparing a floating-point mean to 3.0 can give a different answer from the exact fraction. It uses the *effective* total, so a fatal fault, which caps the total at 14, is already priced in. The [timed mock protocol](/java-lld/timed-mock-protocol-and-time-budgets/) is the minute-by-minute plan to follow in each, and the [whiteboard lesson](/java-lld/whiteboard-diagrams-and-narration/) covers the communication half.

## G6: three mocks, held-out prompts

G6 is the dress rehearsal: three 45-minute mocks, on three different days within three weeks, each on a different prompt that you have not seen. Passing means at least two of the three meet the pass criteria of the rubric, the overall mean is at least 3.0 and none has a fatal fault.

`PromptBank` holds eight held-out prompts, each with at least six assessor criteria. This lesson deliberately does not list the prompts or the criteria, and neither should you if you are going to take G6: reading a prompt and its criteria, and then "solving" it, turns a measurement into rehearsal. What the lesson describes is the *shape*. A criterion is an assessable statement about the artifact, such as "the design states who owns an invariant", worded so that a second scorer can mark it yes or no. The assessor, not the candidate, opens `PromptBank.java`.

`PromptBank.draw(seed, count, alreadyUsed)` selects prompts reproducibly. It shuffles the bank with a generator seeded by `seed` and returns the first `count` that are not in `alreadyUsed`; the same seed gives the same draw, which lets an assessor reproduce a candidate's prompt list, and it throws if too few prompts remain rather than repeating one. The test `drawIsReproducibleAndNeverRepeatsAUsedPrompt` covers both behaviours. A reproducible draw is a design decision with a trade-off: it is auditable and fair, and it is also guessable if the seed is known, so the assessor keeps the seed private.

Failures are the useful output. After each mock, log the failure modes as described in [trade-off prompts and failure review](/java-lld/tradeoff-prompts-and-failure-review/), because three mocks is also exactly the number at which `recurring(2)` begins to mean something. `g6` returns "mocks must be on three different days", "a prompt was repeated", "mocks span more than three weeks", "only 1 of 3 mocks met the pass criteria, need 2", "overall mean below 3.0" and "fatal fault in the mock on <date>" as applicable.

## G7: the senior and principal bar

G7 is optional, and it is where the scoring changes character. Up to G6 the question is whether you can design a sound system. At the senior and principal bar the question is whether you can find what is wrong with a design you did not write, say what happens when it leaves the process, and explain how it would change without breaking its callers. The tasks are a review of a flawed design in 15 minutes, one mock with a mean of at least 3.3, and a written note that names at least three non-obvious failure modes and an API-evolution plan.

The rubric's senior level asks for a total of at least 24 *and* an unprompted production-boundary statement. "Unprompted" is what distinguishes it: a candidate who is asked "what changes with a database?" and answers well has shown knowledge, and a candidate who says it first has shown judgement. The [production-boundary habit](/java-lld/crash-recovery-and-partial-failure-in-lld/) is also what the `SILENT_PRODUCTION_BOUNDARY` failure mode names when it is missing.

### The review exercise: `FlawedSeatHolds`

The design under review is `FlawedSeatHolds`, a venue that holds a seat for a limited time and confirms the hold by taking payment. Callers are several request threads. It is about eighty lines and has seven seeded defects. Read the class in the [source](/examples/java-lld/src/main/java/lld/m14/tradeoffpromptsandfailurereview/flawed/FlawedSeatHolds.java) with a 15-minute timer, write down every defect you find, then rank them by the harm they cause, with a reason for each rank. Do not open the test file yet: each defect has a test named `defect1_…` to `defect7_…` that demonstrates it, and reading those first would turn the review into a lookup. Keep notes on anything you find that you cannot map to a seeded defect, because the exercise also asks for three non-obvious failure modes.

<details>
<summary>Seeded defects, ranked, with the test that shows each and its failure mode</summary>

A ranking is a judgement, and a different defensible order with a stated reason is fine. This one is ordered by harm to the customer or the business.

1. **Swallowed payment failure** (`defect1_swallowedPaymentFailureStillSellsTheSeat`). `confirm` catches the exception from the gateway, prints a line to standard error, marks the seat sold and returns `true`. The venue gives away seats when payment fails. This is `SWALLOWED_FAILURE`, and the repair is a result type that distinguishes a confirmed sale from a failed payment, with the seat staying held.
2. **Check-then-act on the hold** (`defect2_checkThenActLetsTwoCallersBothHoldTheSameSeat`). `hold` asks `containsKey` and then calls `put`, and the map's thread-safety does not cover the pair. A test uses a map that holds both callers at the gap and shows both receive `true`. This is `CHECK_THEN_ACT`, and the repair is one atomic claim or one lock for the whole operation.
3. **Two booleans instead of a state** (`defect3_booleanFlagsLetASoldSeatBeHeldAgainAfterTheSweep`). `held` and `sold` can both be true, and `sweepExpired` clears only `held`. After hold, confirm and an expiry sweep, a second customer can hold a *sold* seat. The seat's lifecycle is an enumeration (free, held, sold) with legal transitions owned by one class, and the failure mode is `INVARIANT_WITHOUT_OWNER`: "a sold seat is never held" is the invariant, and no code owns it.
4. **Money as `double`** (`defect4_doubleMoneyDoesNotSumTenDimesToOne`). Ten prices of 0.10 sum to 0.9999999999999999. It is `MONEY_AS_DOUBLE`, a fatal fault in the rubric, and the repair is whole minor units in a `long`. See [money, minor units and BigDecimal](/java-lld/money-minor-units-and-bigdecimal/).
5. **The wall clock** (`defect5_wallClockMeansExpiryCannotBeControlledByATest`). Expiry reads `System.currentTimeMillis()`, so a test can only control it with a negative time to live. It is `WALL_CLOCK_IN_LOGIC`, and the repair is an injected `Clock`. See [clocks as dependencies](/java-lld/clocks-as-dependencies-and-monotonic-time/).
6. **The leaked audit list** (`defect6_theGetterHandsOutTheInternalAuditList`). `auditLog()` returns the internal mutable list, so any caller can rewrite history or change it while another thread appends. It is `LEAKED_MUTABLE_STATE`, and the repair is `List.copyOf` at the boundary, which returns an unmodifiable snapshot.
7. **`equals` and `hashCode` disagree** (`defect7_equalHoldsHaveDifferentHashCodesSoHashSetsLoseThem`). `equals` compares seat and user; `hashCode` also adds the expiry time. Two equal holds therefore hash differently, which breaks the rule that equal objects must have equal hash codes, and a `HashSet` can fail to find an element that is equal to one it contains.[^hash] It is `BROKEN_EQUALS_HASHCODE`.

The corrected class is `ReviewedSeatHolds`, and four tests (`fixed_…`) show the repairs: payment failure is a `PaymentFailed` result and the seat stays held; a sold seat never returns to free and expiry needs no sleeping because the clock is injected; prices are whole cents and the audit log is a copy; and a 200-round forced race over one seat always produces exactly one winner.

**Findings the seeded list does not name** (my own reading of the source; none has a test, and I did not execute them):

- Only `holds` is a concurrent map. `seats`, `prices` and `audit` are an unsynchronised `HashMap`, `HashMap` and `ArrayList`, so concurrent callers have a data race on them, which is `GUARD_NOT_NAMED` territory. This is probably the most serious finding after the seeded ones, because its effects are unpredictable rather than a clean wrong answer.
- `confirm` never checks that the hold has expired, so a customer can pay for a hold that the sweeper has not yet collected, and a hold that has lapsed still confirms.
- `confirm` does not remove the hold, so the hold stays after the sale.
- `hold` ignores whether the seat is sold, which is the other half of defect 3.
- `sweepExpired` iterates over a copy and removes each entry in a separate step, so it can remove a hold that was replaced between the copy and the removal.
- Charging happens inside the operation. The corrected class also does this under its lock, and its Javadoc says a production version would add a *paying* state and charge outside the lock. That is the production-boundary point: a gateway call can be slow or time out with an unknown result, which an in-memory lock cannot repair.

</details>

### The written note

The second deliverable is a note of about a page. It must contain at least three failure modes that are not simply "the bug in the code", and a plan for evolving the API. A non-obvious failure mode is one that survives fixing the seven defects. For this design, candidates include a payment that times out with an unknown outcome, a process restart that loses every hold, a second instance that holds the same seat in its own memory, and a customer who confirms after expiry. The evolution plan names what you would change in the API, and in what order, so existing callers keep working: for example, adding a result type beside the boolean first, deprecating the boolean, and removing it only after callers move. See [evolving an API without breaking callers](/java-lld/evolving-an-api-without-breaking-callers/).

`GateEvaluator.g7(defectsFoundAndRanked, mockCard, nonObviousFailureModes, evolutionPlan)` requires at least 5 of 7 defects, a mock mean of at least 3.3 (compared as `effectiveTotal * 10 >= 33 * dimensions`, again in integers), at least 3 failure modes and a plan. It does not look at the quality of the note.

## One gate worksheet

Copy this table for each attempt and fill it in at the time, not afterwards.

| Field | Entry |
| --- | --- |
| Gate and date | |
| Time limit and time used | |
| Artifact kept (path, recording, scorecard) | |
| Pass-rule numbers, one per condition | |
| Second scorer and where they differed | |
| Fatal faults, if any | |
| Weakest dimension or failure mode | |
| What I will practise before the next attempt | |

## A failure trace: the green mean with a hole

A candidate completes four studios with raw totals of 27, 26, 26 and 22 out of 28. The fourth studio used `double` for money, so the rubric caps it, and its effective total is 14. The effective totals sum to 93, and the bar is 84 (3.0 times 7 dimensions times 4 studios), so the mean condition holds and the candidate believes G5 is passed. Two things say otherwise. The capped studio also has a dimension scored 0, which is below the floor of 2, and its core tests were red at minute 60, which leaves three green studios, exactly enough for that rule. `g5` therefore returns one failure, "a dimension scored below 2 in at least one studio", and the arithmetic of the mean has hidden a studio that should have been retaken. The lesson of the trace is that an average conceals a hole, and the extra rules exist to stop three good runs from covering a bad one.

## Edge cases and trade-offs

- **Retaking a gate.** A retake needs new material: a new unseen prompt for G2, new snippets for G3, a new `PromptBank` draw for G6. With the same material you measure memory.
- **Skipping a gate.** The gates are cumulative. G6 depends on G2 and G3 in the way the mocks depend on modelling and concurrency, and a G6 pass without them is likely to be luck.
- **One scorer.** Self-scoring is biased toward your intentions: you score the design in your head and not the one on the page. Scoring a day later reduces that bias but does not remove it.
- **A gate you cannot pass on a fatal fault.** Do not argue with the rubric. The four fatal faults are cheap to avoid, and the fix is a habit, not an hour of study.

| Decision | Chosen here | Alternative | Deciding fact |
| --- | --- | --- | --- |
| Pass rules as code | `GateEvaluator`, integers for means | A table in prose | Every unmet condition is reported, and the arithmetic cannot drift |
| Held-out prompts | Criteria kept by the assessor | Published with the lesson | Published prompts get rehearsed, which ends the measurement |
| G4 scenarios | Prose with a key, not code | A code harness | The guarantors live outside the JVM, which the examples do not run |
| G3 broken forms | Two are described, not executed | Forcing a stale read | A stale read depends on the compiler and hardware, and no portable test can force it |
| Seeded review | Seven tested defects | A free-form review | A known list makes the score checkable |

## Exercise: take G1 and G3, and review the design

1. Take the G1 questions closed-book and score yourself against the key. Then run `GateEvaluator.g1` in a scratch test with your result. Acceptance: a recorded count out of twelve with a one-line *reason* for each, and the evaluator's output.
2. Take the six G3 snippets, ten minutes each, writing the class, reason, fix and happens-before edge in the four-field shape of `Diagnosis`. Then write, in a scratch file of your own, a deterministic test for any two of snippets 1, 2, 5 and 6 using a rendezvous of the kind `Gap` provides, and show that it fails against the broken form and passes against the fix. Acceptance: six complete diagnoses, two tests with the before and after results, and the evaluator output.
3. Review `FlawedSeatHolds` against a 15-minute timer. Acceptance: a ranked list with a reason for each rank, at least five seeded defects found, each tied to a failure mode, and a one-page note naming at least three non-obvious failure modes and an evolution plan. Then compare with the hidden solution and record anything you ranked differently and why.

<details class="knowledge-check">
<summary>Why does the course check gate results with a code evaluator and still require a second scorer?</summary>

The evaluator and the human check different things. The evaluator is exact about the things that are countable: non-goals, invariants with an enforcer, contract tests that pass, days between mocks, and means compared as integers. It cannot tell whether a diagnosis is *correct* or a design *good*. A second scorer judges the quality, against the rubric text. If you had only the evaluator, a complete-looking but wrong diagnosis would pass; with only a scorer, the thresholds would drift and a missing day or a repeated prompt would go unnoticed. Together, the code supplies the arithmetic that must not be argued with, and the person supplies the judgement that cannot be computed.

</details>

**Takeaway:** a gate is a closed-book task with a pass rule and a kept artifact. The arithmetic of the rule is code, the quality of the work is a second scorer's judgement, and the senior and principal bar is passed by finding what is wrong in someone else's design and naming the production boundary before anyone asks.

Evidence: source in [GateEvaluator.java](/examples/java-lld/src/main/java/lld/m14/readinessgatesandtheseniorprincipalbar/GateEvaluator.java), [G1Traps.java](/examples/java-lld/src/main/java/lld/m14/readinessgatesandtheseniorprincipalbar/G1Traps.java), [G3Snippets.java](/examples/java-lld/src/main/java/lld/m14/readinessgatesandtheseniorprincipalbar/G3Snippets.java) and [PromptBank.java](/examples/java-lld/src/main/java/lld/m14/readinessgatesandtheseniorprincipalbar/PromptBank.java), plus the seeded design in [FlawedSeatHolds.java](/examples/java-lld/src/main/java/lld/m14/tradeoffpromptsandfailurereview/flawed/FlawedSeatHolds.java) and its corrected [ReviewedSeatHolds.java](/examples/java-lld/src/main/java/lld/m14/tradeoffpromptsandfailurereview/flawed/ReviewedSeatHolds.java); tests in [ReadinessGatesAndTheSeniorPrincipalBarTest.java](/examples/java-lld/src/test/java/lld/m14/readinessgatesandtheseniorprincipalbar/ReadinessGatesAndTheSeniorPrincipalBarTest.java), [G3SnippetsTest.java](/examples/java-lld/src/test/java/lld/m14/readinessgatesandtheseniorprincipalbar/G3SnippetsTest.java) and [TradeoffPromptsAndFailureReviewTest.java](/examples/java-lld/src/test/java/lld/m14/tradeoffpromptsandfailurereview/TradeoffPromptsAndFailureReviewTest.java). Run `mvn -Dtest='lld.m14.readinessgatesandtheseniorprincipalbar.*Test,lld.m14.tradeoffpromptsandfailurereview.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 28 invocations, 0 failures (15 in the readiness package and 13 in the trade-off package). The G4 scenarios, the G2 and G5 criteria and the extra review findings are not covered by any test, and the evaluator tests check thresholds, not the quality of anyone's work. This is the author's own run, not an independent review.

## References

[^pq]: Oracle, Java SE 21 API, [`PriorityQueue`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/PriorityQueue.html): the iterator is not guaranteed to traverse the elements in any particular order, the class is not synchronised, and `poll` retrieves and removes the head, the least element under the ordering.
[^treeset]: Oracle, Java SE 21 API, [`TreeSet`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/TreeSet.html): the ordering must be consistent with `equals` for the set to obey the `Set` contract; if it is not, the set's behaviour is well defined but does not obey the general contract of `Set`.
[^integer]: Oracle, Java SE 21 API, [`Integer.valueOf(int)`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Integer.html): the method caches values in the range -128 to 127, inclusive, and may cache others.
[^abs]: Oracle, Java SE 21 API, [`Math.abs(int)`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html): if the argument is equal to `Integer.MIN_VALUE`, the result is that same value, which is negative; `Math.absExact(int)` throws an `ArithmeticException` in that case.
[^record]: Oracle, Java SE 21 API, [`Record`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Record.html): the implicitly derived `equals` compares record components, using `Objects.equals` for references, so an array component is compared by identity.
[^jls]: Oracle, The Java Language Specification, Java SE 21, [Chapter 17, Threads and Locks](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html): the happens-before edges from an unlock to every later lock of the same monitor and from a write of a volatile field to every later read of it; the definition of a data race; and §17.5, which says a thread that can only see a reference to an object after the object has been completely initialised is guaranteed to see correctly initialised values of its final fields.
[^merge]: Oracle, Java SE 21 API, [`ConcurrentHashMap.merge`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html): the entire method invocation is performed atomically, and the remapping function should be short and simple.
[^hash]: Oracle, Java SE 21 API, [`Object.hashCode`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Object.html): if two objects are equal according to `equals`, calling `hashCode` on each must produce the same integer result.
[^stripe]: Stripe, API Reference, [Idempotent requests](https://docs.stripe.com/api/idempotent_requests): a client-generated idempotency key lets the server recognise a retry of the same request, so a repeat after a connection error does not perform the operation twice.
