---
title: "Lambdas, functional interfaces and streams"
subtitle: "A lambda is a short piece of code passed as a value to fill an interface with one abstract method. A stream is a lazy pipeline of such pieces that runs only when a terminal operation asks for a result."
description: "Write functional interfaces and lambdas that capture effectively final variables, build stream pipelines, observe laziness and short-circuiting through executed traces, and avoid the stream pitfalls: reuse, side effects, checked exceptions and unsafe parallelism."
readingTime: "14 min"
---

Earlier lessons in this module used `() -> ...` inside tests without explaining it. This lesson explains it from scratch. A *lambda expression* is a compact way to hand a piece of behaviour to a method: "when you need to price this order, run this calculation". Streams build on lambdas to describe a sequence of steps over data. They are convenient, and they have enough sharp edges (laziness, single use, hidden side effects, exceptions) that you need the rules before you use them in a design.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/lambdas-functional-interfaces-and-streams.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/lambdas-functional-interfaces-and-streams.svg" width="960" height="540" loading="lazy" alt="Left: a functional interface Discount with one abstract method apply, a lambda price arrow price minus 200 filling it, and a compose arrow joining two discounts. Right: a stream pipeline source, filter, map, terminal toList, with a trace table showing that without a terminal operation nothing runs, and with it elements flow one at a time: filter 1, filter 2, map 2, filter 3, filter 4, map 4. Below, three pitfall boxes: stream used twice throws, checked exception cannot cross a lambda, non-associative parallel reduction." /></a>
  <figcaption>Figure 1. A lambda fills a single-method interface. A stream does nothing until a terminal operation runs, and then pushes elements through the stages one at a time.</figcaption>
</figure>

## Functional interfaces

An *interface* is a set of method contracts, as in [interfaces, inheritance and dynamic dispatch](/java-lld/interfaces-inheritance-and-dynamic-dispatch/). A **functional interface** is one that has exactly one abstract method. The API documentation says "conceptually, a functional interface has exactly one abstract method"; default methods do not count because they have bodies, and "instances of functional interfaces can be created with lambda expressions, method references, or constructor references".[^fi-api]

```java
@FunctionalInterface
public interface Discount {
    long apply(long priceCents);

    default Discount then(Discount next) { return price -> next.apply(apply(price)); }

    static Discount percentOff(int percent) { ... return price -> price - price * percent / 100; }
    static Discount none()                  { return price -> price; }
}
```

`apply` is the single abstract method. The `@FunctionalInterface` annotation asks the compiler to reject the interface if it ever gains a second abstract method, which would silently break every lambda that implements it.[^fi-api] The default method `then` composes two discounts, and the static methods are factories.

A **lambda** writes the implementation inline: `price -> price - 200` means "a `Discount` whose `apply` takes `price` and returns `price - 200`". The compiler works out that the lambda is a `Discount` from where it is used. The test does this:

```java
Discount tenOff = Discount.percentOff(10);
Discount flatTwoHundred = price -> price - 200;
assertEquals(900, tenOff.apply(1000));
assertEquals(700, tenOff.then(flatTwoHundred).apply(1000));
```

Ten percent off 1000 is 900, then 200 off is 700. The test also asserts `percentOff(101)` throws `IllegalArgumentException`. In that line, `() -> Discount.percentOff(101)` is a lambda with no parameters that the test framework runs for you, which is the use you have seen since the first lesson.

The standard library already provides common shapes in `java.util.function`: `Function<T,R>` (one value in, one out), `Predicate<T>` (one value in, true or false out), `Supplier<T>` (nothing in, one out), `Consumer<T>` (one in, nothing out). Define your own, as `Discount` does, when a name carries meaning and the contract has rules ("must not be negative").

### Capturing variables

A lambda body may use local variables of the enclosing method, but only ones that never change after initialization. The specification states "any local variable ... used but not declared in a lambda expression must either be final or effectively final", and gives the reason: the restriction "prohibits access to dynamically-changing local variables, whose capture would likely introduce concurrency problems".[^jls-lambda] *Effectively final* means you never reassign it, even without writing `final`. The test captures `int percent = 25` and gets 750 from `price - price * percent / 100` applied to 1000. I also compiled a version where `percent` is reassigned after its declaration:

```text
error: local variables referenced from a lambda expression must be final or effectively final
```

The usual workaround for counting inside a lambda is a one-element array, `int[] examined = {0}`, used in the example below. It compiles because the *array reference* is effectively final while its contents change. It is also a warning sign: you are mutating shared state from inside a pipeline.

## Streams

A **stream** is a sequence of elements together with a pipeline of operations. You get one from a collection with `.stream()`. (`List<Integer>` here is an ordered list of integers; collections are the subject of [collection contracts and unmodifiable views](/java-lld/collection-contracts-and-unmodifiable-views/).) The package documentation divides the operations into two kinds: *intermediate* operations such as `filter` and `map` return a new stream, and *terminal* operations such as `toList` or `findFirst` produce a result.

### Intermediate operations are lazy

The documentation is explicit that intermediate operations "are always lazy; executing an intermediate operation such as filter() does not actually perform any filtering", and "traversal of the pipeline source does not begin until the terminal operation of the pipeline is executed".[^stream-pkg] The example records every step into a trace list. Given `[1, 2, 3, 4]`, a pipeline that filters evens and multiplies by ten, but ends without a terminal operation, produces an empty trace. The test asserts it is `[]`: building the pipeline ran nothing.

Add `.toList()` at the end and the trace is:

```text
filter 1, filter 2, map 2, filter 3, filter 4, map 4
```

The test asserts exactly this list. Look at the order. Elements move through the *whole* pipeline one at a time: 1 is filtered out and goes no further, 2 passes the filter and is mapped, and so on. A common wrong picture is "filter everything, then map everything"; the trace shows that is not what happens. This matters when your lambdas have side effects, because the order of side effects follows the elements, not the stages. (The exact ordering for a sequential stream over a list is what I observed and what the test asserts; the documentation says the ordering of side effects "may be surprising", so do not build logic on it.)

### Short-circuiting

Some terminal operations can stop early. `findFirst` returns the first element that survives the pipeline and pulls no more. The test counts how many elements the filter examined for `[1, 2, 9, 4, 5, 6]` with the condition "greater than 5". The answer is 3: the filter sees 1, 2 and 9, and `findFirst` stops at 9. The documentation calls such operations short-circuiting, which is how a pipeline can terminate on infinite input.[^stream-pkg] The count of 3 is an observation of this implementation on a sequential list stream; the guarantee is only that the result is the first match.

### Streams are single-use

The documentation says that "after the terminal operation is performed, the stream pipeline is considered consumed, and can no longer be used; if you need to traverse the same data source again, you must return to the data source to get a new stream".[^stream-pkg] Calling a second terminal operation on the same `Stream` object throws `IllegalStateException`, which the test asserts. Keep the stream in one expression or get a fresh one from the collection.

## Failure traces

### Side effects instead of results

The better pattern builds the result with a terminal operation and mutates nothing outside:

```java
public static List<Integer> evensTimesTen(List<Integer> numbers) {
    return numbers.stream().filter(n -> n % 2 == 0).map(n -> n * 10).toList();
}
```

For `[1, 2, 3, 4]` it returns `[20, 40]` and leaves the source list unchanged, both asserted. The documentation discourages side effects in the functions you pass to stream operations: they "can often lead to unwitting violations of the statelessness requirement, as well as other thread-safety hazards", and without explicit guarantees there is no promise about which thread runs them, or even that they run at all, since an implementation may skip stages that cannot affect the result.[^stream-pkg] The trace lists above are for demonstration; production code should not use `add` to an outside list from inside a `map`.

### Exceptions in a lambda

An unchecked exception thrown inside a lambda propagates out of the terminal operation. `parseAll` maps `Integer.parseInt` over a list; the test asserts `["1","2"]` parses to `[1, 2]` and `["1","x"]` throws `NumberFormatException` from the `toList()` call, not from where the stream was built.

A checked exception is different, because the `Function` interface's method declares none. I compiled a `map(name -> load(name))` where `load` throws `IOException`:

```text
error: unreported exception IOException; must be caught or declared to be thrown
```

The standard fix is to wrap at the lambda boundary into an unchecked exception that keeps the cause:

```java
.map(name -> {
    try { return loader.load(name); }
    catch (IOException e) { throw new UncheckedIOException("could not load " + name, e); }
})
```

The test loads `["a","b"]` as `["A","B"]`, and on `["a","bad"]` expects an `UncheckedIOException` whose cause message is `disk`. The wrapping loses compile-time checking, so use this at a deliberate boundary and document the unchecked exception. The cause-preserving shape matches [exceptions and try-with-resources](/java-lld/exceptions-and-try-with-resources/).

### Parallel streams

`parallelStream()` splits the work across threads. It is only safe when the operations are stateless and combine associatively. The documentation says a reduction is parallelizable "so long as the function(s) used to process the elements are associative and stateless".[^stream-pkg] Integer addition qualifies: summing 1 to 10,000 in parallel gives the same value as a loop, which the test asserts. I did not demonstrate a failure. A non-associative operation such as subtraction, or a lambda that appends to a shared `ArrayList`, would give wrong or nondeterministic results; that claim follows from the documentation and is not run here. In design code, default to sequential and measure before parallelizing.

## Edge cases

- **Loop variables.** A classic `for (int i ...)` variable is not effectively final, so you cannot capture it; an enhanced-for variable can be, since it is distinct for each iteration.[^jls-lambda]
- **Method references.** `Integer::parseInt` is shorthand for `s -> Integer.parseInt(s)` and is used in the example.
- **`null` elements.** `List.of` rejects them, and many stream operations then dislike them; keep collections free of `null`.
- **Boxing cost.** `map(n -> n * 10)` on `Integer` boxes and unboxes; the primitive stream `mapToLong` avoids it, as `parallelSum` does.
- **Readability.** A pipeline longer than a few steps, or with nested lambdas, is usually clearer as a named method or a loop.
- **`toList()` result.** On current JDKs it is unmodifiable; do not call `add` on it.

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Loop | Obvious control flow; easy to debug | More lines; mutable accumulators | Complex branching, early exits with state |
| Stream pipeline | Declarative, composable, no accumulator | Laziness, single use, lambda exceptions | Filtering, mapping and collecting data |
| Custom functional interface | Named contract and documentation | One more type | The behaviour has domain meaning (`Discount`) |
| `java.util.function` type | No new type | Generic names | Generic helpers |
| Parallel stream | Uses multiple cores | Needs stateless, associative operations; overhead on small inputs | Large, CPU-bound, independent work, measured |

## Exercise: a shipping rule chain

Define `@FunctionalInterface ShippingRule { long feeCents(long orderCents); }` with a default `then`-style `max` combinator, static factories `flat(long)` and `freeOver(long threshold)`, and write `totalFees(List<Long> orders, ShippingRule rule)` using a stream.

Acceptance criteria: tests for each factory and for composition; a test showing `totalFees` on an empty list returns 0; a test proving that a rule that throws for one order surfaces its exception from `totalFees`, not earlier; and a short note, in your words, on why you did not accumulate the total in an outer variable inside the lambda.

<details class="knowledge-check">
<summary>Check your answers</summary>

`flat(c)` returns `o -> c`, `freeOver(t)` returns `o -> o >= t ? 0 : defaultFee`, and the combinator returns a rule that takes the larger of the two fees. `totalFees` can be `orders.stream().mapToLong(rule::feeCents).sum()`, where `rule::feeCents` is a method reference; for an empty list `sum()` is 0. The throwing-rule test builds the pipeline without error and the exception appears at `sum()`, the terminal operation, because intermediate operations are lazy.

For the note: assigning to an outer local variable inside a lambda does not compile because captured locals must be effectively final; a one-element array would compile but mutates shared state from the pipeline, is unsafe if the stream ever becomes parallel, and relies on side effects the documentation discourages. A terminal `sum()` or `reduce` expresses the total without that state.

Typical mistakes: calling `.sum()` on a `Stream<Long>` (use `mapToLong` first) and forgetting that using the same `Stream` twice throws `IllegalStateException`.

</details>

**Takeaway:** A lambda fills a functional interface; capture only effectively final variables. Streams are lazy, single-use and run only at a terminal operation, so keep the functions you pass stateless, wrap checked exceptions at the boundary, and treat parallel streams as an optimization to measure rather than a default.

Evidence: [Discount.java](/examples/java-lld/src/main/java/lld/m02/lambdasfunctionalinterfacesandstreams/Discount.java), [StreamFacts.java](/examples/java-lld/src/main/java/lld/m02/lambdasfunctionalinterfacesandstreams/StreamFacts.java), [the test](/examples/java-lld/src/test/java/lld/m02/lambdasfunctionalinterfacesandstreams/LambdasFunctionalInterfacesAndStreamsTest.java). Run `mvn -Dtest='lld.m02.lambdasfunctionalinterfacesandstreams.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 10 tests, 0 failures. The two compile errors were produced by running `javac --release 21` on a scratch file. The failing parallel cases, `toList()` mutability, loop-variable capture and exercise were not run. Related: [packages, access, static and nested types](/java-lld/packages-access-static-and-nested-types/), next [text I/O, charsets and resource ownership](/java-lld/text-io-charsets-and-resource-ownership/).

## References

[^fi-api]: Oracle, [Java SE 21 API, `java.lang.FunctionalInterface`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/FunctionalInterface.html), as retrieved: a functional interface has exactly one abstract method, default methods do not count, instances can be created with lambdas, method references or constructor references, and the annotation makes the compiler check the requirement.
[^jls-lambda]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html), §15.27.2 Lambda Body: locals used in a lambda must be final or effectively final; the restriction prohibits capture of dynamically-changing locals; it includes classic loop variables but not enhanced-for variables.
[^stream-pkg]: Oracle, [Java SE 21 API, package `java.util.stream`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/stream/package-summary.html), as retrieved: intermediate versus terminal operations, laziness, short-circuiting, consumed streams, non-interference, side-effects and associativity for parallel reductions.
