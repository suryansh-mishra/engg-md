---
title: "Encapsulation, immutability and defensive copies"
subtitle: "Hide the representation, validate on the way in, and give a class nothing a caller can mutate. An unmodifiable view is not a snapshot."
description: "Build an immutable Schedule with a private constructor and a validating factory, show how a wrapped list lets the original owner change it later, and list the checks that make a class safe to share between threads."
readingTime: "12 min"
---

Encapsulation is not about `private` keywords. It is a promise that the only way to change an object's state is through code that enforces the object's rules. Mutable objects make that promise expensive: every reference that escapes is a way around the rules. An **immutable** object keeps the promise cheaply, because there is nothing to protect after construction. This lesson builds one immutable class, breaks a lookalike, and gives a checklist you can apply to any class you review.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/encapsulation-immutability-and-defensive-copies.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/encapsulation-immutability-and-defensive-copies.svg" width="960" height="540" loading="lazy" alt="Two columns. Left: ViewSchedule wraps the caller's ArrayList in an unmodifiable view, so the original owner's add shows through. Right: Schedule.of copies with List.copyOf into a private unmodifiable list, so the owner's later add affects only the owner's list. Below, a six-point immutability checklist." /></a>
  <figcaption>Figure 1. A view is a window onto someone else's list; a copy is a separate list. Only the copy is a snapshot.</figcaption>
</figure>

## What the class promises

`Schedule` holds a list of daily start times, expressed in minutes after midnight. Its rules are: every value is in the half-open range from 0 up to but not including 1440, the values are strictly increasing, and no element is `null`. The class is meant to be shared freely, so it must be impossible for a caller to break these rules after construction.

```java
public final class Schedule {
    public static final int MINUTES_PER_DAY = 24 * 60;
    private final List<Integer> startMinutes;

    private Schedule(List<Integer> startMinutes) {
        this.startMinutes = startMinutes;
    }

    public static Schedule of(List<Integer> startMinutes) {
        List<Integer> copy = List.copyOf(startMinutes); // snapshot; rejects null elements
        int previous = -1;
        for (int minute : copy) {
            if (minute < 0 || minute >= MINUTES_PER_DAY) {
                throw new IllegalArgumentException("minute out of range: " + minute);
            }
            if (minute <= previous) {
                throw new IllegalArgumentException("minutes must be strictly increasing: " + copy);
            }
            previous = minute;
        }
        return new Schedule(copy);
    }

    public List<Integer> startMinutes() { return startMinutes; }
}
```

A few notations first. `List<Integer>` means a list whose elements are `Integer` objects; the angle brackets are a **generic** type argument, explained in [generics, bounds and type erasure](/java-lld/generics-bounds-and-type-erasure/). `Integer` is the object form of `int`, and the loop `for (int minute : copy)` converts each element back to an `int`, a step called unboxing that [primitives, strings, boxing and overflow](/java-lld/primitives-strings-boxing-and-overflow/) covers; it is safe here because `List.copyOf` has already guaranteed no element is `null`. The constructor is `private` and the only way in is the static factory `of`. That is deliberate: the factory can validate and copy *before* an object exists, so no half-valid `Schedule` is ever visible.

## Why `List.copyOf` and not a wrapper

The documentation for `List.copyOf` says it returns an unmodifiable list containing the elements of the given collection, in iteration order; the collection must not be null and must not contain nulls; and "if the given Collection is subsequently modified, the returned List will not reflect such modifications."[^copyof] That is a **snapshot**: after the call, the caller's list and the schedule's list are independent. The same page notes that lists made by these factories are unmodifiable, so `add` or `set` on them throws `UnsupportedOperationException`, and the test `theExposedListCannotBeModifiedByCallers` checks both. Because the stored list is already unmodifiable and private, the accessor can return it directly with no further copying. That is safe only because of how the field was built; in a class that stored a mutable list you would have to copy again on the way out.

Now the lookalike. The "obvious" version wraps instead of copying:

```java
public ViewSchedule(List<Integer> startMinutes) {
    this.startMinutes = Collections.unmodifiableList(startMinutes);
}
```

`Collections.unmodifiableList` returns, in the API's words, "an unmodifiable view of the specified list. Query operations on the returned list 'read through' to the specified list".[^unmod] A view is a window: nobody can change the list *through the window*, but whoever holds the original list can still change it, and the window shows the change.

1. The caller builds `source = new ArrayList<>(List.of(540, 600))` and passes it in.
2. `ViewSchedule` wraps it. Callers of `startMinutes()` get a list they cannot modify, which looks immutable.
3. The original owner calls `source.add(1)`.
4. `view.startMinutes()` now returns `[540, 600, 1]`. The "immutable" object changed, and the value `1` also violates what would have been the rules, because the validation ran (if at all) only once.

The test `aViewDoesNotProtectAgainstTheOriginalOwner` asserts that exact list. The collections documentation draws the same distinction: an unmodifiable collection is one whose mutator methods throw, and it "is not necessarily immutable"; if the elements are mutable the collection can still appear to change.[^collection] Two separate questions are hiding in the word *immutable*: *can the holder of this reference change it*, and *can anyone change it*. A view answers only the first.

## The immutability checklist

A class is **immutable** if no observable state changes after construction. Use this list when you write or review one:

1. The class is `final`, or its constructors are not accessible to subclasses, so a subclass cannot add mutable state or override accessors.
2. Every field is `final` and `private`.
3. No method changes a field. Operations that "change" the object return a new one.
4. Mutable inputs are copied on the way in, and the validation runs on the copy. Checking the caller's list and then storing it leaves a window in which the caller can change it after your check.
5. Mutable internals are never returned. Either return a copy, an unmodifiable snapshot as above, or a type that cannot be mutated.
6. `this` is not leaked from the constructor, as in [the previous lesson](/java-lld/classes-construction-and-initialization-order/).
7. Element types are themselves immutable, or you document that they are not. A `List<Integer>` is safe because `Integer` cannot be changed. A `List<StringBuilder>` held by an "immutable" class is not.

Point 4 is the subtle one, so here is the failure in order. If `of` validated `startMinutes` directly and then stored it, a second thread could modify the list between the loop and the assignment, and the stored list would hold values the loop never saw. Copying first, then validating the copy, closes that gap.

## Immutability and threads

Immutable objects are the cheapest answer to shared state. The Java Language Specification's rule for `final` fields is that if an object's constructor finishes and a thread can only see a reference to the object after that, the thread is guaranteed to see correctly initialized values of its final fields, and also of objects reachable through them "at least as up-to-date as the final fields are".[^final] So a `Schedule` can be handed to any number of threads without a lock. The guarantee depends on checklist item 6; publish the reference only after the constructor returns. The OS notebook explains the memory-model background in [atomics, memory order and safe publication](/os/atomics-memory-order-and-safe-publication/).

## Edge cases

- **An already-unmodifiable list.** The `List.copyOf` documentation says that, for an unmodifiable list, copying "will generally not create a copy". That is fine here, because the input then cannot change; do not rely on it for a list you merely believe is unmodifiable.
- **Null elements.** `List.copyOf` throws `NullPointerException` for a null element, and the test `listCopyOfRejectsNullElementsAndInvalidValuesAreRejected` provokes it with `Arrays.asList(540, null)`, a list that allows nulls. `List.of(540, null)` would have failed earlier, before `of` ran.
- **Empty is valid.** An empty schedule satisfies every rule, and the code and its test accept it. Deciding that "empty is allowed" is a requirement; write it down.
- **Mutable elements.** If the list held objects that can change, the snapshot would hold the same objects, and their changes would show through. Copying the list is a shallow copy.
- **Cost.** Each construction copies; that is a trade for safety. For a hot path with large lists, consider an immutable structure built once and shared.

## Trade-offs

| Technique | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Immutable class with validating factory | Invariants hold forever; free to share | Changes allocate a new object | Values, configuration, schedules |
| Defensive copy on input and output | Mutable class can protect itself | Allocations; easy to forget one side | A mutable class that must own its state |
| Unmodifiable view | No copy; cheap | Shows later changes by the owner | A read-only window onto a structure you own and keep stable |
| Document "do not mutate" | Nothing to write | Nothing enforces it | Never at a public boundary |

## Exercise: an immutable playlist with a changing method

Write `Playlist` holding track titles. Requirements: constructed only through `Playlist.of(List<String>)`, which rejects null or blank titles and more than 20 tracks; `tracks()` returns an unmodifiable list; `withTrack(String)` returns a *new* playlist with the title appended and leaves the original unchanged.

Acceptance criteria: a test that modifies the source list after construction and sees no effect; a test that tries `tracks().add("x")` and expects `UnsupportedOperationException`; a test that `withTrack` leaves the original at its old size; a test that the twenty-first track is rejected with `IllegalArgumentException`; one sentence explaining why you copied before validating.

<details class="knowledge-check">
<summary>Check your design</summary>

A correct shape: `of` calls `List.copyOf(titles)` first (which also rejects `null` elements), then loops over the copy to reject blank titles and checks `size() <= 20`, then calls the private constructor. `withTrack` builds a fresh `ArrayList` from the current list, adds the new title, and passes it to `of`, so the same validation runs and the limit applies to appended tracks too. Do not write `withTrack` to bypass `of`; that is how an invariant gets a back door.

You copy before validating so that the list you validate is the list you store. If you validated the caller's list and then copied, a concurrent change in between could slip an invalid title in; if you validated and stored the caller's list directly, the caller could break the rule at any later time.

A tempting wrong answer is `Collections.unmodifiableList(titles)`, which passes the "cannot add through `tracks()`" test but fails the "modify the source list afterwards" test.

</details>

**Takeaway:** An object is only as private as its least careful reference. Copy mutable inputs before validating them, never return mutable internals, prefer `final` everything, and remember that an unmodifiable view blocks the holder without stopping the owner.

Evidence: [Schedule.java](/examples/java-lld/src/main/java/lld/m02/encapsulationimmutabilityanddefensivecopies/Schedule.java), [ViewSchedule.java](/examples/java-lld/src/main/java/lld/m02/encapsulationimmutabilityanddefensivecopies/ViewSchedule.java), [the test](/examples/java-lld/src/test/java/lld/m02/encapsulationimmutabilityanddefensivecopies/EncapsulationImmutabilityAndDefensiveCopiesTest.java). Run `mvn -Dtest='lld.m02.encapsulationimmutabilityanddefensivecopies.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 5 tests, 0 failures. The test code uses `() ->` lambdas inside `assertThrows`, read as "code to run later"; [lambdas, functional interfaces and streams](/java-lld/lambdas-functional-interfaces-and-streams/) explains them. Related: [values, references and the heap](/java-lld/values-references-and-the-heap/), next [identity, equality and hashCode](/java-lld/identity-equality-and-hashcode/), and for domain-model use, [entities, value objects and identity](/java-lld/entities-value-objects-and-identity/).

## References

[^copyof]: Oracle, [Java SE 21 API, `java.util.List`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/List.html), `copyOf(Collection)`, as retrieved: "The given Collection must not be null, and it must not contain any null elements. If the given Collection is subsequently modified, the returned List will not reflect such modifications." Also the "List.copyOf static factory methods" section: the lists are unmodifiable and disallow null elements.
[^unmod]: Oracle, Java SE 21 API, [`java.util.Collections`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Collections.html), `unmodifiableList`, as retrieved: "Returns an unmodifiable view of the specified list. Query operations on the returned list 'read through' to the specified list."
[^collection]: Oracle, Java SE 21 API, [`java.util.Collection`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Collection.html), "Unmodifiable Collections": "An unmodifiable collection is not necessarily immutable."
[^final]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html), §17.5 final Field Semantics, as retrieved: a thread that sees a reference only after construction finishes sees correctly initialized final fields, and objects reachable through them at least as up to date.
