---
title: "Command, visitor and the pattern budget"
subtitle: "Turn requests into objects for undo and queues, add operations over a closed hierarchy with a visitor or a sealed switch, and decide with a checklist whether a pattern earns its place."
description: "Build an undoable text editor with commands, compare a classic visitor with a Java 21 sealed switch over the same document tree, and apply a written pattern worksheet to four earlier designs, rejecting the patterns that have nothing to absorb."
readingTime: "14 min"
---

A design pattern is a trade: you pay in classes and indirection and receive protection against one specific kind of change. This lesson covers two patterns that make the trade visible, **Command** and **Visitor**, and then steps back to the question that applies to every pattern: *what change does this absorb, and does that change exist today?* Refactoring.Guru describes Command as turning a request into a stand-alone object that contains all information about it, so requests can be passed as arguments, delayed, queued and undone.[^cmd] It describes Visitor as a way to add an operation over a set of objects of different classes by giving the visitor one method per class.[^vis] The code below uses each where it fits, and the worksheet in the last section rejects some patterns used earlier in the track.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/command-visitor-and-the-pattern-budget.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/command-visitor-and-the-pattern-budget.svg" width="960" height="540" loading="lazy" alt="Three panels: an Editor holding undo and redo stacks of commands that act on a TextBuffer; a Node tree walked by a visitor via accept compared with a sealed switch; and a worksheet table with adopt and reject verdicts for four earlier designs." /></a>
  <figcaption>Figure 1. Command with bounded undo and redo stacks, visitor versus sealed switch, and the worksheet that decides whether a pattern is worth its cost.</figcaption>
</figure>

## Command: a request as an object

A `TextBuffer` supports `insert(position, text)` and `delete(position, length)`, and nothing else. Undo is not in the buffer. It lives in command objects, each of which knows how to apply itself and how to reverse itself:

```java
public interface EditCommand {
    void apply(TextBuffer buffer);
    void undo(TextBuffer buffer);
    String describe();
}
```

`Insert` remembers its position and text. `Delete` remembers what it removed, because that is the state needed to undo it:

```java
public void apply(TextBuffer buffer) { removed = buffer.delete(position, length); }

public void undo(TextBuffer buffer) {
    if (removed == null) throw new IllegalStateException("undo before apply: " + describe());
    buffer.insert(position, removed);
    removed = null;
}
```

The `Editor` is the invoker. It runs a command and keeps two stacks:

```java
public void execute(EditCommand command) {
    command.apply(buffer);          // if this throws, nothing below happens
    undoStack.push(command);
    if (undoStack.size() > maxHistory) {
        undoStack.removeLast();     // oldest entry is dropped: history is bounded
    }
    redoStack.clear();              // a new edit invalidates the redo future
}
```

Refactoring.Guru's editor example stores each executed command in a history stack and reads a backup of the state to revert, and it notes that Command and Memento are often used together for undo, where commands perform operations and mementos save the state just before a command runs.[^cmd] Here the command keeps its own minimal memento, the removed text. The [final lesson of this module](/java-lld/memento-flyweight-interpreter-and-pattern-coverage/) returns to Memento as a pattern of its own.

### Failure trace: undo out of order

Commands record positions, not meaning. Their `undo` is only valid if the buffer is exactly as `apply` left it.

1. `first = Insert(0, "Hello")` and `second = Insert(5, " World")` are applied. The buffer reads `Hello World`.
2. Something removes the first five characters directly. The buffer reads ` World`.
3. `second.undo(buffer)` would delete 6 characters at position 5, which no longer exist. Without a check it would either throw an unrelated `IndexOutOfBoundsException` or, in a longer text, delete the wrong characters without any error.
4. `Insert.undo` compares the slice at its position with the text it inserted and throws `IllegalStateException("buffer changed since apply: ...")`. The test `undoingOutOfOrderIsRefusedNotSilentlyWrong` asserts that and that the buffer is left as it was.

The `Editor` avoids the situation by construction: only the top of the stack is ever undone, so undo is strictly last-in-first-out. A command history is only correct if nothing else mutates the buffer behind its back, and the contract says so.

Two more cases are tested. A command that throws in `apply` leaves the buffer and the history unchanged (`failedCommandLeavesBufferAndHistoryUntouched`). A `CompositeEdit` whose third step throws undoes the first two in reverse, so a macro is all-or-nothing (`compositeIsAllOrNothing`). History is bounded: with `maxHistory = 2` and three edits, the oldest edit becomes permanent (`historyIsBounded`).

## Visitor and the sealed alternative

Now a different kind of change. A `Node` is a small document tree: `Text`, `Bold(child)` and `Seq(children)`. The operations are rendering to HTML and counting words, and we expect more operations, not more node types. The classic **Visitor** puts one method per node class in an interface and gives each node an `accept`:

```java
public interface NodeVisitor<R> {
    R visitText(Node.Text text);
    R visitBold(Node.Bold bold);
    R visitSeq(Node.Seq seq);
}
// in each node:  public <R> R accept(NodeVisitor<R> v) { return v.visitBold(this); }
```

Why `accept`? Because Java chooses overloads by the **declared** type of the argument at compile time. The `OverloadPrinter` demo has `print(Node)` and `print(Node.Text)`; with a variable declared `Node` holding a `Text`, it prints `generic node`, and so does a loop over a `List<Node>` (`overloadsAreChosenByDeclaredTypeSoTheyAreNotDoubleDispatch`). The element calls back into the visitor with `this` typed as its own class, so the right method is chosen. Refactoring.Guru calls this double dispatch and says it lets the right method run without conditionals.[^vis]

`HtmlVisitor` and `WordCountVisitor` are two operations added without touching `Node`. The word counter holds a counter, so it is stateful and must be created for each traversal: reusing one visitor returns 5 for the first document and 10 for the second (`aStatefulVisitorMustNotBeReusedAcrossTraversals`).

Java 21 offers another route. `Node` is declared `sealed` with a closed set of permitted subtypes, and a `switch` over a sealed type must cover every permitted subtype: JEP 441 states that a pattern switch must be exhaustive, so the compiler rejects one that misses a case.[^jep441] The same two operations as functions:

```java
public static int wordCount(Node node) {
    return switch (node) {
        case Node.Text t -> t.value().isBlank() ? 0 : t.value().strip().split("\\s+").length;
        case Node.Bold b -> wordCount(b.child());
        case Node.Seq s -> s.children().stream().mapToInt(NodeOps::wordCount).sum();
    };
}
```

The test `visitorAndSealedSwitchComputeTheSameResults` checks both approaches on the document `Fish & ` + bold `chips <now>` + ` ready`: the same escaped HTML `Fish &amp; <b>chips &lt;now></b> ready` and the same count of 5 words. Compare what each costs when something changes:

| Change | Visitor | Sealed switch |
|---|---|---|
| Add a node type | Edit `NodeVisitor` and every visitor; compile errors guide you | Compile error at each non-exhaustive switch; guided as well |
| Add an operation | New visitor class; no node edits | New static method; no node edits |
| Per-traversal state | Fields in the visitor object | Parameters or a local accumulator |
| Boilerplate | `accept` in every node plus the interface | None |
| Open hierarchy (plugins add node types) | Visitor supports it only by changing the interface | Not possible: sealing forbids it |

On Java 21, for a **closed** hierarchy that your own module owns, the sealed switch gives the same compile-time safety as a visitor with less code. The visitor remains useful when the hierarchy is not sealed, when traversal order or accumulated state is part of the operation, or when you must support code compiled against a version without pattern switches. Refactoring.Guru lists the visitor's costs: you must update all visitors each time a class is added to or removed from the hierarchy, and visitors may lack access to private members.[^vis] Neither is a reason to avoid it, only to prefer the lighter tool when it exists.

## Command's cost and where it ends

Command adds a class per operation and a layer between sender and receiver, which Refactoring.Guru lists as a source of complexity.[^cmd] It is warranted for undo and redo, queueing or delaying, a replayable history, or passing operations as data; otherwise call the method. It differs from Strategy in intent: Strategy swaps different ways of doing the same thing, while Command converts any operation into an object with parameters as fields.[^cmd]

## The pattern budget

Every pattern costs something: more types, more indirection, more places a reader must look. A **pattern budget** is the practice of writing down what you are buying before you spend it. The class `PatternBudget` encodes a three-question worksheet. It is a thinking aid with hard-coded heuristics, not a measurement:

1. **What change does this pattern absorb?** If the answer is blank, reject: nothing is being absorbed.
2. **Is there a simpler tool that already covers it?** If so, reject and record the simpler tool.
3. **Does the change exist today, with at least two variants?** If not, wait for the second variant.

Here it is applied to four designs from earlier lessons, as encoded in the test `worksheetAppliedToFourEarlierDesigns`:

| Earlier design | Pattern | Change absorbed | Variants today | Verdict |
|---|---|---|---|---|
| 05.04 loan service | Singleton | "one shared `LoanService`" | 1 | **Reject**: constructing once in the composition root and passing it in does the same without a hidden global |
| 05.05 parking lot | Strategy | allocation policy chosen per lot | 3 | **Adopt** |
| 05.06 endpoint | Factory Method | subclass picks the `Endpoint` class | 1 | **Reject**: a static factory already names and validates; wait for a second product |
| 05.07 inventory | Observer | unknown subscribers react to stock changes | 3 | **Adopt** |

The Singleton rejection deserves emphasis. A singleton is a hidden global: any code can reach it, nothing in a constructor signature declares the dependency, and tests cannot replace it without a reset hook. [Dependency inversion and seams](/java-lld/dependency-inversion-and-seams/) lists its concurrency and testability hazards in detail. The worksheet's verdict is the short version: the thing you want, *one instance*, is a decision for the composition root, not a property to bake into the class. The Visitor over a three-node sealed hierarchy is rejected the same way in `worksheetRejectsFourBadProposalsForDifferentReasons`, with the simpler tool recorded as "sealed interface with an exhaustive switch". The same test rejects a proposal with no named change.

## When not to use Command or Visitor

- **No undo, queue, history or deferred execution.** Call the method.
- **Commands that mutate shared state from several places.** The history in this lesson is valid only because the `Editor` is the sole writer; if others write, undo is unsafe.
- **A visitor for a hierarchy you can seal.** Use the exhaustive switch on Java 21.
- **A visitor whose hierarchy changes more often than its operations.** Every new class forces every visitor to change.
- **Patterns adopted because the catalogue lists them.** Run the worksheet first.

## Exercise

Add a `Replace(position, length, text)` command and a new `Node` type, and run the worksheet on your own design.

1. Implement `Replace` as a `CompositeEdit` of a delete and an insert, and write a test that undoing it restores the original text exactly.
2. Add `Node.Link(String href, Node child)` and note which files the compiler forces you to edit for the visitor version and which for the switch version.
3. Add a `Proposal` for a pattern you are tempted to add to a design of your own and record its decision.
4. Write one test that fails if `maxHistory` is exceeded without dropping the oldest command.

**Acceptance criteria:** `Replace` is undone in one `undo()` call; the compiler, not a runtime test, reports each place the new node type is unhandled; your proposal names a change and a variant count and includes either an adoption reason or a simpler alternative; and no test uses `Thread.sleep`.

<details class="knowledge-check">
<summary>When is Command justified, how does a sealed switch replace Visitor, and what does the pattern budget ask?</summary>

Command is justified when a request must be undone, queued, delayed, logged or passed as data: each command object carries its parameters and the state needed to reverse itself, an invoker keeps bounded undo and redo stacks, and undo is only valid in last-in-first-out order with nothing else mutating the receiver. A Visitor adds operations to a closed hierarchy through `accept` and double dispatch; on Java 21 a sealed hierarchy with an exhaustive pattern switch gives the same compile-time check with less code, so visitors are kept for unsealed hierarchies or traversal-with-state needs. The pattern budget asks what change a pattern absorbs, whether a simpler tool exists and whether the change exists today with at least two variants; Singleton and Factory Method were rejected on those grounds.

For the exercise: `Replace` composes delete and insert, undo reverses in order; the visitor edit touches the interface and every visitor while the switch edit touches each non-exhaustive switch, both guided by compile errors; a proposal passes only with a named change and variant count.

</details>

**Takeaway:** use Command when a request needs a life of its own, prefer a sealed switch to a visitor for a closed hierarchy on Java 21, and make every pattern answer what change it absorbs before it is allowed into the design.

Evidence: [Editor.java](/examples/java-lld/src/main/java/lld/m05/commandvisitorandthepatternbudget/Editor.java), [Insert.java](/examples/java-lld/src/main/java/lld/m05/commandvisitorandthepatternbudget/Insert.java), [Delete.java](/examples/java-lld/src/main/java/lld/m05/commandvisitorandthepatternbudget/Delete.java), [CompositeEdit.java](/examples/java-lld/src/main/java/lld/m05/commandvisitorandthepatternbudget/CompositeEdit.java), [Node.java](/examples/java-lld/src/main/java/lld/m05/commandvisitorandthepatternbudget/Node.java), [NodeOps.java](/examples/java-lld/src/main/java/lld/m05/commandvisitorandthepatternbudget/NodeOps.java), [PatternBudget.java](/examples/java-lld/src/main/java/lld/m05/commandvisitorandthepatternbudget/PatternBudget.java). Run `mvn -Dtest='lld.m05.commandvisitorandthepatternbudget.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 14 tests, 0 failures. Related: previous lesson [decorators, chains and pipelines](/java-lld/decorator-chain-and-pipelines/), next [adapter and facade at boundaries](/java-lld/adapter-and-facade-at-boundaries/), [the open-closed principle and extension points](/java-lld/ocp-and-extension-points/), [commands, results and domain events](/java-lld/commands-results-and-domain-events/).

## References

[^cmd]: Refactoring.Guru, [Command](https://refactoring.guru/design-patterns/command): intent (a request as a stand-alone object that can be queued, delayed and undone); the editor example with a history stack and state backups; use with Memento for undo; the cost of an extra layer; the comparison with Strategy and with Chain of Responsibility. Secondary source; read in full.
[^vis]: Refactoring.Guru, [Visitor](https://refactoring.guru/design-patterns/visitor): double dispatch through accept methods; applicability to operations over an object structure with different classes; the cons of updating every visitor when the hierarchy changes and of limited access to private members. Secondary source; read in full.
[^jep441]: OpenJDK, [JEP 441: Pattern Matching for switch](https://openjdk.org/jeps/441): the section on exhaustiveness of switch expressions and statements, stating a pattern switch must handle all possible values of its selector. Primary source.
