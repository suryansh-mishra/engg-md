---
title: "Property-based tests for invariants"
subtitle: "An example checks one input you thought of. A property states a rule and lets a seeded generator hunt for the input you did not, then shrinks the failure and tells you the seed that replays it."
description: "Write properties for an allocator, a money type and a reservation ledger: conservation, round trips, commutativity and invariants over command sequences. Use a small seeded runner to generate cases, shrink a counterexample by hand-written candidates, replay it from its case seed, and keep clear that a passing property is evidence, not proof."
readingTime: "18 min"
---

An example-based test says "for this input, that output." A property says "for every input of this kind, this relation holds," and a generator supplies the inputs. The payoff is not volume; it is that a generator is not limited by what its author thought to try, and a good runner turns a failure into a small, replayable report. This lesson builds the mechanism from a few dozen lines so none of it is magic, then applies it to money, allocation and a ledger.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/property-based-tests-for-invariants.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/property-based-tests-for-invariants.svg" width="960" height="540" loading="lazy" alt="A loop in four stages. Generate: a case seed derived from the run seed and the case index feeds a fresh random source. Check: the property is evaluated and returns true, false or throws. Shrink: from a failing value, try smaller candidates and keep the first that still fails, repeating until none does. Replay: the case seed regenerates the original failing value alone. A box beside the loop lists what a pass means: no counterexample in N cases, not a proof." /></a>
  <figcaption>Figure 1. Generate from a per-case seed, check, shrink greedily, and report the seed so the failure can be replayed on its own.</figcaption>
</figure>

## A property is a rule plus a generator

| Piece | Role | In this lesson |
| --- | --- | --- |
| Generator | Builds a random input from a source of randomness | `Generator<T>`, one method taking a `RandomGenerator` |
| Property | A predicate that must hold for every generated input | `Predicate<T>` returning `true`, or throwing on a violation |
| Shrinker | Proposes strictly smaller inputs from a failing one | `Shrinker<T>`, candidates most aggressive first |
| Seed | Makes the whole run repeatable | A `long` per run, and a derived `long` per case |

The runner here, `Properties`, is deliberately small and dependency-free. Its Javadoc is upfront about the limits: no size scaling, only greedy shrinking, and "a property that passes for N cases has not been proved: the result type has no 'proved' state." The `Result` record carries `runs` and a nullable `Failure`; there is no field a caller could read as certainty. The idea of stating properties as ordinary functions and testing them on random input is the one popularized by QuickCheck for Haskell, whose authors describe properties as functions that "can be automatically tested on random input," with custom generators for controlling the data.[^quickcheck] The runner is a Java rendition of the mechanism, not a port of that tool.

## Seeds: every case replayable alone

Reproducibility is the feature that separates a property test from a flaky one. If all cases drew from one shared stream, case 4,000 could only be reproduced by replaying the 3,999 before it. The runner instead derives a seed per case:

```java
public static long caseSeed(long seed, int caseIndex) {
    return seed * 0x9E3779B97F4A7C15L + caseIndex;
}

public static <T> T generateCase(long caseSeed, Generator<T> generator) {
    return generator.generate(new SplittableRandom(caseSeed));
}
```

`SplittableRandom` is documented so that "instances created with the same seed in the same program generate identical sequences of values," which is exactly the guarantee replay needs.[^splittable] The same documentation says its instances are not thread-safe and are "designed to be split, not shared," so each case gets its own instance and nothing is shared across threads. The multiplier is a constant spreading the run seed; that mixing is a design choice of this runner, not a documented requirement of the class. The failure report returns `caseSeed`, and `generateCase(failure.caseSeed(), generator)` rebuilds the original failing value without rerunning anything else. The test checks that equality.

## Property one: conservation

`Allocator.allocate(total, ratios)` splits an amount of minor units in proportion to positive ratios using the largest-remainder method. Its Javadoc names the properties: the shares sum exactly to the total, every share is the floor or the floor plus one of the exact proportional share, and none is negative. `allocationConservesTheTotalAndStaysWithinOneUnitOfTheExactShare` runs 5,000 cases from seed `20_240_607` with totals up to a billion and one to eight ratios between 1 and 100, and asserts the run executed all 5,000 cases and found no failure. A second property, `equalRatiosNeverDifferByMoreThanOneUnit`, checks that when all ratios are equal the largest and smallest shares differ by at most one. Neither property restates the algorithm; each states something a correct algorithm must satisfy, which is why they can also judge a rewrite.

## The bug an example misses and a generator finds

`DroppingAllocator` truncates each share and discards the remainder:

```java
List<Long> shares = new ArrayList<>();
for (int ratio : ratios) {
    shares.add(total * ratio / sum);
}
return shares;
```

The test `anExampleThatLooksFineMissesTheBugThatTheGeneratorFinds` shows why a hand-picked example can pass. Splitting 100 as 1:1 gives 50 and 50 and sums to 100; splitting 100 as 1:3 gives 25 and 75 and sums to 100. Both "nice" inputs divide evenly. Splitting 100 as 1:1:1 gives 33, 33, 33, which sums to 99, and a cent has disappeared. The property `sum(shares) == total` does not need anyone to think of thirds.

The generator found it on its first try. I ran the same check outside the test, with the same seed and generators, on JDK 21: the run stopped at case index 0, with total `456298535` and ratios `[31, 30, 25, 22, 41, 59, 99]`, and the report said it was shrunk to `AllocationCase[total=1, ratios=[1, 1]]` in 44 steps. Almost any random total fails here because the remainder is rarely zero, so this bug does not need a lucky draw. A bug that needs a rare condition, such as a total that is an exact multiple of the ratio sum plus one, would need far more cases or a generator biased toward it.

## Shrinking: from a noisy failure to the smallest one

A failing seven-part, nine-digit case is hard to read. The shrinker supplies smaller candidates, and the runner keeps the first one that still fails:

```java
private static <T> T shrink(T start, Shrinker<T> shrinker, Predicate<T> property, int[] steps) {
    T current = start;
    boolean progress = true;
    while (progress && steps[0] < 10_000) {
        progress = false;
        for (T candidate : shrinker.candidates(current)) {
            if (failureReason(property, candidate) != null) {
                current = candidate;
                steps[0]++;
                progress = true;
                break;
            }
        }
    }
    return current;
}
```

The test's shrinker offers, in order: half the total, the total minus one, each ratio list with one element removed, and each ratio halved or reduced by one. It is greedy, so it can stop at a local minimum that is not the global smallest; it is capped at 10,000 steps so a bad shrinker cannot loop forever. `brokenAllocatorIsCaughtShrunkToTheSmallestCaseAndReplayableFromItsSeed` asserts the final value is exactly `new AllocationCase(1, List.of(1, 1))`, and that running the whole check a second time returns an equal `Failure`. The smallest failing input, one unit shared by two equal parts, is also the clearest explanation: one unit cannot be halved, so the truncating version drops it.

## More properties: round trips, commutativity, and sequences

`moneyFormatParseRoundTripsAndAdditionCommutes` checks that `Money.parse(m.format())` equals `m` for 5,000 random amounts in a range of plus or minus 10^15 minor units, and that `a.plus(b)` equals `b.plus(a)` for two euro amounts under a different seed. The range is deliberate. `format` computes `Math.abs(minorUnits)`, and the JDK documents that for `Long.MIN_VALUE` the result "is that same value, which is negative."[^mathabs] Such an input would produce a garbage string, so the generator stays well away from it. That the boundary is outside the generated range is reasoned from the API text; no test here asserts what `format` does at `Long.MIN_VALUE`, and a real system should either reject it or test it explicitly.

`ledgerKeepsItsInvariantAcrossRandomCommandSequences` applies the technique to state. A `ReservationLedger` of capacity 10 keeps `0 <= held <= capacity` and `held + available == capacity`. The generator produces sequences of up to 40 commands, each a reserve or release of 1 to 7 units; after every command the property checks the invariant. When a release asks for more than is held, the property expects an `IllegalArgumentException`, matching the Javadoc's promise that the failed call leaves state unchanged. The shrinker for sequences offers the first half and the sequence without its first command. This is the same shape as the [model-based lesson](/java-lld/model-based-and-differential-testing/): the input is a program, not a value.

## Choosing the distribution

A generator is a statement about which inputs matter, and the QuickCheck authors make the same point: random testing is most effective when the distribution of test data resembles real data, which is why they put the generator under the tester's control.[^quickcheck] Here the allocation generator draws totals up to a billion and ratios from 1 to 100, which exercises ordinary splits but rarely produces a total of 0, a single part, or ratios that divide the total exactly. Those are edge classes where allocators often differ. Two remedies are cheap: add a few fixed examples for the edges next to the property, or bias the generator so that some fraction of cases pick small totals and one-element lists. Counting how many generated cases fall in each class is a quick way to see whether a green run covered anything interesting.

## A failure trace, end to end

1. Seed `20_240_607`, case 0: `caseSeed(seed, 0)` gives `1455983854595067467`, and `new SplittableRandom` on that value generates the total and ratios above.
2. `DroppingAllocator.allocate` returns shares summing to less than `456298535`, so the predicate returns `false` and `failureReason` records "property returned false."
3. The runner shrinks: 44 times it replaces the current value with the first candidate that still fails, and finally reaches `(1, [1, 1])`, where no candidate fails.
4. It returns `Failure(caseIndex=0, caseSeed=..., original=..., shrunk=(1,[1,1]), shrinkSteps=44, reason=...)`.
5. You run `generateCase(1455983854595067467L, generator)` in a debugger and get the original input back, no search needed.

The `Result` has `runs = 1` there, because the runner returns at the first failure; a passing run reports its full count.

## Edge cases

- A property that throws is a failing case, but only a `RuntimeException`; an `Error` such as `AssertionFailedError` from `assertThrows` inside the property propagates out of the runner immediately, without shrinking.
- A shrinker whose candidates are not strictly smaller can cycle; the 10,000-step cap bounds it, and a result of exactly 10,000 steps signals a bad shrinker.
- Reusing the same seed in every run gives a repeatable suite and a fixed search; changing it gives breadth. The runner supports both, and the failure carries the case seed in either mode.
- A shrunk value must still satisfy the generator's preconditions. Removing the last ratio would produce an empty list, which `allocate` rejects, so the shrinker only removes one when more than one remains.
- A property that is a copy of the implementation proves nothing. Prefer relations a wrong implementation would break: conservation, round trips, monotonicity, symmetry.

## Trade-offs

| Choice | Benefit | Cost |
| --- | --- | --- |
| Per-case seeds | Any case replayable alone | A little more machinery than one stream |
| Fixed run seed | Stable, reviewable CI | Same search every time; vary it deliberately |
| Hand-written shrinker | Candidates respect your domain rules | You must write and maintain it |
| 5,000 cases | Finds common bugs fast | Rare conditions need targeted generators |
| Properties over examples only | Finds inputs nobody thought of | Harder to read as documentation; keep both |

## Exercise

Add a property for `ReservationLedger` that is not a restatement of the code: after any command sequence, releasing everything currently held returns `held` to 0 and `available` to the capacity. Acceptance criteria: write the generator and the property; run it against the real ledger and see it pass; make a one-line mutation of `release` that subtracts one too few and show the property fails; state the shrunk sequence you expect, and compare it with what your shrinker returns; and write down the seed and case index you would paste into a bug report.

<details class="knowledge-check">
<summary>The property passed on 5,000 cases. What may you conclude?</summary>

Only that no counterexample appeared in those 5,000 cases from that generator and seed. It does not show the property holds for all inputs, and it says nothing about regions the generator never produces, such as the `Long.MIN_VALUE` boundary here. Increase confidence by checking that the generator covers the interesting classes (empty, single, equal ratios, exact multiples), by trying other seeds, and by mutating the implementation to confirm the property can fail. Treat a pass as evidence and keep the example tests that document specific cases.

</details>

**Takeaway:** a property is a rule plus a generator; derive a seed per case so any failure replays alone, shrink to the smallest failing input, and read a pass as "none found," never as "proved."

Evidence: [Properties.java](/examples/java-lld/src/main/java/lld/m10/propertybasedtestsforinvariants/Properties.java), [Allocator.java](/examples/java-lld/src/main/java/lld/m10/propertybasedtestsforinvariants/Allocator.java), [Money.java](/examples/java-lld/src/main/java/lld/m10/propertybasedtestsforinvariants/Money.java), [ReservationLedger.java](/examples/java-lld/src/main/java/lld/m10/propertybasedtestsforinvariants/ReservationLedger.java), and [DroppingAllocator.java](/examples/java-lld/src/main/java/lld/m10/propertybasedtestsforinvariants/demo/DroppingAllocator.java). Run `mvn -Dtest='lld.m10.propertybasedtestsforinvariants.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 6 tests in `PropertyTest`, 0 failures. The case-0 report quoted above came from a separate run of the same check on JDK 21, not from the test output. Limitations: the runner has no size scaling and only greedy shrinking; the `Long.MIN_VALUE` behavior of `format` is reasoned from the API text and not tested; I read only the QuickCheck abstract and introduction, so no claim here depends on that paper's shrinking or case studies. Related: [allocation and rounding](/java-lld/allocation-rounding-and-conservation/), [invariants and illegal states](/java-lld/invariants-and-illegal-states/), [first tests with JUnit](/java-lld/first-tests-with-junit/) and [testing boundaries](/deployments/testing-boundaries-and-a-practical-test-portfolio/).

## References

[^quickcheck]: Koen Claessen and John Hughes, [QuickCheck: A Lightweight Tool for Random Testing of Haskell Programs](https://www.cs.tufts.edu/~nr/cs257/archive/john-hughes/quick.pdf), ICFP 2000: abstract and introduction, properties described as functions tested automatically on random input, with custom data generators.
[^splittable]: JDK 21 API, [`SplittableRandom`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/SplittableRandom.html): same seed in the same program gives identical sequences; instances are not thread-safe and are designed to be split, not shared.
[^mathabs]: JDK 21 API, [`Math.abs(long)`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html#abs(long)): for `Long.MIN_VALUE` the result is that same negative value, while `absExact` throws `ArithmeticException`.
