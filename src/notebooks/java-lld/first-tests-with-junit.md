---
title: "First tests with JUnit"
subtitle: "Write eight behaviours of one small class as executable specifications, learn what each assertion and annotation does, and see why a rejected change must leave state untouched."
description: "Build and test a bounded Counter with JUnit: arrange-act-assert, assertThrows, two parameterized tests, boundary and overflow cases, failure atomicity, and the per-method instance lifecycle that isolates tests."
readingTime: "13 min"
---

A test is a small program that sets up a situation, performs one action and checks one outcome, and a good one fails for exactly one reason. This lesson uses a deliberately plain class, a counter that must stay between zero and a limit, so that the attention goes to the testing mechanism and not to the domain. By the end you will have read eight behaviours written as tests, know what each JUnit feature does, and be able to say why a rejected change is not allowed to half-happen.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/first-tests-with-junit.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/first-tests-with-junit.svg" width="960" height="540" loading="lazy" alt="Left: the value line of a Counter from 0 to limit 10 with the accepted range shaded and an attempted decrement from 0 and an increment from 10 shown as rejected arrows that leave the value unchanged. Right: the eight behaviours grouped under initial state, valid change, rejected change, reset, constructor validation and isolation, with the two parameterized tests marked." /></a>
  <figcaption>Figure 1. The counter's rule is an interval. Eight tests cover its inside, its two edges, the failure behaviour, reset, construction and isolation.</figcaption>
</figure>

## The class under test

`Counter` holds an `int` value that must stay in the closed range from 0 to a limit. Its public contract is five methods, and every rule is in the code:

```java
public final class Counter {
    private final int initial;
    private final int limit;
    private int value;

    public Counter(int initial, int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive: " + limit);
        }
        if (initial < 0 || initial > limit) {
            throw new IllegalArgumentException("initial must be in [0, " + limit + "]: " + initial);
        }
        this.initial = initial;
        this.limit = limit;
        this.value = initial;
    }

    public void add(int delta) {
        // long arithmetic: value + delta cannot overflow because both are int-sized
        long result = (long) value + delta;
        if (result < 0 || result > limit) {
            throw new IllegalStateException(
                    "value " + value + " + " + delta + " is outside [0, " + limit + "]");
        }
        value = (int) result;
    }
    // value(), increment(), decrement() (both call add), reset() omitted here
}
```

Three Java ideas appear, and each is covered properly later. A `final` field is assigned once, in the constructor, which is why `initial` and `limit` can never change; [classes, construction and initialization order](/java-lld/classes-construction-and-initialization-order/) explains what the compiler guarantees about that. An `if` that throws at the top of a method is a **precondition check**: invalid input is rejected before any state is touched. And the `long` in `add` is a defensive choice you should understand rather than copy blindly. The Java Language Specification says integer operators "do not indicate overflow or underflow in any way" and that if an integer addition overflows, the result is the low-order bits of the mathematical sum, so its sign differs from the true sum's.[^jls-overflow] With `int result = value + delta`, adding `Integer.MAX_VALUE` to a value of 1 would wrap to a negative number. Because `value` is never negative, a wrapped sum is always negative here and the `result < 0` check would still reject it; I ran that variant against all fourteen test executions and it passed them. The `long` widening makes the check exact, so correctness no longer depends on that small argument. [Primitives, strings, boxing and overflow](/java-lld/primitives-strings-boxing-and-overflow/) returns to this in depth, including a case where the wrapped value is *not* caught.

Notice also what the class does not do: it is not thread-safe, and its Javadoc says so. It is meant to be confined to one thread. [Data races and happens-before](/os/data-races-and-happens-before/) explains what goes wrong when two threads share it, and the walkthrough lesson adds a lock where the rule requires one.

## Anatomy of one test

```java
@Test
void decrementBelowZeroIsRejected() {
    Counter counter = new Counter(0, 10);

    IllegalStateException failure = assertThrows(IllegalStateException.class, counter::decrement);

    assertEquals("value 0 + -1 is outside [0, 10]", failure.getMessage());
}
```

The pattern is **arrange, act, assert**: build the objects, perform the one action, check the outcome. Here the act and assert are fused because the thing being checked is that an exception is thrown. The pieces:

- `@Test` marks a method for JUnit to run. JUnit's user guide says test classes and methods need not be public but must not be private.[^junit-methods] This course omits `public`, as the guide recommends.
- `assertThrows(type, executable)` runs the code and fails the test unless it throws that type; it returns the exception so you can examine it. The JUnit guide's own example checks a division by zero and then asserts on the message.[^junit-assert]
- `counter::decrement` is a **method reference**, and `() -> large.add(Integer.MAX_VALUE)`, which appears below, is a **lambda**. Both mean "a piece of code, not yet run, handed to `assertThrows` so that it can run it inside its own try block". If you wrote `counter.decrement()` directly the exception would escape before `assertThrows` could catch it. You only need that reading now; [lambdas, functional interfaces and streams](/java-lld/lambdas-functional-interfaces-and-streams/) explains the mechanism.
- `import static org.junit.jupiter.api.Assertions.assertEquals;` lets the test write `assertEquals` without `Assertions.`. A single-static-import declaration makes the static members with that name available under their simple name in the compilation unit.[^jls-static] It is only a naming convenience.
- This course writes the expected value first: `assertEquals(expected, actual)`. Keeping one order makes failure messages readable.

## The eight behaviours

`CounterTest` has eight test methods. Two are parameterized, so JUnit runs the file's methods fourteen times in total.

| # | Behaviour | Method | Kind |
| --- | --- | --- | --- |
| 1 | A new counter holds its initial value | `newCounterStartsAtItsInitialValue` | Single |
| 2 | `increment` adds one, repeatedly | `incrementAddsOne` | Single |
| 3 | `add` accepts positive, negative and zero deltas, including reaching exactly 0 and exactly the limit | `addAppliesPositiveZeroAndNegativeDeltas` | Parameterized, 4 rows |
| 4 | Going below 0 is rejected with a precise message | `decrementBelowZeroIsRejected` | Single |
| 5 | A rejected change leaves the value unchanged, even for an overflowing delta | `rejectedChangesLeaveTheValueUnchanged` | Single |
| 6 | `reset` returns to the initial value, not to zero | `resetReturnsToTheInitialValueNotToZero` | Single |
| 7 | The constructor rejects four invalid argument pairs | `constructorRejectsInvalidArguments` | Parameterized, 4 rows |
| 8 | Two counters do not share state | `separateCountersDoNotShareState` | Single |

The third row of the table is written like this:

```java
@ParameterizedTest(name = "start {0} + delta {1} = {2}")
@CsvSource({
    "0, 5, 5",
    "5, -5, 0",
    "4, 0, 4",
    "7, 3, 10",
})
void addAppliesPositiveZeroAndNegativeDeltas(int start, int delta, int expected) {
    Counter counter = new Counter(start, 10);
    counter.add(delta);
    assertEquals(expected, counter.value());
}
```

`@ParameterizedTest` replaces `@Test`, and each `@CsvSource` record becomes one invocation, converted to the method's parameter types. JUnit documents `@CsvSource` with inline records such as `"apple, 23"`.[^junit-param] The point of choosing the rows is boundary coverage: row two reaches exactly the lower edge, row four reaches exactly the upper edge, row three proves a zero delta is allowed. A test that only uses `5 + 5` would pass for an implementation that rejects both edges. Parameterizing removes the copy-paste, but it does not remove the need to choose rows with a reason.

The seventh behaviour has the converse shape: four rows that must all throw, covering a zero limit, a negative limit, a negative initial value and an initial value above the limit. Each row targets a different `if` branch in the constructor, so each is a separate way the code could be wrong.

## Why a rejected change must leave state untouched

Test five carries the most design weight:

```java
Counter counter = new Counter(10, 10);
assertThrows(IllegalStateException.class, counter::increment);
assertEquals(10, counter.value());

Counter large = new Counter(1, Integer.MAX_VALUE);
assertThrows(IllegalStateException.class, () -> large.add(Integer.MAX_VALUE));
assertEquals(1, large.value());
```

The property is called **failure atomicity**: an operation either succeeds completely or fails and leaves the object as it was. The implementation achieves it by computing `result` into a local variable, checking it, and assigning `value` last. If the assignment came first, a thrown exception would leave a counter that has already moved out of range, and the next caller would see a state the class promised never to produce. The second half of the test exists because of the overflow rule above: `1 + Integer.MAX_VALUE` does not fit in an `int`, and the `long` arithmetic makes the check see the true sum.

A short failure trace shows what the tests catch. I ran this mutation on a scratch copy of the class:

1. Someone "simplifies" `add` to `value = value + delta;` followed by the range check, so the value is written before it is validated.
2. Thirteen of the fourteen test executions still pass, because every other test either succeeds or only checks that an exception is thrown.
3. `rejectedChangesLeaveTheValueUnchanged` fails with `expected: <10> but was: <11>`: the increment at the limit threw, but the counter had already moved to 11.
4. That one assertion is the only thing standing between this change and a counter that reports a value outside its own rule after every rejected call.

The lesson is that a test protects only what it names. Without the `assertEquals(10, counter.value())` line after the `assertThrows`, this mutation would pass every test.

## Isolation: a new instance per test method

```java
class InstanceLifecycleTest {
    private int constructedFor = 0;

    @Test void firstTestSeesAFreshInstance()  { constructedFor++; assertEquals(1, constructedFor); }
    @Test void secondTestAlsoSeesAFreshInstance() { constructedFor++; assertEquals(1, constructedFor); }
}
```

Both tests pass in either order, because JUnit creates a new instance of the test class before each test method; the user guide calls this the "per-method" lifecycle and says it is the default, chosen to avoid side effects from mutable test-instance state.[^junit-life] This is why test eight can exist at all in the shape it has, and why an instance field in a test class is safe as a starting value but not as a place to remember something between tests. If your tests only pass when run in a certain order, they share state somewhere, and the fix is to build fresh objects inside each test.

## Edge cases to name before you write tests

- **Boundaries**: values at 0 and at the limit are legal; one step outside each is not. Test the edge and the first illegal value.
- **Zero and identity**: `add(0)` must not throw and must not change the value.
- **Negative deltas**: decrementing is just adding a negative; both go through the same check.
- **Overflow**: a delta that is legal as an `int` but whose sum is not.
- **Reset semantics**: "reset" means to the constructor's initial value; a test with `initial = 0` would pass for a wrong implementation, which is why test six uses 4.
- **Messages**: asserting the exact message pins a contract that callers or logs may rely on; do it only when the message is part of the contract.

## Trade-offs in how to write tests

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| One behaviour per test method | The failing name tells you what broke | More methods | Default |
| Parameterized rows | No copy-paste; boundaries listed in one place | A failing row is less readable than a named test | The same behaviour over several inputs |
| Assert on exception message | Pins an observable contract | Brittle if wording changes | The message is parsed or shown to users |
| Assert only the type | Resilient | Cannot distinguish two failure causes of one type | Cause is not part of the contract |
| Share state in fields | Short tests | Hidden coupling | Avoid; build in each test |

## Exercise: add a ninth behaviour

Add `addMany(int... deltas)` to a scratch copy of `Counter`, which applies the deltas in order and, if any one is rejected, leaves the counter exactly as it was before the call. Write the tests first.

Acceptance criteria: at least one parameterized test whose rows include an empty array equivalent, a sequence that reaches the limit exactly, and a sequence whose final delta is rejected; an assertion after the failing sequence that the value is the one from before the call, not the value after the earlier deltas; no test depends on another's state; run with `mvn -Dtest='lld.m01.counter.*Test' test` from `public/examples/java-lld` and record the counts.

<details class="knowledge-check">
<summary>Check your design</summary>

The key decision is how to get atomicity across several steps. Do not apply deltas one at a time to `value` and try to undo. Instead, accumulate a local `long total = value`, add each delta to it, and check the range after every addition (or only at the end if intermediate overshoot is allowed by your contract; state which you chose and test it). Only after the loop succeeds assign `value = (int) total`. Because nothing is written before the last check, there is nothing to undo.

A reasonable test set: (1) `addMany()` with no arguments leaves the value unchanged; (2) deltas `3, 4, 3` from 0 with limit 10 reach exactly 10; (3) deltas `5, 5, 1` from 0 throw `IllegalStateException` and the value is 0 afterwards, not 10; (4) `3, -4` from 0 with intermediate overshoot rejected throws and leaves 0. The third case is the one that fails for a naive "apply, then roll back on error" implementation if the rollback is forgotten, and it fails for an "apply directly" implementation always. If you allowed intermediate overshoot, say so in the Javadoc, because a reader cannot infer it.

</details>

**Takeaway:** A test names one behaviour and fails for one reason. Choose inputs at the edges, check that a rejected operation leaves state unchanged, and rely on JUnit's per-method instances so that tests stay independent.

Evidence: [Counter.java](/examples/java-lld/src/main/java/lld/m01/counter/Counter.java), [CounterTest.java](/examples/java-lld/src/test/java/lld/m01/counter/CounterTest.java), [InstanceLifecycleTest.java](/examples/java-lld/src/test/java/lld/m01/counter/InstanceLifecycleTest.java). Run `mvn -Dtest='lld.m01.counter.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 16 tests (14 in `CounterTest`, 2 in `InstanceLifecycleTest`), 0 failures. The write-before-check mutation in the failure trace and the `int`-arithmetic variant were each run once on a scratch copy of `Counter`, outside the example project. Related: [the Java 21 baseline](/java-lld/java-21-baseline-and-project-layout/), and for how unit tests sit among other layers, [testing boundaries and a practical test portfolio](/deployments/testing-boundaries-and-a-practical-test-portfolio/).

## References

[^jls-overflow]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/index.html), §4.2.2 (integer operators "do not indicate overflow or underflow in any way") and §15.18.2 (on overflow of an integer addition, the result is the low-order bits of the mathematical sum, so its sign differs from the true sum's), as retrieved.
[^jls-static]: Oracle, JLS SE 21, §7.5.3 Single-Static-Import Declarations: it "imports all accessible static members with a given simple name from a class or interface", as retrieved.
[^junit-methods]: JUnit, [User Guide 6.1.3, "Writing Tests", "Class and method visibility"](https://docs.junit.org/6.1.3/user-guide/): "Test classes, test methods, and lifecycle methods are not required to be public, but they must not be private."
[^junit-assert]: JUnit, User Guide 6.1.3, "Assertions": the `assertThrows(ArithmeticException.class, () -> calculator.divide(1, 0))` example followed by an `assertEquals` on the message.
[^junit-param]: JUnit, User Guide 6.1.3, "Parameterized Classes and Tests": `@ParameterizedTest` with `@CsvSource({ "apple, 23", "banana, 42" })`.
[^junit-life]: JUnit, User Guide 6.1.3, "Test Instance Lifecycle": "JUnit creates a new instance of each test class before executing each test method ... This 'per-method' test instance lifecycle is the default behavior in JUnit Jupiter."
