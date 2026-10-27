---
title: "The open-closed principle and extension points"
subtitle: "Choose between a seam that accepts new behavior without edits and a sealed type that makes every missing case a compile error, and pay for neither until a real change asks for it."
description: "Add the same pricing promotion two ways, as a new DiscountRule lambda and as a new case in a closed enum switch, then compare files touched, silent-failure modes and compile-time safety against a sealed shipping hierarchy."
readingTime: "13 min"
---

The **open-closed principle** says that code should be open to extension and closed to modification: you add new behavior by adding code, not by editing code that already works. As a slogan it hides a choice. "Open" needs a place where new behavior can plug in, an **extension point**, and every extension point has a cost: an interface to maintain, a contract to document and a way for extensions to misbehave. There is also a legitimate opposite, a deliberately *closed* set whose compiler-checked exhaustiveness is the feature. This lesson implements both on one pricing problem and compares them on the change that actually happens.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/ocp-and-extension-points.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/ocp-and-extension-points.svg" width="960" height="540" loading="lazy" alt="Two pricing designs: a calculator accepting DiscountRule lambdas with a clamp, and an enum switch whose default silently returns full price, beside a sealed ShippingMethod switch that fails to compile when a case is missing." /></a>
  <figcaption>Figure 1. Adding a promotion: an open rule list needs zero edits to the calculator; a closed enum switch needs an edit and fails silently if the edit is forgotten; a sealed hierarchy fails at compile time.</figcaption>
</figure>

## The change being absorbed

Product asks for promotions, one at a time: ten percent off, a flat amount off above a minimum, every second unit of one product free, and next quarter something nobody has thought of. The domain objects are small. A `Cart` is an immutable list of items with `subtotal()`; each `Item` has a SKU, quantity and `BigDecimal` unit price. The question is how pricing code absorbs the next promotion.

## Way one: a closed switch

The first implementation is what most teams write on day one. Promotions are an enum and pricing is a `switch`:

```java
public static BigDecimal price(Cart cart, Promotion promotion) {
    BigDecimal subtotal = cart.subtotal();
    switch (promotion) {
        case TEN_PERCENT:
            return subtotal.multiply(new BigDecimal("0.90"));
        default:
            return subtotal;
    }
}
```

Adding a promotion is a three-step edit across files that already work: add an enum constant, add a branch, rerun tests that you hope cover the neighbours. The `default` branch is the hazard. The enum has a constant `HAPPY_HOUR`, but nobody added its branch, and the code compiles. The test `closedSwitchSilentlyIgnoresAPromotionNobodyImplemented` shows the result: the happy-hour cart is priced at the full subtotal of 18.00. No exception, no log line. JEP 441 describes this failure mode directly: a match-all clause means that if someone later adds another constant, "we will only discover the new constant value if it shows up at run time", and it adds the remark that this might happen "maybe not even then".[^jep441] Here a customer eventually notices that a promotion advertised on the website does nothing.

## Way two: an extension point

The second implementation introduces one small interface and makes the calculator depend on it:

```java
@FunctionalInterface
public interface DiscountRule {
    BigDecimal discountFor(Cart cart);
}

public BigDecimal price(Cart cart) {
    BigDecimal subtotal = cart.subtotal();
    BigDecimal best = BigDecimal.ZERO;
    for (DiscountRule rule : rules) {
        BigDecimal offered = Objects.requireNonNull(rule.discountFor(cart), "a rule returned null");
        if (offered.compareTo(best) > 0) best = offered;
    }
    return subtotal.subtract(best.min(subtotal));
}
```

Built-in rules live in a `Rules` factory: `percentOff`, `flatOff(amount, minimumSubtotal)` and `everyNthFree(sku, groupSize)`. Each validates its arguments when created, so `percentOff(101)` and `everyNthFree("tea", 1)` throw `IllegalArgumentException` before any cart is priced. To add the next promotion you write a new rule and pass it in. The test `newRuleNeedsNoChangeToTheCalculator` defines "mugs are free" as a lambda inside the test itself, hands it to an unchanged `PriceCalculator`, and gets a price of 10.00. The calculator file was not opened.

An extension point is a contract, and a contract needs writing down. The interface Javadoc says a rule must be pure and must not return a negative amount, and the calculator enforces its side regardless: the discount is clamped to the range from zero to the subtotal, and a `null` result throws a `NullPointerException` with a message naming the cause. `anExtensionCannotMakeThePriceNegativeOrASurcharge` proves it with a rule that offers 1000 (price becomes zero, not negative) and a rule that offers -5 (price stays at the subtotal, not higher). The policy that only the best rule applies, and that rules do not stack, is documented in the class and pinned by `bestSingleRuleWins`: ten percent off 18.00 is 1.80, two free teas at 2.50 is 5.00, so the price is 13.00. If the business later wants stacking, that is a modification to the calculator, and deliberately so; the extension point opened the *rule* axis and not the *combination policy* axis.

## A failure trace: the forgotten promotion

Compare what happens when the same change, "add happy hour", is half-done in each design.

1. A developer adds the `HAPPY_HOUR` constant to the enum and ships it to the promotions editor. Marketing configures it.
2. In the closed design nothing else is required to compile. The switch reaches `default` and returns the subtotal. The test suite passes because no test mentions the new constant.
3. In the open design the developer cannot "add the constant" without writing a rule, since a rule is the unit of extension. There is no half-finished state to ship: either `Rules.happyHour()` exists and is passed to the calculator, or the promotion does not exist.
4. If the rule is wrong, for example it returns a huge amount, the calculator clamps it and the damage is bounded by the subtotal.

The open design replaces a silent omission by a missing object, which is a much easier bug to find. It does not remove the need for a test of the new rule; it only means that test is a small pure function call.

## The deliberate alternative: a closed set

Open extension is wrong for a different kind of choice. Shipping methods are a short fixed list the business owns, and adding one *should* touch every place that computes with it: fees, delivery estimates, labels. For that case `ShippingMethod` is a sealed interface with three records and the fee switch has no `default`:

```java
public sealed interface ShippingMethod {
    record Standard() implements ShippingMethod {}
    record Express() implements ShippingMethod {}
    record Pickup() implements ShippingMethod {}

    static int feeCents(ShippingMethod method) {
        return switch (method) {
            case Standard s -> 499;
            case Express e -> 1299;
            case Pickup p -> 0;
        };
    }
}
```

JEP 409 describes sealing as a way for a class or interface to control which others may implement it, with the permitted subtypes known to the compiler,[^jep409] and JEP 441 states that a switch expression must be exhaustive and that omitting the match-all clause is better precisely because the compiler can then flag a forgotten case.[^jep441] The test `SealedExhaustivenessCompileTest` makes the claim concrete. It compiles two source strings in memory with the JDK's `javax.tools` compiler, writing no files: one with all cases compiles with no errors, and one with a case missing reports the diagnostic code `compiler.err.not.exhaustive`. That is the property you buy: the sealed design makes the compiler list every switch you must update, the opposite of the open design, which makes sure that you do not have to update any.

## Trade-offs

| Question | Closed enum switch | Open `DiscountRule` list | Sealed hierarchy with switch |
| --- | --- | --- | --- |
| New behavior costs | Edit an enum and a switch | Add one object | Add a permitted type, fix every switch |
| Files touched for a new case | Two or more, existing | None existing | The type plus each switch the compiler finds |
| Forgotten case | Silent (`default`) | Not possible to forget a rule that does not exist | Compile error |
| Who can extend | Only this team | Any caller, so the contract must be defended | Only this team, on purpose |
| Misbehaving extension | n/a | Needs clamping, null checks, documentation | n/a |
| Cost to read | One method | An interface, factories, a policy note | A switch per operation |
| Fits when | Throwaway code | Many variants, authored by different people over time | A small fixed set, many operations |

## When not to open the design

Speculative extension points cost real money. An interface with one implementation and no second in sight is indirection that the next reader must trace. Do not introduce `DiscountRule` for a system that has one promotion and no sign of a second; write the three lines and refactor on the second occurrence, when you know what varies. Be especially wary of plug-in mechanisms for things only your team will ever extend: a sealed type or a plain method is easier to change, because nobody outside owns a published contract. Also do not make the *wrong axis* open. The rule list above is open to new rules but closed to new combination policies; pretending it is open to both produces an interface with enough parameters to express anything and a contract that no one can state. Open the axis that changed twice, and leave the rest closed.

## Exercise

Add one pricing rule two ways: first as an `enum` branch in a closed switch, then as a `DiscountRule` lambda, for "a flat 5.00 off carts of at least 40.00 on the first day of the month".

1. Count the existing files you edited in each approach and write the numbers down.
2. Introduce the closed-switch version with a `default` and show that forgetting the branch is invisible to the tests; then rewrite the switch with no `default`, as a sealed type, and show the compiler rejects the missing case.
3. For the rule version inject a `Clock` so the test does not depend on the real date.
4. Add a test that a rule returning more than the subtotal still gives a price of zero.

**Acceptance criteria:** the rule version edits no existing file; the closed version has a test that fails when a case is forgotten after you remove the `default`; the clock-based test passes at both a qualifying and a non-qualifying date; and you can state in one sentence which axis you left closed.

<details class="knowledge-check">
<summary>What did the closed switch do silently, and which design makes the compiler report a forgotten case?</summary>

The closed enum switch had a `default` branch that returned the full subtotal, so a promotion constant with no branch priced carts at 18.00 without any error. The open rule list cannot half-add a promotion, because the unit of extension is a rule object, and the calculator clamps bad rule output. The sealed hierarchy with a `default`-free switch is the one that makes the compiler report the forgotten case, shown by the in-memory compile test that yields `compiler.err.not.exhaustive`.

For the exercise: the lambda version touches zero existing files, the enum version touches the enum and the switch; the axis left closed is how multiple rules combine (the best one wins, no stacking).

</details>

**Takeaway:** open the axis that has already changed twice with a documented, defended extension point; close the axis that should force a compile error when it grows; and never add either until a real change shows which you need.

Evidence: [PriceCalculator.java](/examples/java-lld/src/main/java/lld/m05/ocpandextensionpoints/PriceCalculator.java), [Rules.java](/examples/java-lld/src/main/java/lld/m05/ocpandextensionpoints/Rules.java), [DiscountRule.java](/examples/java-lld/src/main/java/lld/m05/ocpandextensionpoints/DiscountRule.java), [ShippingMethod.java](/examples/java-lld/src/main/java/lld/m05/ocpandextensionpoints/ShippingMethod.java), [EnumSwitchPricing.java](/examples/java-lld/src/main/java/lld/m05/ocpandextensionpoints/demo/EnumSwitchPricing.java). Run `mvn -Dtest='lld.m05.ocpandextensionpoints.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 9 tests, 0 failures. Related: previous lesson [cohesion, coupling and SRP](/java-lld/cohesion-coupling-and-srp/), next [Liskov, interface segregation and behavioral contracts](/java-lld/liskov-isp-and-behavioral-contracts/), earlier [invariants and illegal states](/java-lld/invariants-and-illegal-states/).

## References

[^jep441]: OpenJDK, [JEP 441: Pattern Matching for switch](https://openjdk.org/jeps/441): a switch expression must be exhaustive; a match-all `default` prevents the compiler from reporting a forgotten case or a newly added constant, which is then discovered only at run time. Read the exhaustiveness sections.
[^jep409]: OpenJDK, [JEP 409: Sealed Classes](https://openjdk.org/jeps/409): a sealed class or interface restricts which classes may extend or implement it through a `permits` clause; records are implicitly final; a permitted subclass may be `non-sealed` to reopen its part of the hierarchy. Read in full.
