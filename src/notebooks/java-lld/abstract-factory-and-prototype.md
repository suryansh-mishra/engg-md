---
title: "Abstract factory and prototype"
subtitle: "Create whole families of matching objects from one factory, copy configured objects instead of rebuilding them, and find out where each idea breaks."
description: "Build HTML and Markdown product families behind an abstract factory, show that mixed families are only caught at run time when the factory is bypassed, and contrast a deep-copy prototype registry with a shallow copy that aliases the original."
readingTime: "15 min"
---

Two creational patterns answer two different questions about construction. **Abstract Factory** answers "how do I get several objects that must belong together?" It is an interface with one creation method per kind of product, and one implementing class per *family* of products. **Prototype** answers "how do I get a new object that starts out like this configured one?" It copies an existing instance instead of running a constructor and re-applying the configuration. Refactoring.Guru states the first intent as producing families of related objects without naming their concrete classes, and the second as copying existing objects without depending on their classes.[^rg-af][^rg-proto] Both can be implemented in a few lines, and both fail in specific ways that this lesson shows with running code: a factory is only as safe as the discipline that keeps clients from bypassing it, and a copy is only as independent as its depth.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/abstract-factory-and-prototype.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/abstract-factory-and-prototype.svg" width="960" height="540" loading="lazy" alt="Left: a grid with two product kinds, heading and link, and two families, HTML and Markdown, with the HtmlKit and MarkdownKit each creating one column, and a bypass arrow that pairs an HTML heading with a Markdown link and is caught only by a run-time family check. Right: a prototype registry that stores a private copy, and two copy results, a deep copy that leaves the original at two items and a shallow copy that shares the list so the original grows to three items." /></a>
  <figcaption>Figure 1. Left: a factory fixes the family by construction, but a client that assembles loose parts can mix families. Right: a registry hands out deep copies; a shallow copy shares the item list with the original.</figcaption>
</figure>

## Abstract Factory: a family from one source

Suppose a page renderer needs two kinds of product, a **heading** and a **link**, in two **families**: HTML and Markdown. Refactoring.Guru's way of finding the shape is to map a matrix of product types against variants, declare an interface per product type, declare one factory interface with a creation method for each, and write one concrete factory per variant.[^rg-af] Here the product interfaces are small:

```java
public interface Heading {
    String family();

    String render(String text);
}
```

`Link` is the same with `render(String label, String url)`. The factory interface lists one method per product:

```java
public interface MarkupKit {
    String family();

    Heading heading();

    Link link();
}
```

`HtmlKit` and `MarkdownKit` implement it. Each returns products that report its own family and render in its syntax; `HtmlKit` also escapes `&`, `<`, `>` and `"`, so a heading `a <b> & c` becomes `<h1>a &lt;b&gt; &amp; c</h1>` and a URL containing a quote cannot break out of the `href` attribute (`htmlKitEscapesMarkupInTextAndAttributes`). The client, `Page`, takes a kit and asks it for both products:

```java
public Page(MarkupKit kit) {
    Objects.requireNonNull(kit, "kit");
    this.heading = kit.heading();
    this.link = kit.link();
}
```

`Page` never names `HtmlKit` or `MarkdownKit`. With the HTML kit, `render("Intro", "docs", "https://example.org/a")` returns `<h1>Intro</h1>` and an anchor; with the Markdown kit it returns `# Intro` and `[docs](https://example.org/a)`. That is the benefit Refactoring.Guru lists: products from one factory are compatible with each other, and clients are not coupled to concrete product classes.[^rg-af] Both tests assert the exact strings.

### Failure: bypassing the factory

The guarantee holds only while the client gets *both* products from *one* kit. `Page` has a second constructor that accepts loose parts, which is what a hurried caller will reach for:

```java
public Page(Heading heading, Link link) {
    this.heading = Objects.requireNonNull(heading, "heading");
    this.link = Objects.requireNonNull(link, "link");
    if (!heading.family().equals(link.family())) {
        throw new IllegalArgumentException(
                "mixed families: " + heading.family() + " heading with " + link.family() + " link");
    }
}
```

The type system sees `Heading` and `Link`, and both are legal arguments, so the compiler cannot reject an HTML heading with a Markdown link. The check has to be a run-time comparison of a `family()` tag. The test `mixingProductsFromDifferentKitsIsOnlyCaughtAtRunTime` builds exactly that pair and expects the message `mixed families: html heading with markdown link`; it also shows that a matching pair assembled by hand is accepted. Two lessons follow. The pattern's safety is a property of *how clients obtain products*, so the cleanest design exposes only the factory and keeps product construction out of reach. And if you must expose loose parts, keep a family marker and validate it where the parts meet; never rely on a comment.

### The other cost: adding a product kind

A new *family* is cheap: write another kit and change nothing else, which is the open/closed benefit. A new *product kind* is not. If `MarkupKit` gains an `image()` method, every existing kit must implement it, and every client that wants images must change. The family dimension is open and the product dimension is closed. Refactoring.Guru lists the general cost as a lot of new interfaces and classes, so the pattern can make code more complicated than it should be.[^rg-af] Use it when several families really exist or are about to, and the products really must match. With one family and one product, a constructor call is simpler.

### Static factory, Factory Method and Abstract Factory

Three things are easily confused, and the code has all of them:

| Term | What it is | Where it appears here |
|---|---|---|
| **Static factory** | A named static method that returns an object | `MarkupKits.named(String)` selects a kit by name |
| **Factory Method** | An overridable creator method that a subclass can redefine to change the product class | Not used by the client; each kit's `heading()` and `link()` are creation methods, one per product |
| **Abstract Factory** | An object that creates a family of products through several creation methods | `MarkupKit` |

`MarkupKits.named("HTML")` (case-insensitive) returns the right kit and rejects `latex` with `IllegalArgumentException` and `null` with `NullPointerException`. That is a static factory: nothing overrides it. Refactoring.Guru notes that abstract factory classes are often based on a set of factory methods, which is what the kit's creation methods are, and that many designs start with Factory Method and evolve towards Abstract Factory, Prototype or Builder.[^rg-af][^rg-fm] The full separation of the static factory from the Factory Method is in [construction, factories and builders](/java-lld/construction-factories-and-builders/).

## Prototype: copy a configured object

Now a different problem. A release checklist has a title and a list of steps, and every team starts from the same template and then edits its own copy. Creating the list from scratch each time repeats the configuration; copying a prepared one keeps it in one place. `Checklist` is the prototype. It is mutable on purpose, because aliasing only matters for mutable state:

```java
private Checklist(Checklist source) {
    this.title = source.title;
    this.items = new ArrayList<>(source.items);
}

public Checklist copy() {
    return new Checklist(this);
}
```

This is the approach Refactoring.Guru recommends in languages with constructor overloading: a constructor that takes an object of the same class and copies each field, with `copy` as a one-line call to it, so the result comes back fully configured right after `new`.[^rg-proto] The important line is `new ArrayList<>(source.items)`. The title is a `String`, which is immutable, so sharing the reference is harmless. The list is mutable, so the copy gets its own list.

### Failure: the shallow copy

`demo/ShallowChecklist` is the same class with one change, in its copy constructor: `this.items = source.items`. The fields are copied and the list is shared. `shallowCopyAliasesTheOriginalsItems` copies a two-item checklist, adds `announce` to the *copy*, and finds three items in the *original*. The deep version (`deepCopyOwnsItsItemsAndLeavesTheOriginalAlone`) keeps the original at `[tag, build]` and its title `Release` after the copy adds an item and retitles itself. The same hazard exists in the JDK's own mechanism. The `Object.clone` documentation says the default operation creates a new instance and initializes all fields with exactly the contents of the corresponding fields of this object, so the contents of fields are not themselves cloned and the result is a shallow copy; a class that wants independence must copy its mutable internal structure and replace the references.[^jdk-clone] The same page says that if a class contains only primitive fields or references to immutable objects, usually no field needs to change. In practice that means: a copy constructor or copy method that you write and test is easier to reason about than the `Cloneable` protocol, and every mutable field needs a decision.

Depth is not always two levels. If the checklist held a list of mutable `Step` objects, copying the list would still share the steps; each level of mutable nesting needs its own copy. Refactoring.Guru also warns that cloning complex objects with circular references can be tricky.[^rg-proto] A prototype with cycles needs a copy that tracks what it has already copied; for such data an immutable design or a rebuild is often simpler.

### The registry: where prototypes live

A **prototype registry** stores named, pre-built objects and returns copies of them. Refactoring.Guru describes it as a catalog of frequently used prototypes where, once the right one is found, the registry clones it and returns the copy.[^rg-proto] `ChecklistRegistry` does two things that make it safe:

```java
public synchronized void register(String name, Checklist prototype) {
    Objects.requireNonNull(name, "name");
    prototypes.put(name, prototype.copy());
}

public synchronized Checklist create(String name) {
    Checklist prototype = prototypes.get(name);
    if (prototype == null) {
        throw new IllegalArgumentException("no prototype named " + name);
    }
    return prototype.copy();
}
```

It copies on the way **in**, so the caller who registered the template cannot change it later, and it copies on the way **out**, so a client's edits never reach the next client. The test `registryStoresAPrivateCopyAndHandsOutFreshCopies` registers a template, then adds `changed after registration` to the original; the first client adds `client edit`; the second client still sees exactly `[tag]`. A registry that stored the reference or returned the stored object would fail one of those two checks. `register` and `create` are `synchronized`, which makes the map thread safe, but `Checklist` itself is not: copy it before handing it to another thread, which is what `create` does. An unknown name throws `IllegalArgumentException` instead of returning `null`.

## Choosing between them

| Question | Abstract Factory | Prototype |
|---|---|---|
| What must stay consistent | A set of products that match each other | One object's configuration |
| How is a product made | By a creation method of the chosen kit | By copying a configured instance |
| What varies | Which family (HTML or Markdown) | Which prepared example to start from |
| Main failure | Clients assemble loose parts and mix families | A shallow copy shares mutable state |
| Main cost | Adding a product kind changes every kit | Every mutable field needs a copy rule; cycles are hard |
| Plain alternative | A constructor or a `switch` on the family | A constructor or builder with defaults |

Prototype can also stand in for subclasses: instead of a subclass per configuration, keep a few configured objects and copy the right one, which Refactoring.Guru describes as an alternative to inheritance for configuration presets.[^rg-proto] Compare the builder in the construction lesson, which assembles a *new* object step by step, and the memento in [Memento, flyweight, interpreter and pattern coverage](/java-lld/memento-flyweight-interpreter-and-pattern-coverage/), which copies state in order to *restore* it.

## When not to use them

- **One family, one product.** A single concrete class behind a constructor needs no kit. Add the interface when a second family exists.
- **Products that do not have to match.** If an HTML heading with a Markdown link is merely ugly rather than wrong, an abstract factory buys nothing.
- **Immutable values.** Copying an immutable object is pointless; share it.
- **Objects that own external resources.** A copy of a connection, thread or file handle is not a meaningful clone; create a new one through a factory.
- **A factory that clients can walk around.** If products are public and constructible, the compatibility guarantee is documentation, not code.

## Exercise

Extend the markup family and the checklist registry, and prove each edge.

1. Add a `Paragraph` product to `MarkupKit` with an HTML and a Markdown implementation. Record every class you had to change, and write a test that a `Page` using only the kit renders a consistent paragraph.
2. Add a `family()` check to a new loose-parts constructor that takes all three products, and write a test for each of the three possible mismatches.
3. Give `Checklist` a nested mutable `Step` class, copy it deeply, and write a test that fails if `Step` objects are shared between a checklist and its copy.
4. Write down which classes changed for step 1, and whether a sixth product kind would change the same number of classes.

**Acceptance criteria:** each mismatch is rejected with a message that names both families; the deep copy has an independence test for every mutable level; the registry has a test that mutating the registered original and a client copy are both invisible to later copies; and no test shares mutable state between threads.

<details class="knowledge-check">
<summary>Why does an abstract factory not fully prevent mixed families, and why must a prototype registry copy twice?</summary>

The factory guarantees compatible products only for clients that obtain every product from one factory. A constructor that accepts loose `Heading` and `Link` arguments cannot be checked by the compiler, so the mismatch appears only at run time, through a family tag compared inside the constructor (`mixed families: html heading with markdown link`). Hiding product construction is the only complete defence.

A registry must copy on registration so the registrant cannot mutate the stored prototype afterward, and copy on creation so one client's edits cannot reach another client or the stored template. A shallow copy fails the same test in a different way: it shares the mutable item list, so the original grows when the copy does.

For the exercise: adding `Paragraph` changes `MarkupKit`, `HtmlKit` and `MarkdownKit` (plus the product interface and `Page`), and each further product kind changes the same set again, which is the closed dimension of the pattern.

</details>

**Takeaway:** an abstract factory keeps a family consistent only while clients cannot bypass it, and costs a change to every kit when a product kind is added; a prototype is only as independent as its copy, so deep-copy every mutable level and copy again at the registry boundary.

Evidence: [MarkupKit.java](/examples/java-lld/src/main/java/lld/m05/abstractfactoryandprototype/MarkupKit.java), [HtmlKit.java](/examples/java-lld/src/main/java/lld/m05/abstractfactoryandprototype/HtmlKit.java), [MarkdownKit.java](/examples/java-lld/src/main/java/lld/m05/abstractfactoryandprototype/MarkdownKit.java), [MarkupKits.java](/examples/java-lld/src/main/java/lld/m05/abstractfactoryandprototype/MarkupKits.java), [Page.java](/examples/java-lld/src/main/java/lld/m05/abstractfactoryandprototype/Page.java), [Checklist.java](/examples/java-lld/src/main/java/lld/m05/abstractfactoryandprototype/Checklist.java), [ChecklistRegistry.java](/examples/java-lld/src/main/java/lld/m05/abstractfactoryandprototype/ChecklistRegistry.java), [ShallowChecklist.java](/examples/java-lld/src/main/java/lld/m05/abstractfactoryandprototype/demo/ShallowChecklist.java), [AbstractFactoryPrototypeTest.java](/examples/java-lld/src/test/java/lld/m05/abstractfactoryandprototype/AbstractFactoryPrototypeTest.java). Run `mvn -Dtest='lld.m05.abstractfactoryandprototype.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 8 tests, 0 failures. Related: previous lesson [proxy and controlled access](/java-lld/proxy-and-controlled-access/), next [template method and the cost of inheritance](/java-lld/template-method-and-inheritance-cost/), [construction, factories and builders](/java-lld/construction-factories-and-builders/), [encapsulation, immutability and defensive copies](/java-lld/encapsulation-immutability-and-defensive-copies/), [bridge and independent variation](/java-lld/bridge-and-independent-variation/).

## References

[^rg-af]: Refactoring.Guru, [Abstract Factory](https://refactoring.guru/design-patterns/abstract-factory): intent; the product-family and variant matrix; applicability; implementation steps; pros and cons (compatible products, decoupling, open/closed for new variants, extra interfaces and classes); relations with Factory Method, Prototype, Builder, Facade and Bridge. Secondary source; read in full.
[^rg-proto]: Refactoring.Guru, [Prototype](https://refactoring.guru/design-patterns/prototype): intent; the problem of copying from outside; the copy-constructor implementation; the prototype registry; pros and cons including circular references; relations with Factory Method, Memento and Abstract Factory. Secondary source; read in full.
[^rg-fm]: Refactoring.Guru, [Factory Method](https://refactoring.guru/design-patterns/factory-method): intent (a creation method in a superclass whose subclasses may change the created type) and the relations section (specialization of Template Method; abstract factories are often based on factory methods). Secondary source; intent and relations read.
[^jdk-clone]: Oracle, [java.lang.Object, Java SE 21 API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Object.html), method `clone`: the convention of independence, the default shallow copy and the `Cloneable` requirement. Primary source; method description read.
