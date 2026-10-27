---
title: "Failure atomicity and exception guarantees"
subtitle: "Say what state an object is in after a method throws: validate before mutating, build the next state on a copy and publish it once, and do not mistake two separately locked steps for a transaction."
description: "Compare three transfer implementations under injected failure: mutate-in-place loses money, copy-then-commit keeps the old state, and per-account locks let an observer see money in flight, with the basic, strong and no-throw guarantee levels."
readingTime: "14 min"
---

When a method throws, the caller needs to know what is true afterwards. Did anything change? Is the object still usable? **Exception safety** is the name for the contract that answers those questions. Wikipedia's summary of the vocabulary, borrowed from C++ library design but applicable in any language with exceptions, lists four levels: the no-throw guarantee, where the operation always succeeds; strong safety, also called commit-or-rollback, where a failed operation has no side effects; basic safety, where a failed operation may leave changes but every invariant still holds; and no safety, where nothing is promised.[^wiki] This lesson implements the middle two, shows the first and last failing in a test, and then separates failure atomicity from a property that is easy to confuse with it: thread safety.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/failure-atomicity-and-exception-guarantees.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/failure-atomicity-and-exception-guarantees.svg" width="960" height="540" loading="lazy" alt="Three timelines of a 30-unit transfer with a failure injected between debit and credit: in-place mutation ends with a total of 120, copy-then-commit ends with the original 150, and two separately locked steps let an observer read 120 mid-transfer before reaching 150." /></a>
  <figcaption>Figure 1. The same injected failure on three designs: in-place mutation loses 30 units, copy-then-commit leaves the published state untouched, and per-account locks are race-free yet expose the middle of the transfer.</figcaption>
</figure>

## The three implementations

The example transfers money between named accounts held as whole minor units, and the invariant is that the total never changes. All three classes implement `Bank` and share a validation helper, `TransferRules.check`, which runs before anything is modified: it rejects nulls, non-positive amounts, equal source and target, unknown accounts, insufficient funds, and (using `Math.addExact`, which throws an exception when the result overflows a `long`[^math]) a credit that would overflow the target.

```java
static void check(Map<String, Long> balances, String from, String to, long amount) {
    Objects.requireNonNull(from, "from");
    Objects.requireNonNull(to, "to");
    if (amount <= 0) {
        throw new IllegalArgumentException("amount must be > 0 but was " + amount);
    }
    // ... same-account, unknown-account and insufficient-funds checks ...
    Math.addExact(target, amount);
}
```

Running the overflow check up front is the first practical rule: do every check that can fail before the first write. The test `overflowOnTheCreditSideIsCaughtBeforeTheDebit` gives account `b` a balance of `Long.MAX_VALUE`, tries to move one unit, and asserts the `ArithmeticException` arrives while `a` still holds 10.

**Mutate in place** is the naive version, kept only to show damage:

```java
balances.put(from, balances.get(from) - amount);
fault.at("after-debit");
balances.put(to, balances.get(to) + amount);
```

`Fault` is a seam: production code announces a named point and a test decides whether that point throws. With the injected failure at `after-debit`, `alice` ends at 70, `bob` stays at 50, and `total()` is 120. Thirty units vanished. This class makes no guarantee, and the assertion `assertEquals(120, bank.total())` documents that on purpose.

**Copy-then-commit** gets the strong guarantee by building the next state privately and publishing it with one reference assignment:

```java
public synchronized void transfer(String from, String to, long amount) {
    TransferRules.check(published, from, to, amount);
    Map<String, Long> next = new TreeMap<>(published);
    next.put(from, next.get(from) - amount);
    fault.at("after-debit");
    next.put(to, next.get(to) + amount);
    fault.at("before-commit");
    published = Map.copyOf(next);
}
```

Every mutation touches only `next`. If anything throws, the assignment on the last line never runs, so `published` is exactly what it was. `Map.copyOf` returns an unmodifiable map with the entries of its argument,[^mapcopy] so even a reader holding an earlier snapshot cannot see later edits. The test `copyThenCommitLeavesPublishedStateUntouchedAtEveryFailurePoint` fails the operation at each announced point and asserts that the snapshot equals the opening state. This is the copy-and-swap idea Wikipedia names as the usual route to strong safety, at the price of extra copying.[^wiki]

## Basic versus strong, on a batch

Strong is not free, and it is not always the right promise. Consider a batch of three transfers of 40 units from an account holding 100. `transferInOrderStoppingAtFirstFailure` applies them one after another through the single-transfer method. The third fails for insufficient funds, but the first two have already committed. The invariant (total 150) holds, and the state is valid, yet it differs from the original: that is the basic guarantee. `transferAllOrNothing` instead applies all three to a working copy, validates each step against the copy, and publishes once; when the third step fails the original state is intact, which is the strong guarantee. Which one to offer is a product decision. A bulk import that should skip bad rows wants the basic guarantee and a report of what failed; a payment run that must be all-or-nothing wants strong. The important part is that the Javadoc says which, so callers do not guess.

## Locks do not give you failure atomicity

The third class, `PerAccountLockBank`, is the instructive mistake. It gives each account its own `ReentrantLock`, and both `debit` and `credit` acquire the account's lock, update, and release in a `finally`. Every individual read and write is properly synchronized; there is no data race. Yet the transfer is two independent critical sections with a gap between them, and the gap is observable.

The test `individuallySynchronizedStepsLetAnObserverSeeMoneyInFlight` makes that concrete without any sleeping. A fault hook at `between-debit-and-credit` counts down a latch and then waits on a second latch. The test thread waits for the first, calls `bank.total()` and sees 120, then releases the transfer and sees 150 afterwards. Each account was read consistently, and the pair was never consistent at that moment. A lock protects an invariant only if every operation that touches the invariant holds the same lock for the whole time the invariant is broken. Two locks for two steps means the invariant is broken between the locks. If the second step then throws, nothing restores the first, which is the loss from the first class, now with thread-safe code.

Compare `copyThenCommitNeverExposesTheMiddleToAnObserver`. The transfer holds the bank's monitor from validation until the reference assignment, so a reader that calls `total()` in the middle blocks until the commit and then sees 150. Be precise about what gave which property. The copy and the single assignment give failure atomicity: an exception leaves the old state. The monitor gives isolation from other threads: nobody reads in the middle. You need both ideas, and neither implies the other; the `/os/` lesson on [data races and happens-before](/os/data-races-and-happens-before/) covers why the monitor's guarantees apply only to code that uses the same monitor.

## What this still does not cover

The strong guarantee here holds inside one JVM for one object. A crash after `published` is assigned loses it anyway, since the map lives in memory. A second system, such as a notification service or another database, is not part of the copy at all. The later M11 lesson [in-process atomicity versus database transactions](/java-lld/in-process-atomicity-versus-database-transactions/) takes this boundary apart row by row. The approach also assumes the state is small enough to copy; for large structures you would use persistent data structures, an undo log, or a transactional store, each with its own cost.

Two further edge cases matter. Exceptions thrown by `fault.at` here are unchecked, standing in for any runtime failure; if a step could fail with a checked exception, the same copy-then-commit structure applies and the `throws` clause just joins the contract. And `finally` blocks are the tool for resource cleanup (unlocking, closing), not for undoing business state, because rollback logic written in `finally` runs on success too.

| Guarantee | Failed call leaves | Cost | Use when |
| --- | --- | --- | --- |
| No-throw | Nothing to leave; it never fails | Hard to achieve; limits the operation | Cleanup, `close`, simple accessors |
| Strong | The original state | Extra copy or undo log | Business operations that must be all-or-nothing |
| Basic | A valid, possibly different state | Callers must tolerate partial progress | Bulk operations that report partial results |
| None | Anything, including broken invariants | None | Never as a published contract |

## Exercise

Implement `Inventory.moveStock(from, to, quantity)` across two warehouses with an injected failure seam.

1. Write the validation checks (unknown warehouse, quantity not positive, insufficient stock, overflow) so that all of them run before any mutation.
2. Implement it with copy-then-commit and add a `Fault` seam with at least two named points.
3. Write a test that fails each point and asserts the snapshot equals the original.
4. Write a deliberately broken in-place version and a test that asserts the lost stock, so you can see what the strong version prevents.

**Acceptance criteria:** the strong version's failure test passes at every announced point; the broken version's test asserts the documented damage; the Javadoc names the guarantee level; and no test uses `Thread.sleep`.

<details class="knowledge-check">
<summary>Why does per-account locking not give a transfer failure atomicity, and what does copy-then-commit add?</summary>

Locking each account around its own update makes every read and write race-free, but the debit and the credit are separate critical sections. Another thread can run between them and see money in flight, and an exception between them leaves the debit applied with nothing to undo it. Copy-then-commit does all mutations on a private copy and publishes the result with one assignment, so a failure leaves the previous published state; holding one monitor for the whole transfer additionally keeps readers out of the middle.

For the exercise: validate everything first, mutate only the copy, publish once, and have the test fail each seam point to prove the snapshot equals the original.

</details>

**Takeaway:** state the guarantee level in the Javadoc, run every check that can fail before the first write, publish new state with a single assignment when you need strong safety, and never treat two separately synchronized steps as one atomic operation.

Evidence: [Bank.java](/examples/java-lld/src/main/java/lld/m06/failureatomicityandexceptionguarantees/Bank.java), [MutateInPlaceBank.java](/examples/java-lld/src/main/java/lld/m06/failureatomicityandexceptionguarantees/MutateInPlaceBank.java), [CopyThenCommitBank.java](/examples/java-lld/src/main/java/lld/m06/failureatomicityandexceptionguarantees/CopyThenCommitBank.java), [PerAccountLockBank.java](/examples/java-lld/src/main/java/lld/m06/failureatomicityandexceptionguarantees/PerAccountLockBank.java), [TransferRules.java](/examples/java-lld/src/main/java/lld/m06/failureatomicityandexceptionguarantees/TransferRules.java), [Fault.java](/examples/java-lld/src/main/java/lld/m06/failureatomicityandexceptionguarantees/Fault.java), [ExceptionGuaranteeTest.java](/examples/java-lld/src/test/java/lld/m06/failureatomicityandexceptionguarantees/ExceptionGuaranteeTest.java). Run `mvn -Dtest='lld.m06.failureatomicityandexceptionguarantees.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 9 tests, 0 failures. Related: [errors and retry contracts](/system/learn/errors-and-retry-contracts/), [transaction boundaries](/system/learn/transaction-boundaries/).

## References

[^wiki]: Wikipedia, [Exception safety](https://en.wikipedia.org/wiki/Exception_safety) (secondary source): no-throw, strong (commit or rollback), basic and no exception safety levels; the copy-and-swap idiom for strong safety; higher levels can cost extra copying.
[^math]: Oracle, [`java.lang.Math.addExact(long, long)` (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html): returns the sum of its arguments, throwing an exception if the result overflows a long.
[^mapcopy]: Oracle, [`java.util.Map.copyOf` (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.html): returns an unmodifiable Map containing the entries of the given Map.
