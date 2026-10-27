---
title: "UML class diagrams and relationships"
subtitle: "Read and draw association, dependency, aggregation, composition, inheritance and realization with their cardinality and ownership, and know what the Java code can and cannot prove."
description: "Map each UML class-diagram relationship to Java code with tests: a navigable association, a shared aggregation, a composition with a disposal lifetime, a 1..* cardinality, generalization, realization and a parameter dependency."
readingTime: "14 min"
---

A class diagram is a claim about structure. "A Book has one Author" and "a Team groups Players" look like two small sketches, but each makes promises about who knows whom, how many, and who is responsible for whom. If the code does not keep those promises, the diagram is decoration. This lesson teaches the six relationships you will actually draw, and then checks each against Java code that a test can interrogate.

The notation here is the UML class-diagram notation as presented in the uml-diagrams.org tutorials, a secondary source; the normative UML specification was not consulted for this lesson, and where the tutorial says UML leaves something undefined, that is stated below.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/uml-class-diagrams-and-relationships.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/uml-class-diagrams-and-relationships.svg" width="960" height="540" loading="lazy" alt="Six UML relationships with line styles and cardinality: association, shared aggregation, composition, generalization, realization and dependency, each with its Java form." /></a>
  <figcaption>Figure 1. The six relationships and the Java each maps to; structure alone cannot distinguish aggregation from composition.</figcaption>
</figure>

## Three questions for every line

Before choosing an arrow, answer three questions about the pair of classes.

1. **Does A hold a reference to B as part of its state (a field), or only use it briefly (a parameter or local)?** The first is a structural relationship, the second a dependency.
2. **How many of B can A relate to, and how many of A can B relate to?** That is the **multiplicity** at each end.
3. **If A goes away, what happens to B?** That is the lifetime and ownership question, and it is the one the diagram notation expresses least precisely.

## The six relationships

| Relationship | Line | Reads as | Typical Java form |
| --- | --- | --- | --- |
| Association | Solid line, optional arrow for navigability | A knows B | A field of type B |
| Dependency | Dashed arrow from client to supplier | A needs B to compile or work | Parameter, local variable or return type of B |
| Aggregation | Hollow diamond at the whole | Whole groups parts that can exist elsewhere | A collection field, parts created outside |
| Composition | Filled diamond at the whole | Whole is responsible for the part's existence | A field the whole creates and disposes |
| Generalization | Solid line, hollow triangle at the parent | B is a kind of A | `class B extends A` |
| Realization | Dashed line, hollow triangle at the interface | B implements A's contract | `class B implements A` |

The dependency page describes the arrow as a supplier-client relationship in which the client is in some sense incomplete without the supplier and a change to the supplier may impact the client; the arrow points from the client to the supplier.[^dep] Aggregation is described as an asymmetric binary association where parts form a directed acyclic graph, and a shared part may be included in several composites and may still exist if they are deleted.[^agg] Composition is the stronger form: a part is included in at most one whole at a time, and when the whole is deleted its parts are "normally" deleted with it.[^comp] Realization relates a specification, such as an interface, to an implementation, and generalization is the inheritance relationship between a more general and a more specific class.[^real]

## Cardinality and navigability

**Multiplicity** is a lower bound and an upper bound written `lower..upper`, where the upper bound may be `*` for unbounded; `1` means exactly one, `0..1` optional, `0..*` any number, `1..*` at least one.[^mult] Two orthogonal ideas live on each association end. **Navigability** says which side holds the reference. **Ownership** says who is responsible for the other side. The tutorial notes that aggregation kind, navigability and end ownership are separate concepts, so a diagram can draw an arrow without also saying who owns what.[^assoc]

## Worked mapping, one relationship at a time

All the code is in one package, and each snippet is accompanied by a test.

### Association with multiplicity 1: Book to Author

```java
public final class Book {
    private final String title;
    private final Author author;          // Book --> Author, multiplicity 1 at the Author end
    public Book(String title, Author author) {
        this.title = Objects.requireNonNull(title, "title");
        this.author = Objects.requireNonNull(author, "author");
    }
}
```

The diagram is `Book "0..*" --> "1" Author`. The lower bound of 1 is a class invariant, so the constructor rejects `null` and the test asserts `NullPointerException` for an orphan book. Navigation is one way: `Author` has no list of books, which is a decision, not an omission. Adding the reverse list creates a second copy of the relationship that has to be kept in step, and is worth doing only when a use case needs "all books by this author" frequently enough to justify it.

### Shared aggregation: Team and Player

```java
public final class Team {
    private final List<Player> players = new ArrayList<>();
    public void add(Player player) { /* no duplicates */ }
    public void disband() { players.clear(); }   // players are untouched
}
```

A player can be on several teams and exists without any of them. The test adds one player to two teams, disbands one, and asserts the other still holds her. In Java the aggregation is only a `List<Player>` field. Nothing in the type says "aggregation": the hollow diamond is a design statement, and the test is what pins down the lifetime.

### Composition: Folder and DiskFile

```java
public DiskFile createFile(String fileName) {
    DiskFile file = new DiskFile(this, fileName);   // package-private constructor
    files.put(fileName, file);
    return file;
}
public void dispose() {
    for (DiskFile file : new ArrayList<>(files.values())) file.dispose();
    files.clear();
    disposed = true;
}
```

Each file has exactly one folder, because only `Folder.createFile` can construct a `DiskFile` and the part stores its owner. When the folder is disposed, every file is marked disposed, and the test asserts `read()` then throws `IllegalStateException`.

This is where the **lifetime caveat** matters. UML says parts are "normally" deleted with the whole, and the tutorial adds that UML does not define how or in what order, and that a part can sometimes be removed before the whole is deleted.[^comp] Java has no destructor: a `DiskFile` object remains in memory as long as anything references it. So "deleted with the whole" cannot mean memory reclamation. It is modeled as a state the part checks, a disposed flag, and anyone still holding a reference gets an exception instead of silently using a file that no longer exists. If your design has a different meaning for composition, such as database cascade delete, you need a different mechanism and a different test.

### Multiplicity 1..* as an invariant: Hospital

A hospital must always have at least one department. The constructor takes the first department, and `close` refuses to remove the last one with `IllegalStateException`. Unlike `0..*`, a lower bound above zero is a rule, not just a collection, and the lesson on [invariants and illegal states](/java-lld/invariants-and-illegal-states/) explains why such rules belong in the object.

### Generalization: SavingsAccount is an Account

`SavingsAccount extends Account` and adds `addInterest()`. It does not weaken any rule from `Account`: a withdrawal beyond the balance is still refused when the savings account is referenced as an `Account`. Inheritance in a diagram is a substitutability claim as well as a code-reuse mechanism; the [Liskov lesson](/java-lld/liskov-isp-and-behavioral-contracts/) states what must hold for that claim to be true.

### Realization and dependency: Statement, AccountFormatter, PlainFormatter

`PlainFormatter implements AccountFormatter` is a realization. `Statement` receives an `AccountFormatter` as a method parameter and keeps no field, so it depends on the interface but is not associated with it:

```java
public String render(Account account, AccountFormatter formatter) {
    return "Statement: " + formatter.format(account);
}
```

If `AccountFormatter.format` changes its signature, `Statement` stops compiling. That is the meaning of the dashed arrow. If `Statement` kept the formatter in a field, the same pair would be an association.

## What a tool can see and what it cannot

A tool that "generates UML from code" can read field types, method parameter types and direct supertypes. The `StructureProbe` class in the example does the same with reflection, and the tests use it two ways. It confirms that `PlainFormatter`'s direct supertypes include `AccountFormatter`, that `Statement`'s parameter types include it, and that its field types do not. Then comes the limiting test:

```java
assertTrue(StructureProbe.fieldTypes(Team.class).contains(Player.class));
assertTrue(StructureProbe.fieldTypes(Folder.class).contains(DiskFile.class));
// Both are "a collection of parts". Only the lifetime tests separate them.
```

Both `Team` and `Folder` look the same to a tool: a collection field. Whether the parts are shared or owned, whether the lower bound is 0 or 1, and what disposal means are invisible in the structure. A generated diagram can therefore be accurate about *what refers to what* and silent, or even misleading, about ownership. Treat generated UML as a map of references, never as proof of a lifetime guarantee, and never draw a filled diamond unless a test or a rule in the code makes the part's life end with the whole.

## A failure trace: the diamond that lied

A team draws `Order ◆— Customer` (composition) because "an order has a customer". Then:

1. Someone implements `Order.cancel()` to call `customer.dispose()` because the diagram said the customer belongs to the order.
2. The same customer has three other orders, which are now holding a disposed customer.
3. The next call on any of those orders throws, or, with a less careful model, quietly reads blank data.

The diagram promised ownership that the domain never had. A customer outlives any order, so the honest relationship is an association from `Order` to `CustomerId` or to `Customer`, with no diamond. The [aggregates lesson](/java-lld/aggregates-and-ownership/) makes the same point from the consistency side: reference across boundaries by identity.

## When not to draw a class diagram

A class diagram earns its place when readers need to agree on structure: who owns what, how many, which classes are in the API. It does not earn it for a handful of classes whose code is already shorter than the diagram, or for dynamic behavior such as ordering of calls, which a sequence diagram or a test shows better. Do not draw every getter, and do not draw diamonds you cannot back with a test or a stated rule. Decide each relationship with the three questions and omit the line if the answer is "no relationship worth showing".

## Exercise

Draw and implement a small library:

- `Library` composes `Shelf` (a shelf belongs to exactly one library and is disposed with it).
- `Shelf` aggregates `Book`s (a book can be moved between shelves and exists without one).
- `Loan` is an association from `Member` to `Book` with `Member` 1 and `Book` 0..1 at the other end (a book is on loan to at most one member).
- `Book` depends on a `Catalog` interface only as a parameter to `register(Catalog)`.

Write each as Java, then tests that prove lifetime: disposing a library disposes shelves but not books; one book cannot be loaned twice; and `register` creates no field.

**Acceptance criteria:** the diagram has multiplicity on every association; every diamond has a test that proves its lifetime claim; no relationship is drawn that the code does not have; and a short note explains one thing a generated diagram would not tell you.

<details class="knowledge-check">
<summary>What does the code mean by composition when Java has no destructor, and why can a tool not tell Team from Folder?</summary>

Composition is modeled as ownership plus a lifetime state: the whole creates the part through a package-private constructor, each part records its single owner, and disposing the whole marks every part disposed so that any later use throws. Memory is not reclaimed on disposal, and UML itself says only that parts are "normally" deleted with the whole. A tool sees a collection field of parts in both `Team` and `Folder`, and sharing, ownership and lower bounds are not in the field types, so only the lifetime tests separate aggregation from composition.

For the exercise: a correct answer has a test that disposes the library and checks the shelves are disposed while a book moved elsewhere is still usable, and a loan test that expects the second loan of the same book to be refused.

</details>

**Takeaway:** draw a relationship only when you can say who holds the reference, how many, and what happens to the other side on removal; then back each claim with a test, because a diagram and the type system cannot establish lifetime on their own.

Evidence: package `lld.m04.umlclassdiagramsandrelationships`: [Book.java](/examples/java-lld/src/main/java/lld/m04/umlclassdiagramsandrelationships/Book.java), [Team.java](/examples/java-lld/src/main/java/lld/m04/umlclassdiagramsandrelationships/Team.java), [Folder.java](/examples/java-lld/src/main/java/lld/m04/umlclassdiagramsandrelationships/Folder.java), [DiskFile.java](/examples/java-lld/src/main/java/lld/m04/umlclassdiagramsandrelationships/DiskFile.java), [Statement.java](/examples/java-lld/src/main/java/lld/m04/umlclassdiagramsandrelationships/Statement.java), [StructureProbe.java](/examples/java-lld/src/main/java/lld/m04/umlclassdiagramsandrelationships/StructureProbe.java). Run `mvn -Dtest='lld.m04.umlclassdiagramsandrelationships.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 7 tests, 0 failures. Next: [sequence, state and package diagrams](/java-lld/sequence-state-and-package-diagrams/); to draw these on a board see the [whiteboard](/whiteboard/) and its [format guide](/whiteboard/format/).

## References

[^dep]: uml-diagrams.org, [UML dependency](https://www.uml-diagrams.org/dependency.html): dependency is a directed supplier-client relationship; the client is in some sense incomplete and dependent on the supplier, and modification of the supplier may impact the client.
[^agg]: uml-diagrams.org, [Shared aggregation](https://www.uml-diagrams.org/aggregation.html): a binary, asymmetric association whose links form a directed acyclic graph; a shared part could be included in several composites and may still exist when composites are deleted.
[^comp]: uml-diagrams.org, [Composite aggregation](https://www.uml-diagrams.org/composition.html): a part could be included in at most one whole at a time; if the whole is deleted its parts are "normally" deleted with it; UML does not define how, when or in what order parts are created, and a part can be removed before the whole is deleted.
[^real]: uml-diagrams.org, [Realization](https://www.uml-diagrams.org/realization.html) and [Generalization](https://www.uml-diagrams.org/generalization.html): realization relates a specification to an implementation and the meaning of "implementation" is not strictly defined; generalization is the relationship between a more general and a more specific classifier. Secondary tutorial sources, not the OMG specification.
[^mult]: uml-diagrams.org, [Multiplicity](https://www.uml-diagrams.org/multiplicity.html): a multiplicity interval has a lower bound and a possibly infinite upper bound, written lower..upper.
[^assoc]: uml-diagrams.org, [Association](https://www.uml-diagrams.org/association.html): aggregation type, navigability and end ownership are orthogonal concepts.
