---
title: "Memento, flyweight, interpreter and pattern coverage"
subtitle: "Save state without exposing it, share immutable objects across a grid, evaluate a tiny language safely, and see all 23 Gang of Four patterns mapped to the lesson that teaches each."
description: "Implement a snapshot-based editor undo with a bounded history, an immutable tile flyweight with an interning pool, and a recursive-descent expression interpreter with overflow and depth limits, then use a complete coverage table to locate each of the 23 classic design patterns in this course."
readingTime: "24 min"
---

Three of the classic patterns are left, and each is narrow. **Memento** captures an object's state so it can be restored later, without letting anyone else read that state. **Flyweight** shares one immutable object among many holders so that a huge number of similar things do not each carry their own copy. **Interpreter** represents sentences of a small language as an object tree and evaluates the tree. Refactoring.Guru's definitions are: Memento lets you save and restore the previous state of an object without revealing the details of its implementation; Flyweight lets you fit more objects into the available RAM by sharing common parts of state between multiple objects.[^rg-mem][^rg-fly] The third is described by the Source Making catalog as defining a representation for a grammar along with an interpreter that uses the representation to interpret sentences.[^sm-int] Each pattern has a failure that is easy to write by accident, and the implementations here have a test for each: a memento that aliases live state, a shared object that is mutable, and an interpreter that lets overflow wrap around or recursion exhaust the stack. After the three patterns, the last section is a coverage map for all 23 patterns in the catalog, pointing to the lesson in this course that treats each one.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/memento-flyweight-interpreter-and-pattern-coverage.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/memento-flyweight-interpreter-and-pattern-coverage.svg" width="960" height="540" loading="lazy" alt="Three panels. Memento: an Editor originator creates an opaque Snapshot with a copied line list and a cursor, and a History caretaker stores snapshots in a bounded deque, dropping the oldest. Flyweight: a hundred by hundred grid of ten thousand cell references pointing to two shared TileType objects, grass and rock, with the position passed as extrinsic state. Interpreter: the expression a times b plus c parsed by recursive descent into an Expr tree of Binary, Num and Var nodes, with arithmetic overflow, division by zero, input length and nesting depth reported as errors." /></a>
  <figcaption>Figure 1. Left: originator, opaque snapshot and caretaker. Middle: many cell references, two shared tile objects. Right: source text becomes an expression tree that evaluates with exact arithmetic.</figcaption>
</figure>

## Memento: snapshots that nobody else can read

An editor holds a list of lines and a cursor, and users want undo. The straightforward design lets the undo code read the editor's fields. That makes the editor's internals public, so any later change to the editor breaks the undo code. Memento keeps the internals private. The **originator** (`Editor`) creates a snapshot of itself and later restores from one. The snapshot is opaque to everybody else. A **caretaker** (`History`) stores snapshots and decides when to ask for them, but never looks inside. Refactoring.Guru's implementation advice matches: nest the memento inside the originator if the language supports nested classes, make it immutable, and have the caretaker handle storage and timing.[^rg-mem]

In Java a nested class gets this for free. A `private` member can be accessed from within the body of the top-level class that encloses the declaration, so the editor can read `Snapshot`'s private fields while no outside class can.[^jls-access]

```java
public static final class Snapshot {
    private final Editor owner;
    private final List<String> lines;
    private final int cursor;

    private Snapshot(Editor owner, List<String> lines, int cursor) {
        this.owner = owner;
        this.lines = List.copyOf(lines);
        this.cursor = cursor;
    }
}
```

The class is public so a caretaker can hold one, and it has no accessors, so the caretaker can hold it but cannot read it. The line `this.lines = List.copyOf(lines)` is the one that matters. `List.copyOf` returns an unmodifiable list that is a copy of the source, so later edits to the editor cannot alter the snapshot.[^jdk-list] The restore method pulls the data back:

```java
public void restore(Snapshot snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    if (snapshot.owner != this) {
        throw new IllegalArgumentException("snapshot belongs to a different editor");
    }
    lines.clear();
    lines.addAll(snapshot.lines);
    cursor = snapshot.cursor;
}
```

The caretaker `History` calls `editor.save()` in `checkpoint()` before a change you may want to undo and `editor.restore(...)` in `undo()`. In `undoRestoresLinesAndCursorFromTheLastCheckpoint`, the editor appends `one`, checkpoints, appends `two`, replaces line 0 with `ONE`, and undoes: the lines are `[one]` and the cursor is 0 again. A second `undo` with an empty history throws `IllegalStateException`, rather than silently doing nothing. Note that the snapshot stores the cursor along with the text; a memento must contain *all* the state needed to restore a consistent object, not just the headline field.

### Failure: a memento that aliases live state

`demo/AliasingEditor` is the same design with one line changed: its memento stores the list it was given.

```java
public record Memento(List<String> lines) {}

public Memento save() {
    return new Memento(lines);
}
```

The record holds a reference to the editor's *live* list. After `append("a")`, `save()`, `append("b")` and `restore(memento)`, the editor shows `[a, b]` instead of `[a]` (`aMementoThatKeepsTheLiveListChangesWithTheEditor`). The snapshot changed because it was never a snapshot. The safe `Editor` is tested the opposite way: `laterEditsDoNotChangeAnAlreadySavedSnapshot` saves, appends, restores, and sees `[a]`; then appends again and restores the *same* snapshot a second time and still sees `[a]`, which shows that restoring does not consume or alias the snapshot. The aliasing bug is the shallow-copy bug of the [prototype lesson](/java-lld/abstract-factory-and-prototype/) in a new place. Refactoring.Guru notes that Prototype can sometimes be a simpler alternative to Memento when the object is straightforward and has no links to external resources.[^rg-mem] The memento's own advantage is that the originator controls what is saved and no other class can read it.

### Failure: unbounded history and foreign snapshots

Two more edge cases are tested. First, mementos use memory, and Refactoring.Guru lists RAM consumption as the pattern's main cost, adding that caretakers must track the originator's lifecycle so obsolete mementos can be destroyed.[^rg-mem] `History` takes a capacity and, once full, drops the oldest snapshot. In `historyIsBoundedAndForgetsTheOldestSnapshot` with capacity 2, three checkpoints leave `size() == 2`; two undos reach `[a]`, the snapshot taken at the second checkpoint, and a third undo throws `IllegalStateException`. The state before the first checkpoint, the empty editor, is no longer reachable, which is the stated price of the bound. Capacity below 1 is rejected. Second, a snapshot belongs to the editor that made it. `aSnapshotCannotBeRestoredIntoADifferentEditor` shows that restoring `first`'s snapshot into `second` throws `IllegalArgumentException` and leaves `second` empty. Neither the compiler nor the access rule catches that; the `owner` check does.

Memento stores a copy of the *whole* state. When state is large and edits are small, a design that records the *operation* and its inverse (the Command pattern) is lighter; Refactoring.Guru notes that Command and Memento can be used together for undo, with commands performing operations and mementos saving the state just before a command executes.[^rg-mem] See [command, visitor and the pattern budget](/java-lld/command-visitor-and-the-pattern-budget/).

## Flyweight: share what is the same, pass what differs

A game map has 10,000 cells. Most are grass, a few are rock. If each cell holds its own tile object with a name, a glyph and a walkable flag, the program stores 10,000 nearly identical objects. A **flyweight** splits state into two parts. The **intrinsic** state is the same for every user of the object (name, glyph, walkability) and is stored in the shared object, which must be immutable. The **extrinsic** state is unique per use (the cell's position) and is passed in by the caller. That is the division Refactoring.Guru prescribes: keep intrinsic fields in the class, make them immutable, and turn methods that used extrinsic fields into methods that take them as parameters.[^rg-fly] `TileType` is a record:

```java
public record TileType(String name, char glyph, boolean walkable) {
    public TileType {
        Objects.requireNonNull(name, "name");
    }

    public String describe(int x, int y) {
        return name + "@" + x + "," + y + (walkable ? "" : " (blocked)");
    }
}
```

`describe(x, y)` takes the position as an argument. The tile does not know where it is drawn, which is what lets 10,000 cells share it.

### The factory that makes sharing automatic

Clients must not call `new TileType(...)` themselves, or sharing depends on their discipline. A flyweight **factory** (here `TilePool`) returns the canonical instance for a name; Refactoring.Guru's implementation suggests a factory that checks for an existing flyweight before creating a new one.[^rg-fly]

```java
public synchronized TileType intern(String name, char glyph, boolean walkable) {
    TileType candidate = new TileType(name, glyph, walkable);
    TileType existing = pool.putIfAbsent(name, candidate);
    if (existing == null) {
        return candidate;
    }
    if (!existing.equals(candidate)) {
        throw new IllegalArgumentException("tile " + name + " already defined as " + existing);
    }
    return existing;
}
```

The pool is keyed by name. A second `intern("grass", '.', true)` returns the very same object; a conflicting definition, `intern("grass", '.', false)`, throws instead of silently returning the old tile or replacing it (`conflictingRedefinitionOfAPooledNameIsRejected`). The pool is `synchronized`, so concurrent callers still get one canonical instance. Because the pool never evicts, its key space must be small and known in advance; keying it by user input would be a memory leak that the pattern was meant to prevent.

`TileMap` stores `TileType[]` references, one per cell. In `manyCellsShareFewTileObjects`, a 100 by 100 map is filled with grass and ten diagonal cells are set to rock. `distinctObjects()` counts the objects referenced by the grid *by identity*, using an `IdentityHashMap`, which compares keys with `==` rather than `equals`,[^jdk-ihm] and returns 2 for 10,000 cells. The pool also has size 2, and `map.at(0, 1)` and `map.at(99, 99)` are the same object (`assertSame`). That test proves *sharing*. It does not measure bytes: the memory saved depends on object layout, the JVM and compressed references, so no number is claimed here. Refactoring.Guru's own caveat applies: you may be trading RAM for CPU cycles when context data must be recalculated per call, and the code becomes more complicated because the state is split.[^rg-fly]

### Failure: the flyweight that is not immutable

Sharing is safe only when the shared object cannot change. `demo/MutableTile` has a `setWalkable` method and `aMutableSharedTileChangesEveryCellAtOnce` fills an array with one instance, calls `setWalkable(false)` through `cells[0]`, and finds that `cells[2]` is blocked too. The change was meant for one cell and applied to all. In `TileType` the fields are record components, so they are final and there is no setter; to make a cell blocked you `set` it to a different shared tile, such as `rock`. Making the intrinsic state immutable is the rule that makes the pattern safe, and it is the difference between a flyweight and a mutable singleton. Refactoring.Guru states the difference: there should be only one Singleton instance, while a Flyweight class can have many instances with different intrinsic states, and Flyweight objects are immutable while a Singleton can be mutable.[^rg-fly]

Use the pattern only when the problem exists. Refactoring.Guru says to apply Flyweight only when the program must support a huge number of objects that barely fit into RAM.[^rg-fly] For a few hundred objects, plain objects are simpler.

## Interpreter: a small language as an object tree

Sometimes a program needs a tiny expression language: a rule such as `a*b + c`, evaluated against variables. The Interpreter pattern represents each grammar rule as a class and evaluates a sentence by walking the resulting tree. The Source Making checklist reads: decide whether a "little language" offers a justifiable return on investment, define a grammar, map each production to a class, organize the classes as a Composite, and define an `interpret(Context)` method; it also notes that the pattern does not address parsing, and that for a very complex grammar other techniques such as a parser are more appropriate.[^sm-int] So the pattern has two halves here: a **parser** that builds the tree, and **expression classes** that evaluate it.

### The grammar and the tree

The grammar has the usual precedence layers:

```
expr   := term (('+'|'-') term)*
term   := factor (('*'|'/') factor)*
factor := NUMBER | IDENT | '-' factor | '(' expr ')'
```

Each layer binds tighter than the one above, which is how `2 + 3 * 4` becomes `(2 + (3 * 4))` and `10-3-2` becomes `((10 - 3) - 2)`, left associative (`parserHonoursPrecedenceAssociativityAndParentheses`). The abstract syntax is a sealed interface with three node types, each of which knows how to evaluate itself against a map of variables:

```java
public sealed interface Expr permits Expr.Num, Expr.Var, Expr.Binary {
    long eval(Map<String, Long> variables);
```

`Num` returns its value, `Var` looks up its name, and `Binary` evaluates both sides and applies an operator. This is the Composite structure the catalog describes: a node is either a leaf or has children and evaluates through them.[^sm-int] Because the interface is sealed, the set of node types is closed and declared in one place; [records, enums and sealed types](/java-lld/records-enums-and-sealed-types/) covers what that buys you. A missing variable is not defaulted to zero: `x + 1` evaluated against an empty map throws `ExpressionException` with the message `unbound variable x`.

### Failure: arithmetic that wraps or hides errors

The most important decision is in how `Op` applies the operators:

```java
long apply(long a, long b) {
    return switch (this) {
        case ADD -> Math.addExact(a, b);
        case SUB -> Math.subtractExact(a, b);
        case MUL -> Math.multiplyExact(a, b);
        case DIV -> b == -1 ? Math.negateExact(a) : a / b;
    };
}
```

Plain `a + b` on `long` wraps around silently: `Long.MAX_VALUE + 1` is a large negative number, and an expression engine that returns it is returning a wrong answer without telling anyone. The `*Exact` methods throw `ArithmeticException` when the result overflows.[^jdk-math] `m + 1` with `m = Long.MAX_VALUE` therefore fails loudly (`arithmeticProblemsAreReportedNotWrappedOrHidden`). Division needs care. The JLS says integer division by zero throws `ArithmeticException`, so `1 / 0` is already an error. It also says that when the dividend is the most negative value of the type and the divisor is -1, overflow occurs and the result equals the dividend, with no exception.[^jls-div] So `Long.MIN_VALUE / -1` would quietly return `Long.MIN_VALUE`, a negative number from a division that should be positive. The `b == -1` branch routes that case through `Math.negateExact`, whose documentation says it throws if the result overflows, which only occurs for the minimum value.[^jdk-math] The test `n / -1` with `n = Long.MIN_VALUE` expects `ArithmeticException`. Two edge cases follow from the grammar. A number literal larger than `Long.MAX_VALUE`, such as `99999999999999999999`, is rejected at parse time with an `ExpressionException` ("number out of range"). Unary minus is parsed as `0 - x`, so `-(1+2)` evaluates to `-3`.

### Failure: hostile input and deep recursion

A recursive-descent parser consumes stack in proportion to nesting. Nesting deep enough would overflow the stack with `StackOverflowError`, which is an `Error`, not an exception the caller expects. The parser therefore bounds both dimensions. `MAX_LENGTH = 200` characters is checked before parsing, and `MAX_DEPTH = 50` is counted in `factor`, which every nesting step (a parenthesis or a unary minus) passes through:

```java
private Expr factor() {
    if (++depth > MAX_DEPTH) {
        throw error("nesting deeper than " + MAX_DEPTH);
    }
    try {
        ...
    } finally {
        depth--;
    }
}
```

`inputLengthAndNestingAreBounded` shows both edges: 51 nested parentheses are rejected, 49 are accepted and evaluate to 1, a long chain `1+1+...+1` is rejected for length, and a thousand unary minus signs are rejected by the depth guard instead of crashing. The limits are *policy*. They are small enough to be safe and large enough for the intended use, and a caller who needs more must change the constant deliberately. Every syntax error is an `ExpressionException` carrying the position, for example `unexpected end of input at position 3` for `1 +`; the tests assert type rather than exact text for the syntax errors (`1 +`, `(1 + 2`, `1 2`, `1 $ 2`). A parser instance is single use, and the public `parse` method makes a fresh one per call, so it holds no shared mutable state.

### When to interpret, and when not to

The catalog's first check-list item is the real test: is a little language worth it? If the rules are a handful of fixed alternatives, a `switch`, a small enum or a lambda is simpler. Interpreter earns its place when rules come from outside the code (configuration, user input) and are combined in ways you cannot enumerate. It has real costs: a grammar to maintain, a parser to harden, and the security question of what the language is allowed to do. This expression language has no assignment, no loops and no calls, which is why its worst case is a bounded evaluation. A language with side effects needs a sandbox, and a language with loops needs a step budget. For anything much bigger than this, use a parser generator or an existing, maintained engine.

## Coverage map: all 23 patterns and where this course teaches each

The following table lists every pattern of the classic catalog, with the lesson in this course that teaches it. Where two patterns share a lesson, that lesson treats both with code and failure traces. None of the other lessons are repeated here; this is a map, not a replacement.

| Pattern | Family | Lesson | The one distinction to remember |
|---|---|---|---|
| Abstract Factory | Creational | [Abstract factory and prototype](/java-lld/abstract-factory-and-prototype/) | Families of matching products from one factory; mixed families only caught at run time if clients bypass it |
| Builder | Creational | [Construction, factories and builders](/java-lld/construction-factories-and-builders/) | Step-by-step assembly of one complex object with validation at `build()` |
| Factory Method | Creational | [Construction, factories and builders](/java-lld/construction-factories-and-builders/) | An overridable creator method, not the same as a static factory method |
| Prototype | Creational | [Abstract factory and prototype](/java-lld/abstract-factory-and-prototype/) | Create by copying a configured instance; depth of copy decides independence |
| Singleton | Creational | [Dependency inversion and seams](/java-lld/dependency-inversion-and-seams/), with safe publication in [Volatile, final fields and safe publication](/java-lld/volatile-final-fields-and-safe-publication/) | One instance plus global access; usually a hidden dependency, so a root-built instance passed in is simpler (see below) |
| Adapter | Structural | [Adapter and facade at boundaries](/java-lld/adapter-and-facade-at-boundaries/) | Makes one existing interface look like another |
| Bridge | Structural | [Bridge and independent variation](/java-lld/bridge-and-independent-variation/) | Two dimensions of variation composed instead of multiplied by inheritance |
| Composite | Structural | [Composite and iterator contracts](/java-lld/composite-and-iterator-contracts/) | Leaves and groups share one interface, forming a tree |
| Decorator | Structural | [Decorators, chains and pipelines](/java-lld/decorator-chain-and-pipelines/) | Wraps an object with the same interface to add behavior |
| Facade | Structural | [Adapter and facade at boundaries](/java-lld/adapter-and-facade-at-boundaries/) | One simple entry point to a subsystem |
| Flyweight | Structural | This lesson | Share immutable intrinsic state; pass extrinsic state in |
| Proxy | Structural | [Proxy and controlled access](/java-lld/proxy-and-controlled-access/) | A stand-in with the same interface that controls access |
| Chain of Responsibility | Behavioral | [Decorators, chains and pipelines](/java-lld/decorator-chain-and-pipelines/) | A request passes along handlers until one handles it |
| Command | Behavioral | [Command, visitor and the pattern budget](/java-lld/command-visitor-and-the-pattern-budget/) | A request as an object: queue it, log it, undo it |
| Interpreter | Behavioral | This lesson | A grammar as classes plus an evaluator; bounded parser and exact arithmetic |
| Iterator | Behavioral | [Composite and iterator contracts](/java-lld/composite-and-iterator-contracts/) | Sequential access to elements without exposing the structure |
| Mediator | Behavioral | [State and mediator](/java-lld/state-and-mediator/) | Peers talk only to a central object that routes between them |
| Memento | Behavioral | This lesson | An opaque copy of state to restore later |
| Observer | Behavioral | [Observer and event listeners](/java-lld/observer-and-event-listeners/) | Subscribers are notified when a subject changes |
| State | Behavioral | [State and mediator](/java-lld/state-and-mediator/) | Behavior depends on the current state object; illegal operations are refused |
| Strategy | Behavioral | [Composition, delegation and strategy](/java-lld/composition-delegation-and-strategy/) | An interchangeable algorithm passed in |
| Template Method | Behavioral | [Template method and the cost of inheritance](/java-lld/template-method-and-inheritance-cost/) | A final skeleton in a base class with overridable steps |
| Visitor | Behavioral | [Command, visitor and the pattern budget](/java-lld/command-visitor-and-the-pattern-budget/) | New operations over a fixed set of types; double dispatch |

The table has 23 rows: 5 creational, 7 structural and 11 behavioral. The class `PatternCatalog` in the same package encodes the same mapping as an enum, and `coverageMapNamesEachOfTheTwentyThreePatternsOnce` asserts the counts 23, 5, 7 and 11 and that all names are distinct. That test checks the *table's shape*; it does not and cannot verify that the lessons teach what the table says, which is a documentation property the reader can check.

### Singleton, accounted for explicitly

Singleton is the one pattern in the table that this course teaches as something to be wary of, so it is worth spelling out where it lives and what it is for. **Purpose:** ensure a class has exactly one instance and give clients a global access point to it; Refactoring.Guru's usual motivation is controlling access to a shared resource such as a database or file.[^rg-single] **Lifetime:** the instance lives as long as its class's initialization does, normally the life of the process, and nothing but the class itself can replace it. **Where it is taught:** [Dependency inversion and seams](/java-lld/dependency-inversion-and-seams/) builds five variants (eager, holder, enum, a broken lazy one reproduced deterministically, and double-checked locking) in `lld.m05.dependencyinversionandseams.demo`, tested by `SingletonTest`. The initialization-on-demand holder form is also taught as a safe-publication technique in [Volatile, final fields and safe publication](/java-lld/volatile-final-fields-and-safe-publication/), with its Java in `lld.m08.volatilefinalfieldsandsafepublication.LazyInit`. Those two lessons already contain the code; this lesson adds no new singleton.

**Why dependency injection is usually simpler.** The same source lists the costs: the pattern solves two problems at once and so violates the Single Responsibility Principle, it can mask a design in which components know too much about each other, it needs special treatment in multithreaded code, and it is hard to unit test because the private constructor and static access point resist mocking.[^rg-single] Constructing the object once in the composition root and passing it to the classes that need it keeps the "one instance" property for that program, makes the dependency visible in each constructor signature, and lets a test pass a fresh fake. The [pattern budget](/java-lld/command-visitor-and-the-pattern-budget/) lesson records exactly that rejection for the loan service. A true singleton is still defensible when the language or platform itself guarantees a single instance, such as a process-wide resource that cannot exist twice; if you do write one, use the holder or enum form, keep it immutable, and keep a seam so callers can receive it rather than reach for it.

### How to use the map

Patterns are not a goal. Several are intentionally cheap in Java: a Strategy is often a lambda, a Command a `Runnable`, an Iterator a `for` loop, and a Singleton is most often a mistake in disguise. The [pattern budget](/java-lld/command-visitor-and-the-pattern-budget/) lesson gives a rule for when a pattern is worth its extra classes. Patterns also combine, and the combinations show up in the sources: abstract factories are often built from factory methods and may use Prototype,[^rg-af] a Flyweight can be used for shared leaf nodes of a Composite,[^rg-fly] and the nodes of an Interpreter's syntax tree are a Composite whose terminal symbols can be shared as Flyweights.[^sm-int] Treat the map as a lookup for vocabulary and for the failure each pattern is prone to, then pick the least machinery that meets the requirement.

## Trade-offs at a glance

| Pattern | Main benefit | Main failure traced here | Main cost |
|---|---|---|---|
| Memento | Undo without exposing internals | A memento that aliases live state | Memory for every snapshot |
| Flyweight | Fewer objects for many similar uses | A mutable shared object changes every holder | Split state; more complex code; may trade RAM for CPU |
| Interpreter | Rules as data in a small language | Wrapped arithmetic; unbounded recursion | Grammar and parser to maintain; scope creep towards a real language |

## When not to use them

- **Memento for tiny or external state.** If the state is one int, store the int. If the state includes a file or a connection, a snapshot cannot restore it.
- **Flyweight without a measured need.** For thousands of objects, ordinary objects are fine; share only when the count really threatens memory.
- **Interpreter for a fixed set of rules.** Use a `switch`, an enum or lambdas.
- **Interpreting untrusted code.** An expression language that can loop or call methods needs a sandbox; this one cannot, and still has input limits.
- **Pattern hunting.** Do not introduce one of the 23 because it is in the list.

## Exercise

Extend each pattern and prove the edge.

1. Add a `redo()` to `History`. Decide what `checkpoint()` does to the redo stack, and write a test for the sequence checkpoint, change, undo, change again, redo.
2. Add a `TileType` attribute `movementCost` (an `int`). Write a test that a conflicting `intern` is rejected when only the cost differs, and explain why the pool compares the whole record.
3. Add a `%` operator to the grammar. Decide how it treats a negative dividend and a zero divisor, map `Long.MIN_VALUE % -1` carefully, and write tests for each decision.
4. Choose five patterns from the map, and for each write one sentence on a place in your own code where you *rejected* the pattern and why.

**Acceptance criteria:** the redo test shows redo is cleared by a new change; the pool test names the exact exception for a conflict; every new operator edge has a test that uses `assertThrows` or an exact result; and the sentences in item 4 each name a concrete cheaper alternative.

<details class="knowledge-check">
<summary>Why must a memento copy the list, why must a flyweight be immutable, and what does <code>n / -1</code> do in the interpreter?</summary>

A memento that keeps the live list changes whenever the editor does, so restoring it restores the *current* state, not the saved one. `List.copyOf` makes the snapshot independent, and the nested private class stops anybody else from reading or changing it.

A flyweight is shared by many holders, so any mutation is visible to all of them. Intrinsic state therefore has to be immutable, and extrinsic state (the position) is passed in per call. The tests show the mutable version changing every cell and the record version having no way to change at all.

In Java, `Long.MIN_VALUE / -1` overflows and yields `Long.MIN_VALUE` without an exception. The interpreter handles a `-1` divisor with `Math.negateExact`, so the overflow is reported as `ArithmeticException` instead of returning a wrong negative number.

</details>

**Takeaway:** a memento is a copy that only its originator can read, a flyweight is an immutable object that many holders share, and an interpreter is only safe when its arithmetic is exact and its input is bounded; use the coverage map to find the full lesson for any of the 23 patterns, and pick the least machinery that meets the requirement.

Evidence: [Editor.java](/examples/java-lld/src/main/java/lld/m05/mementoflyweightinterpreterandpatterncoverage/Editor.java), [History.java](/examples/java-lld/src/main/java/lld/m05/mementoflyweightinterpreterandpatterncoverage/History.java), [TileType.java](/examples/java-lld/src/main/java/lld/m05/mementoflyweightinterpreterandpatterncoverage/TileType.java), [TilePool.java](/examples/java-lld/src/main/java/lld/m05/mementoflyweightinterpreterandpatterncoverage/TilePool.java), [TileMap.java](/examples/java-lld/src/main/java/lld/m05/mementoflyweightinterpreterandpatterncoverage/TileMap.java), [Expr.java](/examples/java-lld/src/main/java/lld/m05/mementoflyweightinterpreterandpatterncoverage/Expr.java), [ExpressionParser.java](/examples/java-lld/src/main/java/lld/m05/mementoflyweightinterpreterandpatterncoverage/ExpressionParser.java), [PatternCatalog.java](/examples/java-lld/src/main/java/lld/m05/mementoflyweightinterpreterandpatterncoverage/PatternCatalog.java), [AliasingEditor.java](/examples/java-lld/src/main/java/lld/m05/mementoflyweightinterpreterandpatterncoverage/demo/AliasingEditor.java), [MutableTile.java](/examples/java-lld/src/main/java/lld/m05/mementoflyweightinterpreterandpatterncoverage/demo/MutableTile.java), [MementoFlyweightInterpreterTest.java](/examples/java-lld/src/test/java/lld/m05/mementoflyweightinterpreterandpatterncoverage/MementoFlyweightInterpreterTest.java). Run `mvn -Dtest='lld.m05.mementoflyweightinterpreterandpatterncoverage.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 13 tests, 0 failures. Related: previous lesson [state and mediator](/java-lld/state-and-mediator/), [encapsulation, immutability and defensive copies](/java-lld/encapsulation-immutability-and-defensive-copies/), [records, enums and sealed types](/java-lld/records-enums-and-sealed-types/), [values, references and the heap](/java-lld/values-references-and-the-heap/), and the HLD lesson [cache-aside and write patterns](/system/learn/cache-aside-and-write-patterns/) for what eviction adds when a shared pool of values must stay bounded.

## References

[^rg-mem]: Refactoring.Guru, [Memento](https://refactoring.guru/design-patterns/memento): intent; the nested-class implementation; applicability; pros and cons (RAM cost; caretakers should track the originator's lifecycle); relations with Command, Iterator and Prototype. Secondary source; read in full.
[^rg-fly]: Refactoring.Guru, [Flyweight](https://refactoring.guru/design-patterns/flyweight): intent; intrinsic and extrinsic state; implementation steps including the factory; applicability ("only when your program must support a huge number of objects which barely fit into available RAM"); pros and cons (RAM versus CPU, complexity); relations with Composite, Facade and Singleton. Secondary source; read in full.
[^rg-af]: Refactoring.Guru, [Abstract Factory](https://refactoring.guru/design-patterns/abstract-factory), relations section: abstract factories are often based on a set of factory methods, and Prototype can be used to compose them. Secondary source; read.
[^sm-int]: Source Making, [Interpreter Design Pattern](https://sourcemaking.com/design_patterns/interpreter): intent, structure, check list (is a little language worth it; grammar; one class per production; Composite structure; `interpret(Context)`), and rules of thumb (the pattern does not address parsing; terminal symbols can be shared as Flyweights; use a parser for complex grammars). Secondary source; read in full. Refactoring.Guru has no Interpreter page, so this is the original pattern reference used for this pattern.
[^jls-access]: Oracle, [The Java Language Specification, Java SE 21, §6.6.1 Determining Accessibility](https://docs.oracle.com/javase/specs/jls/se21/html/jls-6.html#jls-6.6.1): private access is permitted from within the body of the top-level class that encloses the declaration. Primary source; the private-member rule read.
[^jls-div]: Oracle, [The Java Language Specification, Java SE 21, §15.17.2 Division Operator /](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.17.2): integer division by zero throws `ArithmeticException`; most negative value divided by -1 overflows to the dividend with no exception. Primary source; section read.
[^jdk-math]: Oracle, [java.lang.Math, Java SE 21 API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html), `addExact`, `negateExact` and the other `*Exact` methods: throw `ArithmeticException` when the result overflows; `negateExact` overflows only for the minimum value. Primary source; method descriptions read.
[^jdk-list]: Oracle, [java.util.List, Java SE 21 API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/List.html), "Unmodifiable Lists": `List.of` and `List.copyOf` return unmodifiable lists that disallow null elements, and mutable elements may still appear to change. Primary source; section read.
[^rg-single]: Refactoring.Guru, [Singleton](https://refactoring.guru/design-patterns/singleton): intent (one instance with a global access point); the two problems it solves and the Single Responsibility objection; applicability; pros and cons (masks bad design, special multithreaded treatment, difficult to unit test). Secondary source; intent, problem, applicability, implementation, pros and cons and relations sections read; code examples not read.
[^jdk-ihm]: Oracle, [java.util.IdentityHashMap, Java SE 21 API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/IdentityHashMap.html): keys are compared with reference equality, and the class is not a general-purpose `Map`. Primary source; class description read.
