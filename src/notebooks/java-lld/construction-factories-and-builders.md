---
title: "Construction, factories and builders"
subtitle: "Choose between a constructor, a named static factory, a builder and a Factory Method by asking what the construction has to absorb, and keep the finished object immutable."
description: "Separate static factories from the Factory Method pattern, build a validated immutable client configuration with a builder that reports every violation at once, and see when a plain constructor is the better answer."
readingTime: "13 min"
---

Every object has to be created somewhere, and the way you create it decides what callers can get wrong. Four tools cover most cases: a **constructor**, a **static factory** (a named static method that returns an instance), a **Builder** (a helper object that collects the parts and then produces the finished value) and a **Factory Method** (an overridable method that lets a subclass pick the class of the product). The first two are plain Java features and the last two are GoF patterns. They solve different problems, and mixing up the names is the most common mistake. This lesson separates them with running code and ends with when none of them is warranted.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/construction-factories-and-builders.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/construction-factories-and-builders.svg" width="960" height="540" loading="lazy" alt="Four construction tools side by side: constructor, static factory, builder and factory method, each with what it absorbs and what it cannot do, above a call where a static method is hidden but an instance method is overridden." /></a>
  <figcaption>Figure 1. Four ways to construct an object. A static method is resolved by the variable's declared type, so only an instance method can act as the Factory Method.</figcaption>
</figure>

## Static factory: a name, validation, a choice of result

`Endpoint` is an immutable host and port. Its constructor is private, so every instance comes through a named method:

```java
public static Endpoint of(String host, int port) {
    Objects.requireNonNull(host, "host");
    String normalised = host.strip().toLowerCase(Locale.ROOT);
    if (normalised.isEmpty()) {
        throw new IllegalArgumentException("host must not be blank");
    }
    if (port < 1 || port > 65_535) {
        throw new IllegalArgumentException("port out of range: " + port);
    }
    return new Endpoint(normalised, port);
}

public static Endpoint https(String host) { return of(host, 443); }
```

A static factory gives you three things a constructor cannot. It has a **name**: `Endpoint.https("a.io")` says what it means, where `new Endpoint("a.io", 443)` makes the reader know that 443 is the TLS port. It may **normalise or refuse** input before an object exists, and it may return a cached instance or a subtype, because the caller only sees the declared return type. The JDK uses this heavily. The `Integer` documentation says its constructor is deprecated for removal because the static factory `valueOf(int)` is generally a better choice, likely to give better space and time performance,[^integer] and `List.of` and `List.copyOf` are described as static factory methods that return unmodifiable lists which disallow null elements.[^list] Both are examples of the same idea: the factory is free to decide how the value is made.

A static factory is **not** the Factory Method pattern. Hold that thought until the end of the lesson; the difference is tested below.

## Builder: many optional parameters and rules across fields

Now take a client configuration with one required value (the endpoint) and several optional ones: connect timeout, read timeout, retry count, TLS flag and headers. A single constructor forces every caller to pass all of them, in the right order. The failure is easy to reproduce with the `TelescopingConfig` demo class, whose constructor takes `(String host, Duration connectTimeout, Duration readTimeout, int maxRetries, boolean tls)`:

1. A caller means connect 5 s, read 30 s but writes `new TelescopingConfig("h", read, connect, 2, true)`.
2. Both arguments are `Duration`, so the compiler accepts the swap.
3. The object is created with connect 30 s and read 5 s. The test `positionalConstructorAcceptsSwappedTimeoutsSilently` asserts exactly those wrong values.
4. The first sign is a production request that times out reading while connecting patiently, far from the line that caused it.

Refactoring.Guru describes the same problem as a monstrous constructor with many parameters, most of which are unused most of the time, and the other bad alternative of subclassing for every combination.[^builder] The **Builder** moves the parameters into named steps:

```java
ClientConfig c = ClientConfig.builder(Endpoint.of("api.example.com", 8443))
        .readTimeout(Duration.ofSeconds(60))
        .header("X-A", "1")
        .build();
```

Each setter has a name that cannot be swapped by position, defaults live in one place (connect 5 s, read 30 s, 2 retries, TLS on), and the required endpoint is a parameter of `builder(...)`, so a configuration without one cannot be started. The important part is the last step. `build()` is where the rules that involve more than one field are checked, because no single setter can know them:

```java
public ClientConfig build() {
    List<String> problems = new ArrayList<>();
    if (connectTimeout.isNegative() || connectTimeout.isZero()) {
        problems.add("connectTimeout must be positive");
    }
    if (readTimeout.compareTo(connectTimeout) < 0) {
        problems.add("readTimeout must be at least connectTimeout");
    }
    if (maxRetries < 0 || maxRetries > 10) {
        problems.add("maxRetries must be in 0..10 but was " + maxRetries);
    }
    if (!tls && endpoint.port() == 443) {
        problems.add("port 443 requires tls");
    }
    if (!problems.isEmpty()) {
        throw new IllegalStateException("invalid ClientConfig: " + String.join("; ", problems));
    }
    return new ClientConfig(this);
}
```

The builder collects all problems and reports them together, so one run tells the caller everything to fix. The swapped timeouts from the trace above now fail at `build()` with `readTimeout must be at least connectTimeout` instead of reaching production. The test `positionalConstructorAcceptsSwappedTimeoutsSilently` checks both halves: the constructor accepts the swap, the builder rejects it.

## Immutability: what the builder must not leak

A builder is a mutable object that produces an immutable one. Two leaks are easy to write by accident. The first is handing the builder's own map to the product, so a later `header(...)` call changes a config that already exists. `ClientConfig` copies it in its private constructor and wraps the copy:

```java
this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(b.headers));
```

The second is returning the internal map from `headers()`. The product returns the unmodifiable view, and `headersViewCannotBeMutated` expects `UnsupportedOperationException`. The test `builtConfigIsNotAffectedByLaterBuilderChanges` builds, changes the builder (adds a header, sets 7 retries), builds again and asserts the first config still has one header and 2 retries while the second has two headers and 7. `toBuilder()` goes the other way: it starts a new builder from an existing value, so a variation of a config never edits the original.

A single copy is not a deep copy. The map holds strings, which are immutable, so one copy is enough here. If the values were mutable objects, the copy would still share them. That is the same ownership rule from the aggregates lesson, applied to construction.

## Factory Method: the creator decides the product class

The **Factory Method** is a different tool. Refactoring.Guru defines it as providing an interface for creating objects in a superclass while letting subclasses alter the type of objects created, and says the object is still created with `new`, but inside the factory method, which subclasses can override.[^fm] It also states a limit: subclasses may return different products only if the products share a base class or interface.[^fm]

`Exporter` shows the structure. It owns the workflow, a header line and then one line per row, and delegates the one varying step, which formatter to use, to an overridable method:

```java
public abstract class Exporter {
    public final String export(List<Row> rows) {
        RowFormatter formatter = createFormatter();
        StringBuilder out = new StringBuilder("# format=").append(formatter.name()).append('\n');
        for (Row row : rows) {
            out.append(formatter.format(row)).append('\n');
        }
        return out.toString();
    }

    protected abstract RowFormatter createFormatter();   // the factory method
}
```

`CsvExporter` returns a formatter that quotes cells containing commas, quotes or line breaks; `JsonArrayExporter` returns one that escapes quotes, backslashes and newlines. Given two rows, `a, "b,c"` and `say "hi", x`, the CSV exporter produces `a,"b,c"` and `"say ""hi""",x`, while the JSON exporter produces `["a","b,c"]` and `["say \"hi\"","x"]`. The `export` method is `final` and never learns which formatter it got. A third format is a new subclass, or even an anonymous one as the test `clientCodeWorksWithAnyCreatorAndAnAnonymousOneToo` shows, and no existing class is edited.

## Static factory versus Factory Method

The names are close and the mechanisms are not:

| | Static factory | Factory Method |
|---|---|---|
| What it is | A static method that returns an instance | An instance method designed to be overridden |
| Who chooses the class | The method body, at one place | The subclass of the creator |
| Can a subclass change it | No. Static methods are hidden, not overridden | Yes. That is its whole point |
| Typical home | The class itself or a utility class | An abstract creator with a workflow around it |
| Example here | `Endpoint.of`, `Endpoint.https` | `Exporter.createFormatter` |

The Java Language Specification says a static method in a class `C` is said to *hide* an inherited method `m'`, and that this is distinct from overriding.[^jls] The `HidingDemo` class proves what that means. `Parent` and `Child` both declare `static create()` and an instance `createInstance()`. Through a variable declared as `Parent` that holds a `Child`, the instance call returns `Child.createInstance` (dynamic dispatch) while the static call returns `Parent.create`, because the variable's declared type picks the static method. The test `staticFactoryIsHiddenNotOverridden` asserts all four values. If you want callers to change the product by subclassing, a static method cannot do it; make it an instance method. If you only want a clear name and validation, a static factory is simpler and you should not wrap it in a creator hierarchy.

## Trade-offs

| Tool | Gives you | Costs you |
|---|---|---|
| Constructor | Nothing to learn; the compiler checks arity and types | Positional arguments, no name, cannot refuse by returning something else |
| Static factory | Name, normalisation, caching, subtype freedom | Not discoverable like a constructor; cannot be overridden |
| Builder | Named steps, defaults, cross-field validation in one place | An extra class that must stay in sync with the product; a half-built object can exist |
| Factory Method | The creator's workflow stays closed while products vary | A subclass per variation and a creator hierarchy; testing needs a creator |

## When not to use them

- **Two or three required fields of different types**: a constructor or a `record` is clearer than any builder. The builder in this lesson pays for itself only because of defaults and the cross-field rules; with neither, it is boilerplate.
- **One implementation of the product and no foreseen second**: a Factory Method adds a hierarchy to avoid a `new` that nobody wants to replace. Inject a plain `Supplier` or a `RowFormatter` if the caller should choose.
- **Pure normalisation**: a static factory is enough. Do not build a factory class that has one method and one product.
- **A builder that returns a mutable object**: the immutability argument disappears, and so does most of the benefit. Fix the product first.
- **Validation that belongs in the type**: if `Endpoint` can never exist with port 70000, put the check in its factory, not in each builder.

## Exercise

Extend `ClientConfig` with a `proxy` (an optional `Endpoint`) and an `Exporter` with a third format.

1. Add `proxy(Endpoint)` to the builder with `null` meaning no proxy, and add the rule that the proxy may not equal the target endpoint, reported with the other violations.
2. Add a `TsvExporter` by subclassing only; do not edit `Exporter`.
3. Write a test that a config built before `proxy(...)` is called keeps `Optional.empty()` from its accessor.
4. Write a short note on which of your three changes needed a Factory Method, which needed a builder and which was a static factory call.

**Acceptance criteria:** the proxy rule shows up in the same exception message as the other violated rules; no existing test is edited; `Exporter` is unchanged by step 2; and the note names the one thing each tool absorbed.

<details class="knowledge-check">
<summary>What is the difference between a static factory and a Factory Method, and when is a builder justified?</summary>

A static factory is a named static method that returns an instance. It can validate, normalise or cache, but static methods are hidden, not overridden, so the declared type of the variable picks the method and no subclass can change the product. A Factory Method is an overridable instance method on a creator whose workflow stays fixed while subclasses return different products that share an interface. A builder is justified when there are many optional parameters or rules across fields: it gives named steps and defaults, validates in `build()` and reports every problem together, and it must copy mutable state so the product stays immutable.

For the exercise: the proxy is a builder step plus a `build()` rule; the TSV format is a Factory Method override; and `Endpoint.of` remains a static factory call.

</details>

**Takeaway:** use the lightest tool that absorbs the real variation, a name for a static factory, defaults and cross-field validation for a builder and a subclass hook only when the creator's workflow must stay fixed, and never confuse a static method with an overridable one.

Evidence: [Endpoint.java](/examples/java-lld/src/main/java/lld/m05/constructionfactoriesandbuilders/Endpoint.java), [ClientConfig.java](/examples/java-lld/src/main/java/lld/m05/constructionfactoriesandbuilders/ClientConfig.java), [Exporter.java](/examples/java-lld/src/main/java/lld/m05/constructionfactoriesandbuilders/Exporter.java), [CsvExporter.java](/examples/java-lld/src/main/java/lld/m05/constructionfactoriesandbuilders/CsvExporter.java), [HidingDemo.java](/examples/java-lld/src/main/java/lld/m05/constructionfactoriesandbuilders/demo/HidingDemo.java), [TelescopingConfig.java](/examples/java-lld/src/main/java/lld/m05/constructionfactoriesandbuilders/demo/TelescopingConfig.java). Run `mvn -Dtest='lld.m05.constructionfactoriesandbuilders.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 10 tests, 0 failures. Related: previous lesson [composition, delegation and strategy](/java-lld/composition-delegation-and-strategy/), next [observer and event listeners](/java-lld/observer-and-event-listeners/), [entities, value objects and identity](/java-lld/entities-value-objects-and-identity/), [abstract factory and prototype](/java-lld/abstract-factory-and-prototype/).

## References

[^integer]: Oracle, [Integer (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Integer.html): the deprecation note on the `Integer(int)` constructor that points to the static factory `valueOf(int)`. Primary source; the note was read directly.
[^list]: Oracle, [List (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/List.html): the section on unmodifiable lists that calls `List.of` and `List.copyOf` static factory methods and states that they disallow null elements. Primary source.
[^builder]: Refactoring.Guru, [Builder](https://refactoring.guru/design-patterns/builder): intent; the problem of a constructor with many parameters or subclasses for every combination; the optional Director. Secondary source; read in full.
[^fm]: Refactoring.Guru, [Factory Method](https://refactoring.guru/design-patterns/factory-method): intent; objects still created with `new` inside the factory method; the common-interface limit; applicability for framework extension points. Secondary source; read in full.
[^jls]: Oracle, [Java Language Specification SE 21, section 8.4.8.2 Hiding (by Class Methods)](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html#jls-8.4.8.2): the definition of a static method hiding a superclass method. Primary source.
