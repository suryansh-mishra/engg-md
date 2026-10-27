---
title: "Exceptions and try-with-resources"
subtitle: "A thrown exception unwinds the stack until something catches it; try-with-resources guarantees cleanup in reverse order and records, rather than loses, a failure that happens during cleanup."
description: "Classify checked and unchecked exceptions, use try-with-resources to close in reverse order with suppressed exceptions, translate failures while keeping the cause, and reproduce the finally-return bug that silently discards an exception."
readingTime: "13 min"
---

Every operation that touches the outside world can fail: a file is missing, a balance is too low, a connection drops. The question for a design is not whether failures exist but who is told, with what information, and whether cleanup still happens. Java's exception mechanism answers those questions with a small set of rules. This lesson states them, then runs the cases where the obvious code does the wrong thing.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/exceptions-and-try-with-resources.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/exceptions-and-try-with-resources.svg" width="960" height="540" loading="lazy" alt="Left: a timeline for a try-with-resources with two resources: open first, open second, use first, use second throws, close second, close first throws; the close failure is attached as a suppressed exception to the primary exception from the body. Right: a finally block containing return replaces a thrown IllegalStateException with a normal result, and a translate method wraps NumberFormatException as the cause of an IllegalStateException while finally still runs." /></a>
  <figcaption>Figure 1. Resources close in reverse order. A close failure during an already-failing block is attached to the primary exception, not thrown over it.</figcaption>
</figure>

## How an exception travels

`throw new X(...)` creates an exception object and stops normal execution. The JVM looks for a `catch` clause that matches the exception's type in the current method, then in the caller, and so on up the call stack; blocks it leaves are abandoned (running any `finally` blocks on the way). If nothing catches it, the thread dies with a stack trace.

The language divides exceptions into two families. **Unchecked** exceptions are `RuntimeException` and its subclasses plus `Error` and its subclasses; **checked** exceptions are all the others, meaning `Throwable` and its subclasses except those.[^jls-kinds] The compiler enforces the difference. A method that might throw a checked exception must either catch it or declare it with `throws`, so the caller cannot ignore it. Unchecked exceptions need no declaration.

A working convention (this lesson's judgement, not a language rule):

- **Unchecked** for programming errors the caller should not catch: a `null` argument, an illegal argument, a call in the wrong state. `IllegalArgumentException` and `IllegalStateException` are the standard choices.
- **Checked** for expected, recoverable outcomes the caller must decide about: an overdraft, a missing file.

`ExceptionScenarios.withdraw` shows both. A non-positive amount is the caller's bug, so it throws `IllegalArgumentException`. An amount larger than the balance is a business outcome, so it throws `InsufficientFundsException`, declared `extends Exception`, which makes it checked. That class carries data, the shortfall in cents:

```java
public static long withdraw(long balanceCents, long amountCents) throws InsufficientFundsException {
    if (amountCents <= 0) { throw new IllegalArgumentException("amountCents must be positive: " + amountCents); }
    if (amountCents > balanceCents) { throw new InsufficientFundsException(amountCents - balanceCents); }
    return balanceCents - amountCents;
}
```

The test asserts that `withdraw(1000, 300)` returns 700, that `withdraw(100, 250)` throws the checked exception with `shortfallCents()` equal to 150, and that `withdraw(100, 0)` throws `IllegalArgumentException`. In the test code, `() -> ExceptionScenarios.withdraw(100, 250)` is a small piece of code handed to `assertThrows` so the test framework can run it and catch what it throws; this form is called a lambda, explained in [lambdas, functional interfaces and streams](/java-lld/lambdas-functional-interfaces-and-streams/).

## try-with-resources

A resource is an object that holds something that must be released: a file, a socket, a database connection. A class that implements `AutoCloseable` has a `close()` method, and the statement

```java
try (LoggedResource first = new LoggedResource("first", events, firstCloseFails);
        LoggedResource second = new LoggedResource("second", events, false)) {
    first.use(false);
    second.use(bodyFails);
}
```

closes the resources automatically. The language rule: resources are "closed automatically, in the reverse order from which they were initialized, after execution of the try block", and "an exception from the closing of one resource does not prevent the closing of other resources".[^jls-twr] `LoggedResource` appends `open`, `use` and `close` events to a list so the order is visible. The test asserts exactly:

```text
open first, open second, use first, use second, close second, close first
```

Reverse order is the right order because the second resource may depend on the first, in the way a reader depends on the stream it wraps.

## Two failures at once: suppressed exceptions

What happens if the body throws and a `close()` also throws? Without the language feature, a hand-written `finally` that closes the resource would let the close exception *replace* the body exception, and the original cause would be lost. The specification says the close exception "is suppressed if an exception was thrown previously by an initializer, the try block, or the closing of a resource".[^jls-twr] The primary exception stays primary, and the other is recorded on it: `Throwable.addSuppressed` attaches it and `getSuppressed()` returns them.[^api-throwable]

The test `bodyFailureIsPrimaryAndCloseFailureIsSuppressed` makes the body fail (`use failed: second`) and the first resource's `close()` fail (`close failed: first`). It asserts that the exception thrown is the body failure, that it has exactly one suppressed exception whose message is `close failed: first`, and that the event list still shows both resources were closed. The sibling test shows the other case: when the body succeeds and only `close()` fails, the close failure becomes the primary exception with nothing suppressed.

This is also why `close()` should not throw casually. The `AutoCloseable` documentation advises implementers to release the underlying resources and mark the resource closed *before* throwing, and notes that `close` is not required to be idempotent although implementers are strongly encouraged to make it so.[^api-autoclosable]

## Failure trace: `return` inside `finally`

A `finally` block runs whether or not the `try` block throws. The specification states what happens if the `finally` block itself completes abruptly: "the try statement completes abruptly for reason S (and reason R is discarded)", where R was the reason the try block had ended, such as a thrown exception.[^jls-finally] A `return` in `finally` is exactly such an abrupt completion.

```java
@SuppressWarnings("finally")
public static String returnFromFinallySwallows() {
    try {
        throw new IllegalStateException("important failure");
    } finally {
        return "looks fine";
    }
}
```

1. The `try` block throws `IllegalStateException`. Before it propagates, `finally` must run.
2. The `finally` block executes `return "looks fine"`, which completes abruptly with a return.
3. The thrown exception is discarded. The caller receives the string and never learns about the failure.

The test asserts the result is `"looks fine"`. The code compiles with only a warning, which the example suppresses so that the build stays clean. In real code, never `return`, `break` or `continue` out of a `finally` block, and keep `finally` for cleanup that cannot fail.

## Translating without losing the cause

A lower layer's exception usually does not belong in a higher layer's API. The `Throwable` documentation explains why: letting it propagate "would tie the API of the upper layer to the details of its implementation", and a "wrapped exception" lets the upper layer report the failure without that coupling.[^api-throwable] Pass the original as the *cause* when you create the new exception:

```java
try {
    throw new NumberFormatException("not a number");
} catch (NumberFormatException cause) {
    events.add("translating " + cause.getMessage());
    throw new IllegalStateException("could not read amount", cause);
} finally {
    events.add("finally ran");
}
```

The test asserts that the thrown `IllegalStateException`'s `getCause()` is a `NumberFormatException`, and that the event list is `translating not a number` followed by `finally ran`: the `finally` block still runs even though the `catch` block throws. Dropping the cause (`new IllegalStateException("could not read amount")`) would remove the line number of the real failure from every log that follows.

## Edge cases

- **Catching too much.** `catch (Exception e)` also catches the bugs you want to see, and `catch (Throwable t)` catches `Error` subclasses such as `OutOfMemoryError`. Catch the narrowest type you can handle.
- **Swallowing.** An empty `catch` block turns a failure into silence. At least log with the exception object, or rethrow wrapped.
- **Interruption.** If you catch `InterruptedException` you must either rethrow it or restore the flag with `Thread.currentThread().interrupt()`; this matters for any code that runs on worker threads, such as the pools in [workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/).
- **Resource initialization.** If the second resource's constructor throws, the first is still closed; resources are closed only if they were initialized to non-null values.[^jls-twr]
- **Stack trace cost.** Creating an exception captures a stack trace, so using exceptions for ordinary loop control is slow and obscures intent.
- **Message content.** Put the facts needed to diagnose (ids, amounts) in the message or fields, never secrets or full personal data.

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Checked exception | Caller cannot forget the case | Signature noise; forces wrapping through layers | Expected, recoverable business outcome |
| Unchecked exception | Clean signatures | Easy to forget to handle | Programming errors, violated preconditions |
| Return value (e.g. `Optional`, result record) | No unwinding; explicit in the type | Callers can still ignore it | Common outcomes such as "not found" |
| try-with-resources | Reverse close, no lost exceptions | Needs `AutoCloseable` | Any file, socket, connection |
| Manual `finally` | Works for non-`AutoCloseable` cleanup | Easy to mask the primary failure | Rare; prefer to wrap in a resource |

[Text I/O, charsets and resource ownership](/java-lld/text-io-charsets-and-resource-ownership/) applies try-with-resources to real readers, and [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) shows why a "failed" call can still have happened.

## Exercise: a safe transfer

Write `Transfer.move(long fromCents, long toCents, long amountCents)` returning a record of two new balances, which throws `IllegalArgumentException` for a non-positive amount and the checked `InsufficientFundsException` when the source is too low. Write an `AuditScope` class implementing `AutoCloseable` that records `enter` and `exit` events in a list, and use it in a try-with-resources around the transfer.

Acceptance criteria: tests for success, overdraft (checking `shortfallCents`) and bad amount; a test proving `exit` is recorded even when the transfer throws; a test where `AuditScope.close()` throws, asserting how the exceptions combine when the transfer also fails; and a short paragraph on why a `return` in a `finally` block would break the audit.

<details class="knowledge-check">
<summary>Check your answers</summary>

The success case returns the reduced and increased balances. The overdraft case throws the checked exception with a shortfall equal to `amount - from`. The bad-amount case throws unchecked, before any state changes, so no partial transfer exists. For `AuditScope`, the `exit` event is added in `close()`, which try-with-resources always runs, so it appears in the list even when `move` throws.

When both the transfer and `close()` throw, the transfer's exception is primary and the close exception is available from `getSuppressed()`, exactly as in the `bodyFailureIsPrimaryAndCloseFailureIsSuppressed` test. If only `close()` throws, it becomes the primary exception.

For the paragraph: a `return` in `finally` would complete abruptly and discard whatever exception the transfer threw, so the caller would see a successful-looking result and the audit would record a clean exit for a failed transfer. A common mistake is writing the audit as a manual `try/finally` and putting the throwing call in `finally` too, which masks the primary failure.

</details>

**Takeaway:** Use checked exceptions for outcomes the caller must handle and unchecked ones for misuse, close everything with try-with-resources so failures during cleanup are suppressed rather than lost, wrap with a cause when crossing a layer, and never let a `finally` block return or throw over the original failure.

Evidence: [ExceptionScenarios.java](/examples/java-lld/src/main/java/lld/m02/exceptionsandtrywithresources/ExceptionScenarios.java), [LoggedResource.java](/examples/java-lld/src/main/java/lld/m02/exceptionsandtrywithresources/LoggedResource.java), [InsufficientFundsException.java](/examples/java-lld/src/main/java/lld/m02/exceptionsandtrywithresources/InsufficientFundsException.java), [the test](/examples/java-lld/src/test/java/lld/m02/exceptionsandtrywithresources/ExceptionsAndTryWithResourcesTest.java). Run `mvn -Dtest='lld.m02.exceptionsandtrywithresources.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 6 tests, 0 failures. The remarks on catching `Throwable`, interruption, stack-trace cost and the exercise were not run. Related: [generics, bounds and type erasure](/java-lld/generics-bounds-and-type-erasure/), next [primitives, strings, boxing and overflow](/java-lld/primitives-strings-boxing-and-overflow/).

## References

[^jls-kinds]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-11.html), §11.1.1 The Kinds of Exceptions: unchecked exception classes are the run-time exception classes and the error classes; checked exception classes are all others.
[^jls-twr]: Oracle, JLS SE 21, [§14.20.3 try-with-resources](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html) and §14.20.3.1: resources are closed in reverse order of initialization, only if initialized to non-null, an exception from closing one resource does not prevent closing the others, and such an exception is suppressed if one was thrown earlier by an initializer, the try block, or the closing of a resource.
[^jls-finally]: Oracle, JLS SE 21, [§14.20.2 Execution of try-finally and try-catch-finally](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html): if the finally block completes abruptly for reason S, the try statement completes abruptly for reason S and reason R is discarded.
[^api-throwable]: Oracle, [Java SE 21 API, `java.lang.Throwable`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Throwable.html), as retrieved: causes and "wrapped exceptions", `addSuppressed(Throwable)` and `getSuppressed()`.
[^api-autoclosable]: Oracle, [Java SE 21 API, `java.lang.AutoCloseable`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/AutoCloseable.html), `close()`, as retrieved: release resources and mark closed before throwing; not required to be idempotent, but implementers are strongly encouraged to make it so.
