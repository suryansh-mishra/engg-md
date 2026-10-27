---
title: "Template method and the cost of inheritance"
subtitle: "Fix an algorithm's skeleton in a base class, let subclasses fill in steps, then trace the three ways that arrangement hurts and the strategy version that avoids them."
description: "Implement a final template method with a mandatory step and two hooks for a CSV line importer, reproduce constructor dispatch and a double-counting fragile base class from running code, and compare the template with a final strategy-based importer that produces the same report."
readingTime: "16 min"
---

**Template Method** fixes the order of an algorithm in one method and lets subclasses supply individual steps. Refactoring.Guru defines it as skeleton in the superclass, with steps that subclasses may override without changing the structure.[^rg-tm] That is a good deal when the skeleton really is shared: the loop, the error accounting and the ordering are written once. It is a bad deal when the base class and its subclasses become entangled, because inheritance couples them tightly. This lesson builds one working example, a line importer, and then shows three costs with tests: what a subclass is allowed to change, what happens when a base constructor calls an overridable method, and what a fragile base class does to a subclass that overrides too much. The final section builds the same algorithm with composition and compares the two.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/template-method-and-inheritance-cost.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/template-method-and-inheritance-cost.svg" width="960" height="540" loading="lazy" alt="Left: a final importAll template loop with four steps per line: skip blank lines, parse (mandatory abstract step), accept (hook with default true) and afterAccepted (hook with empty default); CsvImporter supplies parse and MinimumAmountImporter overrides accept. Right: two failure traces. A base constructor calls an overridable prefix method before the subclass field is assigned, giving the greeting [null] hello, and a subclass overriding both runAll and run counts six calls for three items." /></a>
  <figcaption>Figure 1. Left: the final template calls one mandatory step and two hooks per line. Right: two ways the inheritance contract breaks, both reproduced by tests.</figcaption>
</figure>

## The skeleton: one final method, three kinds of step

`LineImporter` reads lines such as `apple, 5` and produces a report of accepted entries and rejection messages. The algorithm is: skip blank lines, parse the line into an entry, decide whether to keep it, record it, and tell a hook that an entry was recorded. The skeleton is written once:

```java
public final Report importAll(List<String> lines) {
    List<Entry> accepted = new ArrayList<>();
    List<String> rejected = new ArrayList<>();
    int lineNumber = 0;
    for (String line : lines) {
        lineNumber++;
        if (line.isBlank()) {
            continue;
        }
        Entry entry;
        try {
            entry = parse(line);
        } catch (IllegalArgumentException e) {
            rejected.add("line " + lineNumber + ": " + e.getMessage());
            continue;
        }
        if (!accept(entry)) {
            rejected.add("line " + lineNumber + ": filtered " + entry.key());
            continue;
        }
        accepted.add(entry);
        afterAccepted(entry);
    }
    return new Report(accepted, rejected);
}
```

Three kinds of step follow the vocabulary of the original catalog, as Refactoring.Guru describes it. An **abstract step** has no default and every subclass must implement it: `parse`. An **optional step** has a default that subclasses may override: `accept` returns `true`. A **hook** is an optional step with an empty body, usually placed before or after a crucial step: `afterAccepted`. The source adds that a template method works even if a hook is not overridden.[^rg-tm] The three declarations are:

```java
protected abstract Entry parse(String line);

protected boolean accept(Entry entry) {
    return true;
}

protected void afterAccepted(Entry entry) {}
```

`CsvImporter` supplies the one required step by delegating to a static function, `parseLine`, which splits on commas and throws `IllegalArgumentException` for a wrong field count or a non-integer amount. For the input `apple, 5`, a blank line, `pear,x`, `fig,1,2` and `plum,2`, the report has two accepted entries (`apple` 5 and `plum` 2) and two rejections, `line 3: amount is not an int: x` and `line 4: expected key,amount but got 3 fields` (`templateRunsTheFixedStepsAndReportsMalformedLines`). Line numbers count the blank line, so they match the input file. `MinimumAmountImporter` extends `CsvImporter` and overrides only `accept` to keep entries at or above a threshold; with a minimum of 3, only `apple` survives and `plum` is reported as `line 5: filtered plum`.

### Why `importAll` is final

The point of the pattern is that subclasses change steps, never the order. If the method were overridable, a subclass could skip the blank-line rule or swallow rejections, and every claim about the report would become a claim about *each subclass*. Refactoring.Guru's implementation advice is to consider making the template method final for this reason, and its structure section says concrete classes may override steps but not the template method.[^rg-tm] The JLS says it is a compile-time error to override a `final` method.[^jls-final] The test `theTemplateMethodItselfCannotBeOverridden` checks the modifier by reflection, so removing `final` fails a test rather than silently loosening the design. This is the same idea as the sealed hierarchies in [records, enums and sealed types](/java-lld/records-enums-and-sealed-types/): the author decides what is open.

### What the hooks promise, and what they do not

A hook is code the base class calls and does not control, so its contract needs to be stated. `parse` may throw `IllegalArgumentException`, and only that exception means "this line is malformed". Anything thrown from `accept` or `afterAccepted` is not caught. `aFailingHookPropagatesInsteadOfBecomingARejection` overrides `afterAccepted` to throw `IllegalStateException("sink down")` and asserts that `importAll` rethrows it. This is a decision, not an accident. A downstream failure such as a broken sink is a different kind of event from a malformed line, so reporting it as `line 1: sink down` would hide a real fault in a list of data errors. The cost is that a partially filled `accepted` list is discarded when a hook fails; see [failure atomicity and exception guarantees](/java-lld/failure-atomicity-and-exception-guarantees/) for how to state that guarantee. The other test, `afterAcceptedHookSeesOnlyAcceptedEntries`, proves the ordering contract: the hook runs for `apple` and never for a rejected line.

The class is also documented as stateless between calls. `importAll` keeps its working lists in locals, so a subclass without mutable fields can be shared by threads. A subclass that adds a mutable field, such as a counter updated in a hook, loses that guarantee and must take responsibility for it.

## Failure 1: the constructor calls an overridable method

The first inheritance trap is not about the pattern's steps. It is about *when* they run. A base-class constructor that calls an overridable method will run the subclass's override before the subclass has initialized its own state. `demo/GreeterBase` shows the shape:

```java
protected GreeterBase() {
    this.greeting = "[" + prefix() + "] hello";
}

protected abstract String prefix();
```

and `Polite` stores the prefix in a field:

```java
public Polite(String prefix) {
    this.prefix = prefix;
}
```

`new GreeterBase.Polite("Dr").greeting()` returns `[null] hello`, not `[Dr] hello` (`constructorDispatchSeesTheSubclassFieldBeforeItIsAssigned`). The trace follows the JLS procedure for creating a class instance. Memory is allocated and every instance variable, including the subclass's, gets its default value, which is `null` for a reference. The constructor of `Polite` starts with an implicit `super()`, so the base constructor runs first; its body calls `prefix()`; and then the subclass's instance initializers and constructor body run, which is too late.[^jls-new] The JLS states the consequence directly: unlike C++, Java does not alter method dispatch during construction, so an overriding method is used even before the new object is completely initialized.[^jls-new] The dispatch rule that makes this work is the ordinary one, in which the lookup starts from the actual run-time class of the target object.[^jls-dispatch]

Note that the field is `final` and is still observed as `null`. Final fields are not protected from being read early. In this lesson's `LineImporter` there is no such call: nothing in the constructor path calls `parse`, `accept` or `afterAccepted`. The rule to carry over is a design rule: constructors of a class meant for extension should not call overridable methods. If initialization must run a step, give the object a separate `start()` method, or take the steps as constructor arguments, as in the strategy version below.

## Failure 2: the fragile base class

The second trap appears when a base class calls its own overridable methods and the subclass cannot see which calls it makes. `demo/Batch` loops over items and calls `run` for each one:

```java
public void runAll(List<String> items) {
    for (String item : items) {
        run(item);
    }
}

public void run(String item) {}
```

A subclass wants to count how many items were processed and overrides both entry points:

```java
@Override
public void runAll(List<String> items) {
    count += items.size();
    super.runAll(items);
}

@Override
public void run(String item) {
    count++;
    super.run(item);
}
```

Calling `runAll` with `a`, `b`, `c` yields a count of 6, not 3 (`overridingBothALoopAndItsStepDoubleCounts`). `runAll` adds 3, then `super.runAll` calls `run` three times, and each call adds 1. Nothing in the base class's *signature* says that `runAll` calls `run`; that is an implementation detail, and base class authors may change it. If a later release made `runAll` copy items directly without calling `run`, the count would silently become 3 and the subclass would still compile. This is the "fragile base class" problem: subclass correctness depends on private knowledge of the superclass's self-calls. Refactoring.Guru lists the related risks: the pattern may violate Liskov substitution when a subclass suppresses a default step, and a template with many steps becomes harder to maintain.[^rg-tm] The defences are the ones `LineImporter` uses: make the template final, give each overridable method one narrow contract, document when it is called, and expose few steps. `Batch` does none of these.

## The same algorithm with composition

Refactoring.Guru draws the main contrast: Template Method is based on inheritance and works at the class level, so it is static, while Strategy is based on composition and can switch behavior at run time.[^rg-tm] `StrategyImporter` runs the identical loop but receives the three varying steps as functions:

```java
public StrategyImporter(
        Function<String, LineImporter.Entry> parser,
        Predicate<LineImporter.Entry> filter,
        Consumer<LineImporter.Entry> onAccepted) {
    this.parser = Objects.requireNonNull(parser, "parser");
    this.filter = Objects.requireNonNull(filter, "filter");
    this.onAccepted = Objects.requireNonNull(onAccepted, "onAccepted");
}
```

The class is `final`, so there is nothing to override, and every collaborator is checked for `null` at construction, so there is no half-built state a step could see. `strategyVersionGivesTheSameReportWithoutSubclassing` builds one with `CsvImporter::parseLine`, `entry -> entry.amount() >= 3` and a lambda that records keys, runs it on the same lines as `new MinimumAmountImporter(3)`, and asserts that the two `Report` values are equal and that the hook saw only `apple`. Records give `Report` value equality, which makes that comparison exact. The composition version is not free. The loop is written twice here, because the two classes do not share it; a real design would keep only one of them. A function type also gives each step less structure than a named protected method with documentation. For the strategy pattern in full, with interchangeable objects and run-time swapping, see [composition, delegation and strategy](/java-lld/composition-delegation-and-strategy/).

## Template or strategy

| Question | Template Method | Strategy by composition |
|---|---|---|
| Where does the algorithm live | Base class, as a final method | A class that receives its steps |
| How are steps supplied | Overriding protected methods | Constructor or method arguments |
| When is the choice made | At compile time, by choosing the subclass | At construction or run time |
| Can steps share state with the skeleton | Yes, through protected fields (risky) | Only through arguments you pass |
| Main failure | Constructor dispatch; fragile base; Liskov violations | More objects and wiring; steps are less documented |
| Testing a step | Subclass in the test | Pass a lambda |
| Good fit | A stable skeleton with few steps and framework-style extension points | Steps that vary independently or change at run time |

Refactoring.Guru also says that Factory Method is a specialization of Template Method, and that a factory method may be one step in a larger template.[^rg-fm] That is why the previous lesson, [abstract factory and prototype](/java-lld/abstract-factory-and-prototype/), treated overridable creation methods as the family's building blocks.

## When not to use it

- **One implementation.** If only `CsvImporter` exists, a plain class is simpler than a hierarchy.
- **Many steps.** Each overridable method is a contract. When the list grows long, pass a small interface or functions instead.
- **Steps that vary independently.** Inheritance gives one axis of variation; two axes need [bridge](/java-lld/bridge-and-independent-variation/) or composition, or the hierarchy multiplies.
- **Code you do not own.** Subclassing a class whose self-calls are undocumented is the fragile base case above.
- **Run-time switching.** A subclass is chosen at construction; strategies can be swapped.

## Exercise

Extend the importer and test every boundary you add.

1. Add an `onRejected(int lineNumber, String reason)` hook to `LineImporter`, called after each rejection. State in its Javadoc whether an exception from it propagates, and write a test for that statement.
2. Write a subclass that adds a mutable counter field updated from `afterAccepted`, and show with two threads sharing one instance that the documented thread-safety claim no longer applies. Fix it by making the subclass non-shared or the counter atomic, and say which you chose.
3. Add a second constructor argument to `MinimumAmountImporter` and make `accept` depend on it; then write the constructor-dispatch bug deliberately by calling `accept` from the base constructor, and show the test that exposes it.
4. Port your `onRejected` hook to `StrategyImporter`, and compare the number of lines changed in each version.

**Acceptance criteria:** every new overridable step has a stated exception policy with a test; the deliberate constructor-dispatch bug is reproduced by a failing test before being fixed; no test depends on the order of unrelated hooks; and the comparison names one situation where each version is better.

<details class="knowledge-check">
<summary>Why is <code>importAll</code> final, why does <code>[null] hello</code> happen, and why does a counting subclass report 6 for 3 items?</summary>

`importAll` is final so a subclass can change steps but not the algorithm's order or its error accounting; otherwise every guarantee would have to be re-proved for each subclass. The test checks the modifier by reflection.

`[null] hello` happens because instance creation initializes all fields to defaults, runs the superclass constructor first, and only then runs the subclass's constructor body. The base constructor calls `prefix()`, dispatch uses the run-time class, and the override reads a field that has not been assigned yet. Java does not change dispatch during construction.

The counting subclass reports 6 because it overrides both `runAll` and `run`. `runAll` adds the size, then `super.runAll` calls `run` for each item, and each call adds one more. The base class never promised which method calls which, so the subclass depended on a hidden detail.

</details>

**Takeaway:** a template method is safest when it is final, has one required step and a few documented hooks, and never calls an overridable method from a constructor; when steps vary independently or at run time, pass them in instead of inheriting them.

Evidence: [LineImporter.java](/examples/java-lld/src/main/java/lld/m05/templatemethodandinheritancecost/LineImporter.java), [CsvImporter.java](/examples/java-lld/src/main/java/lld/m05/templatemethodandinheritancecost/CsvImporter.java), [MinimumAmountImporter.java](/examples/java-lld/src/main/java/lld/m05/templatemethodandinheritancecost/MinimumAmountImporter.java), [StrategyImporter.java](/examples/java-lld/src/main/java/lld/m05/templatemethodandinheritancecost/StrategyImporter.java), [GreeterBase.java](/examples/java-lld/src/main/java/lld/m05/templatemethodandinheritancecost/demo/GreeterBase.java), [Batch.java](/examples/java-lld/src/main/java/lld/m05/templatemethodandinheritancecost/demo/Batch.java), [TemplateMethodTest.java](/examples/java-lld/src/test/java/lld/m05/templatemethodandinheritancecost/TemplateMethodTest.java). Run `mvn -Dtest='lld.m05.templatemethodandinheritancecost.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 8 tests, 0 failures. Related: previous lesson [abstract factory and prototype](/java-lld/abstract-factory-and-prototype/), next [state and mediator](/java-lld/state-and-mediator/), [composition, delegation and strategy](/java-lld/composition-delegation-and-strategy/), [construction, factories and builders](/java-lld/construction-factories-and-builders/), [encapsulation, immutability and defensive copies](/java-lld/encapsulation-immutability-and-defensive-copies/).

## References

[^rg-tm]: Refactoring.Guru, [Template Method](https://refactoring.guru/design-patterns/template-method): intent; abstract steps, optional steps and hooks; "consider making the template method final"; applicability; pros and cons (Liskov, harder to maintain with more steps); relations with Factory Method and Strategy (inheritance versus composition, class level versus object level). Secondary source; read in full.
[^rg-fm]: Refactoring.Guru, [Factory Method](https://refactoring.guru/design-patterns/factory-method), relations section: Factory Method as a specialization of Template Method and as a step inside one. Secondary source; relations read.
[^jls-final]: Oracle, [The Java Language Specification, Java SE 21, §8.4.3.3 final Methods](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html#jls-8.4.3.3): a final method cannot be overridden or hidden, and attempting to is a compile-time error. Primary source; section read.
[^jls-new]: Oracle, [The Java Language Specification, Java SE 21, §12.5 Creation of New Class Instances](https://docs.oracle.com/javase/specs/jls/se21/html/jls-12.html#jls-12.5): default initialization of all instance variables, superclass constructor before instance initializers and the constructor body, and the statement that method dispatch is not altered during creation. Primary source; section read.
[^jls-dispatch]: Oracle, [The Java Language Specification, Java SE 21, §15.12.4.4 Locate Method to Invoke](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.12.4.4): dynamic method lookup starts from the actual run-time class of the target object. Primary source; beginning of the section read.
