---
title: "Dependency inversion and seams"
subtitle: "Let the domain own the interface it needs, pass collaborators in through the constructor, wire everything in one composition root, and treat every static singleton as a seam you chose not to cut."
description: "Build a loan service whose clock and storage arrive by constructor, show a fake clock moving time in a test, and examine five singleton implementations, including a deterministic reproduction of the broken lazy version."
readingTime: "14 min"
---

A **dependency** here means a class that another class names directly in its source. **Dependency inversion** reverses the usual direction: instead of high-level policy depending on a low-level detail (a database, the system clock, a file), the policy owns a small interface that states what it needs, and the detail implements that interface. A **seam** is a place where you can change behavior without editing the code around it. A constructor parameter is a seam; a call to `Instant.now()` or a static `getInstance()` is not. This lesson cuts the seams for a small loan service and then looks hard at the commonest seam you did not cut, the singleton.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/dependency-inversion-and-seams.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/dependency-inversion-and-seams.svg" width="960" height="540" loading="lazy" alt="Wiring diagram: LibraryApp composition root creates InMemoryLoanRepository and a Clock and passes both to LoanService, with source dependencies pointing at the domain-owned LoanRepository interface, beside a list of five singleton variants and their hazards." /></a>
  <figcaption>Figure 1. The composition root is the only place that names concrete classes; the adapter depends on the domain interface. Right: how each singleton variant fails or survives.</figcaption>
</figure>

## The domain owns the interface

`LoanService` implements two rules: a loan lasts 14 days, and each full overdue day costs 25 cents. It needs the current time and a place to keep loans. Both arrive through the constructor:

```java
public LoanService(Clock clock, LoanRepository loans) {
    this.clock = Objects.requireNonNull(clock, "clock");
    this.loans = Objects.requireNonNull(loans, "loans");
}
```

`LoanRepository` lives in the domain package and is shaped by the service's needs: `saveIfAbsent` returns a boolean so that "already on loan" is decided atomically by the store, not by a read followed by a write. The implementation, `InMemoryLoanRepository`, sits in an `adapter` package and imports the domain interface; the domain package imports nothing from `adapter`. That is the inversion: the source-code arrow points from detail to policy. Time uses the JDK's own abstraction. The `Clock` documentation says its primary purpose is to let alternate clocks be plugged in, and that applications using an object rather than a static method can simplify testing.[^clock]

Fowler's article on inversion of control separates two ways to deliver a collaborator: a service locator the class asks, or injection, where "there is no explicit request, the service appears in the application class".[^fowler] He also states a default worth adopting: create valid objects at construction time, with constructor parameters giving "a clear statement of what it means to create a valid object in an obvious place", and start with constructor injection.[^fowler] `LoanService` follows that default; every field is `final`, which a reflection test asserts.

## The composition root

Somebody still has to create the concrete objects. The **composition root** is the single place that does it, as close to `main` as possible. In `LibraryApp`:

```java
public static LoanService wire(Clock clock) {
    return new LoanService(clock, new InMemoryLoanRepository());
}

public static void main(String[] args) {
    Clock clock = Clock.systemUTC();
    for (String arg : args) {
        if (arg.startsWith("--at=")) clock = Clock.fixed(Instant.parse(arg.substring(5)), ZoneOffset.UTC);
    }
    System.out.print(run(clock));
}
```

Running with `--at=2025-03-01T09:00:00Z` swaps the system clock for a fixed one, and the output is the same on every machine: `due 2025-03-15T09:00:00Z` and `fee 0`. The test `compositionRootRunsReproduciblyWithAFixedClock` asserts that exact text and that two runs are identical. No framework is involved. A container can automate wiring for a large application, but Fowler notes that inversion of control "comes at a price": it is hard to understand and to debug, and it should justify itself over the plainer alternative.[^fowler]

## A fake clock moves time without sleeping

In `SeamsTest` a small `SettableClock` extends `Clock` and exposes `advance(Duration)`. With it the fee rule can be tested at its boundaries in milliseconds: returned exactly at the due instant costs 0; five hours late is not a full day and costs 0; seventeen days and two hours after check-out, three full days overdue, costs 75 cents. None of these tests sleeps; a test that waited for a real 14 days is not possible.

## A failure trace: the static version

`StaticLoanService` is the same feature written the quick way: a static method reading `Instant.now()` and a static `HashMap` of loans.

1. Test A checks out book `b1` for Asha. It passes and does not clean up.
2. Test B, in an unrelated class, checks out `b1` for Ben. The static map still holds Asha's loan, so it throws `IllegalStateException`. Test B fails, and only when A ran first.
3. The author adds `resetForTests()` and calls it in an `@AfterEach`. Test B now passes, but any future test that forgets the call can fail and the failure points at the wrong test.
4. The overdue rule cannot be tested at all. The due date is `Instant.now()` plus 14 days, so the test can only assert that it falls inside a range captured before and after the call, which is what `staticVersionCannotControlTimeAndLeaksStateBetweenTests` does.
5. Running tests in a different order changes which ones fail.

The defect is not the algorithm. It is hidden inputs: the wall clock and a process-wide map are both inputs to every call that the signature does not show.

## Singleton: what it is and what it costs

A **singleton** has two jobs: ensure a class has exactly one instance, and give everyone global access to it. Refactoring.Guru's description says the pattern "violates the Single Responsibility Principle" because it solves two problems at once, can mask a design in which components know too much about each other, and needs special treatment in multithreaded code.[^rg] Those are the costs; the lesson now shows the five ways to build one and what each one risks.

**Eager.** `EagerSingleton` is a `private static final` instance created when the class initializes. JLS 12.4.2 specifies that class initialization happens under an initialization lock so that only one thread runs it.[^jls12] Creation is therefore thread safe. The hazard is what it exposes: `region` is a mutable global. In `mutableGlobalStateLeaksFromOneTestIntoTheNext`, one body sets the region to `US` and the next sees `US` where it expects the default `EU`. The cure is the same as for the static loan service: pass the settings in.

**Holder idiom.** `HolderSingleton` creates its instance in a nested `Holder` class that initializes the first time `getInstance` touches it (JLS 12.4.1 lists the triggers for initialization).[^jls12] It is lazy and needs no `synchronized` or `volatile`, because the JVM's initialization lock does the work. The JSR-133 FAQ recommends this idiom over double-checked locking.[^jsr133]

**Enum.** `EnumSingleton` has one constant. The JLS states that an enum class has no instances other than its constants and that explicitly instantiating one is a compile-time error.[^jls8] It is the shortest correct form and is not lazy in any special way.

**Broken lazy.** `BrokenLazySingleton` checks for null and then assigns. Two threads can both see null. A test that hopes to catch this with real threads is flaky, so the class takes a hook that runs between the check and the assignment, and the test forces the interleaving with two latches. The sequence is: thread one checks and finds null, then blocks in the hook; the test thread calls `getInstance` and creates instance X; the hook is released; thread one creates instance Y. The test asserts `assertNotSame` and that `created()` equals 2. This is a deterministic demonstration that the idiom is wrong, not a claim about how often it happens.

**Double-checked locking.** The JSR-133 FAQ calls the unsynchronized-read form broken because the initializing writes and the write to the field can be reordered, so a reader may see a partially constructed object. It adds that under the Java 5 memory model, making the field `volatile` fixes the idiom by creating a happens-before relationship, but that there is no longer a good reason to use it.[^jsr133] `DclSingleton` is the `volatile` version. Its test starts eight threads together, twenty rounds, and finds one instance each round. That is evidence of no counterexample under this load, not a proof; the proof is the memory model, not the test.

## Singletons and testability

Every variant above also carries a code-level hazard that the concurrency discussion hides: a singleton is reachable from anywhere, so no signature reveals that a class depends on it. Tests then need back doors such as `resetForTests()`, which exists on two demo classes only because the static state cannot be recreated per test. If you need exactly one instance, have the composition root create one and pass it to everything that needs it. You keep the "one instance" property and lose the global.

## Trade-offs

| Question | `new` inside the class | Constructor injection | Static singleton |
| --- | --- | --- | --- |
| Test controls time and storage | No | Yes | Only via reset hooks |
| Hidden inputs | Yes | No, in the signature | Yes |
| Wiring cost | None | A root that wires | None at call site |
| Number of instances | Many | You decide | One per JVM (per class loader) |
| Risk | Untestable | Constructor parameter lists grow | Shared mutable state, order-dependent tests |
| Fits when | Pure value objects | Anything with I/O, time, randomness | Truly process-wide, immutable, stateless |

## When not to invert

Do not introduce an interface for every class. `Loan` is a record; `LineItem`-style values do not need abstractions, and a `LoanFactory` interface that only ever builds `Loan` is noise. Invert at the edges where behavior varies or where the outside world enters: time, randomness, I/O, other systems. Inside the domain, call concrete classes directly. A composition root that has grown to hundreds of lines of wiring is a sign that the object graph is too tangled, not that you need a container yet. And a genuinely immutable, stateless, process-wide resource, such as a constant lookup table, can be a plain `static final`; the hazards above come from mutable state, not from the word static.

## Exercise

Take a `ReminderService` that reads `LocalDate.now()` and a static `Map<String, Reminder>` to decide which reminders are due.

1. Draw the wiring diagram before and after: which classes name which concrete classes.
2. Define a domain-owned `ReminderStore` interface and inject a `Clock`.
3. Write a `main` composition root that accepts `--on=2025-06-01` to fix the date.
4. Write the boundary tests (due on the day, not due the day before) with a fake clock.

**Acceptance criteria:** no `now()` or static field remains in the service; the domain package imports nothing from the adapter package; all tests run in well under a second without `Thread.sleep`; and the root's output is identical across two runs with the same `--on`.

<details class="knowledge-check">
<summary>What does the composition root buy you, which singleton variants are thread safe on creation, and what is the remaining hazard?</summary>

The composition root is the only code that names concrete classes, so every other class receives its clock and storage and a test can supply a fixed or settable clock and a fresh in-memory store with no global reset. Eager, holder and enum singletons are created under the JVM's class-initialization guarantees, and the `volatile` double-checked version is correct under the Java 5 memory model; the unsynchronized lazy version is not, and the lesson forces the second instance deterministically with latches. The remaining hazard for all of them is global reachability: mutable shared state hidden from signatures leaks between tests and needs reset back doors.

For the exercise: the domain package should import only `java.time` and its own `ReminderStore`; the boundary tests are "due on the day" and "not due the day before".

</details>

**Takeaway:** make the domain own the interface it needs, pass time and storage in, wire them in one root, and if you must have a singleton choose the holder or enum form, keep it immutable, and still prefer passing the one instance in.

Evidence: [LoanService.java](/examples/java-lld/src/main/java/lld/m05/dependencyinversionandseams/LoanService.java), [LoanRepository.java](/examples/java-lld/src/main/java/lld/m05/dependencyinversionandseams/LoanRepository.java), [InMemoryLoanRepository.java](/examples/java-lld/src/main/java/lld/m05/dependencyinversionandseams/adapter/InMemoryLoanRepository.java), [LibraryApp.java](/examples/java-lld/src/main/java/lld/m05/dependencyinversionandseams/app/LibraryApp.java), [StaticLoanService.java](/examples/java-lld/src/main/java/lld/m05/dependencyinversionandseams/demo/StaticLoanService.java), [BrokenLazySingleton.java](/examples/java-lld/src/main/java/lld/m05/dependencyinversionandseams/demo/BrokenLazySingleton.java), [DclSingleton.java](/examples/java-lld/src/main/java/lld/m05/dependencyinversionandseams/demo/DclSingleton.java), [HolderSingleton.java](/examples/java-lld/src/main/java/lld/m05/dependencyinversionandseams/demo/HolderSingleton.java). Run `mvn -Dtest='lld.m05.dependencyinversionandseams.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 208 test executions, 0 failures; each of the four concurrency tests runs 50 times, retaining the 20 inner rounds in the checkout and double-checked-locking fixtures. Related: previous lesson [Liskov, interface segregation and behavioral contracts](/java-lld/liskov-isp-and-behavioral-contracts/), next [composition, delegation and strategy](/java-lld/composition-delegation-and-strategy/), the singleton revisited in [the pattern budget](/java-lld/command-visitor-and-the-pattern-budget/), [hash tables and mutable keys](/java-lld/hash-tables-and-mutable-keys/), [testing boundaries](/deployments/testing-boundaries-and-a-practical-test-portfolio/).

## References

[^clock]: Oracle, [`java.time.Clock` API documentation](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/Clock.html): alternate clocks can be plugged in; applications that use an object rather than a static method can simplify testing; `Clock.fixed`. Read the class description.
[^fowler]: Martin Fowler, [Inversion of Control Containers and the Dependency Injection pattern](https://martinfowler.com/articles/injection.html): service locator versus injection, the price of inversion of control, and the preference for constructor injection and valid objects at construction. Read the sections on the choice between locator and injection and on constructor versus setter injection.
[^rg]: Refactoring.Guru, [Singleton](https://refactoring.guru/design-patterns/singleton): intent, the two problems it solves, the criticism that it violates the single-responsibility principle, can mask bad design and needs special handling in multithreaded programs. Secondary source; read in full.
[^jls12]: Oracle, [Java Language Specification SE 21, chapter 12](https://docs.oracle.com/javase/specs/jls/se21/html/jls-12.html), sections 12.4.1 (when initialization occurs) and 12.4.2 (initialization procedure with a per-class initialization lock). Read both sections.
[^jls8]: Oracle, [Java Language Specification SE 21, chapter 8](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html), section 8.9: an enum class has no instances other than its constants, and explicit instantiation is a compile-time error. Read that section.
[^jsr133]: Jeremy Manson and Brian Goetz, [JSR 133 (Java Memory Model) FAQ](https://www.cs.umd.edu/~pugh/java/memoryModel/jsr-133-faq.html): the double-checked locking discussion, the effect of `volatile` under the new memory model and the recommendation of the initialization-on-demand holder idiom. Read the double-checked locking question.
