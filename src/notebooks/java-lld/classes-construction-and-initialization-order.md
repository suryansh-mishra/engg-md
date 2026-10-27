---
title: "Classes, construction and initialization order"
subtitle: "Construction runs in a fixed order, superclass first, and an object can be observed half-built if a constructor calls an overridable method or lets this escape."
description: "Trace static initialization, field initializers, instance initializer blocks and constructor bodies through a three-class hierarchy, then reproduce two half-built-object bugs and fix each by finishing construction before anything else can see the object."
readingTime: "11 min"
---

A class is a template; an object is one instance of it with its own copies of the fields. What a constructor *does* looks simple, but the order in which fields get values across a hierarchy is rigid, and a few lines in the wrong place let other code see an object whose fields still hold defaults. This lesson gives you the order, proves it with a trace you can run, and then breaks it two ways so you recognise the failure when it appears in someone else's code.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/classes-construction-and-initialization-order.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/classes-construction-and-initialization-order.svg" width="960" height="540" loading="lazy" alt="A numbered timeline for new Puppy(): static initializers of Animal, Dog, Puppy run once, then for each instance the steps field defaults, Animal initializers and body, Dog initializers and body, Puppy body. Below, a second panel shows HalfBuiltBase calling describe() during super() while the child's label field is still null." /></a>
  <figcaption>Figure 1. Static work runs once, top of hierarchy first. Each new object then runs superclass construction to completion before the subclass fields are assigned.</figcaption>
</figure>

## What a class gives you

A class declares **fields** (the state of each instance), **constructors** (the code that sets that state up) and **methods** (the operations). A field marked `static` belongs to the class itself, one copy for all instances. A field marked `final` can be assigned only once; for an instance field the compiler requires that this happen by the end of every constructor. You create an object with `new`, and that expression runs one constructor. Everything below is about what happens between the `new` and the moment the reference is handed back.

## The order, from the specification

The Java Language Specification describes two separate things: initializing a *class*, and creating an *instance*.

**Class initialization** runs the static initializers and static field initializers of the class. It happens immediately before the first of several triggers: an instance of the class is created, a static method is invoked, or a non-constant static field is used or assigned. When a class is initialized, its superclasses are initialized first, if not already.[^jls-init] So `new Puppy()` on a fresh JVM initializes `Animal`, then `Dog`, then `Puppy`, once each.

**Instance creation** follows. The specification says all instance variables of the new object, including those declared in superclasses, first receive default values: zero, `false` or `null`. Then the chosen constructor runs a procedure. If it does not start with `this(...)`, it begins with an explicit or implicit call to a superclass constructor (`super(...)`), and that runs the same procedure recursively. Only when it returns does this class execute its instance initializers and instance variable initializers "in the left-to-right order in which they appear textually", and then "the rest of the body" of the constructor.[^jls-new]

So the order for each object is: defaults for every field in the whole hierarchy, then, from the root down, for each class: superclass constructor, this class's field initializers and initializer blocks in text order, this class's constructor body.

## Observing it

The example uses three classes that write to a shared list called `Trace` so the order can be asserted. `Animal` has a static block, a field initializer, an instance initializer block (a bare `{ ... }` in the class body) and a constructor; `Dog extends Animal` and `Puppy extends Dog` follow the same pattern.

```java
public class Animal {
    static { Trace.record("Animal static init"); }
    private final int legs = Trace.recordAndReturn("Animal field initializer", 4);
    { Trace.record("Animal instance init block"); }
    public Animal() { Trace.record("Animal constructor body (legs=" + legs + ")"); }
}
```

The test builds a `Puppy` twice and records each time. The first object produces nine events and the second produces six, because the three static steps do not repeat:

```text
Animal static init           <- first object only
Dog static init              <- first object only
Puppy static init            <- first object only
Animal field initializer
Animal instance init block
Animal constructor body (legs=4)
Dog field initializer
Dog constructor body (breed=mixed)
Puppy constructor body
```

Read it against the rules. `Puppy`'s constructor begins with `super()`, which is `Dog`'s constructor, which begins with `super()`, which is `Animal`'s. `Animal` has no explicit superclass except `Object`, so its own initializers run first, then its body. Control returns to `Dog`, whose field initializer runs *before* its constructor body, and then to `Puppy`. Nothing in `Dog` or `Puppy` runs before `Animal` is complete. That is the guarantee that makes subclass constructors safe to write: when your constructor body starts, every superclass has already finished.

## Failure trace 1: an overridable call in a constructor

The reverse direction is the danger. The superclass finishes first, but during that time the object is already a `HalfBuiltChild`, and method calls dispatch on the real class.

```java
public class HalfBuiltBase {
    private final String summary;
    public HalfBuiltBase() { this.summary = describe(); }
    protected String describe() { return "base"; }
    public final String summary() { return summary; }
}

public final class HalfBuiltChild extends HalfBuiltBase {
    private final String label;
    public HalfBuiltChild(String label) { super(); this.label = label; }
    @Override protected String describe() { return "child:" + label; }
}
```

1. The caller writes `new HalfBuiltChild("ready")`.
2. All fields get defaults, so `label` is `null`.
3. The child constructor calls `super()`. The base constructor calls `describe()`.
4. The specification states that Java "does not specify altered rules for method dispatch during the creation of a new class instance", so the *child's* override runs, even before the new object is completely initialized.[^jls-new]
5. The override reads `label`, still `null`, and returns `"child:null"`. The base stores that in its `summary`.
6. The child's constructor body then assigns `label = "ready"`, too late.

The test asserts `summary()` is `"child:null"` while a later call to `describe()` returns `"child:ready"`. Both strings come from the same object, which shows it is the order, not the code, that was wrong. The fix in `FixedReport` is to call nothing overridable in a constructor: compute `summary()` on demand from fully built state and make the class `final`. If you must offer an extension point, call it after construction, from a factory method.

## Failure trace 2: `this` escapes

A constructor can also leak the object by handing `this` to someone else.

```java
public EscapingSubscriber(Hub hub, String name) {
    hub.register(this);   // escape: 'this' is visible before 'name' is assigned
    this.name = name;
}
```

`Hub.register` immediately calls back `onWelcome()`, which reads `name`. The test shows the callback saw `"null"`, because it ran before the assignment. In a single thread this is a half-built object. With several threads it is worse: the specification's usage model for `final` fields says to set them in the constructor and not "write a reference to the object being constructed in a place where another thread can see it before the object's constructor is finished"; only then is a thread that sees the object guaranteed to see correctly initialized `final` fields.[^jls-final] Publishing `this` from inside the constructor throws that guarantee away, and the result is a bug that may appear only occasionally. [Atomics, memory order and safe publication](/os/atomics-memory-order-and-safe-publication/) covers the cross-thread side. The fix is `createRegistered`: a static factory finishes construction through a private constructor, then registers the finished object.

## Edge cases

- **Constructors are not inherited.** A subclass declares its own and chooses which superclass constructor to call; with none written, the compiler supplies a call to the superclass's no-argument constructor, and it is an error if none exists.
- **`this(...)` delegation.** A constructor starting with `this(...)` hands the whole procedure to another constructor of the same class; field initializers then run once, in that target.
- **Field initializer order inside one class** is textual. A field initializer that refers to another field declared later is rejected or sees a default, so keep dependent fields in order.
- **Static initialization failures.** If a static initializer throws, the class is unusable; every later use fails. Keep static initializers trivial.
- **Initializer order depends on trigger, not on the `main` method.** Which class initializes first can change when a test run shares a JVM with other tests, which is why the trace test is written to expect one-time static output only for its own classes.

## Trade-offs

| Technique | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Constructor assigns all state, calls nothing overridable | Object is complete when built | Cannot customise during construction | Default |
| Static factory finishing construction, then registering | Safe publication of a finished object | Constructor is private | An object must register itself |
| Template method called after construction | Allows subclass hooks | Callers must remember a second step | A framework you control |
| Final class | No subclass can observe a half-built parent | No extension | Value-like classes |

## Exercise: predict the trace

For the hierarchy below, write the exact list of messages printed by `new B()`, on a fresh JVM, before you run it.

```java
class A { static { System.out.println("A static"); } int x = init("A.x"); A() { System.out.println("A()"); show(); } void show() { } static int init(String s) { System.out.println(s); return 1; } }
class B extends A { static { System.out.println("B static"); } int y = init("B.y"); B() { System.out.println("B()"); } @Override void show() { System.out.println("show y=" + y); } }
```

Acceptance criteria: your list has seven lines in the order the rules give; you can state which line shows `y` observed as `0`; and you can say how you would change `A` so that `show()` is not called from its constructor.

<details class="knowledge-check">
<summary>Check your trace</summary>

The expected output is: `A static`, `B static`, `A.x`, `A()`, `show y=0`, `B.y`, `B()`. The two static lines come first, superclass first, because creating `B` triggers initialization of `B` and therefore `A`. Then instance creation starts: `A`'s field initializer prints `A.x`, `A`'s constructor body prints `A()` and calls `show()`, which dispatches to `B`'s override. `B.y` has not been initialized yet (its initializer runs only after `A`'s constructor returns), so the override prints `show y=0`, the default. Then `B.y` runs, then `B()`.

To fix it, remove the `show()` call from `A()`; if the output is needed, provide a method such as `describe()` that callers invoke after construction, or make `A.show()` non-overridable by declaring it `final` or `private`.

I compiled and ran this snippet on OpenJDK 21.0.13.0.2 (outside the example project) and it printed exactly these seven lines.

</details>

**Takeaway:** Statics initialize once, superclass first. Each instance runs defaults, then superclass construction, then this class's initializers in text order, then its constructor body. Never call an overridable method or hand out `this` from a constructor; finish building, then publish.

Evidence: [Animal.java](/examples/java-lld/src/main/java/lld/m02/classesconstructionandinitializationorder/Animal.java), [Dog.java](/examples/java-lld/src/main/java/lld/m02/classesconstructionandinitializationorder/Dog.java), [Puppy.java](/examples/java-lld/src/main/java/lld/m02/classesconstructionandinitializationorder/Puppy.java), [HalfBuiltBase.java](/examples/java-lld/src/main/java/lld/m02/classesconstructionandinitializationorder/HalfBuiltBase.java), [EscapingSubscriber.java](/examples/java-lld/src/main/java/lld/m02/classesconstructionandinitializationorder/EscapingSubscriber.java), [the test](/examples/java-lld/src/test/java/lld/m02/classesconstructionandinitializationorder/ClassesConstructionAndInitializationOrderTest.java). Run `mvn -Dtest='lld.m02.classesconstructionandinitializationorder.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 4 tests, 0 failures. Related: [values, references and the heap](/java-lld/values-references-and-the-heap/), next [encapsulation, immutability and defensive copies](/java-lld/encapsulation-immutability-and-defensive-copies/).

## References

[^jls-init]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-12.html), §12.4 and §12.4.1 When Initialization Occurs: a class is initialized immediately before the first instance creation, static method invocation, or use or assignment of a non-constant static field; superclasses are initialized first, as retrieved.
[^jls-new]: Oracle, JLS SE 21, §12.5 Creation of New Class Instances: instance variables get default values; the constructor then runs the superclass constructor, then "the instance initializers and instance variable initializers ... in the left-to-right order in which they appear textually", then "the rest of the body"; and "the Java programming language does not specify altered rules for method dispatch during the creation of a new class instance."
[^jls-final]: Oracle, JLS SE 21, [§17.5 final Field Semantics](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html): "do not write a reference to the object being constructed in a place where another thread can see it before the object's constructor is finished", as retrieved.
