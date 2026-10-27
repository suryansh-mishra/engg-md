---
title: "Preconditions, nulls and Optional"
subtitle: "Reject bad input at the door with a named exception, keep illegal argument and illegal state apart, and use Optional only as a return type for ordinary absence."
description: "Build a validation table for a small course-seat catalog: one row per rule giving the input, the check, the exception type and the test, plus a measured look at why orElse evaluates its fallback eagerly."
readingTime: "10 min"
---

A **precondition** is a condition the caller must satisfy before a method may run. If a precondition is false, the method should say so immediately and precisely, instead of failing three calls later with a confusing symptom. Java gives you a small set of tools for that: `Objects.requireNonNull` for null checks, `IllegalArgumentException` for bad values, `IllegalStateException` for calls at the wrong moment, and `Optional` for a result that may legitimately be missing. Using them consistently is mostly a matter of deciding, per rule, which category the failure belongs to and writing that decision down.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/preconditions-nulls-and-optional.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/preconditions-nulls-and-optional.svg" width="960" height="540" loading="lazy" alt="A decision tree for a failed check: null goes to NullPointerException via requireNonNull, a malformed value goes to IllegalArgumentException, a valid value at the wrong time goes to IllegalStateException, and an ordinary missing result is returned as an empty Optional." /></a>
  <figcaption>Figure 1. Four outcomes for one question, "what is wrong?": a null, a malformed value, a legal value at the wrong moment, or an ordinary absence that is not a failure at all.</figcaption>
</figure>

## Fail fast, and name the culprit

`Objects.requireNonNull(obj, message)` checks that a reference is not null and returns it, so it can be used inline in an assignment. The JDK documents it as designed primarily for parameter validation in methods and constructors.[^objects] The value of failing at the boundary is that the stack trace points at the caller that passed `null`, not at some later dereference deep inside the object. The message argument is what turns a bare `NullPointerException` into a useful one: `requireNonNull(courseId, "courseId")` tells the reader which parameter it was.

Null is only one way input can be wrong. A blank string is non-null and still unusable; a negative seat count is non-null and still meaningless. The example class `CourseCatalog` pulls these checks into one helper so that every method treats text the same way:

```java
private static String requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isBlank()) {
        throw new IllegalArgumentException(name + " must not be blank");
    }
    return value;
}
```

## Illegal argument versus illegal state

The JDK's wording draws the line. `IllegalArgumentException` signals that a method has been passed an illegal or inappropriate argument. `IllegalStateException` signals that a method has been invoked at an illegal or inappropriate time, meaning the environment or application is not in an appropriate state for the requested operation.[^exceptions] The practical test is: would the same call with the same arguments succeed at some other time? If never, it is an argument problem. If it would succeed after something else happens, it is a state problem.

In `CourseCatalog.enroll`, `seats = 0` is an argument error (no schedule makes zero seats meaningful), and so is an unknown course id. But asking for four seats when three remain, or enrolling in a closed course, is a state error: after another student drops, or after the course reopens, the same call would be fine. Keeping the two apart matters to callers, because the right reaction differs: fix the input, or retry later or choose another course.

## Optional as a return type

For absence that is an ordinary answer, return `Optional`. The JDK documentation says `Optional` is primarily intended for use as a method return type where there is a clear need to represent "no result" and where using `null` is likely to cause errors, and that a variable of type `Optional` should never itself be null.[^optional] `CourseCatalog.remaining(courseId)` returns `Optional<Integer>`, because asking about a course that does not exist is a reasonable question. Compare it with `enroll`, which throws for the same unknown id: querying is allowed to find nothing, but acting on something that is not there is a caller error.

That also tells you where not to use `Optional`: do not use it for fields or method parameters, and do not return `Optional` to dodge a precondition. A `null` that signals "caller broke the rule" should still be a `NullPointerException`.

## Eager versus lazy defaults

`Optional` offers `orElse(other)` and `orElseGet(supplier)`. They look interchangeable and are not. In Java, argument expressions are evaluated, in order, before the method is invoked.[^jls] So `value.orElse(expensive())` always runs `expensive()`, even when the Optional holds a value. `orElseGet` receives a supplier and calls it only when the Optional is empty.[^optional] The test `orElseEvaluatesItsFallbackEagerlyAndOrElseGetDoesNot` puts a counter in the fallback and asserts the counter is 1 after the eager call on a present Optional, still 1 after the lazy call, and 2 only after the lazy call on an empty one. A cheap constant fallback is fine with `orElse`; anything that allocates heavily, reads a file or has side effects belongs in `orElseGet`. For "absence is a bug here", use `orElseThrow` with an exception that carries context, as `DefaultLookup.required` does.

## The validation table

The deliverable for this lesson is a table that mirrors the code, so a reviewer can check each rule against a test. This is the table for `CourseCatalog`, and the parameterized test `everyRuleThrowsTheDocumentedExceptionWithUsefulMessage` runs one row per line and asserts both the exception type and a fragment of the message.

| Input | Check | Exception | Test row |
| --- | --- | --- | --- |
| `courseId == null` | `requireNonNull` | `NullPointerException` naming `courseId` | null courseId |
| `studentId` blank | `isBlank` | `IllegalArgumentException` | blank studentId |
| `seats <= 0` | range check | `IllegalArgumentException` with the value | zero seats, negative seats |
| course id not in catalog | map lookup | `IllegalArgumentException` | unknown course |
| course closed | state flag | `IllegalStateException` | closed course |
| `seats > remaining` | compare | `IllegalStateException` | more seats than left |
| `capacities == null` | `requireNonNull` | `NullPointerException` | null capacity map |
| a capacity `< 0` | range check | `IllegalArgumentException` | negative capacity |

## A failure trace: validating the wrong copy

The constructor copies the caller's map before checking it:

```java
Map<String, Integer> copy = new HashMap<>(capacities);
for (Map.Entry<String, Integer> e : copy.entrySet()) {
    String id = requireText(e.getKey(), "courseId");
    Integer capacity = Objects.requireNonNull(e.getValue(), "capacity for " + id);
    // ...
}
```

Suppose it validated the caller's map directly and then kept a reference. A caller could then pass a valid map, wait for construction to finish, and put `-5` into the original map. The catalog would hold an unvalidated value. The test `failedEnrollChangesNothingAndConstructorCopiesItsInput` creates the catalog with capacity 2, then changes the input map to 99, and asserts the catalog still reports 2. Validate the copy you keep, not the object the caller still owns.

The same test checks something else: a failed `enroll` changes nothing, because the checks all run before the single `remaining.put`. The `null`-valued entry case shows why messages matter: `nullValueInsideTheMapNamesTheOffendingKey` asserts the exception message mentions `java`, so the failure points to the entry rather than a vague "map has a null".

## Edge cases and judgement

Not every rule needs an exception type of its own. Resist inventing custom exceptions for each rule; reserve a named type for failures a caller is expected to handle specially, as `SeatTakenException` is in the previous lesson, [public API surface and minimal interfaces](/java-lld/public-api-surface-and-minimal-interfaces/). Messages should include the offending value when it is safe to do so, but never secrets. And validation at a boundary does not replace validation of invariants inside the object: [failure atomicity](/java-lld/failure-atomicity-and-exception-guarantees/) is the next step, where "validate then mutate" becomes a design rule.

| Choice | Benefit | Cost |
| --- | --- | --- |
| `requireNonNull` with a parameter name | Immediate, precise failure | A line per parameter |
| `IllegalArgumentException` for bad values | Caller knows to fix the input | Needs a stated rule per parameter |
| `IllegalStateException` for wrong timing | Caller knows to retry or change state | Requires the state model to be explicit |
| `Optional` for routine absence | Type shows the answer can be empty | Allocates; must not be used as a parameter or field |
| `orElseGet` for costly fallbacks | Fallback runs only when needed | Slightly longer than `orElse` |

## Exercise

Write the validation table for a `Coupon` class with `redeem(String code, int cartTotalCents)` and `lookup(String code)`.

1. List every input and rule, classifying each as null, argument or state.
2. Return `Optional` from `lookup` and throw from `redeem` for the same unknown code, and write one sentence explaining the difference.
3. Add a parameterized test with one row per table line.
4. Add a test with a counter proving that your fallback is evaluated only when needed.

**Acceptance criteria:** every table row has a test that asserts the exception class and a message fragment; no method accepts or returns `null` for routine absence; the constructor validates a defensive copy of any collection it keeps.

<details class="knowledge-check">
<summary>How do you decide between IllegalArgumentException and IllegalStateException, and when is Optional right?</summary>

Ask whether the same call with the same arguments could succeed at another time. If never, the argument is wrong and the exception is `IllegalArgumentException`; if it could succeed once something else changes, the state is wrong and it is `IllegalStateException`. A null is a third case, reported with `requireNonNull` and a parameter name. `Optional` is right as a return type when "nothing found" is an ordinary answer to a query; it is not a way to avoid stating a precondition.

For the exercise: an unknown coupon code is an argument problem for `redeem` but an ordinary empty result for `lookup`; an expired coupon is a state problem; a null code is `NullPointerException`.

</details>

**Takeaway:** write one validation row per rule, check at the boundary with the exception that matches the cause, return `Optional` only for ordinary absence, and use `orElseGet` when the fallback is not free.

Evidence: [CourseCatalog.java](/examples/java-lld/src/main/java/lld/m06/preconditionsnullsandoptional/CourseCatalog.java), [DefaultLookup.java](/examples/java-lld/src/main/java/lld/m06/preconditionsnullsandoptional/DefaultLookup.java), [ValidationTableTest.java](/examples/java-lld/src/test/java/lld/m06/preconditionsnullsandoptional/ValidationTableTest.java). Run `mvn -Dtest='lld.m06.preconditionsnullsandoptional.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 14 test invocations (nine table rows plus five other tests), 0 failures. Related: [API contracts and validation](/system/learn/api-contracts-and-validation/).

## References

[^objects]: Oracle, [`java.util.Objects.requireNonNull` (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Objects.html): checks that a reference is not null; designed primarily for parameter validation in methods and constructors; the overload with a message supplies the exception detail.
[^exceptions]: Oracle, [`IllegalArgumentException`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/IllegalArgumentException.html) and [`IllegalStateException`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/IllegalStateException.html) (Java SE 21 API): illegal or inappropriate argument versus a method invoked at an illegal or inappropriate time.
[^optional]: Oracle, [`java.util.Optional` (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Optional.html): intended as a method return type for "no result"; a variable of type Optional should never itself be null; `orElseGet` calls the supplier only when no value is present.
[^jls]: Java Language Specification, SE 21, [§15.12.4.2 Evaluate Arguments](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.12.4.2): argument expressions are evaluated in order, left to right, to yield argument values before the method's body runs. Supplementary reading, not required: Baeldung's [Java Optional guide](https://www.baeldung.com/java-optional) discusses the same `orElse`/`orElseGet` difference.
