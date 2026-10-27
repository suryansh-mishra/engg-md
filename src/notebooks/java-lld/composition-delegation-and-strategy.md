---
title: "Composition, delegation and strategy"
subtitle: "Pull a decision that varies into a collaborator the object delegates to, name it when it has identity and state, and use a plain lambda when it is one expression."
description: "Build a parking lot whose spot-allocation policy is a Strategy object and whose fee rule is a lambda, compare it with a subclass-per-policy design, and test any strategy against any fee rule without writing a new class."
readingTime: "13 min"
---

Two classes can share behavior by **inheritance**, where one is a kind of the other, or by **composition**, where one holds the other and **delegates** a part of its work to it. Inheritance is decided at compile time, for the whole object, and couples the child to the parent's internals. Composition is decided when you wire the object, per decision, and couples the holder only to a small interface. **Strategy** is the composition pattern for one specific situation: you have several interchangeable ways to do the same thing and want to choose among them from outside. Refactoring.Guru states its intent as defining a family of algorithms, putting each in a separate class and making their objects interchangeable.[^rg] This lesson uses a parking lot to show when that is worth it and when a lambda is enough.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/composition-delegation-and-strategy.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/composition-delegation-and-strategy.svg" width="960" height="540" loading="lazy" alt="A ParkingLot delegating to an AllocationStrategy object (nearest, best fit, random) and a fee lambda, beside an inheritance tree where each strategy and fee rule combination needs its own subclass." /></a>
  <figcaption>Figure 1. Composition: three strategies and two fee rules give six combinations from five small parts. Inheritance: one subclass per combination.</figcaption>
</figure>

## The variation

A parking lot has spots with a size and a distance from the entrance; vehicles have a size. Three allocation policies are wanted:

- **Nearest entrance**: the closest spot that fits.
- **Best fit**: the smallest spot that fits, so large spots stay free for large vehicles.
- **Random**: spread wear across spots, with a seeded generator for testing.

A second, independent decision is the fee: hourly (rounded up to whole hours) or a flat rate. Everything else, which spots are free, ticket numbers and releasing a spot, is the same in every configuration.

## The subclass design

The inheritance version makes the policy an overridable method. `InheritedLot` is abstract with `choose(free, vehicle)`, and `Nearest` and `SmallestFirst` override it. For two policies this is tidy and small. It stops working when the second axis arrives. If the fee rule is also an overridable method, each combination is a class: two policies and two fees make four subclasses, three policies and two fees make six, and a clock or capacity rule makes it worse, because the number of classes is the product of the options. The choice is also baked into the type. To switch a running lot from nearest to best fit at peak hours, you must build a different object, which means moving its occupancy state across. The tests include `inheritedAndComposedVersionsChooseTheSameSpots` to confirm both designs choose the same spots; the difference is only in how they scale.

## The composition design

The composed `ParkingLot` owns what is truly its own, the spots and the active tickets, and delegates two decisions through constructor parameters:

```java
public ParkingLot(List<Spot> spots, AllocationStrategy strategy, Clock clock, ToIntFunction<Duration> feeCents)

public interface AllocationStrategy {
    Optional<Spot> choose(List<Spot> candidates, Vehicle vehicle);
}
```

The lot does the filtering before it delegates: candidates are free spots that already fit the vehicle, so each strategy only ranks. `NearestEntrance` is one `Comparator` over distance then id. `BestFit` ranks by spot size, then distance, then id. `RandomSpot` holds a `RandomGenerator` supplied by the caller, so a test passes `new Random(42)` and gets a reproducible sequence. The tests pin the behavior with concrete spots: with a large spot at distance 1, a small spot at 5 and two medium spots at 3 and 2, a small vehicle gets spot 1 under nearest (wasting the large spot) and spot 2 under best fit, and a medium vehicle gets spot 4 under best fit.

Because the two decisions are independent parameters, any combination works. `anyStrategyComposesWithAnyFeeRuleWithoutANewClass` is a parameterized test over three strategies and two fee rules, six cases. It parks a medium vehicle, advances a settable clock by 90 minutes, leaves, and checks 400 cents for hourly (two started hours at 200) or 500 for flat, and that the spot count returns to full. Six behaviors came from five small classes and lambdas, with no combination class.

## A failure trace: the strategy that breaks its contract

A strategy is a collaborator the lot does not control. Its Javadoc contract says the lot passes only free spots that fit, never an empty list, and that the result must be one of the candidates. Here is what happens when it is wrong:

1. A buggy strategy ignores its argument and returns `new Spot(99, 0, LARGE)`, a spot that is not in the lot.
2. If the lot trusted the result it would store a ticket for spot 99 and mark nothing real as occupied; the next vehicle could be given the same real spot, and two cars end up on one space.
3. The lot checks `candidates.contains(chosen)` after the call and throws `IllegalStateException("strategy chose a spot that was not offered")`. A second broken strategy that returns `Optional.empty()` for a non-empty list is rejected with its own message.
4. The test `lotRejectsAStrategyThatBreaksItsContract` covers both. A third test, `lotOffersOnlyFreeFittingSpotsAndNeverAnEmptyList`, uses a spy strategy to prove the lot's half of the contract: a large vehicle is offered only spot 1, and when no large spot is left the strategy is not called at all.

This is the same lesson as the previous one: a replaceable part needs a written contract and a check at the boundary, because the point of the design is that other people will write the parts.

## Policy object or lambda

`AllocationStrategy` is an interface with named classes. The fee rule is a bare `ToIntFunction<Duration>`:

```java
private static final ToIntFunction<Duration> HOURLY = d -> (int) ((d.toMinutes() + 59) / 60) * 200;
private static final ToIntFunction<Duration> FLAT = d -> 500;
```

The difference is deliberate. A fee is one stateless expression from duration to cents; a name, a class and a file would add nothing. Refactoring.Guru notes that languages with functional types let you express strategies as anonymous functions without extra classes and interfaces.[^rg] An allocation policy earns a named type for several reasons: it has parameters or state (`RandomSpot` holds a generator), it has a contract that deserves Javadoc and its own tests, you want to log or display its name, and it may later need a second method. The rule of thumb is that a strategy starts as a lambda and is promoted to a class when it grows state, a name worth printing or a contract worth documenting. In Java the promotion is cheap because callers pass the same type either way.

## Trade-offs

| Question | Subclass per policy | Strategy object | Lambda |
| --- | --- | --- | --- |
| Classes for 3 policies and 2 fees | 6 | 5 | 2 constants and 3 classes |
| Switch at runtime | Replace the object | Pass a different collaborator | Pass a different function |
| Policy with state | Fields on each subclass | Fields on the strategy | Captured variables, easy to hide |
| Testing a policy alone | Needs the whole lot | A plain function call | A plain function call |
| Documentation of a contract | On the abstract method | On the interface | In a comment, easy to forget |
| Fits when | Two or three fixed variants | Several named, stateful variants | One stateless expression |

## When not to use Strategy

Refactoring.Guru's own caution is that if you only have a couple of algorithms that rarely change, there is no real reason to overcomplicate the program with new classes and interfaces, and that clients must know the differences between strategies to choose one.[^rg] Do not extract a strategy for a branch that has one implementation and no pending second. A boolean field and an `if` is the honest design for two cases that change together. Do not use Strategy to hide a decision the caller must understand: if choosing "best fit" changes who gets a spot, the people configuring it need to know, and a flag with a documented effect may be clearer than a type. Do not let strategies reach back into the context: if a strategy needs five fields from the lot, the interface is wrong and the data belongs in the `choose` arguments, as `candidates` and `vehicle` do here. Strategy also differs from Command: both parameterize an object with an action, but Strategy describes different ways of doing the same thing, while Command turns an operation into an object to queue, store or undo, which is the topic of a later lesson.[^rg]

## Exercise

Add a fourth strategy, `PreferFloor(int floor)`, to a lot whose spots gain a `floor` field, and one more fee rule.

1. Write `PreferFloor` as a class with a documented contract, and write the extra fee rule as a lambda.
2. Add them to the parameterized combination test without creating any combination class.
3. Write a test that a strategy returning a non-offered spot is rejected.
4. Write down which of your new parts could have been a lambda and which could not, and why.

**Acceptance criteria:** no existing strategy is edited; the combination test has one row per strategy and fee pair; the contract-violation test fails if you remove the lot's `contains` check; and the explanation names state, a name or a contract as the reason for each class.

<details class="knowledge-check">
<summary>Why does composition scale better than subclassing here, and when is a lambda enough?</summary>

Subclassing ties each combination of allocation policy and fee rule to its own class, so two independent decisions multiply into the product of the options, and the choice is fixed in the object's type. Composition makes each decision a constructor parameter, so any strategy works with any fee rule, each part is tested alone and the lot can be rewired without changing its own code. A lambda is enough for a stateless one-expression rule like the fee; promote it to a named class when it needs state (a generator), a name or a contract worth documenting.

For the exercise: `PreferFloor` takes a parameter so it is a class; the extra fee rule is stateless so a lambda is enough; removing the `contains` check should make the contract test fail.

</details>

**Takeaway:** delegate the decision that varies, keep the contract on the interface and check it at the boundary, use a class when the policy has state or a name, and a lambda when it is one expression.

Evidence: [ParkingLot.java](/examples/java-lld/src/main/java/lld/m05/compositiondelegationandstrategy/ParkingLot.java), [AllocationStrategy.java](/examples/java-lld/src/main/java/lld/m05/compositiondelegationandstrategy/AllocationStrategy.java), [NearestEntrance.java](/examples/java-lld/src/main/java/lld/m05/compositiondelegationandstrategy/NearestEntrance.java), [BestFit.java](/examples/java-lld/src/main/java/lld/m05/compositiondelegationandstrategy/BestFit.java), [RandomSpot.java](/examples/java-lld/src/main/java/lld/m05/compositiondelegationandstrategy/RandomSpot.java), [InheritedLot.java](/examples/java-lld/src/main/java/lld/m05/compositiondelegationandstrategy/demo/InheritedLot.java). Run `mvn -Dtest='lld.m05.compositiondelegationandstrategy.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 63 test executions, 0 failures; the concurrent parking test runs 50 times. Related: previous lesson [dependency inversion and seams](/java-lld/dependency-inversion-and-seams/), next [construction, factories and builders](/java-lld/construction-factories-and-builders/), [template method and the cost of inheritance](/java-lld/template-method-and-inheritance-cost/), [design a ticket booking system](/system/learn/design-a-ticket-booking-system/).

## References

[^rg]: Refactoring.Guru, [Strategy](https://refactoring.guru/design-patterns/strategy): intent; applicability when variants of an algorithm should be switchable and when many similar classes differ only in one behavior; the caution about a couple of rarely changing algorithms; the note on anonymous functions; the comparison with Command. Secondary source; read in full.
