---
title: "Allocation, rounding and conservation"
subtitle: "Split an amount across weights so the parts always add up to the whole, with a deterministic remainder rule that is tested, not hoped for."
description: "Implement largest-remainder allocation over exact minor units: floor each share, hand out the leftover units by fractional remainder with ties to the lowest index, mirror negatives, survive Long.MAX_VALUE, reject bad weights, and verify conservation and fairness with a seeded property test."
readingTime: "14 min"
---

Splitting 1.00 euro three ways cannot give three equal parts in whole cents. Divide and round each share and you get 0.33 + 0.33 + 0.33 = 0.99: a cent has vanished. Round up and you get 1.02 and a cent appeared from nowhere. Anything that moves money, such as a bill split, a revenue share, a discount spread over line items or a refund across payments, needs the invariant that the parts sum to the whole *exactly*, plus a rule for who gets the odd unit that is deterministic, so two runs, two servers and a test agree. This lesson builds that rule on the [`Money` type from the previous lesson](/java-lld/money-minor-units-and-bigdecimal/) and then tests the invariant, not just a few examples.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/allocation-rounding-and-conservation.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/allocation-rounding-and-conservation.svg" width="960" height="540" loading="lazy" alt="Three-step pipeline: floor each share, rank the fractional remainders with ties to the lowest index, then give one leftover unit to each of the top-ranked entries. A worked example splits 100 cents by weights 3, 3, 2 into floors 37, 37, 25 with remainders 4, 4, 0 and one leftover unit, giving 38, 37, 25. Beneath it, the naive rounding of one euro three ways loses a cent, while the allocator gives 34, 33, 33." /></a>
  <figcaption>Figure 1. Conservation by construction: floor, rank remainders, distribute exactly the leftover. Nothing is rounded independently, so nothing can drift.</figcaption>
</figure>

## The invariant and why independent rounding breaks it

State the property first, because it is what the tests will check: for every total and every valid weight vector, the sum of the shares equals the total, no share is off from its exact proportional value by a whole unit or more, shares have the sign of the total, and a zero weight receives nothing. Rounding each share independently cannot guarantee the first property: each rounding error is local, and nothing makes the errors cancel. The fix is not a better rounding mode. It is to stop rounding *per share* and instead decide the whole distribution at once. Martin Fowler's `Money` pattern describes exactly this hazard, that it is easy to lose pennies to rounding errors.[^fowler]

## The rule: largest remainder, ties to the lowest index

`Allocator.allocate(Money total, long... weights)` documents its rule in the class Javadoc, because a rule that lives only in the code is a rule someone will "simplify":

1. Work on the absolute value of the total, remembering its sign.
2. Each share starts at `floor(total × weight / sumOfWeights)` in minor units, with the remainder of that division kept as the share's fractional remainder (scaled by the weight sum, so it stays an integer).
3. The units still undistributed are what the floors left out. There are always fewer of them than there are non-zero weights.
4. Rank entries by remainder, largest first, ties by lowest index, and give one unit each to the top entries until the leftover is gone.
5. Reapply the sign.

```java
BigInteger[] qr = magnitude.multiply(BigInteger.valueOf(weights[i])).divideAndRemainder(sum);
floors[i] = qr[0];
remainders[i] = qr[1];
distributed = distributed.add(qr[0]);
...
byRemainder.sort(Comparator.<Integer, BigInteger>comparing(i -> remainders[i]).reversed()
        .thenComparingInt(i -> i));
for (int k = 0; k < leftover; k++) { floors[byRemainder.get(k)] += 1; }
```

Because the floors never exceed the exact shares and the leftover is handed out in whole units, the sum is the total by arithmetic, not by luck: the leftover is *defined* as total minus the distributed floors. Each share is either its floor or its floor plus one, so each is within one minor unit of the exact value, and the entries that receive the extra unit are those who were closest to the next whole unit. Weights of zero have a remainder of zero and a floor of zero, so they never outrank an entry with a positive remainder; the test `allocate(5, 0, 1, 1)` gives `0, 3, 2`.

## Worked cases from the tests

| Total (minor) | Weights | Floors | Remainders (over the weight sum) | Result | Why |
| --- | --- | --- | --- | --- | --- |
| 100 | 1, 1, 1 | 33, 33, 33 | 1, 1, 1 | 34, 33, 33 | tie, lowest index wins |
| 2 | 1, 1, 1 | 0, 0, 0 | 2, 2, 2 | 1, 1, 0 | two leftover units |
| 100 | 3, 3, 2 | 37, 37, 25 | 4, 4, 0 | 38, 37, 25 | tie on 4, index 0 wins |
| 5 | 1, 2 | 1, 3 | 2, 1 | 2, 3 | 5 times 1 over 3 is 1.67, 3.33 |
| 5 | 2, 1, 2 | 2, 1, 2 | 0, 0, 0 | 2, 1, 2 | exact, no leftover |

(The weight sums are 3, 3, 8, 3 and 5 on the five rows.) The second row shows why "give the leftover to the first entry" is not enough: with two leftover units the rule must name who gets the second, and lowest index is the documented, stable answer. The fourth row shows the ranking at work: the exact shares are 1.67 and 3.33, the floors 1 and 3 leave one unit, and the first entry has the larger fractional part (0.67 against 0.33), so it rounds up to 2. Handing the leftover to whichever entry comes last, or to a fixed entry, would pick 3.33 up to 4 instead and be less fair.

## Negative totals mirror positive ones

A refund is a negative total. If negatives used the same floor logic with sign applied afterwards, the remainder would go to the opposite entries and `allocate(-x)` would not be the mirror image of `allocate(x)`. The rule avoids this by allocating the magnitude and negating the result, so `-100` over `1, 1, 1` is `-34, -33, -33`: the first entry gets the extra unit in magnitude, as for the positive case. The seeded test checks the mirror property for every generated case except `Long.MIN_VALUE`, whose negation does not exist as a `long`.

## Extremes: why the intermediate math is not `long`

`total × weight` can exceed 64 bits even when both factors are valid longs, so a `long` implementation overflows silently and, worse, a plausible-looking wrong answer ships. The class uses `BigInteger` internally for the products, sums and remainders, so nothing intermediate can overflow; only the final shares must fit a `long`, and they do, because every share's magnitude is at most the total's. The tests pin the edges: `Long.MIN_VALUE` to a single weight gives `Long.MIN_VALUE`, to two equal weights gives half each, `Long.MAX_VALUE` over two weights of `Long.MAX_VALUE` gives `4611686018427387904` and `4611686018427387903`, and three equal weights of `Long.MAX_VALUE` still sum back to `Long.MAX_VALUE`, checked with `Math.addExact`, which throws if the sum overflows.[^math] Calling for exact arithmetic where overflow matters is the `Math` documentation's own advice: choose the type and algorithm to avoid overflow, and use the `Exact` methods where it must be detected.

## Validation: reject before computing

Invalid input never reaches the arithmetic: no weights, all-zero weights (nothing to divide by) and negative weights throw `IllegalArgumentException`, with the message naming the index; a null total throws `NullPointerException`; `allocateEqually` rejects zero or negative parts. Every share keeps the total's currency and therefore its minor-unit scale (a BHD total of 1000 splits three ways into `0.334 BHD, 0.333 BHD, 0.333 BHD`), and the result list is unmodifiable, so a caller cannot change shares after the conservation check. A zero-sum weights vector is a contract violation rather than "split nothing", because returning zeros would hide a configuration bug that loses the money.

## The property test: a seeded generator, not a handful of examples

Examples confirm the cases you thought of; the invariant has to hold for the ones you did not. `seededRandomizedConservationAndFairnessProperties` runs 5,000 rounds. Totals come from four regimes (small, around a trillion, within five of the extremes, and any long), weights have up to 12 entries with some zeros and some near `Long.MAX_VALUE / 16`. For each case it asserts:

- determinism: allocating twice gives equal lists;
- conservation: the `BigInteger` sum of shares equals the total;
- fairness: `|share × weightSum − total × weight|` is less than `weightSum`, i.e. within one minor unit of exact;
- zero weights get zero, and no sign flip;
- the mirror property for the negated total.

The seed defaults to `20250601`, is printed at the start, and can be overridden with `-Dlld.seed=...`; every assertion message carries the seed, round, total and weights, so a failure is a reproducible case rather than a flaky mystery. This is randomized testing of a *specified* property, not proof: 5,000 cases cannot show every input conserves, though conservation here also follows from the construction above. The test is a regression net for refactors, which is what it is for.

## Trade-offs and limits

| Choice | Benefit | Cost |
| --- | --- | --- |
| Largest remainder | Exact conservation, each share within one unit | Result depends on all weights, so one weight change can move the extra unit |
| Ties to lowest index | Deterministic and documented | Systematically favours earlier entries on exact ties |
| Remainder to the first entry only | Simple | Unfair when remainders differ; needs a different rule when more than one unit remains |
| `BigInteger` intermediates | No overflow | Slower than `long`, irrelevant for a handful of shares |

Ties to the lowest index is a *business* choice that happens to be deterministic. If the contract demands round-robin fairness over many invoices, an allocation rule must also receive some persistent state or an ordering key; an index in an argument list is not that. The allocator also does not know about legal rules (tax rounding at invoice level, minimum charges, cash rounding) and it does not convert currencies. Treat it as the primitive that guarantees conservation, and apply policy around it.

## Exercise

Add `allocateWithCap(Money total, long[] weights, Money[] caps)` that never gives an entry more than its cap, redistributing the excess to uncapped entries.

1. Specify, in the Javadoc, what happens when the caps sum to less than the total.
2. Keep conservation: the shares sum to the total or the call throws.
3. Test a case where one cap binds, one where two bind in sequence and one where none bind, and compare the last with `allocate`.
4. Add a seeded property that conservation holds or the documented exception is raised.

**Acceptance criteria:** no `double`; no share exceeds its cap; ties still go to the lowest index; the seed appears in every failure message.

<details class="knowledge-check">
<summary>Why does independent rounding lose cents, and what does the allocator do instead?</summary>

Each rounding decision is local, so nothing forces the errors to cancel: 100 cents split three ways rounds to 33 + 33 + 33, a cent short. The allocator floors every share, computes the leftover as total minus the floors, and gives one unit to each of the entries with the largest fractional remainders, breaking ties by lowest index. Because the leftover is defined by subtraction and handed out in whole units, the sum equals the total by construction, and each share is within one unit of exact. Negative totals are allocated by magnitude and negated so they mirror positives, and `BigInteger` intermediates stop `total × weight` overflowing.

For the exercise: with caps, redistribute the excess among uncapped entries, document and test the case where caps cannot absorb the total, and assert conservation (or the exception) in the property test.

</details>

**Takeaway:** conserve money by deciding the whole distribution at once, floor first, then hand out exactly the leftover by a documented, deterministic rule, and back the invariant with a seeded property test and tests at the extremes.

Evidence: [Allocator.java](/examples/java-lld/src/main/java/lld/m07/allocationroundingandconservation/Allocator.java), [AllocationConservationTest.java](/examples/java-lld/src/test/java/lld/m07/allocationroundingandconservation/AllocationConservationTest.java). Run `mvn -Dtest='lld.m07.allocationroundingandconservation.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 7 tests, 0 failures. Related: [Money: minor units and BigDecimal](/java-lld/money-minor-units-and-bigdecimal/), [design a payment system](/system/learn/design-a-payment-system/).

## References

[^fowler]: Martin Fowler, [Money](https://martinfowler.com/eaaCatalog/money.html), Patterns of Enterprise Application Architecture: rounding to the smallest currency unit makes it easy to lose pennies.
[^math]: Oracle, [Math (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html): choose the primitive type and algorithm to avoid overflow; the `Exact` methods throw `ArithmeticException` on `int` and `long` overflow.
