---
title: "Records, enums and sealed types"
subtitle: "Three ways to say a type has a closed shape: a record fixes its fields, an enum fixes its instances, a sealed interface fixes its variants. The compiler then checks the cases you handle."
description: "Model immutable data with records and compact constructors, closed instance sets with enums, and closed type hierarchies with sealed interfaces, then see the compiler reject an exhaustive switch the moment a new variant appears."
readingTime: "11 min"
---

Most business code is a pile of small data shapes: a deposit command, a priority level, a result that is either a success or one of three failures. Ordinary classes can model all of that, but they leave the closedness implicit, so nothing tells you what you forgot to handle. Java 21 has three features that make the shape explicit, and one of them lets the compiler find forgotten cases for you.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/records-enums-and-sealed-types.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/records-enums-and-sealed-types.svg" width="960" height="540" loading="lazy" alt="Three panels. Left: a record Deposit with two components, accountId and amountCents, feeding a compact constructor that validates before the fields are assigned. Middle: an enum Priority with three fixed constants LOW, NORMAL and URGENT, each carrying a weight. Right: a sealed interface Command with permitted variants Open, Deposit and Close, and a switch that lists three cases; a fourth variant Freeze is shown in dashed outline with a compile error arrow pointing at the switch." /></a>
  <figcaption>Figure 1. A record closes the fields, an enum closes the instances, a sealed interface closes the subtypes. A switch with no default over a sealed type stops compiling when the closed set grows.</figcaption>
</figure>

## Records: a class that is only its data

A record declares a class in one line by listing its components:

```java
public record Batch(String name, List<String> accountIds) { ... }
```

(`List<String>` means a list whose elements are all strings; the angle brackets are generics, covered in [generics, bounds and type erasure](/java-lld/generics-bounds-and-type-erasure/).) For that header the compiler provides private final fields, a constructor taking every component, one accessor per component (`name()`, not `getName()`), and `equals`, `hashCode` and `toString` "derived from all of the component fields".[^record-api] A record is also implicitly `final`, and cannot be declared `abstract`, so no subclass can add state.[^jls-record]

Two equal-looking records are equal, and print their parts. The test builds two separate `Command.Deposit("acct-1", 500)` objects, asserts they are not the same object, asserts they are equal with equal hash codes, and checks that `toString()` prints exactly `Deposit[accountId=acct-1, amountCents=500]`. The equality rule is component by component: reference components use `Objects.equals`, primitive components compare as their wrapper's `compare` would.[^record-api] Compare this with the hand-written `Sku` in [identity, equality and hashCode](/java-lld/identity-equality-and-hashcode/): a record writes that class for you, and cannot get `equals` and `hashCode` out of step.

What a record does **not** do is make its components immutable. The fields cannot be reassigned, but a `List` component is still the list the caller passed in. That is why the next piece matters.

## The compact constructor: validate before assigning

The API documentation names the main reasons to write your own constructor: "to validate constructor arguments, perform defensive copies on mutable components, or normalize groups of components".[^record-api] The compact form omits the parameter list and the field assignments:

```java
record Deposit(String accountId, long amountCents) implements Command {
    public Deposit {
        requireText(accountId, "accountId");
        if (amountCents <= 0) {
            throw new IllegalArgumentException("amountCents must be positive: " + amountCents);
        }
    }
}
```

In a compact constructor the names `accountId` and `amountCents` mean the *parameters*, not the fields, and "after the last statement ... all component fields of the record class are implicitly initialized to the values of the corresponding formal parameters".[^jls-compact] You may reassign a parameter before that happens, but you may not assign the fields directly or `return` early. So a validated record can never exist in an invalid state: if the check throws, no object is created.

The same mechanism does the defensive copy from [encapsulation, immutability and defensive copies](/java-lld/encapsulation-immutability-and-defensive-copies/):

```java
public record Batch(String name, List<String> accountIds) {
    public Batch {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        accountIds = List.copyOf(accountIds);
    }
}
```

`List.copyOf` returns an unmodifiable snapshot (and rejects `null` elements). The test `recordWithListComponentCopiesIt` builds a batch from `["a","b"]`, adds `"c"` to the caller's list afterwards, and asserts the batch still holds exactly `["a","b"]`. Without the copy line the record would hold the caller's list and the batch's content would change whenever the caller's list did. I did not run that no-copy variant; the claim follows from the rule that a record's fields hold whatever reference was passed in.

Money is `long amountCents`, never `double`: binary floating point cannot represent most decimal fractions exactly, and primitives are covered in [primitives, strings, boxing and overflow](/java-lld/primitives-strings-boxing-and-overflow/).

## Enums: a fixed set of instances

An enum is "a restricted kind of class that defines a small set of named class instances", and it "has no instances other than those defined by its enum constants"; explicit `new` is a compile error.[^jls-enum]

```java
public enum Priority {
    LOW(1), NORMAL(5), URGENT(10);

    private final int weight;
    Priority(int weight) { this.weight = weight; }
    public int weight() { return weight; }
    ...
}
```

Each constant is created once when the enum class is initialized, and can carry data (the weight) and behaviour (`label()` uses a `switch` that returns different text per constant). Because there is exactly one instance per constant, `==` is the correct comparison and cannot misfire. Lookup by name is built in: `Priority.valueOf("LOW")` returns the constant, and `valueOf("low")` throws `IllegalArgumentException`, because names are case-sensitive; the test checks both. The custom `fromWeight` follows the same discipline, throwing a clear exception rather than returning `null` when no constant matches.

Use `ordinal()` (the constant's position) only for display or array indexing inside the enum itself. Persisting it is fragile, because inserting a new constant in the middle renumbers every later one.[^enum-api] Persist the name or an explicit code field.

## Sealed interfaces: a closed family of types

`Command` is a *sealed* interface with three record variants:

```java
public sealed interface Command {
    record Open(String accountId) implements Command { ... }
    record Deposit(String accountId, long amountCents) implements Command { ... }
    record Close(String accountId) implements Command { ... }
}
```

An interface may be sealed "if all its direct subclasses and direct subinterfaces are known when the interface is declared, and no other ... are desired or required".[^jls-sealed] When the variants are declared in the same file, as here, the `permits` clause can be left out: this file has none and compiles under `--release 21`. Each variant is a record, so it is also final: the family is closed at both levels.

The payoff is in `switch`. Here is the audit method:

```java
return switch (command) {
    case Command.Open open       -> "open " + open.accountId();
    case Command.Deposit deposit -> "deposit " + deposit.amountCents() + " cents to " + deposit.accountId();
    case Command.Close close     -> "close " + close.accountId();
};
```

This is a *pattern* switch: `case Command.Deposit deposit` tests whether the value is a `Deposit` and, if so, binds it to the variable `deposit` already typed as `Deposit`. A switch expression must be exhaustive, and the specification says a set of case patterns is exhaustive when it covers the selector's type, which for a sealed interface means covering all permitted subtypes.[^jls-exhaustive] There is no `default`, so there is no silent fallback for a case you forgot.

The second method uses a *record deconstruction pattern*, `case Command.Deposit(String accountId, long amountCents) -> amountCents`, which pulls the components out directly. Both are final in Java 21; JEP 441 delivered pattern matching for `switch` in that release.[^jep441]

## Failure trace: add a variant

The point of this design is what happens when the model evolves. I copied `Command.java` and `CommandAudit.java` to a scratch directory, added `record Freeze(String accountId) implements Command {}` to the sealed interface, and compiled with `javac --release 21`. Before the change it compiled. After it:

```text
src/CommandAudit.java:13: error: the switch expression does not cover all possible input values
src/CommandAudit.java:22: error: the switch expression does not cover all possible input values
2 errors
```

The compiler pointed at both switches. That is a design review you did not have to schedule: every place that interprets a `Command` is found before the program runs. With an open `interface Command` and an `if/else` chain, adding `Freeze` would compile cleanly and fall through to a generic "unknown command" branch at runtime.

## Edge cases

- **Records and arrays.** A record with an array component compares the array by reference, not by contents, because array `equals` is identity. Prefer a `List` copy.
- **Records and inheritance.** A record cannot extend a class (it extends `java.lang.Record`), but it can implement interfaces, which is how `Open`, `Deposit` and `Close` join `Command`.
- **`default` defeats the check.** Adding `default ->` to a switch over a sealed type makes it exhaustive trivially and turns the compile error into a silent wrong branch. Leave it out when you want the compiler's help.
- **Enum with behaviour per constant.** If each constant needs substantially different logic, constants can have class bodies, which makes the enum implicitly sealed.[^jls-enum] Often a sealed interface with records is cleaner when the variants carry different data.
- **Serialization of enums by name.** Renaming a constant breaks stored data just as inserting one breaks stored ordinals.
- **Nested records are static.** A record nested inside another class does not capture the outer instance, so it is cheap and cannot reach outer state.[^jls-record]

## Trade-offs

| Need | Tool | Strength | Cost |
| --- | --- | --- | --- |
| Immutable data with value equality | Record | Almost no code; equals/hashCode cannot drift | Shallow: mutable components need a copy; no extra fields |
| Fixed instances, same data per constant | Enum | `==` safe; `valueOf`, `values()` built in | Cannot add constants at runtime; ordinal fragile |
| Closed variants with different data | Sealed interface + records | Compiler checks every switch | Adding a variant forces edits everywhere it is handled |
| Open extension by third parties | Plain interface | Anyone can implement | No exhaustiveness; unknown variants at runtime |

Closed is a decision, not a default. A payment-method list your team owns is a good sealed type. A plugin point that other teams extend must stay open.

## Exercise: model an elevator call

Define a sealed interface `Call` with three record variants: `HallCall(int floor, Direction direction)`, `CarCall(int floor)` and `Maintenance(String reason)`, and an enum `Direction { UP, DOWN }`. Write `Dispatcher.describe(Call)` as an exhaustive switch expression with no `default`.

Acceptance criteria: floors must be at least 0 or the constructor throws; `Maintenance` rejects blank reasons; two equal `HallCall` values are equal and print their components; `describe` returns a distinct string for each variant; and a short note in your own words says what happens to `describe` if you add `record Fire()` to `Call`, and how you checked.

<details class="knowledge-check">
<summary>Check your answers</summary>

Each record needs a compact constructor: `HallCall` and `CarCall` throw `IllegalArgumentException` when `floor < 0`, `HallCall` also rejects a `null` direction with `Objects.requireNonNull`, and `Maintenance` rejects `null` or blank reasons (as `Command` does with its private `requireText`). Equality and printing come free, so the tests just assert them. `describe` is a `switch` on `call` with one `case` per variant and no `default`.

For the note: adding `record Fire() implements Call {}` makes the switch non-exhaustive, so `describe` stops compiling with "the switch expression does not cover all possible input values", exactly like the `Freeze` experiment above. You check by actually adding it and compiling, which takes a minute. If you wrote `default ->` the code would still compile and `Fire` would silently take that branch, which is why this exercise forbids it.

A common mistake is declaring `Direction` values as strings `"UP"` and `"DOWN"`, which allows typos; the enum makes illegal values unrepresentable.

</details>

**Takeaway:** Use a record when a type is only its data, an enum when the instances are a fixed list, and a sealed interface when the variants are fixed but carry different data. Validate in the compact constructor, copy mutable components there, and leave `default` off switches over sealed types so the compiler lists what you forgot.

Evidence: [Command.java](/examples/java-lld/src/main/java/lld/m02/recordsenumsandsealedtypes/Command.java), [CommandAudit.java](/examples/java-lld/src/main/java/lld/m02/recordsenumsandsealedtypes/CommandAudit.java), [Batch.java](/examples/java-lld/src/main/java/lld/m02/recordsenumsandsealedtypes/Batch.java), [Priority.java](/examples/java-lld/src/main/java/lld/m02/recordsenumsandsealedtypes/Priority.java), [the test](/examples/java-lld/src/test/java/lld/m02/recordsenumsandsealedtypes/RecordsEnumsAndSealedTypesTest.java). Run `mvn -Dtest='lld.m02.recordsenumsandsealedtypes.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 5 tests, 0 failures. The `Freeze` compile error was reproduced by running `javac --release 21` on a scratch copy; that copy is not part of the shipped tests. The no-copy `Batch` variant, the array-component remark and the elevator exercise were not run. Related: [identity, equality and hashCode](/java-lld/identity-equality-and-hashcode/), next [interfaces, inheritance and dynamic dispatch](/java-lld/interfaces-inheritance-and-dynamic-dispatch/).

## References

[^record-api]: Oracle, [Java SE 21 API, `java.lang.Record`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Record.html), as retrieved: implicit canonical constructor, accessors and `equals`/`hashCode`/`toString` derived from all component fields; equality of reference components by `Objects.equals` and primitive components by the wrapper's `compare`; reasons to declare an explicit constructor.
[^jls-record]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html), §8.10 Record Classes: a record class is implicitly final, cannot be abstract or sealed, and a nested record class is implicitly static.
[^jls-compact]: Oracle, JLS SE 21, [§8.10.4.2 Compact Canonical Constructors](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html): the simple name of a component in the body denotes the implicit parameter; no assignment to component fields and no `return`; fields are initialized from the parameters after the body completes.
[^jls-enum]: Oracle, JLS SE 21, [§8.9 Enum Classes](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html): "a small set of named class instances"; "An enum class has no instances other than those defined by its enum constants"; explicit instantiation is a compile-time error; an enum with constant class bodies is implicitly sealed.
[^enum-api]: Oracle, [Java SE 21 API, `java.lang.Enum`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Enum.html), `ordinal()`: the ordinal is the constant's position in its declaration, with the initial constant at zero. The advice to persist names rather than ordinals is this lesson's own engineering judgement.
[^jls-sealed]: Oracle, JLS SE 21, [§9.1.1.4 sealed and non-sealed Interfaces](https://docs.oracle.com/javase/specs/jls/se21/html/jls-9.html): the interface can be sealed if all direct subclasses and subinterfaces are known when it is declared.
[^jls-exhaustive]: Oracle, JLS SE 21, [§15.28.1](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html) ("It is a compile-time error if a switch expression is not exhaustive") and [§14.11.1.1 Exhaustive Switch Blocks](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html): a switch block is exhaustive if it has a default label or its unguarded case elements cover the selector type.
[^jep441]: OpenJDK, [JEP 441: Pattern Matching for switch](https://openjdk.org/jeps/441), status Closed/Delivered, release 21.
