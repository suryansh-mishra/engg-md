---
title: "Race conditions: check-then-act and read-modify-write"
subtitle: "Locking every access does not make a multi-step decision correct. The two shapes that go wrong are check-then-act and read-modify-write, and both are cured by making the whole step one critical section."
description: "Separate a data race from a race condition using the JLS definition, break an inventory and a counter with every access synchronized, force the bad interleaving deterministically, and fix both by widening the critical section."
readingTime: "13 min"
---

"Race" names two different defects. A **data race** is a memory-model defect: two threads touch the same variable, at least one writes, and nothing orders them. A **race condition** is a logic defect: the program's result depends on how steps from different threads interleave, and some interleavings break an invariant. This lesson is about the second kind, because it survives the usual cure for the first. You can put every field access under a lock, have no data race at all, and still sell the same stock twice.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/race-conditions-check-then-act-and-read-modify-write.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/race-conditions-check-then-act-and-read-modify-write.svg" width="960" height="540" loading="lazy" alt="Two lanes for threads A and B reserving 80 units from a stock of 100. In the broken version each lane holds a lock for the check, releases it, and later holds it again for the update, so both checks see 100 and the stock ends at negative 60. In the fixed version the check and update share one lock hold, so the second thread sees 20 and is refused. A side table lists which defects each version has." /></a>
  <figcaption>Figure 1. Same lock, same fields. The broken reservation splits one decision into two critical sections; the fixed one keeps the decision whole.</figcaption>
</figure>

## Two defects, two definitions

The language specification defines the first one precisely: "when a program contains two conflicting accesses that are not ordered by a happens-before relationship, it is said to contain a data race", where two accesses are conflicting "if at least one of the accesses is a write".[^jls-race] It then says something that surprises people who know C: data races do not make Java undefined. Operations such as array-length reads, checked casts and virtual calls "are not directly affected by data races. Therefore, a data race cannot cause incorrect behavior such as returning the wrong length for an array."[^jls-race] A racy Java read still returns *some* value that was written, which is a weaker promise than "the latest value", but far from C's undefined behavior. The [memory-model lesson](/java-lld/the-java-memory-model-in-practice/) develops exactly which values it may return.

The second sentence you need comes from the section on sequential consistency: "Sequential consistency and/or freedom from data races still allows errors arising from groups of operations that need to be perceived atomically and are not."[^jls-sc] That is the definition of a race condition in this lesson: an **atomicity** failure, not a visibility failure. The [OS lesson on data races and happens-before](/os/data-races-and-happens-before/) makes the same split for C and POSIX.

| | Data race | Race condition |
| --- | --- | --- |
| What is wrong | Conflicting accesses unordered by happens-before | A group of steps that must act as one is interleaved |
| Fixed by | Establishing an ordering edge (lock, volatile, join) | Making the group one atomic step |
| Survives locking every access? | No, locking orders the accesses | Yes |
| Detected by | Reasoning about happens-before, race detectors | Reasoning about invariants; forced interleavings |

## Check-then-act

An **invariant** is a statement that must be true whenever no thread is inside the code that maintains it. For an inventory it is `0 ≤ available ≤ initial`. `BrokenInventory` keeps every access to `available` under the object's monitor, and still breaks that invariant:

```java
private synchronized int available() { return available; }
private synchronized void take(int quantity) { available -= quantity; }

public boolean reserve(int quantity) {
    if (available() >= quantity) {
        betweenCheckAndAct.run();
        take(quantity);
        return true;
    }
    return false;
}
```

Each helper is a critical section, because `synchronized` makes only one thread at a time hold the monitor and orders consecutive holders.[^jls-monitor][^jls-sync] But `reserve` is not one section. Between `available()` returning and `take()` starting, no lock is held, so another thread can run its own check. The trace with a stock of 100 and two requests for 80:

1. Thread A calls `available()`, sees 100, and releases the monitor.
2. Thread B calls `available()`, sees 100, and releases the monitor.
3. A calls `take(80)`: stock is 20. B calls `take(80)`: stock is -60.
4. Both calls returned `true`; the invariant is broken, with no data race anywhere.

The hook, `betweenCheckAndAct`, is how the test avoids hoping. It is a `Runnable` that production code would leave as a no-op; the test passes one that waits on a two-party `CyclicBarrier`, so neither thread can act until both have checked:

```java
CyclicBarrier bothChecked = new CyclicBarrier(2);
BrokenInventory inventory = new BrokenInventory(100, rendezvous(bothChecked));
List<Boolean> results = runBoth(() -> inventory.reserve(80) ? 1 : 0,
                                () -> inventory.reserve(80) ? 1 : 0);
assertEquals(List.of(true, true), results);
assertEquals(-60, inventory.remaining());
```

The barrier wait has a five-second limit and fails loudly instead of hanging. Because the schedule is forced, the test is deterministic: it carries `@RepeatedTest(50)`, so the 50 repetitions all run inside one Maven execution, and each one must produce the broken result.

The fix, in `Inventory`, makes the check and the act one critical section:

```java
public synchronized boolean reserve(int quantity) {
    requirePositive(quantity);
    if (available < quantity) {
        return false;
    }
    available -= quantity;
    return true;
}
```

Now the same two requests can only be ordered one way or the other: the second to enter sees 20 and returns `false`. `fixedReserveAcceptsExactlyOneOfTwoCompetingRequests` asserts exactly one winner and 20 remaining. That test cannot force a bad schedule, because there is no gap to force; it checks that *every* schedule it happens to run is correct, which is evidence rather than proof, and the argument that it holds in general is the monitor's mutual exclusion.

## Read-modify-write

The same defect appears when the "check" is a read and the "act" is a write computed from it. `SplitLockCounter` builds an increment from a synchronized getter and a synchronized setter:

```java
public void increment() {
    int observed = get();
    betweenReadAndWrite.run();
    set(observed + 1);
}
```

Each call is atomic; the sequence is not. With both threads reading 0 before either writes, both set 1, and the counter ends at 1 instead of 2. `SafeCounter.incrementAndGet` is the repair: `value++` and the read of the result sit inside one synchronized method. The test `safeCounterCountsEveryIncrementFromManyThreads` runs four threads of 5,000 increments each and expects exactly 20,000. Notice what that test is: a stress run, not a forced interleaving. It would also have passed against a counter that loses an update once in a hundred million schedules; its value is as a regression check on the fixed class, never as the evidence that the broken one is broken.

## Design lessons from the failure

- **Expose operations, not primitives.** A class that offers `get` and `set` hands its callers the two halves of a compound action and invites them to build the race on top. `Inventory` exposes `reserve` and `release`, so the unit of atomicity is the unit of meaning.
- **The lock must be the same one.** Mutual exclusion exists between holders of the *same* monitor. Two synchronized methods on different objects, or a synchronized method and a read through an unguarded field, are not ordered by this mechanism.
- **Read the guard as part of the invariant.** `Inventory.available()` is synchronized too. An unsynchronized getter could return a stale value, which is a data race as defined above, even though the writes are protected.
- **The invariant can span more than one field or object.** Moving stock between two inventories needs one lock that covers both; locking each alone is the same split-section mistake. That case, and the lock ordering it forces, is the subject of the [locks lesson](/java-lld/locks-conditions-and-lock-ordering/).
- **Across processes the same shape reappears**, and a Java lock cannot help there. A uniqueness constraint or conditional update in a database plays the role of the single critical section; see [locks and deadlocks](/system/learn/locks-and-deadlocks/) and [transaction boundaries](/system/learn/transaction-boundaries/).

## Choosing how to make the step atomic

| Approach | Good when | Cost |
| --- | --- | --- |
| One lock around check and act (`synchronized`) | The invariant covers several fields; the step is short | Every caller of that object serializes; callbacks under the lock are dangerous |
| Atomic variable with compare-and-set | The state is one value or one immutable snapshot | Retry loops, and care about repeated or expensive computation; see [atomics](/java-lld/atomics-cas-and-retry-loops/) |
| Confine the state to one thread | A single owner can queue the requests | The handoff needs its own safe publication |
| Database constraint or conditional write | State outlives one JVM or spans processes | Not a substitute for in-process correctness |

## Exercise

Add `boolean reserveBoth(int first, int second)` to `Inventory` that either takes both quantities or takes nothing. Acceptance criteria: the invariant `0 ≤ available ≤ initial` holds under any interleaving; a request whose total exceeds the stock changes nothing; invalid (zero or negative) quantities throw before any change; write a forced-interleaving test against a deliberately split version of your method that fails it, and a test that the real one passes.

<details class="knowledge-check">
<summary>How would you implement <code>reserveBoth</code>, and why is calling <code>reserve(first)</code> then <code>reserve(second)</code> wrong even though each call is atomic?</summary>

Implement it as a single `synchronized` method: validate both quantities, then check `available >= first + second` (guarding against `int` overflow with `Math.addExact` or by comparing `first > available - second` after validation), and only then subtract both. The composition of two atomic calls is a compound action. Another thread can run between them, and if the second reserve fails you have taken the first quantity and must undo it with `release`, which another thread may observe in the meantime, so a caller can see stock that was never really available. For the test, build a split variant whose hook sits between the two `reserve` calls, rendezvous two callers there, and assert the broken outcome (for example a request that returned `false` having briefly consumed stock). Then assert exactly one of two competing `reserveBoth(60, 30)` calls on stock 100 succeeds and available is 10.

</details>

**Takeaway:** a lock around each access orders the accesses but does not make a decision atomic. Find the invariant, find every step that must not be interleaved, and put those steps in one critical section; then force the bad schedule in a test so the failure is demonstrated rather than hoped for.

Evidence: [Inventory.java](/examples/java-lld/src/main/java/lld/m08/raceconditionscheckthenactandreadmodifywrite/Inventory.java), [SafeCounter.java](/examples/java-lld/src/main/java/lld/m08/raceconditionscheckthenactandreadmodifywrite/SafeCounter.java), and the broken [BrokenInventory.java](/examples/java-lld/src/main/java/lld/m08/raceconditionscheckthenactandreadmodifywrite/demo/BrokenInventory.java) and [SplitLockCounter.java](/examples/java-lld/src/main/java/lld/m08/raceconditionscheckthenactandreadmodifywrite/demo/SplitLockCounter.java). Run `mvn -Dtest='lld.m08.raceconditionscheckthenactandreadmodifywrite.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 152 tests, 0 failures; three of the tests are `@RepeatedTest(50)`.

## References

[^jls-race]: Java Language Specification, Java SE 21, [§17.4.1 Shared Variables](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.1) (definition of conflicting accesses) and [§17.4.5 Happens-before Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5) (definition of a data race; "a data race cannot cause incorrect behavior such as returning the wrong length for an array"; the happens-before consistency rule that limits which write a read may see).
[^jls-sc]: Java Language Specification, Java SE 21, [§17.4.3 Programs and Program Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.3): "Sequential consistency and/or freedom from data races still allows errors arising from groups of operations that need to be perceived atomically and are not."
[^jls-monitor]: Java Language Specification, Java SE 21, [§17.1 Synchronization](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.1): each object has a monitor; only one thread at a time may hold a lock on it; other threads attempting to lock it block.
[^jls-sync]: Java Language Specification, Java SE 21, [§17.4.4 Synchronization Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.4): an unlock on a monitor synchronizes-with all subsequent locks on that same monitor.
