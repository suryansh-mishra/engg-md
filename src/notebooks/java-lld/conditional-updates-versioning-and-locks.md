---
title: "Conditional updates, versioning and locks"
subtitle: "Make a lost update impossible by writing only if the row is still at the version you read, retry the whole read-modify-write on conflict, and reserve locks and constraints for what a version check cannot express."
description: "Compare-and-set over a version number, with a bounded retry that re-runs the transform on fresh data; blind overwrite shown losing an update; sorted-order row locks that survive opposite transfers; and an atomic no-overlap booking check as the analogue of a unique or exclusion constraint. SQL shapes are labelled illustrations."
readingTime: "15 min"
---

The repository from lesson 11.01 loads an aggregate, changes it and saves it. Two callers doing that at the same moment both read version 1, both compute a new value and both save: the second save silently erases the first. This is the *lost update*, and it is the most common concurrency bug in code that "uses a database". The fix is old and small: make the write conditional on the state you read. If the row has moved on, the write must fail, and the caller decides what to do.

This lesson implements that idea in memory so it can be tested with genuinely competing threads, then places it next to the alternatives (row locks, unique and exclusion constraints) and says what each is for. The store is a simulation of a contract; the SQL in this lesson is labelled illustration and was not executed.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/conditional-updates-versioning-and-locks.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/conditional-updates-versioning-and-locks.svg" width="960" height="540" loading="lazy" alt="Timeline of two writers A and B both reading value 0 at version 1. A compares and sets expected version 1 and wins, producing value 1 at version 2. B tries expected version 1, gets zero rows affected, re-reads value 1 at version 2, and succeeds on attempt 2 producing value 2 at version 3. A lower panel shows the blind overwrite alternative where both write 1 and one increment is lost. Three side panels name row locks with sorted order, unique constraints and no-overlap exclusion as the other tools." /></a>
  <figcaption>Figure 1. Optimistic concurrency: detect the conflict at write time, then redo the whole read-modify-write on fresh data.</figcaption>
</figure>

## The mechanism: compare-and-set on a version

```java
public record Versioned<V>(V value, long version) { }

public Optional<Versioned<V>> compareAndSet(K key, long expectedVersion, V newValue) {
    Versioned<V>[] written = newHolder();
    rows.computeIfPresent(key, (k, current) -> {
        if (current.version() != expectedVersion) return current;       // lost the race
        written[0] = new Versioned<>(newValue, current.version() + 1);
        return written[0];
    });
    return Optional.ofNullable(written[0]);
}
```

`VersionedStore` is the in-memory analogue of an update that carries its expected version in the `WHERE` clause and reports how many rows it changed. Its Javadoc says so, and says it models the contract (one atomic compare-and-set per key) and not a database. `computeIfPresent` on a `ConcurrentHashMap` is atomic per key, which is what makes the check and the write one step. The documentation says the entire method invocation is performed atomically, and that the function should be short and simple because other updates may block meanwhile.[^chm] An empty result means "zero rows affected": the key is missing or the version moved. `createIsRejectedWhenTheKeyExistsLikeAUniqueConstraint` covers the sibling case: `create` uses `putIfAbsent` and throws `DuplicateKeyException`, the analogue of a unique or primary-key violation.

The first test pins the contract: expected version 0 and a missing key both fail, version 1 succeeds and yields `Versioned(11, 2)`, and re-using version 1 fails because it is now stale.

## Illustration, not executed: the SQL shape

```sql
-- Protocol illustration only. No SQL was executed for this lesson.
UPDATE cart
   SET payload = ?, version = version + 1
 WHERE id = ? AND version = ?;
-- rows affected = 1: we won.  rows affected = 0: someone else changed it (or it is gone); re-read and decide.
```

PostgreSQL's documentation describes why this works under its default Read Committed level. An updater that finds its target row already modified by a concurrent transaction waits for that transaction to finish; if it commits, the second updater re-evaluates its `WHERE` condition against the updated row and proceeds only if it still matches.[^iso] With a version in the condition, a stale version no longer matches, so zero rows change. This is the database's documented behaviour, not a result of this lesson's tests. The same page warns that under Repeatable Read applications must be prepared to retry transactions due to serialization failures,[^iso] which is the same retry discipline in another form.

## The retry: redo everything, bounded, explicit failure

```java
for (int attempt = 1; attempt <= maxAttempts; attempt++) {
    Versioned<V> current = store.get(key).orElseThrow(...);
    V next = transform.apply(current.value());          // re-run on fresh data every attempt
    if (store.compareAndSet(key, current.version(), next).isPresent()) return attempt;
}
throw new RetriesExhaustedException(String.valueOf(key), maxAttempts);
```

Three properties matter. The transform is *re-run* on the fresh value after every loss, never patched with the stale one. The loop is bounded, and the budget is checked by the constructor (`maxAttempts` of zero is rejected). Exhaustion is an explicit exception the caller can surface or retry later, not a silent success or an endless spin. There is no sleep or backoff, because the in-memory store has no real contention window; against a remote database you would add jittered backoff, and the systems-track lesson on [retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/) covers budgets. Also note what is *not* retried: a transform with side effects (sending an email) would repeat on every attempt, so keep the transform pure.

## Competing writers, tested

`twoWritersReadingTheSameVersionExactlyOneWinsAndTheLoserRetriesOnFreshData` forces the interleaving with a `CyclicBarrier`: both threads read version 1 before either writes. The result: the counter is 2, the version is 3, and the attempt counts, sorted, are `[1, 2]`: one winner, one retry. A schedule found by luck would not give a deterministic assertion; the barrier does. The test is bounded by timeouts on every wait and `shutdownNow` in `finally`.

`blindOverwriteLosesAnUpdateWhereTheVersionedPathDoesNot` runs the same shape through `unconditionalPut`: both read 0, both write 1, and the final value is 1: two increments, one survived. The method exists *only* so the test can show the hazard, and is labelled that way in its Javadoc.

`manyWritersWithBoundedRetriesNeverLoseAnIncrement` has 8 writers each add 1 three hundred times with a large retry budget; the final value is exactly 2,400 and the version is 2,401. `retryBudgetIsBoundedAndExhaustionIsAnExplicitFailure` has a rival that overwrites the row inside every transform, so each attempt loses: with a budget of 3 the transform runs exactly 3 times and the exception message names 3 conflicting attempts.

A stress test like the 8-writer one is evidence, not proof: it shows the bounded loop and the compare-and-set compose under contention in this JVM, but passing runs cannot rule out a rare interleaving. The deterministic barrier tests carry the actual argument.

## Pessimistic alternative: row locks

`RowLockedBalances` is an analogue of `SELECT ... FOR UPDATE`: a per-key lock held across the read-modify-write, taken in sorted key order, with a timeout so a bug becomes an exception and not a hang. PostgreSQL's documentation says `FOR UPDATE` locks the retrieved rows so other transactions cannot lock, modify or delete them until the current transaction ends, and that a transaction seeking a row lock waits indefinitely for conflicting locks unless a deadlock is detected, so holding transactions open for long is a bad idea.[^locks] The same page names the best defence against deadlock: acquire locks on multiple objects in a consistent order.[^locks] The test `pessimisticRowLocksConserveMoneyAndOppositeTransfersDoNotDeadlockBecauseOfLockOrdering` has two threads run 2,000 opposite transfers (a to b, b to a) simultaneously; starting from 2,000 each so neither thread can run out of funds by getting ahead, the total stays 4,000, a ends at 2,000, and nothing deadlocks because both threads lock `a` before `b`. Without the ordering, opposite transfers are the textbook deadlock. This is an in-process stand-in: a real row lock lives in the database and is released when its transaction ends, even if the client crashes, which a `ReentrantLock` is not.

## Constraints: the last line of defence

Some invariants span rows, so a version on one row cannot guard them. "No two bookings of the same room overlap" is one. `NoOverlapBookings` makes the check and the insert a single atomic step (synchronized), the analogue of an exclusion constraint, with half-open intervals so touching bookings do not conflict. PostgreSQL's range-type documentation says a unique constraint is usually unsuitable for range types and that an exclusion constraint is more appropriate, giving the non-overlapping reservation example with `EXCLUDE USING GIST (during WITH &&)` and the resulting error for a conflicting row.[^range]

```sql
-- Illustration only; not executed here. Shape of the database-level guarantee.
CREATE TABLE booking (
  room   text,
  during tsrange,
  EXCLUDE USING GIST (room WITH =, during WITH &&)   -- scalar equality part needs the btree_gist extension
);
```

The test launches 8 contenders for overlapping slots of one room behind a barrier and asserts exactly one winner and one stored booking; then it checks that adjacent half-open slots and other rooms are independent. A separate "is it free?" query followed by an insert would race, which is the reason the check belongs inside the same atomic operation, in process or in the database. Similarly, PostgreSQL's `INSERT ... ON CONFLICT` provides an alternative action to raising a unique or exclusion violation,[^insert] which is the database form of "create if absent" that `putIfAbsent` models.

## Choosing

| Tool | Detects or prevents | Cost | Use when |
| --- | --- | --- | --- |
| Version check plus retry | Lost update on one row | Wasted work on conflict; retry policy needed | Low or moderate contention, pure transform |
| Row lock | Concurrent modification of locked rows | Blocking; deadlock risk; held across the work | High contention, short critical section, or no retry possible |
| Unique constraint | Duplicate keys | Violation handling | Identity and idempotency keys |
| Exclusion constraint | Overlap across rows | Index and extension support | Scheduling and allocation invariants |
| In-JVM lock only | Races inside one process | Useless across instances | Protecting in-memory state |

When *not* to use optimistic retries: when conflicts are frequent enough that most attempts fail (a hot counter), when the transform has external effects, or when the caller cannot tolerate the latency of repeated attempts. A conditional update also protects only what the condition names; a version on the cart row says nothing about a stock row in another table.

## Exercise

Give `RetryingUpdater` a jittered delay between attempts, injected so tests need no real sleep.

1. Accept a `Backoff` interface returning a delay for each attempt; the production version adds random jitter, the test version records calls.
2. Test that a lost race calls the backoff and a first-try success does not.
3. Show the 8-writer test still gives 2,400.
4. State why the transform must stay free of side effects.

**Acceptance criteria:** no `Thread.sleep` in tests; the attempt limit remains enforced; exhaustion still throws `RetriesExhaustedException`.

<details class="knowledge-check">
<summary>How does a version check prevent a lost update, and what must the retry do?</summary>

The write carries the version it read and succeeds only if the row is still at that version; otherwise zero rows change and the caller knows another writer got there first. Two writers that read version 1 cannot both succeed: one produces version 2, the other fails, re-reads and re-runs the whole transform on the fresh value, ending with both increments applied at version 3. The retry must be bounded, must redo the computation (never patch stale data), and must end in an explicit failure when the budget runs out. A blind overwrite has no such check and loses an update.

For the exercise: inject the backoff so tests can assert it was called without sleeping, keep the transform free of side effects since it may run many times, and keep the attempt cap.

</details>

**Takeaway:** guard read-modify-write with a conditional write, retry the whole operation a bounded number of times, use ordered row locks where contention makes retries wasteful, and let database constraints guard invariants that span rows.

Evidence: [VersionedStore.java](/examples/java-lld/src/main/java/lld/m11/conditionalupdatesversioningandlocks/VersionedStore.java), [RetryingUpdater.java](/examples/java-lld/src/main/java/lld/m11/conditionalupdatesversioningandlocks/RetryingUpdater.java), [RowLockedBalances.java](/examples/java-lld/src/main/java/lld/m11/conditionalupdatesversioningandlocks/RowLockedBalances.java), [NoOverlapBookings.java](/examples/java-lld/src/main/java/lld/m11/conditionalupdatesversioningandlocks/NoOverlapBookings.java), [CompetingWritersTest.java](/examples/java-lld/src/test/java/lld/m11/conditionalupdatesversioningandlocks/CompetingWritersTest.java). Run `mvn -Dtest='lld.m11.conditionalupdatesversioningandlocks.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 253 test executions, 0 failures; each of the five concurrent scenarios runs 50 times. Repetition does not establish correctness for every possible schedule. SQL shown is illustration; no database ran. Related: [isolation and anomalies](/system/learn/isolation-and-anomalies/), [locks and deadlocks](/system/learn/locks-and-deadlocks/).

## References

[^chm]: Oracle, [ConcurrentHashMap (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html): `computeIfPresent` and related methods perform the whole invocation atomically; the function should be short and simple because other updates may block meanwhile.
[^iso]: PostgreSQL 18 documentation, [13.2. Transaction Isolation](https://www.postgresql.org/docs/18/transaction-iso.html): under Read Committed a second updater waits for the first and then re-evaluates its `WHERE` condition on the updated row; Repeatable Read applications must be prepared to retry on serialization failures.
[^locks]: PostgreSQL 18 documentation, [13.3. Explicit Locking](https://www.postgresql.org/docs/18/explicit-locking.html): `FOR UPDATE` row locks last until the transaction ends; waits are indefinite unless a deadlock is detected; acquire locks on multiple objects in a consistent order.
[^range]: PostgreSQL 18 documentation, [8.17. Range Types](https://www.postgresql.org/docs/18/rangetypes.html): exclusion constraints, not unique constraints, for non-overlapping ranges, with the reservation example.
[^insert]: PostgreSQL 18 documentation, [INSERT](https://www.postgresql.org/docs/18/sql-insert.html): `ON CONFLICT` specifies an alternative action to raising a unique or exclusion constraint violation.
