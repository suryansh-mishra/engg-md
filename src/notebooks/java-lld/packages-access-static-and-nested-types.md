---
title: "Packages, access, static and nested types"
subtitle: "Packages group code, access modifiers decide who may touch what, static members belong to the class rather than any object, and nested classes either carry a hidden link to an outer object or do not."
description: "Use packages and the four access levels to hide implementation, explain static fields as shared state, and compare inner and static nested classes, with compile errors from calling package-private members and creating an inner class without its outer instance."
readingTime: "12 min"
---

A class that anyone can reach into is a class nobody can safely change. Most of what makes a Java design maintainable is deciding what is visible, and Java gives you three scopes to decide it with: the package, the class, and the nesting of one class inside another. A fourth idea, `static`, decides whether something belongs to the class itself or to each object. This lesson uses a small ledger to show all four and the mistakes each one invites.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/packages-access-static-and-nested-types.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/packages-access-static-and-nested-types.svg" width="960" height="540" loading="lazy" alt="Two package boxes. The ledger package contains public class Ledger with a private field, a package-private method postingsSnapshot, a public inner class Cursor holding an outer reference, a public static nested Builder, and a package-private record Posting. The client package contains LedgerClient which can reach public members but is blocked by crossed arrows from the package-private method and the Posting type. A strip below shows the static counter shared across three Ledger objects." /></a>
  <figcaption>Figure 1. Package-private members are visible inside the package and invisible outside it. An inner class holds a hidden outer reference; a static nested class does not.</figcaption>
</figure>

## Packages

A *package* is a named group of related classes. The first line of a source file declares it, `package lld.m02.packagesaccessstaticandnestedtypes.ledger;`, and by convention the files sit in matching directories under the source root, which is why the Maven layout in [Java 21 baseline and project layout](/java-lld/java-21-baseline-and-project-layout/) puts them under `src/main/java/lld/...`. A package gives names a namespace, so two classes called `Ledger` in different packages do not collide, and it is the unit of the second access level below.

This example has two packages. `...ledger` holds the implementation: `Ledger` and `Posting`. `...client` holds `LedgerClient`, which stands for code written by someone else who only uses the ledger.

## The four access levels

The access rules the specification gives are short. A top-level type with `public` can be used from anywhere the module exports it; one with no modifier "has package access" and "may be accessed only from within the package in which it is declared". A member is accessible only if its class is accessible and the member itself permits it: `public` permits everyone, `protected` permits the same package plus subclasses, no modifier permits the same package only, and `private` permits only the declaring class (and, as shown below, code nested within it).[^jls-access] The Oracle tutorial describes the same four levels with a table of who gets in.[^tut-access]

| Modifier | Same class | Same package | Subclass elsewhere | Anyone |
| --- | --- | --- | --- | --- |
| `private` | yes | no | no | no |
| none (package-private) | yes | yes | no | no |
| `protected` | yes | yes | yes | no |
| `public` | yes | yes | yes | yes |

In the example:

- `Posting` is a `record` with no modifier, so the *type itself* is package-private. Code outside `...ledger` cannot even name it.
- `Ledger.postings` is `private`; only `Ledger` and its nested classes can touch the list.
- `Ledger.postingsSnapshot()` has no modifier, so same-package code (the test) may call it, while clients may not.
- `post`, `size`, `name`, `cursor` and the constants are `public`: the actual API.

The rule of thumb is *start as private as possible and widen only when something needs it*. Every public member is a promise to every future caller; every private member is free to change.

## What a wrong access looks like

I put a class in the `client` package that tries to reach beyond the public API and compiled it:

```java
static int snoop(Ledger ledger) { return ledger.postingsSnapshot().size(); }
static Object make()            { return new Ledger.Cursor(); }
```

```text
error: postingsSnapshot() is not public in Ledger; cannot be accessed from outside package
error: an enclosing instance that contains Ledger.Cursor is required
```

The first is the access rule. The second is the nested-class rule, covered below. The point is that the compiler, not a code review, enforces the boundary. `LedgerClient` in the example uses only public members and compiles; the test calls it and gets `cash:500` from a sample ledger and `(empty)` from a new one.

## `static`: one per class, not one per object

A `static` field is shared. The specification says that "there exists exactly one incarnation of the field, no matter how many instances (possibly zero) of the class may eventually be created", and it comes into being when the class is initialized.[^jls-static] `Ledger` has two:

```java
public static final long MAX_POSTING_CENTS = 1_000_000_00L;   // constant
private static int ledgersCreated;                              // shared mutable state
```

The constant is fine: it never changes, so sharing it is harmless. The counter is the hazard. Every `Ledger` increments the same variable, so the value after `Ledger.named("one")`, `Ledger.named("two")` and `new Ledger.Builder("three")` is 3, which the test asserts. Static mutable state has three costs that you pay in every real system:

1. **Hidden coupling.** Two objects that look independent are linked through the counter.
2. **Test pollution.** Statics survive across test methods, even though JUnit makes a new test-class object per method, as in [first tests with JUnit](/java-lld/first-tests-with-junit/). That is why the test has a `@BeforeEach` calling `resetCreatedCountForTests()`. Without it the counter test would pass or fail depending on which test ran first.
3. **Concurrency.** `ledgersCreated++` is a read, an add and a write, and two threads can interleave them and lose an update. The class says in its Javadoc that it is not thread-safe, naming the counter as the reason. I did not run a multi-threaded test; the hazard is a property of the unsynchronized read-modify-write, and the concurrency lessons treat it properly.

A `static` method has no `this`: the specification says `this` and `super` are prohibited in a static context.[^jls-static] `Ledger.named(...)` is a *static factory*: it calls the private constructor and returns the object. A factory can validate (`Objects.requireNonNull`), return a cached object, or later return a subclass, while a public constructor cannot do these without changing every caller.

## Nested types: inner versus static nested

A class declared inside another is *nested*. The Oracle tutorial divides them: non-static nested classes are *inner classes*, and nested classes declared `static` are *static nested classes*. An inner class "has direct access to that object's methods and fields" and is associated with an instance of its enclosing class; the tutorial gives reasons to nest at all: logical grouping, increased encapsulation, readability.[^tut-nested]

`Ledger.Cursor` is inner:

```java
public final class Cursor {
    private int position;
    public boolean hasNext() { return position < postings.size(); }   // reads the outer instance's field
    public String next()     { return postings.get(position++).describe(); }
}
```

Every `Cursor` carries a hidden reference to the `Ledger` that created it, and `postings` in `hasNext` means "the postings of that ledger", even though the field is `private`. Nesting makes this legal. The test creates a cursor on an empty ledger, sees `hasNext()` is false, posts one entry to the same ledger, and then sees `hasNext()` is true and `next()` returns `cash:100`: the cursor reads the ledger's *current* state through the hidden reference. Compiling `new Ledger.Cursor()` with no ledger gave the "enclosing instance ... is required" error shown earlier; you must write `ledger.cursor()` or `ledger.new Cursor()`.

`Ledger.Builder` is a static nested class:

```java
public static final class Builder {
    private final Ledger ledger;
    public Builder(String name) { this.ledger = new Ledger(name); }
    public Builder post(String account, long cents) { ledger.post(account, cents); return this; }
    public Ledger build() { return ledger; }
}
```

It has no hidden reference to an outer `Ledger`; it is an ordinary class that happens to live in the `Ledger` namespace, which is why `new Ledger.Builder("built")` needs no ledger. It can still call the private `Ledger` constructor, because nested code is inside the declaring class's private boundary. The test builds `new Ledger.Builder("built").post("a", 1).post("b", 2).build()` and asserts size 2. Each `post` returns the builder, so calls chain. A builder is a way to assemble an object stepwise; this one is deliberately small.

**Default to `static` for nested classes.** The hidden reference of an inner class keeps the outer object alive, so a long-lived `Cursor` prevents its `Ledger` from being collected, and it makes the class harder to construct and to test. Use an inner class only when it needs the outer instance.

## Failure trace: a cursor that outlives its assumptions

Consider code that holds a `Cursor` while the ledger gains postings. In this example the cursor reads `postings.size()` on each call, so it sees new entries, which the test confirms. Now imagine the cursor had copied the list at creation: it would show a stale view. Neither behaviour is wrong; the bug is not deciding which one the class promises and not documenting it. The same issue returns in [access order, iteration and fail-fast iterators](/java-lld/access-order-iteration-and-fail-fast-iterators/), where the JDK's iterators choose to fail fast instead.

## Edge cases

- **One public top-level class per file**, named after the file; other top-level classes in the file would be package-private.
- **Same package name is not secrecy.** Code in another source root or JAR can declare the same package and so gain package access; modules and sealed hierarchies are stronger boundaries.
- **A `public` method of a package-private type** is still unreachable from outside the package by name, but can leak through a public method that returns it; `Ledger` avoids that by never returning a `Posting`.
- **Local and anonymous classes** declared inside methods can capture local variables only if those do not change after capture; lambdas, which replace most anonymous classes, are in [lambdas, functional interfaces and streams](/java-lld/lambdas-functional-interfaces-and-streams/).
- **Static initialization order** matters when static fields depend on each other; see [classes, construction and initialization order](/java-lld/classes-construction-and-initialization-order/).
- **Static imports** shorten references to static members but hide where names come from; use them sparingly, as in test assertions.

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Package-private type or method | Invisible outside the package; free to change | Tests must share the package | Implementation details |
| `public` API | Callers can use it | A promise you must keep | Operations the design intends |
| Static constant | One value, clear name | None | Fixed limits and defaults |
| Static mutable field | Easy global counter | Hidden coupling, test pollution, races | Almost never; prefer an instance owned by a caller |
| Static factory method | Naming, validation, flexibility | Slightly unusual to find | Construction with rules |
| Static nested class | Namespacing, access to outer private statics | Needs a reference if it must read outer state | Builders, helper types |
| Inner class | Natural access to outer instance | Hidden reference, more memory | Iterators and views tied to one object |

## Exercise: hide a seat

Create package `...seating` with a public `Venue` class, a package-private `Seat` record (`row`, `number`), a public inner `Finder` that finds the first free seat, and a public static nested `Builder` that sets the venue's name and row count. Create a second package with a client class that books a seat through the public API only.

Acceptance criteria: a test in the same package that reads `Seat` directly; a client test that uses only public members; a scratch attempt (not committed) that calls the package-private method from the client package, with the compiler message copied into your notes; a counter of venues created with a `@BeforeEach` reset, and a sentence naming the two problems the counter would cause in a multi-threaded server.

<details class="knowledge-check">
<summary>Check your answers</summary>

`Seat` has no modifier, so only `...seating` code can name it; `Venue` exposes `book()` returning a string or an id, not the record, so no `Seat` leaks. `Finder` is inner and reads the venue's private seat list, so it needs `venue.new Finder()` or a `venue.finder()` method. `Builder` is static nested and calls the venue's private constructor.

The scratch compile from the client package fails with a message like "... is not public in Venue; cannot be accessed from outside package". For the counter, the two problems are that it is a shared, unsynchronized read-modify-write, so concurrent construction can lose increments, and that statics persist across tests unless reset, so test results can depend on order.

Common mistakes: making the record `public` "to make the test compile" when the test could simply sit in the same package, and making `Finder` inner out of habit although it could be a static nested class that takes the list as a constructor argument.

</details>

**Takeaway:** Start every member private, widen to package access for same-package tests and siblings, and make public only what the design promises. Treat static mutable state as shared global state, prefer static nested classes, and use an inner class only when it genuinely needs its outer instance.

Evidence: [Ledger.java](/examples/java-lld/src/main/java/lld/m02/packagesaccessstaticandnestedtypes/ledger/Ledger.java), [Posting.java](/examples/java-lld/src/main/java/lld/m02/packagesaccessstaticandnestedtypes/ledger/Posting.java), [LedgerClient.java](/examples/java-lld/src/main/java/lld/m02/packagesaccessstaticandnestedtypes/client/LedgerClient.java), [the test](/examples/java-lld/src/test/java/lld/m02/packagesaccessstaticandnestedtypes/ledger/PackagesAccessStaticAndNestedTypesTest.java). Run `mvn -Dtest='lld.m02.packagesaccessstaticandnestedtypes.**.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 6 tests, 0 failures. The two compile errors were produced by running `javac --release 21` on a scratch copy with an extra class in the client package. The race on the static counter, the module remarks and the exercise were not run. Related: [primitives, strings, boxing and overflow](/java-lld/primitives-strings-boxing-and-overflow/), next [lambdas, functional interfaces and streams](/java-lld/lambdas-functional-interfaces-and-streams/).

## References

[^jls-access]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-6.html), §6.6.1 Determining Accessibility: package access for types without a modifier; a member is accessible only if its type is accessible and the member permits access; `public` permits access; `protected` permits the package and subclasses (§6.6.2). The `private` rule follows from the same section.
[^tut-access]: Oracle, [The Java Tutorials, Controlling Access to Members of a Class](https://docs.oracle.com/javase/tutorial/java/javaOO/accesscontrol.html), as retrieved: the four access levels and the table of which classes have access. The tutorial was written for JDK 8; the access table is unchanged.
[^jls-static]: Oracle, JLS SE 21, [§8.3.1.1 static Fields](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html): exactly one incarnation of a static field, incarnated when the class is initialized; a static context prohibits `this` and `super`.
[^tut-nested]: Oracle, [The Java Tutorials, Nested Classes](https://docs.oracle.com/javase/tutorial/java/javaOO/nested.html), as retrieved: inner classes versus static nested classes, direct access of an inner class to the enclosing instance's members, and the reasons to use nested classes. The tutorial's statement that inner classes cannot declare static members predates later Java releases and is not relied on here.
