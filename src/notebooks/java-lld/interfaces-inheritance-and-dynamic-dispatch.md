---
title: "Interfaces, inheritance and dynamic dispatch"
subtitle: "Which method runs is decided in two stages: the compiler picks a signature from the declared types, then the JVM picks the implementation from the actual object. Fields and static methods skip the second stage."
description: "Predict six method calls on a Base reference holding a Derived object, explain why overloads, fields and static methods do not dispatch dynamically, and compare an inheritance-based counting bag that double counts with a delegating one that does not."
readingTime: "13 min"
---

Object-oriented design rests on one trick: you call a method on a variable, and the object behind it decides what happens. Java does that for instance methods and, deliberately, not for fields, static methods or overload choice. Learning exactly where the line falls is what lets you read unfamiliar code and predict it. This lesson works through six calls whose results surprise most newcomers, then shows why inheritance can quietly break a class that looks correct.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/interfaces-inheritance-and-dynamic-dispatch.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/interfaces-inheritance-and-dynamic-dispatch.svg" width="960" height="540" loading="lazy" alt="Left: a variable receiver of static type Base pointing at a Derived object. Two decision columns: the compiler column picks the method signature and the field and the static method from the declared type; the JVM column picks the overriding implementation from the actual class. Right: an inheritance counting bag where addAll calls add and counts each item twice, beside a delegating counting bag that wraps a bag and counts once." /></a>
  <figcaption>Figure 1. Compile time chooses the signature using the declared type; run time chooses the implementation of an overridable instance method using the object's actual class.</figcaption>
</figure>

## The vocabulary

A **class** describes objects: fields (state) and methods (behaviour). A subclass written `class Derived extends Base` *inherits* the members of `Base` and may **override** an instance method by declaring one with the same signature (name plus parameter types). An **interface** is a set of method contracts a class promises to provide, written `class Derived implements Greeter`. A class has at most one superclass but may implement many interfaces. A **default method** is an instance method declared in an interface with a body, giving "a default implementation for any class that implements the interface without overriding the method".[^jls-default]

Every variable has two types. The **static type** is the type written in its declaration. The **run-time type** is the class of the object it actually holds. In `Base receiver = new Derived();` the static type is `Base` and the run-time type is `Derived`.

## Two stages of method selection

When the compiler sees `receiver.over(asString)` it works through the method-invocation rules: find the class to search from the static type of the receiver, then determine which *method signature* applies, using the static types of the arguments and choosing the most specific applicable method.[^jls-invoke] That is stage one, and it happens before the program runs.

At run time, for an instance method that is not private, "overriding may occur" and the JVM performs *dynamic method lookup*: starting from the actual class of the target object, it searches for a method that overrides the chosen one, moving to the superclass if none is found there.[^jls-lookup] If the receiver is `null`, a `NullPointerException` is thrown at that point.

So the signature is fixed by declared types, and only the *implementation* of that signature is chosen by the object. Static methods are not dispatched at all: "If the invocation mode is static, no target reference is needed and overriding is not allowed."[^jls-lookup]

## Six calls

`Derived` extends `Base` and implements `Greeter`. `Base` has `who()`, two overloads `over(Object)` and `over(String)`, a public final field named `field`, and a static `kind()`. `Derived` overrides `who()` and `over(Object)` only, declares its own `field`, declares its own static `kind()`, and implements `Greeter.name()`.

```java
Base receiver = new Derived();
Object asObject = "text";
String asString = "text";
Greeter greeter = (Derived) receiver;
return List.of(
        receiver.who(),            // 1
        receiver.over(asString),   // 2
        receiver.over(asObject),   // 3
        receiver.field,            // 4
        greeter.greet(),           // 5
        Base.kind());              // 6
```

The test asserts the exact results, and I list the reasoning:

1. **`Derived.who`.** `who` is overridden; dynamic lookup starts at `Derived` and finds it.
2. **`Base.over(String)`.** The argument's static type is `String`, so stage one picks `over(String)`, the most specific overload. `Derived` does not override that overload, so lookup falls through to `Base`'s version. The object being a `Derived` is irrelevant to the *choice* of overload.
3. **`Derived.over(Object)`.** The variable `asObject` has static type `Object` even though it holds a string. Stage one picks `over(Object)`. Stage two finds `Derived` overrides *that* signature. This is the same string as call 2, yet a different method runs: the declared type of the argument decided.
4. **`Base.field`.** Fields are not overridden. `Derived` declares a field of the same name, which *hides* the superclass field; a hidden field can still be reached "by using a qualified name",[^jls-field] and `receiver.field` resolves through the static type `Base`. Never rely on this in design; it is a trap, not a feature.
5. **`hello derived`.** `greet()` is a default method on `Greeter` that calls the abstract `name()`. `Derived` implements `name()` as `"derived"`. The default body runs, and its call to `name()` dispatches to `Derived` as usual.
6. **`Base.kind`.** A static method belongs to the class named in the call. `Derived` declaring a static `kind()` *hides* `Base.kind()` rather than overriding it.[^jls-hide] The test also asserts `Derived.kind()` is `"Derived.kind"`. Calling a static method through an instance variable is legal but misleading; call it through the class name.

A habit to take away: for each call, write down the static type of the receiver and of every argument first, then ask whether the member is an overridable instance method.

## `@Override` and abstract classes

The annotation `@Override` asks the compiler to fail if the method does not actually override something. Typing `equal(Object)` instead of `equals(Object)` would otherwise quietly add a new method and leave the old behaviour in place. Use it on every override.

Choosing between the building blocks:

- An **interface** carries a contract and no state; use it for what callers depend on.
- An **abstract class** shares state and partial behaviour among subclasses you also control.
- A **default method** adds behaviour to an interface without breaking existing implementers, but it can only use the interface's other methods, not fields.

## Failure trace: the fragile base class

Suppose you need a bag that counts how many items were ever added. `SimpleBag` implements `Bag` with `add`, `addAll` and `size`; its `addAll` loops and calls `add` for each item. That is an *implementation detail*, mentioned only in a comment.

`InheritedCountingBag` extends `SimpleBag` and overrides both methods to bump a counter:

```java
@Override public void add(String item)                    { additions++; super.add(item); }
@Override public void addAll(Collection<String> newItems) { additions += newItems.size(); super.addAll(newItems); }
```

`Collection<String>` means any collection of strings. Now trace `bag.addAll(List.of("a","b","c"))`:

1. The overriding `addAll` adds 3 to `additions`, then calls `super.addAll`.
2. `SimpleBag.addAll` loops and calls `add(item)`. Inside that method `this` is the counting bag, so dynamic lookup runs the *overriding* `add`.
3. Each of those three calls adds 1 more. `additions` ends at 6.

The test asserts `size()` is 3 and `additions()` is 6. Nothing in the subclass looked wrong, and every method does what it says. The bug exists only in the interaction with the superclass's undocumented self-call. If a later version of `SimpleBag` changed `addAll` to bypass `add`, the count would silently become 3. This is the *fragile base class* problem: a subclass depends on how the superclass is implemented, not only on what it promises.

The fix is **delegation** (also called composition): hold a `Bag` and forward to it.

```java
public final class DelegatingCountingBag implements Bag {
    private final Bag delegate;
    private int additions;
    ...
    @Override public void addAll(Collection<String> items) {
        additions += items.size();
        delegate.addAll(items);
    }
}
```

Now the wrapped bag calls its *own* `add`, and the wrapper never sees it. The test adds three items by `addAll` and one by `add`, and asserts `size()` is 4 and `additions()` is 4. The wrapper works with any `Bag`, including one that implements `addAll` differently. Making the wrapper `final` closes the same door for its own subclasses. I only ran the wrapper over a `SimpleBag`; the claim about other implementations follows from the code, which touches the delegate only through the `Bag` interface.

## Edge cases

- **Calling an overridable method from a constructor** runs the subclass override before the subclass's fields are initialized, as in [classes, construction and initialization order](/java-lld/classes-construction-and-initialization-order/).
- **Overload ambiguity.** If two overloads both apply and neither is more specific, the code does not compile. Passing `null` to the `Object`/`String` pair above picks `String`, the more specific one.
- **Visibility changes.** An override may not reduce accessibility. A `public` method in an interface must be `public` in the implementing class.
- **Diamond defaults.** If a class inherits two default methods with the same signature from two interfaces, it must override the method and choose; the compiler enforces this.[^jls-default]
- **Private methods are never overridden**, even if a subclass declares one with the same name.
- **`super.method()`** bypasses overriding and calls the superclass version directly; it is the one invocation mode where overriding is not allowed.[^jls-lookup]

## Trade-offs

| Technique | Strength | Cost | Prefer when |
| --- | --- | --- | --- |
| Implement an interface | Callers depend on a contract only | No shared code unless defaults are used | You want several independent implementations |
| Extend a class | Reuses code and state | Couples the subclass to superclass internals | You own both, and the superclass documents its self-calls |
| Delegate to a field | Isolates from internals; swap the delegate | Forwarding code; wrappers must forward every method | Adding behaviour around an existing type |
| Default method | Evolves an interface safely | Cannot hold state; conflicts to resolve | Convenience methods built on abstract ones |
| `final` class | Prevents unplanned subclasses | Callers cannot extend | The type is not designed for inheritance |

A workable rule: use interfaces for what callers see, delegation to reuse behaviour, and inheritance only for a hierarchy you design and document as a whole. This is a design judgement of this course, not a language rule. [Records, enums and sealed types](/java-lld/records-enums-and-sealed-types/) shows the other way to close a hierarchy.

## Exercise: predict, then run

Add `Greeter` to your own small hierarchy: `Shape` with `String describe()` and `String kind()` (static), `Square extends Shape` overriding `describe`, and a static `kind()` of its own. Write a method that calls `describe()` and `Shape.kind()` and `Square.kind()` on a `Shape s = new Square();` variable.

Acceptance criteria: write your predictions as comments before running; a JUnit test asserts each result; add an overload `scale(Object)` and `scale(Integer)` to `Shape`, call it with an `Object` variable holding an integer and an `Integer` variable, and record which runs; then write a one-paragraph explanation, naming static type and run-time type, of the two scale calls.

<details class="knowledge-check">
<summary>Check your answers</summary>

`s.describe()` returns `Square`'s text because instance methods dispatch on the run-time type. `Shape.kind()` and `Square.kind()` return their own class's value, since static methods hide and are chosen by the named class; `s.kind()` would compile and return `Shape`'s because of the static type, which is why you should avoid it.

For the overloads, the variable of static type `Object` selects `scale(Object)` even though it holds an integer, and the variable of static type `Integer` selects `scale(Integer)`. The compiler picks the overload from the argument's declared type; no run-time type test happens for overload choice. If your prediction for the `Object` case was `scale(Integer)`, you were thinking of dynamic dispatch on the argument, which Java does not do. If `Square` overrides only `scale(Object)`, the `Integer` call still reaches `Shape`'s `scale(Integer)`, as call 2 in the table did.

A frequent slip is forgetting `@Override` and typing a slightly different signature, so `Square` adds a second method and `describe()` still returns the `Shape` text.

</details>

**Takeaway:** The compiler chooses the signature from declared types; the JVM chooses the implementation of an overridable instance method from the actual object. Fields, static methods and overload choice are decided at compile time. Prefer delegation to reuse behaviour, because a subclass inherits the superclass's hidden self-calls along with its methods.

Evidence: [DispatchTable.java](/examples/java-lld/src/main/java/lld/m02/interfacesinheritanceanddynamicdispatch/DispatchTable.java), [Base.java](/examples/java-lld/src/main/java/lld/m02/interfacesinheritanceanddynamicdispatch/Base.java), [Derived.java](/examples/java-lld/src/main/java/lld/m02/interfacesinheritanceanddynamicdispatch/Derived.java), [SimpleBag.java](/examples/java-lld/src/main/java/lld/m02/interfacesinheritanceanddynamicdispatch/SimpleBag.java), [InheritedCountingBag.java](/examples/java-lld/src/main/java/lld/m02/interfacesinheritanceanddynamicdispatch/InheritedCountingBag.java), [DelegatingCountingBag.java](/examples/java-lld/src/main/java/lld/m02/interfacesinheritanceanddynamicdispatch/DelegatingCountingBag.java), [the test](/examples/java-lld/src/test/java/lld/m02/interfacesinheritanceanddynamicdispatch/InterfacesInheritanceAndDynamicDispatchTest.java). Run `mvn -Dtest='lld.m02.interfacesinheritanceanddynamicdispatch.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 4 tests, 0 failures. The null-overload, diamond-default and private-method remarks and the exercise were not run. Related: [encapsulation, immutability and defensive copies](/java-lld/encapsulation-immutability-and-defensive-copies/), next [generics, bounds and type erasure](/java-lld/generics-bounds-and-type-erasure/).

## References

[^jls-invoke]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html), §15.12 Method Invocation Expressions, §15.12.2 Compile-Time Step 2: Determine Method Signature and §15.12.2.5 Choosing the Most Specific Method (section titles read; the two-stage description in this lesson is checked against the executed results).
[^jls-lookup]: Oracle, JLS SE 21, [§15.12.4.4 Locate Method to Invoke](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html): static invocation does not allow overriding; a `null` target throws `NullPointerException`; `super` invocation does not allow overriding; otherwise dynamic method lookup starts from the actual run-time class R of the target object and searches for a method that overrides the chosen one.
[^jls-field]: Oracle, JLS SE 21, [§8.3 Field Declarations](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html): a field declaration can hide a field in a superclass, and a hidden field can still be accessed by a qualified name.
[^jls-hide]: Oracle, JLS SE 21, [§8.4.8.2 Hiding (by Class Methods)](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html): a static method hides a static method of a superclass with a subsignature; hiding differs from overriding.
[^jls-default]: Oracle, JLS SE 21, [§9.4 Method Declarations (interfaces)](https://docs.oracle.com/javase/specs/jls/se21/html/jls-9.html): "A default method is an instance method declared in an interface with the default modifier ... which provides a default implementation for any class that implements the interface without overriding the method"; a compile-time error occurs if a class inherits override-equivalent defaults without resolving them (§9.4.1.3).
