---
title: "Volatile, final fields and safe publication"
subtitle: "Volatile orders one variable, final freezes a constructor's work, and neither makes a compound update atomic. Publishing an object means choosing an edge that carries its fields."
description: "Learn exactly what volatile and final fields guarantee in Java 21, why a volatile counter still loses updates, how an escaping constructor breaks final-field safety, and which lazy-initialization idioms are correct."
readingTime: "15 min"
---

A lock buys you both exclusion and visibility, but sometimes all you need is a way to hand a value from one thread to another, or to share an object nobody will change. Java has two keywords for those narrower jobs, `volatile` and `final`, and a vocabulary, **safe publication**, for getting an object's reference to another thread so that the thread also sees the object's fields. Both keywords are routinely over-trusted. This lesson states precisely what each one promises, shows the two classic ways to lose the promise, and ends with lazy initialization, where the edge cases collect.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/volatile-final-fields-and-safe-publication.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/volatile-final-fields-and-safe-publication.svg" width="960" height="540" loading="lazy" alt="Three panels. Left: a writer thread writes data then a volatile ready flag, a reader thread reads the flag then data, with an edge from the flag write to the flag read carrying the earlier data write. Middle: two threads each read a volatile counter as 0 then each write 1, ending at 1, labelled read then write is not one step. Right: a constructor timeline with the freeze at constructor exit, and an escaped this listener call before the fields are assigned, showing default values." /></a>
  <figcaption>Figure 1. Left: a volatile flag carries the plain write before it. Middle: a volatile counter still loses an update. Right: final-field safety begins at the end of the constructor, so a reference that escapes earlier sees defaults.</figcaption>
</figure>

## What `volatile` promises

The Java Language Specification introduces it as "a second mechanism" alongside locking: if a field is declared volatile, "the Java Memory Model ensures that all threads see a consistent value for the variable".[^jls-volatile] The precise form is an ordering rule: "a write to a volatile variable v synchronizes-with all subsequent reads of v by any thread", where "subsequent" is defined by the synchronization order, a single total order of all synchronization actions.[^jls-sync] Since synchronizes-with edges are happens-before edges and happens-before is transitive, there are two consequences worth separating:

- **Visibility of the variable itself.** A read of a volatile sees the last write to it in the synchronization order, so a stop flag that one thread sets is seen by any thread that reads it later in the synchronization order.
- **Carrying earlier writes.** Anything the writer did *before* writing the volatile happens-before everything the reader does *after* reading that value. A plain field written before the flag is therefore visible through the flag.

The second point is the one people miss, and the test `flagWriteHappensBeforeFlagReadSoEarlierPlainWriteIsVisible` demonstrates it:

```java
class Box {
    int data;
    volatile boolean ready;
}
// writer thread
box.data = 42;
box.ready = true;
// reader thread: spin with a deadline until ready, then read data
```

`data` is a plain `int`. The writer assigns it, then sets `ready`; a reader that sees `ready == true` is guaranteed to read 42. The reader's loop is bounded by a five-second deadline using `System.nanoTime()` and `Thread.onSpinWait()`, so a failure would be a visible test failure, not a hang. Without `volatile` on `ready` the loop could legally spin forever, because a data race has no ordering; the earlier [data-race definition](/java-lld/race-conditions-check-then-act-and-read-modify-write/) says why.

For 64-bit values, volatile has one more effect: "writes and reads of volatile long and double values are always atomic", while a single write to a non-volatile `long` or `double` is treated as two separate 32-bit writes, so a reader can see halves of two different values.[^jls-long] The specification adds that implementations are "free to perform writes to long and double values atomically or in two parts" and encourages programmers to declare shared 64-bit values volatile or synchronize.[^jls-long] This repository does not demonstrate tearing, because a 64-bit HotSpot JVM does not show it; it is a rule you follow, not a failure you can reproduce here.

## What `volatile` does not promise

Volatile makes each individual read and each individual write atomic and ordered. It does not turn `value++` into one step, because that statement is a read followed by a write and another thread's write can fall between them. `VolatileCounter` is the proof:

```java
private volatile int value;

public void increment() {
    int observed = value;
    betweenReadAndWrite.run();
    value = observed + 1;
}
```

The trace is the one from the previous lessons, with volatile added to the field:

1. Thread A reads `value == 0`, thread B reads `value == 0`, forced by a two-party barrier in the hook.
2. A writes 1; B writes 1.
3. After both finish, `get()` is 1, not 2.

Every access was ordered, so there is no data race. There is still a race condition, an atomicity failure. The test runs under `@RepeatedTest(50)` and asserts 1 each time. The right tools for a counter are the single-lock `SafeCounter` from the previous lesson or an atomic variable from the [atomics lesson](/java-lld/atomics-cas-and-retry-loops/); volatile fits a one-writer flag or a reference that is replaced whole, never a read-modify-write.

## `final` fields and the freeze

A `final` field is assigned once, in the constructor. The memory-model rule built on that is strong and narrow. The specification defines a **freeze** that "takes place when c exits", where c is the constructor that wrote the final field, and says: "A thread that can only see a reference to an object after that object has been completely initialized is guaranteed to see the correctly initialized values for that object's final fields." It also promises that the thread sees objects and arrays referenced from those final fields "at least as up-to-date as the final fields are".[^jls-final] So a properly constructed immutable object can even be passed through a data race and still read correctly, which is the basis of thread-safe immutable classes.

The sentence has three conditions, and each one is a way to lose the guarantee:

- **The object must be completely initialized.** The usage model in the specification is to set final fields in the constructor "and do not write a reference to the object being constructed in a place where another thread can see it before the object's constructor is finished."[^jls-final] Handing out `this` during construction breaks it.
- **The referenced objects are covered only up to the constructor's end.** A final field pointing to an `ArrayList` freezes the *reference*; elements added later, after construction, are not covered. Only writes made before the freeze come along.
- **Reflection and similar mechanisms can change finals.** The specification allows it "in some cases, such as deserialization" and says the object must not be made visible or its final fields read until all updates are complete.[^jls-final-mod] Treat that as outside the normal contract.

`EscapingRegistration` breaks the first condition on purpose:

```java
public EscapingRegistration(Consumer<EscapingRegistration> listener) {
    listener.accept(this);
    this.name = "orders";
    this.port = 8080;
}
```

The test passes a listener that records what it sees. It sees `name == null` and `port == 0`: the default values, even though both fields are `final` and the code runs on a single thread. The specification states that a read of a final field in the constructing thread is ordered against the initialization "by the usual happens-before rules", and "otherwise it sees the default value".[^jls-final-read] The corrected `Registration` constructs first and notifies after, in a static factory:

```java
public static Registration create(String name, int port, Consumer<Registration> listener) {
    Registration registration = new Registration(name, port);
    listener.accept(registration);
    return registration;
}
```

The listener now sees `"orders"` and 8080. An *escaping* `this` is not limited to explicit callbacks; starting a thread or registering a listener from inside a constructor does the same, which is why the factory shape is the safer default.

The JSR 133 FAQ adds a caution that belongs next to every claim about final: even for an immutable object, "you still typically need to use synchronization" to make sure other threads *see the reference* in the first place, since final protects the fields, not the variable that holds the reference.[^faq-immutable] `racilyPublishedObjectWithFinalFieldsIsNeverSeenHalfBuilt` publishes a two-final-field object through a plain, racy field 200,000 times and counts readers who see `x != y`; it finds zero. The allowed outcomes are `null` or a fully built object, so this is a bounded observation consistent with the guarantee, not a proof of it, and the same loop with non-final fields would prove nothing either way on this machine.

## Safe publication, and lazy initialization

**Safe publication** is giving another thread the reference through an edge that carries the object's contents. The edges this lesson and the previous one established are a volatile write then read, an unlock then lock of the same monitor, thread start and join, and the freeze for final fields. Class initialization is another: the FAQ says that if a field is "set in a static initializer, it is guaranteed to be made visible, correctly, to any thread that accesses that class."[^faq-dcl]

Lazy initialization collects every one of these ideas, and `LazyInit` implements three correct variants. The initialization-on-demand holder relies on class initialization:

```java
private static final class Slot {
    static final Object INSTANCE = HolderSource.create();
}
public static Object get() { return Slot.INSTANCE; }
```

The variant with a monitor takes it on every call. Double-checked locking is correct only with `volatile`:

```java
private volatile T instance;

public T get() {
    T local = instance;
    if (local == null) {
        synchronized (this) {
            local = instance;
            if (local == null) {
                local = factory.get();
                instance = local;
            }
        }
    }
    return local;
}
```

The FAQ explains that without it the idiom "doesn't work" because the writes that initialize the object and the write to the field can be reordered, and that under the new memory model making the field volatile "will 'fix'" the problem by creating the happens-before edge between construction and the reader.[^faq-dcl] `RacyDcl` is the same code without `volatile`. Its fast-path read of `instance` races with the write inside the lock, so the reader that sees a non-null reference has no guarantee about the writes that built the object. I will be direct: this repository does not demonstrate that failure, and no test asserts it. The test only shows that all variants run the factory once under eight contending threads, which the monitor ensures even for `RacyDcl`; the part that is unsafe is *publication*, not creation. Whether volatile or a holder is cheaper is a question for a benchmark; this lesson makes no performance claim.

| Option | Correct? | Notes |
| --- | --- | --- |
| Holder class | Yes | Laziness comes from class loading rules; no lock in your code; only for static singletons |
| `synchronized` getter | Yes | Simplest; takes the monitor every call |
| DCL with `volatile` | Yes | Fast path reads a volatile; easy to get subtly wrong when edited |
| DCL without `volatile` | No | Data race on the reference; do not use |
| Eager `static final` | Yes | No laziness; correct by class initialization |

## Exercise

A `ConfigHolder` stores a `Map<String, String>` in a `volatile Map` field and lets any thread call `get(key)`. An updater thread wants to change one key. Write `set(key, value)` that never lets a reader see a half-updated map. Acceptance criteria: readers do no locking; no reader ever observes a map that mixes old and new content from one update; two concurrent `set` calls do not lose either update; a test forces two setters to read the same snapshot and proves the naive version loses one change while your version keeps both.

<details class="knowledge-check">
<summary>Why is replacing the volatile map with a modified copy safe for readers, and why does the naive version still lose an update?</summary>

Build a new `HashMap` from the current snapshot, apply the change, wrap it with `Map.copyOf` (or `Collections.unmodifiableMap` over a private copy), and assign it to the volatile field. The assignment is one volatile write, so the contents of the new map, written before it, are visible to any reader who sees the reference, and readers never see a half-updated map because the map they hold is never mutated afterwards. But "read snapshot, copy, assign" is a read-modify-write: two setters that read the same snapshot each assign a map containing only their own change, and whichever writes last erases the other. Volatile gives the readers consistency, not the writers atomicity. Fix it with `synchronized` around the whole read-copy-assign on the writer side (readers still need no lock), or with an `AtomicReference` and a compare-and-set loop. For the test, hook between the snapshot read and the assignment, rendezvous two setters there, and assert the naive version keeps one key while the fixed version keeps both.

</details>

**Takeaway:** use `volatile` for a flag or a whole-value replacement, never for a compound update; use `final` and construct before you share; and when you hand an object to another thread, name the edge that carries it: a volatile write, a monitor, a thread start or join, or class initialization.

Evidence: [Registration.java](/examples/java-lld/src/main/java/lld/m08/volatilefinalfieldsandsafepublication/Registration.java), [LazyInit.java](/examples/java-lld/src/main/java/lld/m08/volatilefinalfieldsandsafepublication/LazyInit.java), and the broken [VolatileCounter.java](/examples/java-lld/src/main/java/lld/m08/volatilefinalfieldsandsafepublication/demo/VolatileCounter.java), [EscapingRegistration.java](/examples/java-lld/src/main/java/lld/m08/volatilefinalfieldsandsafepublication/demo/EscapingRegistration.java) and [RacyDcl.java](/examples/java-lld/src/main/java/lld/m08/volatilefinalfieldsandsafepublication/demo/RacyDcl.java). Run `mvn -Dtest='lld.m08.volatilefinalfieldsandsafepublication.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 56 tests, 0 failures; the volatile-counter test is `@RepeatedTest(50)`. Limitations: non-volatile `long` tearing and the failure of non-volatile double-checked locking are described from the specification but not reproduced.

## References

[^jls-volatile]: Java Language Specification, Java SE 21, [§8.3.1.4 volatile Fields](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html#jls-8.3.1.4): volatile as a second mechanism beside locking; the Java Memory Model ensures that all threads see a consistent value; a final variable cannot also be volatile.
[^jls-sync]: Java Language Specification, Java SE 21, [§17.4.4 Synchronization Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.4): a write to a volatile variable synchronizes-with all subsequent reads of it; the synchronization order is a total order over all synchronization actions; thread start is also a synchronizes-with edge. See also [§17.4.5](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5) for the happens-before consequences.
[^jls-long]: Java Language Specification, Java SE 21, [§17.7 Non-Atomic Treatment of double and long](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.7): non-volatile 64-bit writes may be two writes; volatile long and double accesses are always atomic; references are always atomic.
[^jls-final]: Java Language Specification, Java SE 21, [§17.5 final Field Semantics](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.5) and [§17.5.1](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.5.1): the freeze when the constructor exits; correctly initialized values for a thread that sees the reference only after completion; the usage model; objects reachable from final fields are at least as up-to-date as the fields.
[^jls-final-read]: Java Language Specification, Java SE 21, [§17.5.2 Reading final Fields During Construction](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.5.2): a read in the constructing thread before the assignment sees the default value.
[^jls-final-mod]: Java Language Specification, Java SE 21, [§17.5.3 Subsequent Modification of final Fields](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.5.3): reflection and implementation-dependent means can change final fields; the object should not be visible to other threads until all updates are complete.
[^faq-immutable]: Jeremy Manson and Brian Goetz, [JSR 133 (Java Memory Model) FAQ](https://www.cs.umd.edu/~pugh/java/memoryModel/jsr-133-faq.html), "How do final fields work under the new JMM?": after constructing an immutable object you still typically need synchronization to ensure the reference is seen by other threads.
[^faq-dcl]: JSR 133 FAQ, ["Does the new memory model fix the double-checked locking problem?"](https://www.cs.umd.edu/~pugh/java/memoryModel/jsr-133-faq.html): the reordering problem; making the field volatile creates the happens-before edge; the initialization-on-demand holder idiom and the static-initializer guarantee. The FAQ is a secondary explanatory source; the JLS is the normative authority.
