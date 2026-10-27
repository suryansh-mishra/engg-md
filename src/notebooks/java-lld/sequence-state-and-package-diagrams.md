---
title: "Sequence, state and package diagrams"
subtitle: "Choose the diagram that matches the question: message order for a sequence diagram, legal edges for a state diagram, allowed imports for a package diagram, and check each against code."
description: "Draw a sequence diagram with an alt branch, a state diagram and a package diagram for one small system, and replace 'the diagram is probably right' with tests that compare message order, edge sets and import rules."
readingTime: "13 min"
---

A class diagram answers "what is related to what". Three other questions come up constantly in design discussions, and they each have their own diagram. "In what order do these objects talk?" is a **sequence diagram**. "Which moves are legal for this object?" is a **state diagram**. "Which parts of the code may depend on which?" is a **package diagram**. Using the wrong diagram for the question is the most common reason a drawing is unhelpful: a class diagram cannot show call order, and a sequence diagram cannot show a lifecycle.

This lesson draws one of each for a small system and then does something diagrams usually skip: it checks them against the code, so the picture cannot quietly drift away from what the program does. The notation is the standard UML one, described here from the uml-diagrams.org tutorials, which are secondary sources.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/sequence-state-and-package-diagrams.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/sequence-state-and-package-diagrams.svg" width="960" height="540" loading="lazy" alt="A sequence diagram with an alt branch, a two-state turnstile diagram and a package diagram, each paired with the test that compares it to the code." /></a>
  <figcaption>Figure 1. Three diagrams for three questions: order of messages, legal state edges, and allowed package imports, each checked by a test.</figcaption>
</figure>

## Which diagram answers which question

| Question | Diagram | Shows | Cannot show |
| --- | --- | --- | --- |
| Who calls whom, in what order, under what condition? | Sequence | Lifelines, messages, `alt` and `loop` fragments | Data contents, timing guarantees, full state |
| Which events are legal in which state? | State machine | States, transitions, guards | Who sends the event, ordering across objects |
| Which modules may import which? | Package | Packages and dependencies between them | Whether an import is actually used, runtime calls |
| What does a class hold and implement? | Class (previous lesson) | Structure and multiplicity | Behavior over time |

A sequence diagram is described as the most common interaction diagram, focused on the messages exchanged between lifelines and the order of those messages.[^seq] A state machine diagram shows discrete behavior of part of a system through finite state transitions.[^state] A package diagram is a structure diagram showing packages and the dependencies between them, often used to present a layered application.[^pkg]

## Sequence: order and the alternative branch

The flow is an order: reserve stock, charge the customer, and if the charge is declined release the stock. In text form, one message per line:

```
OrderFlow -> Inventory : reserve
OrderFlow -> Payments : charge
alt charge declined:
OrderFlow -> Inventory : release
```

The code:

```java
public Outcome place(String customer, String sku, int quantity, long cents) {
    if (!inventory.reserve(sku, quantity)) {
        return Outcome.OUT_OF_STOCK;
    }
    if (!payments.charge(customer, cents)) {
        inventory.release(sku, quantity);
        return Outcome.PAYMENT_DECLINED;
    }
    return Outcome.PLACED;
}
```

The `alt` fragment is the `if` around `release`. To compare the two, the test substitutes recording test doubles for `Inventory` and `Payments`. Each double appends one line to a `MessageLog`, and `SequenceSpec.parse` turns the diagram text into the expected list of lines, rejecting any line that is not of the form `Sender -> Receiver : message`. There is one test for each path: the happy path expects `reserve`, `charge`; the declined path expects `reserve`, `charge`, `release`; and out-of-stock expects only `reserve`, proving payments is never reached.

What does this check? Message **order** and **endpoints**. What does it not check? Timing, concurrency, the arguments, and the exception paths: if `charge` throws, this diagram is silent, and so is the code, which would leave the stock reserved. That is a real defect in the example's flow, surfaced by asking what the diagram does not draw. A fuller design adds an `opt`/`catch` fragment and a compensation test, which the earlier [aggregates lesson](/java-lld/aggregates-and-ownership/) showed for a different flow.

## State: the edge set

A turnstile has two states and two events. Drawn as edges:

```
LOCKED   -COIN-> UNLOCKED
UNLOCKED -PUSH-> LOCKED
```

The code is a total function from `(state, event)` to an `Optional<State>`; an empty result means the event has no effect and is not drawn.

```java
public static Optional<State> next(State from, Event event) {
    return switch (from) {
        case LOCKED -> event == Event.COIN ? Optional.of(State.UNLOCKED) : Optional.empty();
        case UNLOCKED -> event == Event.PUSH ? Optional.of(State.LOCKED) : Optional.empty();
    };
}
```

`StateSpec.parse` reads the drawn edges into a set (rejecting malformed lines and duplicates) and `StateSpec.implemented()` enumerates every state and event, collecting the edges the function actually has. One test asserts the two sets are equal. A second test draws a third edge, `LOCKED -PUSH-> LOCKED`, and asserts the sets differ, which proves the check is not vacuous. Compare this to the table-driven job in the [state machines lesson](/java-lld/state-machines-and-legal-transitions/): there the check is a full state-by-event matrix on a bigger machine, and here it is the minimal form of the same idea.

A subtle choice appears in the diagram: a push on a locked turnstile does nothing, and the diagram omits that self-loop. Omitting is a convention. If the business wants such "ignored" events visible, because ignoring is different from refusing, draw them or use a result type.

## Package: allowed imports

The third drawing is about structure at a larger scale: three sub-packages, `domain`, `app` and `infra`, with the rule that dependencies point inward.

```
infra --> app --> domain
```

A package diagram shows dependency between packages; this one says `domain` imports nothing from its siblings, `app` may import `domain`, and `infra` may import both. The checker scans the Java source under the sample package and reports each import of a sibling sub-package that the diagram does not allow:

```java
Map<String, Set<String>> allowed = Map.of(
        "domain", Set.of(),
        "app", Set.of("domain"),
        "infra", Set.of("app", "domain"));
assertEquals(List.of(), PackageRules.violations(Path.of("src/main/java"), BASE, allowed));
```

A second test draws a stricter diagram in which `infra` may import only `domain`, and the checker reports exactly `infra must not depend on app (TextReceipt.java)`, because `TextReceipt` calls `Basket`. This is the point of checking: the drawn rule and the real code disagree, and the disagreement has a name and a file.

The limit is stated in the class's Javadoc and tested: the scanner reads only `import` lines. A fully qualified name used in code, reflection or a string would pass unnoticed, so `importScannerSeesOnlyImportLines` shows that a fully qualified use is not seen. A clean report therefore means "no forbidden imports", not "no forbidden dependencies". Compiler-enforced module boundaries, or a dedicated tool, give stronger guarantees; a tiny scanner gives a cheap tripwire.

## Failure trace: when a diagram quietly diverges

1. A team draws the sequence diagram above and publishes it in a design document.
2. A later change adds a fraud check between reserve and charge, in code only.
3. Nobody updates the picture. A new engineer reads the diagram, writes a test double that expects `reserve`, `charge`, and the real flow now sends a third message.
4. In a project with the recording-double test, step 3 fails the first time it runs, with the actual lines printed next to the expected ones. Without it, the document is wrong and nobody finds out until an incident.

The same mechanism applies to the other two diagrams: the extra state edge and the extra import both turn into failing tests that name what changed.

## Drawing them on the whiteboard

The site's [whiteboard](/whiteboard/) is a place to sketch these before writing any code, one diagram per page. Its [format guide](/whiteboard/format/) describes a version-1 JSON document of titled pages, each holding a scene and an explanation, which you can keep alongside the lesson text. Whatever tool you draw with, put the text form (the message lines, the edge list, the allowed-import map) in the repository as well, because the text form is what a test can read.

## Choosing and limiting diagrams

| Choice | Benefit | Cost | Prefer when |
| --- | --- | --- | --- |
| Hand-drawn diagram only | Fast, flexible | Drifts silently | Early exploration |
| Text spec plus test | Cannot drift unnoticed | Limited notation, more work | The diagram documents rules that matter |
| Generated diagram from code | Always current structure | No ownership, order, or intent | Orientation in an unfamiliar codebase |
| Compiler-enforced modules | Strong boundary guarantee | Setup cost | Package rules must never be broken |

## When not to use these

A sequence diagram for two objects and one call is noise; the code is the diagram. A state diagram for something with two states and no rules is a boolean. A package diagram for a project with one package is a reflex. Draw a diagram when someone will use it to make or check a decision. And do not treat a passing spec test as a proof of correctness: it only compares code to the text you wrote.

## Exercise

For a checkout with `Cart`, `Pricing`, `Payments` and `Notifier`:

1. Write a sequence for the happy path and one `alt` path in the `Sender -> Receiver : message` text form, implement the flow with recording doubles, and assert both paths.
2. Write the state edges for a `Cart` (OPEN, CHECKED_OUT) and a test that equates drawn edges with an implemented function.
3. Put three sub-packages in a sample tree, write the allowed-import map, and add a second, stricter map that a test proves is violated.

**Acceptance criteria:** each diagram has a text form the test parses; each check has a negative test showing it detects a mismatch; and a comment lists one thing the diagram cannot show.

<details class="knowledge-check">
<summary>What does the stricter package test show, and what can the sequence test not tell you about an exception from charge?</summary>

The stricter map forbids `infra` from importing `app`, and the checker reports `infra must not depend on app (TextReceipt.java)`, which proves it detects a real disagreement between the drawn rule and the source. The sequence test records only the messages that were sent in the three drawn paths, so it says nothing about what happens if `charge` throws: the flow would leave the stock reserved, and the diagram, which draws no exception branch, does not reveal it.

For the exercise: each negative test draws one extra edge, message or allowed import, and expects the comparison to fail with a message naming the difference.

</details>

**Takeaway:** pick the diagram by the question (order, legality, or dependency), keep a text form that a test can parse, and always add a negative test so a passing check means something.

Evidence: package `lld.m04.sequencestateandpackagediagrams`: [OrderFlow.java](/examples/java-lld/src/main/java/lld/m04/sequencestateandpackagediagrams/OrderFlow.java), [SequenceSpec.java](/examples/java-lld/src/main/java/lld/m04/sequencestateandpackagediagrams/SequenceSpec.java), [Turnstile.java](/examples/java-lld/src/main/java/lld/m04/sequencestateandpackagediagrams/Turnstile.java), [StateSpec.java](/examples/java-lld/src/main/java/lld/m04/sequencestateandpackagediagrams/StateSpec.java), [PackageRules.java](/examples/java-lld/src/main/java/lld/m04/sequencestateandpackagediagrams/PackageRules.java). Run `mvn -Dtest='lld.m04.sequencestateandpackagediagrams.*Test' test` from `public/examples/java-lld` (the package test reads `src/main/java` relative to the project directory). Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 9 tests, 0 failures. Previous: [UML class diagrams](/java-lld/uml-class-diagrams-and-relationships/); next module begins with [cohesion, coupling and SRP](/java-lld/cohesion-coupling-and-srp/).

## References

[^seq]: uml-diagrams.org, [Sequence diagrams](https://www.uml-diagrams.org/sequence-diagrams.html): the most common kind of interaction diagram, focused on the messages exchanged between lifelines; typical elements include lifelines, messages and combined fragments.
[^state]: uml-diagrams.org, [State machine diagrams](https://www.uml-diagrams.org/state-machine-diagrams.html): a behavior diagram showing discrete behavior of part of a system through finite state transitions.
[^pkg]: uml-diagrams.org, [Package diagrams](https://www.uml-diagrams.org/package-diagrams.html): a structure diagram which shows packages and dependencies between the packages, used for example to show a multi-layered application. These are tutorial sources, not the OMG specification.
