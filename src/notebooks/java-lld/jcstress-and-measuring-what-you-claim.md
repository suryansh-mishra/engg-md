---
title: "jcstress and measuring what you claim"
subtitle: "A concurrency tool reports counts, and counts need a table that says which outcomes are allowed. Read the table first, then say exactly what the run did and did not reach, and never describe a tool you did not execute as if you had."
description: "Read litmus-test results the way jcstress does, with acceptable, interesting and forbidden outcomes, using a small hand-written store-buffering probe and a result-interpreter. Learn why zero forbidden outcomes is absence of evidence, why machine-dependent counts are reported rather than asserted, where JMH fits for performance claims, and that no jcstress or JMH run was made for this lesson."
readingTime: "22 min"
---

Concurrency tools give you numbers: this many runs saw outcome A, that many saw B, none saw C. The numbers mean nothing until you know which outcomes the specification allows, how hard the run tried to reach the rare ones, and whether the machine could produce them at all. This lesson is about reading such results without overclaiming. It uses a hand-written probe and a small interpreter, because those are what exist and were run here. **Neither jcstress nor JMH was run for this lesson, and the project has no dependency on either.** Where they appear below, it is as what they are documented to do and what you would run locally yourself.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/jcstress-and-measuring-what-you-claim.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/jcstress-and-measuring-what-you-claim.svg" width="960" height="540" loading="lazy" alt="A two-by-two grid of store-buffering outcomes, r1 and r2 each zero or one. Three cells are acceptable for both volatile and plain fields. The zero-zero cell is forbidden for volatile fields and merely interesting for plain fields. Below, counts from three manual 200,000-iteration runs show volatile zero-zero always 0 while plain zero-zero varied from 315 to 23,569. A footer reads: no forbidden outcome seen is absence of evidence; jcstress and JMH were not run." /></a>
  <figcaption>Figure 1. The same four outcomes, graded by a table. Volatile fields forbid (0,0); plain fields allow it, and how often it appears is machine-dependent.</figcaption>
</figure>

## Three tools, three questions

| Tool | Question it answers | Does not answer |
| --- | --- | --- |
| JUnit test with a forced schedule | Does this code survive or fail this one interleaving? | Other interleavings |
| jcstress-style litmus test | Which outcomes of a small concurrent pattern occur, graded against a table? | Throughput, or any outcome the run did not reach |
| JMH benchmark | How fast is this code under controlled measurement? | Whether it is correct |

The tools do not substitute for each other. A litmus test says nothing about speed; a benchmark says nothing about correctness; a unit test with a forced hook says nothing about what a real CPU's memory ordering does.

## How a jcstress result is graded

The jcstress README says its tests are "probabilistic" and "require substantial time," that you should run longer for reliable results, and that many CI setups use a quick preset for turnaround. It also warns that a test failure "does not immediately mean the implementation bug"; the usual suspects include test infrastructure and grading errors.[^jcstress] A sample test in that repository, `BasicJMM_01_DataRaces`, declares its table with `@Outcome` annotations: one outcome ACCEPTABLE for "not seeing the object yet," one ACCEPTABLE for seeing a valid object, and an unlabeled `@Outcome` marked FORBIDDEN for "other cases." The sample's comments also make a useful point: even with a data race, "data races do not break the JVM." I read the README and that sample from the pinned repository commit; the README describes outcome classes as acceptable, forbidden and special. I did not read the documentation of jcstress's other classes in detail, so the three-way split in this lesson's code is a teaching model, not a transcription of its grading.

`OutcomeTable` is that reading applied to counts you give it. Its Javadoc says it "is NOT jcstress and does not produce samples." Expectations are `ACCEPTABLE`, `INTERESTING` and `FORBIDDEN`, and `interpret` produces one of three verdicts:

```java
if (!forbiddenSeen.isEmpty()) {
    verdict = Verdict.FORBIDDEN_OBSERVED;
    text = "Forbidden outcome observed: the claimed guarantee does not hold on this platform (or the table is wrong).";
} else if (!unexpected.isEmpty()) {
    verdict = Verdict.UNEXPECTED_OUTCOME;
    text = "An outcome that is not in the table appeared: the model of the test is incomplete; fix the table before reading anything else.";
} else {
    verdict = Verdict.NO_FORBIDDEN_OBSERVED;
    text = "No forbidden outcome among " + samples + " samples. This is absence of evidence on this run, not a proof; "
            + "outcomes never seen (" + neverSeen + ") show which schedules this run did not reach.";
}
```

There is no verdict called "correct." An outcome with a nonzero count that is missing from the table is not ignored; it means the table, which is a model of the test, is incomplete. Negative counts throw `IllegalArgumentException`. Outcomes that are allowed but never observed are listed, because they tell you what the run failed to reach: a test where only one allowed outcome ever shows up is probably not exercising the interesting schedules. The tests in `OutcomeInterpretationTest` cover each of these paths with hand-written counts, including that the same counts are `FORBIDDEN_OBSERVED` under one table and `NO_FORBIDDEN_OBSERVED` under another. The expectation is part of the claim, not a property of the data.

## The litmus test: store buffering

Two threads each write one variable and then read the other:

```text
Thread 1: x = 1; r1 = y;
Thread 2: y = 1; r2 = x;
```

Can both reads return 0? With `volatile` fields, no. The JLS gives every execution a synchronization order, "a total order over all of the synchronization actions of an execution," consistent with each thread's program order,[^jls444] and volatile reads and writes are synchronization actions. Synchronization-order consistency then requires that a volatile read not see a write that follows it, nor one that has a later write between.[^jls447] Suppose both reads returned 0. A volatile read may not see a write that comes after it in the synchronization order, so a read that returns the initial value must precede the other thread's write: `r1 = y` comes before `y = 1`, and `r2 = x` comes before `x = 1`. Program order adds `x = 1` before `r1 = y` and `y = 1` before `r2 = x`. Chain them: `x = 1` < `r1 = y` < `y = 1` < `r2 = x` < `x = 1`. That is a cycle in a total order, which is impossible, so at least one read returns 1. This is an argument from the rules, not an execution I observed.

With plain fields the memory model allows `(0, 0)`. The JLS example for happens-before consistency has the same shape, `B = 1; r2 = A` against `A = 2; r1 = B`, and states the trace "can observe r2 == 0 and r1 == 0 and still be happens-before consistent."[^jls45] The probe `StoreBufferingLitmus` is a hand-written version of this pattern, and its Javadoc is plain that it is "a teaching probe, not jcstress." Its bodies are:

```java
if (volatileFields) {
    vol.x = 1;
    vol.r1 = vol.y;
} else {
    plain.x = 1;
    plain.r1 = plain.y;
}
```

Making two bodies overlap closely enough to show anything is the hard part. A first version released both threads with a blocking barrier. The class Javadoc records the result: it "was measured to release the threads too far apart: neither (1,1) nor (0,0) appeared, so a 'no forbidden outcome' result would have said nothing." The fix is a bounded spin handshake, capped at 200 million spins so a missing partner fails loudly instead of hanging:

```java
arrivals.incrementAndGet();
long spins = 0;
while (arrivals.get() < target) {
    if (++spins > MAX_SPINS) {
        throw new IllegalStateException("partner thread never arrived at iteration " + i);
    }
    Thread.onSpinWait();
}
body.run();
end.await(10, TimeUnit.SECONDS);
```

After the bodies, a `CyclicBarrier` whose action records the outcome and resets the variables runs once both threads have arrived. The `r1` and `r2` cells are plain ints even in the volatile variant, safe because the barrier action runs after both threads have arrived.

## What the runs showed

The test `volatileStoreBufferingNeverShowsZeroZeroAndEverySampleIsCounted` runs 50,000 iterations with volatile fields and asserts that the four counts sum to 50,000, that `r1=0,r2=0` is exactly 0, and that the verdict is `NO_FORBIDDEN_OBSERVED`. The plain variant test runs 20,000 iterations and asserts only that the counts sum correctly and the verdict under the plain table is not forbidden, because "any count is legal and machine-dependent." I also ran `main` three times on this machine (Apple M5, 10 CPUs, OpenJDK 21.0.13.0.2) with 200,000 iterations:

| Run | Variant | (0,0) | (0,1) | (1,0) | (1,1) |
| --- | --- | --- | --- | --- | --- |
| 1 | volatile | 0 | 141,849 | 58,132 | 19 |
| 1 | plain | 22,932 | 66,984 | 110,084 | 0 |
| 2 | volatile | 0 | 92,664 | 107,331 | 5 |
| 2 | plain | 23,569 | 92,000 | 84,431 | 0 |
| 3 | volatile | 0 | 152,421 | 47,531 | 48 |
| 3 | plain | 315 | 148,638 | 51,047 | 0 |

Read these as a single-machine, single-JVM observation. Volatile `(0,0)` was zero in all three, consistent with the rule above and not a proof of it. Plain `(0,0)` appeared in every run, so this machine does exhibit the reordering the memory model permits, but its count ranged from 315 to 23,569, a factor of about 75 between runs, with the same code on the same hardware. Plain `(1,1)` was never seen, even though it is also an allowed outcome; this is exactly what the "never seen" list is for. A different CPU, such as one with stronger memory ordering, might show plain `(0,0)` rarely or not at all. And the volatile `(1,1)` counts of 19, 5 and 48 show the schedule does vary run to run. None of this was graded by jcstress.

## A failure trace: reading a result you cannot trust

Suppose someone runs the plain variant on a laptop under load and gets `(0,0) = 0` in 20,000 iterations. Two wrong conclusions are tempting:

1. "Plain fields are safe here." They are not; the JLS allows `(0,0)`, and this machine showed it in 315 to 23,569 of 200,000 iterations on three other runs.
2. "The test passed." The plain test only asserts that counts sum correctly. A zero would mean this run did not reach a schedule that the specification allows, which the `neverSeen` list would show.

The correct reading is the one the interpreter writes: no forbidden outcome among N samples, absence of evidence, outcomes never seen are listed. If the table said `(0,0)` is `FORBIDDEN` for a plain field, a nonzero count would be a counter-example to a claim the table should not have made, and the table is what needs fixing.

## Measuring performance claims

A speed claim is a different kind of claim from a correctness claim, and it needs different evidence. The JMH README recommends a standalone Maven project that depends on your application's jars, says running from an existing project or an IDE gives "less reliable" results, notes that JMH "is not intended to be used in the same way as a typical testing library such as JUnit," and asks that benchmarks be peer reviewed.[^jmh] The sample `JMHSample_08_DeadCode` shows the central trap: `measureWrong` discards the computed value, so "the entire computation is optimized away" and the time looks unrealistically fast, while `measureRight` returns it and JMH consumes it through a `Blackhole`.[^jmh08] Its run instructions request a single fork (`-f 1`) and mention other options. The practical rules that follow: do not time a loop with `System.nanoTime` and call it a benchmark, use JMH when the claim is about speed, consume results, use forks, and report the machine and JVM. This project makes no performance claims; the machine-specific counts above are observations about memory-ordering outcomes, not throughput, and are not benchmark results.

## Optional local runs

Do these yourself if you want the real tools; they were not executed for this lesson. For jcstress, the README suggests a prebuilt JAR or building the repository; the sample documents `java -jar jcstress-samples/target/jcstress.jar -t BasicJMM_01_DataRaces` for a single test, and the README's `-m quick` mode for a short run. The README says compiling all of its tests needs JDK 17 or newer. When you read a report, apply the table logic above: which outcomes are forbidden, whether any appeared, which allowed ones never did, and how long the run was.

## Edge cases

- A tool's grading table can be wrong. An unexpected outcome is a signal about the table first.
- A test that never reaches its interesting schedules reports success; check the never-seen list, and prefer longer runs.
- Counts from one machine do not transfer. Weaker or stronger memory models, JIT versions, and core counts change them.
- A handshake that releases threads too far apart yields a vacuous pass; verify the probe can show the outcome it claims to hunt, as the plain variant does here.
- Spin loops need a bound and a failure message, or a missing partner becomes a hung build.

## Trade-offs

| Choice | Benefit | Cost |
| --- | --- | --- |
| Hand-written probe | Visible, tiny, no dependency | Not a calibrated harness; weak schedule control |
| jcstress | Purpose-built for outcome sampling | Separate build, long runs, needs careful tables |
| Asserting a plain-field count | Looks decisive | Machine-dependent and flaky; report instead |
| Interpreter with no "proved" verdict | Prevents overclaiming | Cannot give a green "done" |
| JMH for speed | Handles warmup, forking, dead-code traps | Not a correctness tool; setup overhead |

## Exercise

Given this table for a message-passing litmus test with `data` plain and `ready` volatile, where the reader prints `r1 = ready` and `r2 = data`: outcomes `r1=0,r2=0` ACCEPTABLE, `r1=0,r2=1` ACCEPTABLE, `r1=1,r2=1` ACCEPTABLE, and `r1=1,r2=0` FORBIDDEN. Acceptance criteria: build the expectation map and call `OutcomeTable.interpret` on counts of your choosing to produce each of the three verdicts; explain, from the JLS rule that a volatile write synchronizes-with later reads of it, why `r1=1,r2=0` is forbidden; state two things a run with zero `r1=1,r2=1` samples would and would not tell you; and, optionally and clearly labeled as not run by this lesson, write down the exact jcstress command you would use and what you would look for in the report.

<details class="knowledge-check">
<summary>A litmus run of 50,000 iterations shows no forbidden outcome. What can you say?</summary>

Only that no forbidden outcome appeared in those samples on that machine, JVM and run, and which allowed outcomes the run did reach and which it never saw. It does not show the outcome is impossible; that claim comes from the specification, for volatile fields the JLS synchronization order, and from review. Check the never-seen list, confirm the probe can produce the surprising outcome in a variant where it is allowed, and report counts as observations rather than assertions when the platform is free to vary them.

</details>

**Takeaway:** write the outcome table before you read the counts, treat zero forbidden outcomes as absence of evidence, report machine-dependent counts instead of asserting them, use JMH only for speed claims, and say plainly which tools you actually ran.

Evidence: [OutcomeTable.java](/examples/java-lld/src/main/java/lld/m10/jcstressandmeasuringwhatyouclaim/OutcomeTable.java) and [StoreBufferingLitmus.java](/examples/java-lld/src/main/java/lld/m10/jcstressandmeasuringwhatyouclaim/StoreBufferingLitmus.java). Run `mvn -Dtest='lld.m10.jcstressandmeasuringwhatyouclaim.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 8 tests in `OutcomeInterpretationTest`, 0 failures. The table of counts comes from three manual runs of `StoreBufferingLitmus` with 200,000 iterations. jcstress and JMH were not run, and no dependency on either exists in the project; nothing here is a jcstress or JMH result. Limitations: single machine, single architecture, counts vary widely between runs; the volatile argument is reasoned from the JLS, with only zero observed counts as supporting evidence. Related: [the Java memory model in practice](/java-lld/the-java-memory-model-in-practice/), [volatile, final fields and safe publication](/java-lld/volatile-final-fields-and-safe-publication/), [testing concurrent code honestly](/java-lld/testing-concurrent-code-honestly/) and [atomics and memory order](/os/atomics-memory-order-and-safe-publication/).

## References

[^jcstress]: [openjdk/jcstress README](https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/README.md) and sample [`BasicJMM_01_DataRaces`](https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_01_DataRaces.java), pinned at commit 1d143cbd: probabilistic tests, run longer for reliability, `@Outcome` expectations, and failures that do not immediately mean an implementation bug.
[^jls444]: JLS 21, [section 17.4.4, Synchronization Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.4): a total order over all synchronization actions, consistent with program order.
[^jls447]: JLS 21, [section 17.4.7, Well-Formed Executions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.7): synchronization-order consistency for volatile reads.
[^jls45]: JLS 21, [section 17.4.5, Happens-before Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5): Example 17.4.5-1, a trace that can observe both reads returning the initial value and remain happens-before consistent.
[^jmh]: [openjdk/jmh README](https://github.com/openjdk/jmh/blob/a194eead0136bb66e5e59e4fdb2e18543e730929/README.md), pinned at commit a194eead: a standalone project is recommended, IDE runs are less reliable, JMH is not used like JUnit, and benchmarks should be peer reviewed.
[^jmh08]: [`JMHSample_08_DeadCode`](https://github.com/openjdk/jmh/blob/a194eead0136bb66e5e59e4fdb2e18543e730929/jmh-samples/src/main/java/org/openjdk/jmh/samples/JMHSample_08_DeadCode.java), pinned at commit a194eead: dead-code elimination removes unused computation; returned results are consumed by a `Blackhole`.
