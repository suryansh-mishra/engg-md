---
title: "Evolving an API without breaking callers"
subtitle: "Binary, source and behavioural compatibility are three different promises; compile v1 and v2 in memory and watch which ones each change breaks."
description: "Use the JDK compiler inside JUnit to compile a library v1 and a caller, swap in v2, and observe which changes break old bytecode, which break old source, and which break neither. Covers overloads, return types, interface methods, default methods, sealed hierarchies and deprecation."
readingTime: "17 min"
---

Once a type is public, someone else's code depends on it, and you cannot see that code. Changing the type then raises three separate questions. Will a program compiled against the old version still **run** when the new version is dropped in? Will the old **source** still compile against the new version? And when both succeed, does the program still **behave** the way its authors expected? Teams often treat these as one question called "backward compatible" and are surprised when a patch release that compiled everywhere crashes at runtime in a downstream service. This lesson makes the three promises concrete by compiling code in memory during a test and observing the results, so that each claim below is an executed fact on JDK 21, not a rule of thumb.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/evolving-an-api-without-breaking-callers.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/evolving-an-api-without-breaking-callers.svg" width="960" height="540" loading="lazy" alt="Matrix of six library changes against three questions: does old bytecode still run, does old source still compile, and what failure appears. Adding an overload is fine on both; changing a return type fails both; adding an abstract interface method fails old implementers at call time; adding a default method is fine; adding a sealed subtype passes linking but fails a switch at run time; deprecation only warns." /></a>
  <figcaption>Figure 1. Six changes against two executed checks. A cell is a test result on JDK 21, not an opinion; the third column names the failure the runtime or compiler actually reported.</figcaption>
</figure>

## Three promises, three owners

The Java Language Specification devotes a chapter to **binary compatibility**. Its point is that the compiled form of a class (the *binary*) can keep working under a set of changes even when no recompilation happens, and that this matters because for widely distributed libraries it is often impractical or impossible to recompile every dependent binary.[^jls13] The specification then lists, change by change, which edits preserve compatibility with pre-existing binaries. That is a different list from "does your source still compile", which is decided by the compiler's rules, and different again from behaviour, which only your tests can tell you.

Keeping the three apart tells you who is affected. A source break is loud and immediate for anyone who rebuilds. A binary break appears only when old bytecode meets new bytecode, which happens in a classpath with a transitive dependency you did not rebuild. A behavioural break passes both and is found by users.

## The harness: compile in memory, link across versions

`InMemoryCompiler` wraps the JDK compiler from `javax.tools`. It compiles source strings entirely in memory, returns class bytes plus diagnostics, and a small `BytesClassLoader` loads classes from those bytes. It passes `--release 21` so the language level is fixed, and it compiles only the sources it is given, so it is bounded and touches no files. The test pattern is the same each time:

```java
Result lib1 = compileOk(sources("compat.Lib", v1, "compat.Caller", CALLER_INT));
Result lib2 = compileOk(sources("compat.Lib", v2));
// binary question: old caller bytes + NEW library bytes in one loader
assertEquals(6, invoke(mixed(lib1, "compat.Caller", lib2), "compat.Caller", "run"));
// source question: recompile the caller against v2
compileOk(sources("compat.Lib", v2, "compat.Caller", CALLER_INT));
```

The first assertion models a dependency upgrade with no rebuild: the caller class file is the one produced against v1, but the library class loaded beside it is v2. The second models a rebuild. Each test asks both questions, which is how you separate them. This harness needs a JDK rather than a JRE, because it calls the system compiler, and the code throws an explicit error saying so when none is found.

## The matrix, one change at a time

**Adding a method or overload.** v2 adds `price(int, int)` beside `price(int)`. The old caller still runs and still compiles. The JLS states that adding a method to a class does not break compatibility with pre-existing binaries.[^jls13] The caveat is source-level: an overload can make a previously unambiguous call ambiguous, and the specification notes that because overload resolution happens at compile time, the method an old binary uses is already chosen.[^jls13] Binary safety does not imply source safety here, which is why the matrix tracks both.

**Changing a return type.** v2 changes `int price(int)` to `long price(int)`. This looks harmless, since an `int` converts to `long`, but the JVM links calls by the full method descriptor, including the return type. The JLS says changing the result type has the combined effect of deleting the old method and adding a new one.[^jls13] The test confirms it: the old caller bytes throw `NoSuchMethodError` at the call, because the descriptor `(I)I` no longer exists. Recompiling is no help either, because `int x = Lib.price(3)` now fails with "possible lossy conversion". This is a break in both columns, and it is the classic "I only widened the type" mistake.

**Adding an abstract method to an interface.** This one has a subtle shape. The JLS says that adding an abstract method to an interface does not break compatibility with pre-existing binaries, in the sense of linking.[^jls13] The test shows what that means in practice: the old implementer class `Tenth` still loads against the new interface, so there is no failure at startup. The failure arrives later, when a caller invokes the new method on an old implementer, as `AbstractMethodError` thrown from inside the call. Source compatibility fails immediately: recompiling `Tenth` reports that it "does not override abstract method". A change that sails through linking and fails in production on one code path is the most dangerous kind, which is why "binary compatible" must not be read as "safe".

**Adding a default method.** v2 adds `default String name()`. Old implementers load, the new method resolves to the default, and recompiling works. The JLS says adding a default method is binary compatible, and it records a residual risk: an `IncompatibleClassChangeError` if a class inherits two unrelated interfaces that both declare a default with the same signature.[^jls13] Default methods are therefore the standard tool for adding behaviour to a published interface, but they are a tool with a stated sharp edge, and they cannot express a method that has no sensible default.

**Adding a permitted subtype to a sealed interface.** Sealed hierarchies exist so that an exhaustive `switch` needs no `default`. The JLS says adding a permitted direct subclass is binary compatible, because the JVM is not required to check exhaustiveness at link time, but it calls the resulting runtime failure a *migration incompatible* change, since an exhaustive switch may throw `MatchException` on an instance of a subclass unknown at compile time.[^jls13] The test reproduces both halves. Old `Caller` bytecode with the v2 hierarchy still handles `Circle` and `Square`, but passing a `Triangle` throws `MatchException`. Recompiling the caller fails with "does not cover all possible input values", which is the compiler doing its job. If you publish a sealed type, adding a subtype is a breaking change for consumers' switches, even though no linker complains.

**Deprecation.** `@Deprecated(since = "2.0", forRemoval = true)` changes nothing in the binary: the old caller runs unchanged. Source compilation succeeds and emits a warning that the method is "marked for removal". The `Deprecated` documentation says `since` records the version where deprecation began, that `forRemoval = true` signals intent to remove in a future version, and that the reason and replacement should be explained in the Javadoc because a replacement often has subtly different semantics.[^deprecated] Deprecation is the communication channel for a *future* break, not a break itself.

## Choosing a strategy

The matrix suggests a ladder, from cheapest to most disruptive.

| Need | Safe approach | What to avoid |
| --- | --- | --- |
| New optional capability | Add an overload or a new method | Changing an existing signature |
| New behaviour on an interface | Add a `default` method | Adding an abstract method |
| Replace a method | Add the new one, deprecate the old with `since` and `forRemoval`, document the replacement | Deleting it in the same release |
| Change a return type | Add a new method with a new name | Widening the type in place |
| Close a type for exhaustive switches | `sealed`, but treat each new permitted subtype as a breaking change | Silently adding subtypes in a minor release |
| Behaviour must change | Version the contract, keep the old behaviour behind the old entry point | Reinterpreting a method in place |

A deprecation cycle has stages: announce with `@Deprecated` and a replacement, keep the old path working for a stated period (long enough for the slowest consumer to upgrade), then remove in a release the version policy allows. For a service API rather than a library the same logic applies with versioned endpoints or additive fields, but the mechanism there is a wire contract, not the JVM's linker.

## Behavioural compatibility is a separate test suite

None of the matrix cells says anything about meaning. If `price(int)` used to round down and now rounds half-up, no compiler or linker objects. The defence is a *characterization test* suite for the public contract: tests that pin current observable behaviour, including edge cases, run against both versions. In this repository the previous lessons on [public API surface](/java-lld/public-api-surface-and-minimal-interfaces/) and [preconditions](/java-lld/preconditions-nulls-and-optional/) supply the vocabulary; here the matrix supplies the mechanical half. A release checklist worth having: list the public members that changed, run the old callers' tests against the new binary, then recompile the old sources and compare results.

## A failure trace

A library team ships version 1.4 of a `Discount` interface with a new abstract `name()` method, reasoning "binary compatible per the specification". A downstream service upgrades the jar without rebuilding. It starts normally, because the class `Tenth` loads. Eleven days later a report endpoint calls `describe(discount)`, which invokes `name()`; the JVM throws `AbstractMethodError` and the endpoint returns 500. Had the team added `default String name()` instead, old implementers would have used the default. The cost of the wrong choice was invisible to every build and to every startup check.

## Limits of this harness

The experiments run on one compiler and one runtime, JDK 21, with `--release 21`. They demonstrate the cells listed and do not prove completeness: the JLS chapter lists many more changes (fields, constants inlined at compile time, throws clauses, generics erasure). The compile-in-memory technique extends to any change you care about, and a few lines of test per change are cheaper than discovering it from a consumer. Reflection-based callers and serialization have their own compatibility rules that this lesson does not cover.

## Exercise

Extend `CompatibilityMatrixTest` with one new row.

1. Choose a change not already covered, for example making a class `final`, narrowing a method's `throws` clause, or changing a `static final int` constant.
2. Predict the binary and source outcome before running, writing the prediction in a comment, then consult the matching JLS 13 section.
3. Write the test with both questions (old bytes against new library; recompile old source).
4. Record whether the prediction held, and if not, why.

**Acceptance criteria:** the test compiles only in-memory sources, asserts the specific error type or compiler message rather than only "failed", and passes under `mvn -Dtest='lld.m06.evolvinganapiwithoutbreakingcallers.*Test' test`.

<details class="knowledge-check">
<summary>Why can a change be binary compatible and still be unsafe, and which of the six changes in the matrix demonstrate it?</summary>

Binary compatibility only means old class files still link against the new version. Adding an abstract interface method links fine but old implementers throw `AbstractMethodError` when the new method is called; adding a permitted subtype to a sealed interface links fine but an old exhaustive switch throws `MatchException` on the new subtype. Source compatibility is a separate check, and behaviour a third. Changing a return type fails both binary (`NoSuchMethodError`) and source ("possible lossy conversion"); adding an overload and adding a default method pass both; deprecation passes both and only warns.

For the exercise, a reasonable prediction for making a non-final class `final` is: old callers that only use it still run, while a pre-existing subclass fails with `IncompatibleClassChangeError` when loaded; JLS 13.4.2.3 states this. State your prediction first, then compare.

</details>

**Takeaway:** compatibility has three owners, the linker, the compiler and your tests; "binary compatible" can still crash on one code path, so evolve by adding, deprecate before removing, and verify each claim by compiling both versions.

Evidence: [InMemoryCompiler.java](/examples/java-lld/src/main/java/lld/m06/evolvinganapiwithoutbreakingcallers/InMemoryCompiler.java), [CompatibilityMatrixTest.java](/examples/java-lld/src/test/java/lld/m06/evolvinganapiwithoutbreakingcallers/CompatibilityMatrixTest.java). Run `mvn -Dtest='lld.m06.evolvinganapiwithoutbreakingcallers.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 6 tests, 0 failures. Related: [API contracts and validation](/system/learn/api-contracts-and-validation/), [unit, integration, contract and end-to-end tests](/deployments/unit-integration-contract-and-end-to-end-tests/).

## References

[^jls13]: Oracle, [The Java Language Specification, Java SE 21, chapter 13: Binary Compatibility](https://docs.oracle.com/javase/specs/jls/se21/html/jls-13.html): 13.2 on what binary compatibility is, 13.4.12 (adding a method does not break pre-existing binaries), 13.4.15 (a result-type change deletes the old method and adds a new one), 13.4.2.1 and 13.5.2 (adding a permitted subclass is binary compatible but may make an exhaustive switch throw `MatchException`, a migration incompatible change), 13.5.4 (adding an abstract method to an interface does not break linking) and 13.5.7 (default methods and the `IncompatibleClassChangeError` clash case).
[^deprecated]: Oracle, [Deprecated (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Deprecated.html): `since` records the first deprecating version, `forRemoval = true` states intent to remove, and the reason and replacement should be documented.
