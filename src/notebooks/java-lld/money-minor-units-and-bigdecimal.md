---
title: "Money: minor units and BigDecimal"
subtitle: "Hold an exact integer amount of a currency's smallest unit, use BigDecimal only for rates and conversions, and make every rounding and overflow decision explicit."
description: "Build an immutable Money record over a long of minor units and a java.util.Currency: strict parsing, exact-or-throw arithmetic, currency-mismatch errors, BigDecimal scale pitfalls, rounding-mode tables including negative half cases, and the per-line versus total tax policy decision."
readingTime: "15 min"
---

Money looks like arithmetic and behaves like a contract. A price is not just a number: it has a currency, a smallest unit it can actually be paid in, rules for when a fraction must be rounded, and an expectation that the cents add up when someone checks the invoice. Floating-point types fail the contract quietly; plain `BigDecimal` satisfies the arithmetic but leaves currency, scale and rounding to every caller; an unchecked `long` wraps silently on overflow. This lesson builds a small `Money` value type, tests its behaviour including the awkward cases, and treats `BigDecimal` as a tool for the places where a decimal fraction really is needed.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/money-minor-units-and-bigdecimal.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/money-minor-units-and-bigdecimal.svg" width="960" height="540" loading="lazy" alt="Left: the Money record holds a Currency and a long of minor units, with examples for EUR with two fraction digits, JPY with none and BHD with three. Middle: a table of rounding modes applied to 5 and 7 times 0.5 and to negative 5 and negative 7 times 0.5, showing where half-up, half-even, floor and ceiling differ. Right: per-line versus total tax rounding giving 3 versus 2 cents on three 10 cent lines at 5 percent." /></a>
  <figcaption>Figure 1. The amount is an exact integer of minor units; fractions exist only transiently, and the rounding mode that resolves them is a named business rule.</figcaption>
</figure>

## Why not double

A `double` stores a binary fraction, and most decimal fractions do not have an exact binary form. The `BigDecimal` documentation makes the point in the open: `new BigDecimal(0.1)` is not exactly 0.1 but 0.1000000000000000055511151231257827021181583404541015625, because 0.1 cannot be represented exactly as a binary floating-point value; the constructor's results "can be somewhat unpredictable", and the documentation points to the string constructor or `valueOf` instead.[^bigdecimal] `MoneyTest` asserts that expansion, so the trap is shown by an executed test and not just recited. A price stored as a `double` can drift by a fraction of a cent in a way no amount of formatting at display time repairs, and money is exactly the domain where totals are audited to the cent.

Martin Fowler's `Money` pattern names the same two problems: handling currencies (avoid adding dollars to yen without accounting for the difference) and rounding, since monetary calculations are often rounded to the smallest currency unit, where "it's easy to lose pennies" through rounding errors.[^fowler] The pattern's answer is a dedicated type. That is the design here.

## The type: currency plus exact minor units

```java
public record Money(Currency currency, long minorUnits) implements Comparable<Money> {
    public Money {
        Objects.requireNonNull(currency, "currency");
        if (currency.getDefaultFractionDigits() < 0) {
            throw new IllegalArgumentException("currency has no minor unit: " + currency.getCurrencyCode());
        }
    }
    ...
}
```

`java.util.Currency` knows each currency's default number of fraction digits, and its documentation notes that this equals the minor unit in ISO 4217: two for the euro, zero for the Japanese yen; for pseudo-currencies such as IMF Special Drawing Rights it returns -1.[^currency] The ISO 4217 standard is the list of currency codes and their minor units, maintained by the registration authority.[^iso] The `Money` constructor uses that -1 to reject pseudo-currencies (the test uses the code `XXX`) because "the smallest unit" is undefined for them. The `fractionDigits()` method returns the currency's value, and the parameterized test checks EUR 2, USD 2, JPY 0 and BHD 3. A constant `2` appears nowhere, so a yen price of 500 is 500, and a Bahraini dinar price of 1.234 is 1,234 fils.

Because the amount is an integer of minor units in a record, equality is the record's: same currency and same units. `Money.ofMinor("EUR", 1234)`, `Money.parse("EUR", "12.34")` and `Money.ofMajor("EUR", new BigDecimal("12.3400"), UNNECESSARY)` are all equal and share a hash code, tested in `sameAmountBuiltThreeWaysIsEqualBecauseMoneyHasNoScale`. There is no scale to disagree about.

## BigDecimal's scale versus equality

That last property is worth contrasting with `BigDecimal`, which has a value *and* a scale. Its documentation says numerically equal values with different scales are members of the same cohort, that the natural ordering treats them as equal, and that `equals` requires both numerical value and representation to be the same.[^bigdecimal] It adds that numerically equal values that differ in scale, like 2.0 and 2.00, will generally not have the same hash code, and that the class's natural ordering is inconsistent with `equals`.[^bigdecimal] The test makes the consequences concrete: `2.0.equals(2.00)` is false, `compareTo` returns 0, a `HashSet` holds both as two entries and a `TreeSet` holds one. The scale and precision also differ (1 and 2 for `2.0`; 2 and 3 for `2.00`), and dividing by 3 with the same rounding mode gives `0.7` for the first and `0.67` for the second, because the result takes its scale from the dividend. A `BigDecimal` used as a map key or in a set for "the same amount" is a bug waiting for a different code path to supply a different scale.

## Parsing and conversion: no silent rounding

User and API input arrives as decimal text, so one conversion point is unavoidable. `ofMajor` moves the decimal point by the currency's fraction digits, rounds to a whole number of minor units with a mode the caller must pass, and calls `longValueExact()`, which throws if the value does not fit. `parse` is the strict form: it passes `RoundingMode.UNNECESSARY`, which the `RoundingMode` documentation defines as asserting that the requested operation has an exact result, so no rounding is necessary, and an `ArithmeticException` is thrown if rounding would be needed.[^rounding] So `parse("EUR", "12.345")` and `parse("JPY", "12.5")` throw, while `"12.340"` loses nothing and is accepted. Input with more precision than the currency allows is an error to report to the caller, not a quantity to quietly drop.

## Arithmetic: exact or an exception

Addition, subtraction, negation and multiplication by a quantity use `Math.addExact`, `subtractExact`, `negateExact` and `multiplyExact`. The `Math` documentation notes that for `int` and `long` computations where overflow errors must be detected, the methods ending in `Exact` throw `ArithmeticException` on overflow.[^math] `arithmeticIsExactOrThrowsNeverWraps` covers the edges: `Long.MAX_VALUE + 1`, `Long.MIN_VALUE - 1`, the negation of `Long.MIN_VALUE` (which has no positive counterpart), doubling the maximum, and scaling the maximum by 1.5 all throw, while `MAX + 0` and `-MAX` succeed. Mixing currencies is a different class of error: `plus`, `minus` and `compareTo` throw `IllegalArgumentException` on a currency mismatch, because adding euros to dollars is a programmer error with no correct answer. `Money` does not convert; exchange rates are a separate service with their own rounding rule and time dependence, so conversion belongs outside this type.

A `long` of minor units spans about nine quintillion units, which covers every realistic ledger line; if a use case can exceed that (aggregate reporting in a currency with very small units), aggregate in `BigInteger` at the edge rather than widen the transaction type.

## Where BigDecimal belongs

A tax rate, a discount factor or a conversion rate is a decimal fraction, and the product of an integer of minor units and a fraction is generally not an integer. The method `times(BigDecimal factor, RoundingMode rounding)` does the multiplication in `BigDecimal` (built from `BigDecimal.valueOf(minorUnits)`), rounds to scale zero with the given mode, and converts back exactly. The rounding mode is a required parameter on purpose. The documentation for `BigDecimal` division is equally strict: when the exact quotient has a non-terminating decimal expansion and no scale or rounding mode is supplied, `divide` throws `ArithmeticException`.[^bigdecimal] The test confirms `1 / 3` throws and that `divide(3, 2, HALF_EVEN)` gives `0.33`.

## Rounding modes disagree only on the halfway cases

The parameterized test `roundingModesDisagreeOnlyOnTheHalfwayCases` multiplies minor units by 0.5, so odd inputs are exactly halfway:

| Input (minor units) × 0.5 | Exact | HALF_UP | HALF_EVEN | FLOOR | CEILING |
| --- | --- | --- | --- | --- | --- |
| 5 | 2.5 | 3 | 2 | 2 | 3 |
| 7 | 3.5 | 4 | 4 | 3 | 4 |
| -5 | -2.5 | -3 | -2 | -3 | -2 |
| -7 | -3.5 | -4 | -4 | -4 | -3 |
| 4 | 2 | 2 | 2 | 2 | 2 |

HALF_UP rounds ties away from zero; HALF_EVEN rounds ties to the even neighbour; FLOOR goes toward negative infinity and CEILING toward positive infinity, so for negatives they swap roles. The `RoundingMode` documentation describes HALF_EVEN as the mode that statistically minimizes cumulative error when applied repeatedly over a sequence of calculations, sometimes known as "banker's rounding".[^rounding] That is a property of sequences, which matters when many amounts are rounded and summed; it does not make HALF_EVEN correct for a rule that says "round half up", and many tax regimes specify the mode. The mode is policy: write it where the rule is written, not inside a helper. `UNNECESSARY` throws on the odd rows, which the test also asserts.

## Per-line versus total: a policy that changes the answer

Take three invoice lines of 10 cents each, taxed at 5 percent with HALF_UP. Rounding each line gives `10 × 0.05 = 0.5 → 1` cent per line, so 3 cents in total. Rounding the total gives `30 × 0.05 = 1.5 → 2` cents. Both are internally consistent; they differ by a cent, and `roundingEachLineVersusRoundingTheTotalIsAPolicyDecision` asserts 3 versus 2. Which is right is a rule from the tax authority or the contract, not a coding choice, and an invoice must say which it uses. The next lesson, on [allocation, rounding and conservation](/java-lld/allocation-rounding-and-conservation/), shows how to split a total across parts so that no cent appears or vanishes.

## Trade-offs and limits

| Choice | Benefit | Cost |
| --- | --- | --- |
| `long` minor units | Exact, fast, value equality, no scale | Bounded range; conversion at the edges |
| `BigDecimal` as the amount | Arbitrary precision | Scale-sensitive `equals`; callers must manage scale and rounding |
| Unchecked `long` arithmetic | Simplest | Silent wraparound |
| Required rounding mode | Policy is visible | One more argument everywhere |
| Currency in the type | Mismatch cannot compile into an answer | No implicit conversion |

This type does not model cryptocurrencies with sub-unit precision, financial instruments quoted to many decimals, or per-currency rounding increments such as cash rounding to the nearest 5 cents. It also uses the JDK's currency data, so a currency whose minor unit changes would need an updated runtime; test with the currencies you actually serve. And it is not persistence: a database column's type, scale and rounding are a separate boundary, covered later.

## Exercise

Add `Money.splitTax(BigDecimal rate, RoundingMode mode, Money... lines)` returning the tax as one `Money`.

1. Provide two variants, `perLine` and `onTotal`, and name them so the policy is visible.
2. Test the three-line example and a case where both policies agree.
3. Test a JPY invoice (zero fraction digits) and a BHD invoice (three).
4. Test overflow: a total that overflows `long` must throw rather than wrap.

**Acceptance criteria:** no `double` anywhere; the mode is a parameter; each overflow case asserts `ArithmeticException`; mixing currencies in `lines` throws `IllegalArgumentException`.

<details class="knowledge-check">
<summary>Why store minor units in a long, and which three decisions must be explicit rather than defaulted?</summary>

A `long` of minor units is exact, has value equality with no scale, and cannot hide a fraction of a cent; the currency determines how many digits a minor unit has, so JPY has none and BHD has three. The three explicit decisions are rounding (a required `RoundingMode`, with `parse` using `UNNECESSARY` so extra precision is an error), overflow (the `Exact` arithmetic methods throw instead of wrapping), and currency (mixing throws and no conversion is implied). `BigDecimal` is used only for rates and factors, where equality of scale (2.0 versus 2.00) would otherwise bite.

For the exercise: the two tax policies give 3 versus 2 cents on three 10-cent lines at 5 percent with HALF_UP; both named variants must be tested, and an overflowing total must throw.

</details>

**Takeaway:** keep money as an exact integer of a currency's minor units in an immutable type, confine `BigDecimal` to rates and parsing, and make rounding mode, overflow behaviour and currency mismatch visible decisions with tests for the halfway and boundary cases.

Evidence: [Money.java](/examples/java-lld/src/main/java/lld/m07/moneyminorunitsandbigdecimal/Money.java), [MoneyTest.java](/examples/java-lld/src/test/java/lld/m07/moneyminorunitsandbigdecimal/MoneyTest.java). Run `mvn -Dtest='lld.m07.moneyminorunitsandbigdecimal.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 20 tests, 0 failures. Related: [keys, constraints and invariants](/system/learn/keys-constraints-and-invariants/), [design a payment system](/system/learn/design-a-payment-system/).

## References

[^bigdecimal]: Oracle, [BigDecimal (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/math/BigDecimal.html): unscaled value and scale; cohorts of equal numerical value; `equals` requires equal scale while the natural ordering does not; `hashCode` differs for 2.0 and 2.00; `new BigDecimal(double)` yields the exact binary value; `divide` throws on a non-terminating expansion.
[^rounding]: Oracle, [RoundingMode (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/math/RoundingMode.html): definitions of the modes including `HALF_UP`, `HALF_EVEN` (statistically minimizes cumulative error over a sequence of calculations) and `UNNECESSARY` (no rounding allowed, `ArithmeticException` otherwise).
[^currency]: Oracle, [Currency (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Currency.html): `getDefaultFractionDigits` equals the ISO 4217 minor unit (2 for the euro, 0 for the yen) and is -1 for pseudo-currencies.
[^math]: Oracle, [Math (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html): the `Exact` methods throw `ArithmeticException` on `int` and `long` overflow.
[^iso]: SIX, [ISO 4217 currency codes](https://www.six-group.com/en/products-services/financial-information/market-reference-data/data-standards.html): the standard list of currency codes with minor unit information.
[^fowler]: Martin Fowler, [Money](https://martinfowler.com/eaaCatalog/money.html), Patterns of Enterprise Application Architecture: a dedicated type to handle currencies and to avoid losing pennies through rounding.
