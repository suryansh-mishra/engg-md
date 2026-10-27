---
title: "In-process atomicity versus database transactions"
subtitle: "A lock gives mutual exclusion inside one JVM; a database commit gives all-or-nothing and durability inside one database; neither extends to a second system, and a simulated store is not a database."
description: "Six scenarios, each with a test, that name exactly who guarantees what: a lock stops lost updates but cannot roll back or survive a crash, a simulated transactional store models invisible-until-commit and all-at-once visibility, two locked systems expose the middle of a transfer, and a failed notification cannot undo a commit."
readingTime: "14 min"
---

"It's synchronized, so it's atomic" is one of the most expensive sentences in backend code. It is true of one property, mutual exclusion among threads that use the same lock in the same JVM, and false of the others people silently assume: that a failure half-way undoes the earlier steps, that a crash loses nothing, and that a second system sees the change at the same instant or not at all. This lesson separates those properties and attaches each to the mechanism that actually provides it, using six small scenarios that each have an executed test.

One caveat governs everything below. The "database" in these tests, `SimulatedDatabase`, is a Java object that models three promises and nothing else. It is not PostgreSQL, it has no disk, no isolation levels and no lock manager, and no SQL runs anywhere in this lesson. Its job is to make the *contract* of a transactional store concrete so that we can contrast it with a lock. What a real database guarantees comes from its documentation, which I cite as the authority.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/in-process-atomicity-versus-database-transactions.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/in-process-atomicity-versus-database-transactions.svg" width="960" height="540" loading="lazy" alt="Three concentric scopes. Innermost: a lock in one JVM, giving mutual exclusion only. Middle: a database commit, giving all-or-nothing, invisible until commit, and durability after acknowledgement. Outermost: a second system such as a notification service, covered by neither. A six-row grid lists the scenarios: exact counters under a lock, no rollback on a thrown exception, lock state lost on restart while committed state survives, two locked banks showing 120 mid-transfer, notifier failure after commit not undoing it, and all-or-nothing visibility versus half-visible per-key updates." /></a>
  <figcaption>Figure 1. Each mechanism has a scope. Problems appear at the boundaries, where one scope's guarantee is assumed to cover the next.</figcaption>
</figure>

## What the database documentation actually promises

The PostgreSQL tutorial says the essential point of a transaction is that it bundles multiple steps into a single, all-or-nothing operation; intermediate states are not visible to other concurrent transactions, and if a failure prevents completion, none of the steps affect the database.[^tx] It continues that a transaction is atomic: from the point of view of other transactions it either happens completely or not at all, and that updates made so far by an open transaction are invisible to others until it completes, "whereupon all the updates become visible simultaneously".[^tx] It also notes that you can end with `ROLLBACK` instead of `COMMIT` and all updates so far are cancelled.[^tx]

Durability is a separate promise with a separate mechanism. PostgreSQL's reliability documentation states the goal that all data recorded by a committed transaction be stored in a nonvolatile area safe from power loss, operating system failure and hardware failure, and then spends several paragraphs on the layers of caching (operating system buffer cache, controller caches, drive caches) that can defeat it if misconfigured.[^walrel] Write-ahead logging is the mechanism: changes to data files must be written only after WAL records describing them have been flushed to permanent storage, so that after a crash the database can be recovered by redoing changes from the log.[^wal] Durability is therefore a property of the storage configuration as well as the software, and a lock has no counterpart for it.

## The two in-memory models

`LockedAccounts` is balances in the memory of one JVM, guarded by one `ReentrantLock`. Its Javadoc lists what that does and does not give: mutual exclusion among threads that use this lock, so compound updates do not interleave; no rollback when an update throws half-way; no survival of a process crash; no effect on any other lock domain or system.

```java
public void transfer(String from, String to, long amount) {
    lock.lock();
    try {
        balances.merge(from, -amount, Math::addExact);
        hook.at("after-debit");              // tests can throw here
        balances.merge(to, amount, Math::addExact);
    } finally { lock.unlock(); }
}
```

`SimulatedDatabase` models the three promises named in its Javadoc: a transaction's writes are invisible until commit; commit publishes all of them at once, so readers see none or all; and committed state survives the loss of any client, because it lives in an object that stands in for durable storage. It does not model disks, isolation levels, locks or deadlocks. A `Tx` stages writes privately; `commit` applies them under the instance's monitor; dropping a `Tx` reference without committing is how a test simulates a client crash.

## Six scenarios

| # | Scenario | Test result | Who guarantees what |
| --- | --- | --- | --- |
| 1 | 8 threads each deposit 1, 2,000 times, under one lock | balance is exactly 100 + 16,000 | The **lock** guarantees no lost update |
| 2 | Transfer throws between debit and credit | alice is 70 and the total is 120 | The lock releases in `finally` but gives **no rollback** |
| 3 | Process restarts | lock-guarded state is back at 100; committed state in the simulated store survives; an uncommitted write is gone | Only **durable committed state** survives; locks and memory do not |
| 4 | Two separately locked "banks", a transfer between them paused midway | an observer sees a total of 120, then 150 | Each lock is fine; **no one** guarantees the pair |
| 5 | Commit succeeds, then a notification call throws | the commit stands, one notification attempt | The **commit** is not undone by a later failure elsewhere |
| 6 | Reader during a commit versus readers of per-key updates | the reader sees all of the commit; a `ConcurrentHashMap` pair shows alice 70 and bob 50 | **Transaction** gives all-or-nothing visibility; per-key atomicity does not |

### 1. What the lock does give

Eight threads deposit 2,000 times each and the result is exactly 16,100. Without the lock, `merge` on a plain `HashMap` is not safe for concurrent use; with it, no update is lost. The test is bounded: a fixed pool, five-second `get` timeouts and `shutdownNow` in `finally`. That is the lock's entire promise, and it is a real one; the OS track's [mutexes, spinlocks and futexes](/os/mutexes-spinlocks-and-futexes/) lesson explains how it is built.

### 2. The lock is not failure atomicity

`LockedAccounts` runs a debit, reaches a hook, and the test makes the hook throw. The `finally` block releases the lock, as it should, but the debit has been applied and the credit never runs: alice is at 70, the total is 120, and 30 units have vanished. Holding a lock across both steps means nobody *else* observes the intermediate state through this lock; it does not mean the intermediate state is undone. To get rollback you must either write the compensating logic yourself (see [failure atomicity and exception guarantees](/java-lld/failure-atomicity-and-exception-guarantees/)) or delegate to a store whose transaction does it. Two individually synchronized updates are not a transaction.

### 3. Restart: what survives

`process1` transfers 30 and is dropped; `process2` is built from the same opening state and sees alice at 100, since the transfer left no trace anywhere. With the simulated store, a client writes in a transaction and "crashes" before commit: the snapshot is unchanged, because uncommitted writes were never visible. In the other case the client commits and *then* crashes: the committed state remains. The ordering is the entire lesson. Surviving a crash is a property of data that has been committed to something that outlives the process, and the acknowledgement of the commit is the point after which the client may rely on it. In real PostgreSQL that is the WAL flush described above, not a Java lock.

### 4. Two systems, two locks

Two `LockedAccounts` instances stand for two independent systems. A transfer debits one, pauses, then credits the other. While it is paused, an observer sums both and sees 120; after it resumes, 150. Each lock behaved perfectly. The *pair* had no owner, so the intermediate state was observable, and a crash in the pause would have lost 30 for good. This is the structural reason cross-service flows need an explicit design (idempotent steps, recovery and compensation, covered in [crash recovery and partial failure](/java-lld/crash-recovery-and-partial-failure-in-lld/) and in the systems track on [sagas and compensation](/system/learn/sagas-and-compensation/)) instead of more locking.

### 5. A later failure elsewhere does not undo the commit

A transaction commits; then a notifier, a second system, throws. The database state still shows the committed result, and the notification was attempted once; whether that notification arrived is the caller's problem. A commit cannot be un-committed by an exception in code that runs after it.

### 6. Visibility: all of a commit, or half of a per-key update

While a commit is paused mid-way (a hook inside `applyAtomically`), a reader calls `snapshot()` and blocks on the monitor; after the resume it sees the complete commit. The simulation gets that by synchronizing commit and snapshot on one monitor, which implements the *promise* and says nothing about how PostgreSQL does it. For contrast, a `ConcurrentHashMap` updated key by key shows `alice=70, bob=50` while the second put is pending. Each `put` is atomic on its own, and nothing makes the pair atomic. The class's own documentation says aggregate operations are not necessarily atomic with respect to the map as a whole.[^chm] Per-key atomicity is not multi-key atomicity.

## Two more cases the table does not simulate

Two *instances* of a service sharing one database, and *retry after a timeout*, both belong in this table in a design review, with an honest "not simulated here" next to them. Two instances means a JVM lock covers neither, so a shared invariant needs a database constraint, a conditional update or a database lock, which is lesson 11.03 on [conditional updates, versioning and locks](/java-lld/conditional-updates-versioning-and-locks/). A retry after a timeout means the first attempt's outcome is *unknown*: it may have committed, so a retry needs an idempotency key (lesson 11.04). The systems-track lesson on [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) covers the general problem.

## Illustration, not executed: the SQL shape of scenario 2

```sql
-- Illustration of the protocol shape only; no SQL was run for this lesson.
BEGIN;
UPDATE account SET balance = balance - 30 WHERE id = 'alice';
UPDATE account SET balance = balance + 30 WHERE id = 'bob';
COMMIT;   -- or ROLLBACK, after which neither update is visible
```

If the process dies between the two updates, the database discards the uncommitted transaction; the debit never becomes visible. That is the documented behaviour of a transaction, not a result produced by this lesson's tests. Whether the commit itself is durable depends on the storage configuration the reliability chapter discusses.

## Limits and trade-offs

| Mechanism | Gives | Does not give |
| --- | --- | --- |
| In-JVM lock | Mutual exclusion among its users | Rollback, durability, cross-JVM or cross-system effect |
| `ConcurrentHashMap` | Per-key atomicity and safe publication | Multi-key atomicity |
| Database transaction | All-or-nothing, invisible-until-commit, durability on commit | Anything outside that database |
| Notification after commit | Best-effort side effect | Atomicity with the commit |

This lesson's simulation deliberately omits isolation levels. Real databases offer several, with different anomalies and costs, and picking one is a design decision; see the systems-track [isolation and anomalies](/system/learn/isolation-and-anomalies/). Locks remain right for in-memory invariants; the point is to name the guarantee you need and check the mechanism provides it.

## Exercise

Extend `LockedAccounts.transfer` so that a failure after the debit restores it.

1. Implement rollback in a `catch`, then show the scenario 2 test passes with the total back to 150.
2. Add a second failure point inside the rollback itself and decide what the method should do.
3. Write down what still cannot be fixed: a crash between debit and rollback, and a second JVM.
4. State which of the six scenarios your change changes.

**Acceptance criteria:** the new test uses the same `Hook` mechanism; the Javadoc says what the method does *not* guarantee (crash, other instances); no claim of "transaction" appears for in-memory state.

<details class="knowledge-check">
<summary>What does a lock guarantee, what does a database commit add, and what covers neither?</summary>

A lock guarantees mutual exclusion among threads using it in one JVM, so compound updates do not interleave and counters stay exact. It gives no rollback (the debit stays when the credit throws), no durability (state dies with the process) and no effect on another system. A database transaction adds all-or-nothing and invisible-until-commit semantics and, once committed and flushed, survival of a crash. Neither covers a second system: a failed notification after a commit does not undo it, and two independently locked systems expose the middle of a cross-system transfer.

For the exercise: a `catch` that credits the amount back restores the total, but a crash between the debit and the rollback, a failure in the rollback and a second JVM remain unsolved. Those need durable intent and recovery, not a bigger lock.

</details>

**Takeaway:** name the guarantee you need (exclusion, rollback, durability, cross-system consistency) and the mechanism that provides it; a lock supplies the first only, a database commit supplies the next two inside one database, and everything outside it needs an explicit protocol.

Evidence: [LockedAccounts.java](/examples/java-lld/src/main/java/lld/m11/inprocessatomicityversusdatabasetransactions/LockedAccounts.java), [SimulatedDatabase.java](/examples/java-lld/src/main/java/lld/m11/inprocessatomicityversusdatabasetransactions/SimulatedDatabase.java), [AtomicityScenariosTest.java](/examples/java-lld/src/test/java/lld/m11/inprocessatomicityversusdatabasetransactions/AtomicityScenariosTest.java). Run `mvn -Dtest='lld.m11.inprocessatomicityversusdatabasetransactions.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 6 tests, 0 failures. No database was run. Related: [transaction boundaries](/system/learn/transaction-boundaries/), [locks and deadlocks](/system/learn/locks-and-deadlocks/).

## References

[^tx]: PostgreSQL 18 documentation, [3.4. Transactions](https://www.postgresql.org/docs/18/tutorial-transactions.html): transactions are all-or-nothing; intermediate states are invisible to other transactions; updates become visible simultaneously on completion; `ROLLBACK` cancels the updates so far.
[^walrel]: PostgreSQL 18 documentation, [28.1. Reliability](https://www.postgresql.org/docs/18/wal-reliability.html): committed data should be stored in a nonvolatile area safe from power loss, OS failure and hardware failure; the caching layers that can defeat this.
[^wal]: PostgreSQL 18 documentation, [28.3. Write-Ahead Logging (WAL)](https://www.postgresql.org/docs/18/wal-intro.html): changes to data files must be written only after the WAL records describing them have been flushed to permanent storage, enabling redo after a crash.
[^chm]: Oracle, [ConcurrentHashMap (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html): thread-safe per operation; aggregate operations are not necessarily atomic with respect to the map as a whole.
