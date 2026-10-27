---
title: "Case: a library"
subtitle: "One title, many physical copies, and a member limit that crosses two aggregates: decide what each lock owns, then say honestly what happens between two updates."
description: "Build a library lending system in Java 21: title versus physical copy, loans with due dates and fines computed from an injected Clock in the library's zone, FIFO holds with a pickup window, member limits, and two aggregates with separate monitors and a documented crash window."
readingTime: "29 min"
---

A library looks like a tidy data model and hides three design questions. The first is what a "book" is: the title everyone talks about, or the physical copy that someone is holding. The second is what time means: a loan is due on a *day*, and a day depends on the time zone. The third is who owns each rule: a copy is lent to at most one person (a property of the title), while a member may hold at most N loans (a property of the member), and a single checkout touches both.

This studio builds all of it in the package `lld.cases.library`, independent of the other studios. The aggregate vocabulary comes from [aggregates and ownership](/java-lld/aggregates-and-ownership/); the clock and calendar rules from [clocks as dependencies and monotonic time](/java-lld/clocks-as-dependencies-and-monotonic-time/) and [instants, durations, dates and zones](/java-lld/instants-durations-dates-and-zones/). If you have not run the pattern before, do [the parking lot](/java-lld/case-parking-lot/) first.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-library-system.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-library-system.svg" width="960" height="540" loading="lazy" alt="Two aggregates, a TitleRecord per title holding copies, open loans and a FIFO hold queue, and a MemberAccount per member holding the loan count and fines, linked by identity only. A copy state machine with Available, Reserved and OnLoan, and the step order of checkout and return across the two aggregates." /></a>
  <figcaption>Figure 1. Two kinds of aggregate that reference each other by identity. No thread holds both monitors. The limit invariant is kept by a claim-then-release protocol, not by a shared lock.</figcaption>
</figure>

## S0. Clarify and scope

**Requirements (six).**

1. A library has titles; each title has one or more physical copies.
2. A member borrows a copy of a title, with a due date a fixed number of calendar days ahead, and returns it by copy.
3. A member may have at most N loans at once and at most one loan per title.
4. Returning after the due date creates a fine per full calendar day late, up to a cap. An outstanding fine blocks borrowing until paid in full.
5. When every copy is out, a member can join a FIFO hold queue. A returned copy is reserved for the head of the queue for a pickup window, and then passes on.
6. Every operation is safe to call from many threads.

**Non-goals.** Catalogue search; RFID or barcode scanning; inter-library loan; renewals; per-member currency or tax. Also deliberately out: *open overdue loans do not block a new checkout* (only assessed fines do), because blocking on overdue loans needs a daily sweep that the model has no trigger for. The studio states this instead of implying it.

**Assumptions.** One library with one policy and one time zone. Money is whole cents. Everything lives in memory, so the answer to "what survives a crash" is "nothing", and S8 is where that matters.

## S1. Model

| Concept | Kind | Owner | Notes |
| --- | --- | --- | --- |
| `TitleId`, `MemberId` | value (record) | none | Typed identities, so a member id cannot be passed as a title id. |
| `CopyId` | value (record) | none | `(TitleId, 1-based number)`. A copy has no life outside its title. |
| `Loan` | value (record) | its `TitleRecord` | Copy, member, borrowed and due `LocalDate`. |
| `LibraryPolicy` | value (record) | injected | Zone, loan days, member limit, fine rate and cap, hold pickup window. |
| `TitleRecord` | aggregate root | one per title | Copy states, open loans, FIFO hold queue. Own monitor. |
| `MemberAccount` | aggregate root | one per member | Active loan count, outstanding fine. Own monitor. |
| `Library` | facade | itself | Routes by id, orchestrates the two aggregates, injects the `Clock`. |

**Title versus copy.** The model separates the two on purpose. Holds are placed on a *title* ("I want any copy of Dune"); loans are of a *copy* ("copy 2 of Dune is due on the 16th"); a return names a copy because the person at the desk holds a physical object. If the model had only a `Book` with a boolean `lent`, two copies of one title would need two `Book` objects that nothing connects, and the hold queue would have no home. If it had only titles with a counter, a return could not say *which* loan ended. `TitleRecord` stores one state per copy and lets the title own the queue.

The states of a copy are a sealed hierarchy, so a `switch` over them is checked for completeness:

| Copy state | Meaning | Leaves by |
| --- | --- | --- |
| `Available` | on the shelf | checkout by anyone, or hold placed (rejected while any is available) |
| `Reserved(member, expiresAt)` | held at the desk for one member | that member's checkout, cancel, or expiry |
| `OnLoan(loan)` | with a member | return |

Results are sealed types (`CheckoutResult`, `ReturnResult`, `HoldResult`), as in [the vending studio](/java-lld/case-vending-machine/): an ordinary refusal such as `NO_COPY_AVAILABLE` is a value, and a misuse such as paying a fine that does not exist is an `IllegalArgumentException`.

## S2. API and contract

| Method | Result | Notes |
| --- | --- | --- |
| `checkOut(member, title)` | `Loaned` or `Rejected(reason)` | Reason: unknown title or member, fines outstanding, limit reached, already borrowed, no copy. |
| `returnCopy(copy)` | `Returned(loan, date, fine)` or `Rejected` | Assesses the fine to the borrower and frees the copy for the queue. |
| `placeHold(member, title)` | `Queued(position)` or `Rejected` | Only while no copy is free. |
| `cancelHold(member, title)` | boolean | Leaves the queue, or gives up a reserved copy. |
| `payFine(member, cents)` | cents still owed | Positive, no more than owed; otherwise `IllegalArgumentException`. |
| `titleStatus(title)`, `memberStatus(member)` | snapshots | Read-only views. |

That is seven public methods. `violations()` is package-private and exists for tests only.

**Thread-safety statement.** Every public method may be called from any thread. Each aggregate has its own monitor, and the rule that makes the design simple to reason about is: *no thread ever holds two monitors*. With one lock held at a time there is no lock order to get wrong, which is the classic source of deadlock described in [locks, conditions and lock ordering](/java-lld/locks-conditions-and-lock-ordering/). The price is that the cross-aggregate limit cannot be one atomic step, and S5 explains how that is handled. Within one aggregate, an unlock happens-before a later lock of the same monitor, so the next operation sees the full effect of the previous one.[^jls17]

## S3. State and invariants

| # | Invariant | Enforced by |
| --- | --- | --- |
| L1 | A copy is on loan to at most one member | `TitleRecord` stores one `CopyState` per copy; `checkOut` changes exactly one slot, in one monitor |
| L2 | A member has at most one claim (loan or reservation) on a title | `loanOf`, `indexReservedFor` and `holds.contains` are checked before any change |
| L3 | A hold queue exists only while no copy is `Available` | a free copy goes to `nextState`, which gives it to the queue head first; `placeHold` is rejected while a copy is free |
| L4 | Holds are served in arrival order | `ArrayDeque`, `addLast` on join and `removeFirst` after preparing the next reservation |
| L5 | A member never exceeds the loan limit | `MemberAccount.claimSlot` counts *before* the title is touched |
| L6 | Account loan count equals open loans, when quiescent | claim-then-release protocol, audited by `Library.violations()` |
| L7 | An assessed fine blocks checkout until paid in full | `claimSlot` refuses while `outstandingFineCents > 0` |
| L8 | A rejected checkout leaves no new loan or claimed member slot | each rejection precedes loan assignment, or its pending slot is released; lazy expiry maintenance may still advance holds |

L1 to L4 are *true invariants* in Vernon's sense: they must hold at the end of every operation, and they all concern one title, so one monitor guards them. L5 and L6 span two aggregates, which is why they get a protocol and an audit instead of a lock.[^vernon1]

`TitleRecord.violations()` is the executable form of L2 to L4, and every test ends with `assertEquals(List.of(), library.violations())`. An invariant that is only written in a comment is a wish; one that a test can call is a check.

## S4. Core mechanism

### Fines: whole days, by calendar, in the library's zone

A loan stores `LocalDate` values, not instants. "Due on the 25th" is a calendar fact that should not change if the clocks change. The `Library` converts the injected `Clock`'s current instant to a date in the policy's zone, which is exactly what `LocalDate.ofInstant(Instant, ZoneId)` does,[^localdate] and the fine counts whole days between two dates with `ChronoUnit.DAYS.between`.[^chrono]

```java
    public long fineFor(Loan loan, LocalDate returnedOn) {
        long daysLate = ChronoUnit.DAYS.between(loan.dueOn(), returnedOn);
        if (daysLate <= 0) {
            return 0;
        }
        long daysToReachCap = 1 + (fineCapCents - 1) / finePerDayCents;
        return daysLate >= daysToReachCap ? fineCapCents : daysLate * finePerDayCents;
    }
```

The cap is applied by computing the day count at which the cap is reached, and the multiplication only happens below that count. The subtraction-based ceiling avoids overflowing while calculating the threshold itself. The constructor also requires `fineCapCents <= Long.MAX_VALUE / maxLoans`: the largest set of outstanding fines must fit in the account. Because any assessed fine blocks new checkout claims until it is paid, at most the already-claimed loan slots can add fines during that period. A return on the due date is free when `daysLate` is zero or negative.

The `Clock` is an input, never read inside the aggregates. Following the JDK's own guidance, the library receives a `Clock` once, and tests give it a settable one.[^clock] `TitleRecord` does not even have a clock field: the facade passes it `now` and `today`, so the aggregate is a pure function of its state and its arguments.

The fine table test pins the arithmetic with a rate of 25 cents per day and a cap of 500, which the code reaches after 20 days:

| Days after due | Fine (cents) | Why |
| --- | --- | --- |
| -3, 0 | 0 | not late; due date itself is free |
| 1, 2 | 25, 50 | one per full day |
| 19 | 475 | last day below the cap |
| 20, 21, 4000 | 500 | capped |

A second test crosses the end of daylight saving time in London on 25 October 2026. A loan due on the 25th is returned at 23:30 UTC that day, which is still 23:30 local time, so it is on time and free. A different loan returned at 00:10 UTC on 9 November is one calendar day after its due date and owes 25. Counting 24-hour blocks instead of calendar days would be wrong on one side or the other of every clock change.

### Checkout: claim, act, release

```java
        CheckoutResult.Rejection blocked = account.claimSlot(policy.maxLoans());
        if (blocked != null) {
            return new CheckoutResult.Rejected(blocked);
        }
        boolean lent = false;
        try {
            CheckoutResult result = record.checkOut(member, now, today(now));
            lent = result instanceof CheckoutResult.Loaned;
            return result;
        } finally {
            if (!lent) {
                account.releaseSlot();
            }
        }
```

The shape is deliberate. The member's monitor is taken and released by `claimSlot`, which increments the count if (and only if) the limit and fines allow. Then the title's monitor is taken inside `record.checkOut`. If the title says no (no copy, already borrowed, or an exception), `finally` gives the slot back. Both monitors are never held at once, and the count can only *overcount* for a moment, never undercount, so the limit cannot be exceeded.

Inside the title, the order of checks decides who gets what:

1. Reservations that have lapsed are expired first, so the answer reflects the current instant.
2. A member who already has a loan on this title is refused.
3. A copy reserved for *this member* is taken first, otherwise any available copy.
4. If neither exists, the request is rejected, and a reserved copy for someone else is not available to you.

### Returns and the FIFO queue

```java
    private void expireReservations(Instant now) {
        for (int i = 0; i < copies.length; i++) {
            if (copies[i] instanceof Reserved reserved && !now.isBefore(reserved.expiresAt())) {
                copies[i] = nextState(now);
            }
        }
    }

    /** A copy that just became free goes to the head of the queue, or back on the shelf. */
    private CopyState nextState(Instant now) {
        MemberId next = holds.peekFirst();
        if (next == null) {
            return AVAILABLE;
        }
        Instant expiresAt = now.plus(policy.holdPickup());
        holds.removeFirst();
        return new Reserved(next, expiresAt);
    }
```

One function, `nextState`, decides what a freed copy becomes, and it is used by three paths: a return, a cancelled reservation, and an expired reservation. That is what keeps L3 true: there is no path where a copy becomes `Available` while the queue is non-empty. An expired reservation passes to the next waiting member with a *fresh* window, and returns to the shelf only if the queue is empty.

Expiry is *lazy*: nothing runs in the background, and every operation on a title first sweeps lapsed reservations using the instant passed in. That avoids a scheduler thread and makes the behaviour deterministic under a test clock, at the cost that an unread title's expired reservation sits in memory until the next call.

### Return crosses the aggregates in the opposite order

```java
        LocalDate today = today(now);
        Optional<Loan> ended = record.returnCopy(copy, now);
        if (ended.isEmpty()) {
            return new ReturnResult.Rejected(ReturnResult.Rejection.NOT_ON_LOAN);
        }
        long fine = policy.fineFor(ended.get(), today);
        accounts.get(ended.get().member()).completeReturn(fine);
        return new ReturnResult.Returned(ended.get(), today, fine);
```

The title goes first because only it knows which member held the copy. The account update comes second, and between them is the crash window discussed next.

## S5. Concurrency and failure

**Shared state.** Each `TitleRecord`'s copy array and queue; each `MemberAccount`'s two numbers. The two top-level maps (`titles`, `accounts`) are filled in the constructor and never modified, so reading them needs no lock. The constructor is the safe publication point: the facade is built, then handed to the threads.

**Guard.** Per-aggregate `synchronized` methods. There is no cross-aggregate lock and no code path that nests two monitors.

**Two things the design accepts.**

| Situation | What happens | Why that is acceptable |
| --- | --- | --- |
| A member with limit 1 starts a checkout on title A that will fail, and at the same moment a checkout on title B | B can see `LIMIT_REACHED` because A's claim is still pending | A false rejection is retryable and safe. A false acceptance would break the limit, which is what the ordering prevents. |
| An unexpected failure interrupts the operation between the title's `returnCopy` and the account's `completeReturn` | In a still-running process, the copy can be back while the account still counts the loan | `violations()` can detect this cross-aggregate mismatch. A JVM crash instead loses *all* this in-memory state; the analogous half-committed crash window matters when the aggregates are persisted separately. |

The second row is the honest cost of keeping two aggregates in separate monitors. Fowler's summary of the pattern is that transactions should not cross aggregate boundaries;[^fowler] Vernon's second part says that when a business rule needs two aggregates to agree, the answer is eventual consistency, usually by a message or a repair step, rather than one bigger transaction.[^vernon2] This code follows that advice in miniature: the claim is a reservation of capacity, the audit is the repair check, and a persistent version would use a durable outbox (S8) in place of an in-memory call.

The alternative is one lock over the whole library. It is simple and has no window, but every title blocks every other, and a long operation stalls the whole system. For a library that is acceptable; the studio keeps two aggregates because the point of the exercise is to practise the boundary decision, and the trade-off table says what the simpler choice would look like.

**Forced-interleaving tests.** `LibraryConcurrencyTest` has three:

1. 16 members race for the last copy of one title, released together by a `CyclicBarrier`.[^barrier] Over 100 fresh libraries, exactly one `Loaned` result occurs each time, `violations()` is empty, and the sum of all members' active loans is 1, which shows the 15 losers released their claims.
2. One member (limit 1) tries two different titles at once, 300 rounds. Exactly one succeeds, the member's count is 1, and the audit is clean.
3. Eight threads run 3,000 seeded random operations each (checkout, return, hold, cancel, pay fines, advance a shared test clock). At the end `violations()` is empty, each title's copies add up to the count it started with, and the number of loans still held by the workers equals the number of `OnLoan` copies.

The barrier makes the threads start close together; it does not force a specific interleaving, so these tests give high-probability coverage of the race, not a proof. What they assert are the properties that must hold for *every* interleaving.

## S6. Tests

| Class | Tests | Covers |
| --- | --- | --- |
| `LibraryTest` | 31 | checkout and due date in the zone, UTC versus local date, two copies, return frees one copy, duplicate borrowing, member limit, unknown ids, 8-row fine table (parameterized), DST boundary, fine blocks checkout, payment rules, FIFO holds, reservation expiry passing on and returning to the shelf, holder at the limit, cancel from queue or reservation, nonsensical holds, constructor validation, maximum-value fine arithmetic, aggregate fine bounds, calendar/deadline failure atomicity |
| `LibraryConcurrencyTest` | 3 | the three forced races above |

The tests inject `MutableClock`, a thread-safe settable `Clock`, so time is moved by statements rather than by sleeping. No test waits on real time.

```java
    @Test
    void holdsAreServedInArrivalOrderAndTheFreedCopyIsReserved() {
        Library library = library();
        library.checkOut(ANA, EMMA);
        assertEquals(new HoldResult.Queued(1), library.placeHold(BEN, EMMA));
        assertEquals(new HoldResult.Queued(2), library.placeHold(CAL, EMMA));

        library.returnCopy(new CopyId(EMMA, 1));

        assertEquals(new TitleStatus(0, 0, 1, List.of(CAL)), library.titleStatus(EMMA).orElseThrow());
```

Read the last assertion slowly. After the return, the copy is reserved for the head of the queue, BEN, so a reader may expect `List.of(CAL)` to be wrong. It is right, because the status shows *who is still waiting* (CAL), because BEN's position has become the reservation. A queue and a reservation are different states of the same hold.

**Evidence from the run that produced this lesson.** JDK 21.0.13, JUnit 6.1.3, from `public/examples/java-lld`:

```bash
mvn -Dtest='lld.cases.library.*Test' test
```

The three concurrency methods run 50 times each. The current suite has 181 test executions, including the arithmetic and failure-atomicity regressions. A clean run is evidence for the exercised inputs, not a proof.

## S7. Extensions and what they break

1. **Renewals and open-overdue blocking.** Renewal changes a loan's due date, so `Loan` stops being a pure value created once; the title must replace it atomically, which touches L1 and the fine computation. Blocking on open overdue loans needs the account to know each loan's due date, a second copy of data the title already owns. That is the moment to ask whether `Loan` becomes its own aggregate, which is prompt 1 below.
2. **Persistence per aggregate.** A `TitleRecord` becomes a row set loaded with a version, so two requests to one title conflict by optimistic check instead of by monitor. The crash window in S5 becomes real, and the repair needs an outbox. The vending studio met the same unknown-outcome idea with hardware; here it appears with storage.

## S8. Production boundary

In production a database provides the atomicity that the monitors give here, and the aggregate boundary becomes the transaction boundary: one transaction per title, one per member, and the cross-aggregate step becomes an event or an idempotent retry. See [in-process atomicity versus database transactions](/java-lld/in-process-atomicity-versus-database-transactions/) and the system-design lessons on [transaction boundaries](/system/learn/transaction-boundaries/), [keys, constraints and invariants](/system/learn/keys-constraints-and-invariants/) (a unique key on the open loan of a copy enforces L1 even if code is wrong) and [sagas and compensation](/system/learn/sagas-and-compensation/). Notifications for a ready hold would be sent by a consumer that must tolerate duplicates; see [idempotent consumers](/system/learn/idempotent-consumers/).

## Trade-off prompts

Decide your answer first; the hidden answers are in the check block below.

1. **Is `Loan` its own aggregate?** Under what requirement would you promote it, and what would you give up?
2. **Fines: compute on read or store them?** What changes in correctness if the policy changes while a book is out?
3. **Who gets a returned copy first?** Compare reserving it for the head of the queue with letting the first person at the desk take it.
4. **One lock or two kinds of aggregate?** What does the claim-then-release protocol buy and what does it leave behind?

| Decision | Chosen here | Alternative | What the alternative costs |
| --- | --- | --- | --- |
| Where `Loan` lives | Value inside `TitleRecord` | Its own aggregate with an id | A separate store and a second consistency step for L1 |
| Fines | Assessed at return, stored | Computed on read from loans | A policy change rewrites history; but no stale totals |
| Returned copy | Reserved for the queue head, with expiry | First to the desk | Fast, but queues become decoration |
| Limit invariant | Claim then release, with audit | One library lock | Simple and exact; serializes everything |
| Expiry | Lazy, swept by operations | Background scheduler | A thread, shutdown rules, and a nondeterministic test |

## Exercise: rerun it from a blank file in 45 minutes

Start with an empty package and no copy of this code. Time-box: 45 minutes. You are done when your tests satisfy every criterion.

**Acceptance criteria.**

1. Six requirements and at least three non-goals, one of which says what is *not* blocked by an overdue loan.
2. Separate identity types for title, member and copy; a `Loan` that stores `LocalDate` values.
3. A `Clock` injected into the facade only, and a settable test clock. No `Thread.sleep` in any test.
4. A fine function tested with a table of at least six rows including the due date itself, one day late, the cap and a very large lateness, plus one test that crosses a daylight-saving change in a named zone.
5. FIFO holds: three members join, the first return reserves the copy for the head, and an unclaimed reservation passes to the next after the pickup window.
6. A `violations()` style audit and a test per invariant that fails if you break the code on purpose.
7. A forced race where at least 8 threads compete for the last copy and exactly one wins, plus a test where one member tries two titles at once under a limit of 1.
8. A written paragraph on what happens if the process stops between the title update and the account update.

<details class="knowledge-check">
<summary>Answers to the four trade-off prompts, and a self-check for the rerun</summary>

**1. Is `Loan` its own aggregate?** Not here: a loan has no rule of its own that must be true independently of its copy, and L1 needs the loan and the copy state to change together, so they belong in one monitor. Promote it when it has its own lifecycle and rules that other aggregates must read without locking a title: renewals, a history of all past loans for reporting, or "no more than N overdue loans" evaluated per member. You would give up atomic change of "copy state and loan", so you would need a protocol like the one used between title and member, plus an audit.

**2. Fines on read or stored.** Computing on read means the total follows the current policy, so raising the daily rate silently raises what a member owes for a loan that was returned last month; it also needs every closed loan kept forever. Storing the fine at return fixes the amount under the rule in force at that moment, makes payment simple, and is easy to audit, but it cannot show a "running" fine for a book still out. The design uses the same `fineFor` function both ways: stored at return, and available to display an estimate for an open loan. A store-at-return design needs a deliberate adjustment event if the library waives a fine.

**3. The returned copy.** Reserving it for the head of the queue is the only rule under which "FIFO holds" is true; if the first person at the desk could take it, a hold would be a hint, and the head of the queue could wait forever. The cost is that the copy sits idle during the pickup window, so the window is a tunable and an expired reservation passes on with a fresh window. The reservation is lazy-expired so tests can control time.

**4. One lock or two aggregates.** One lock gives an exact, windowless answer and is the right default for a small library. The two-aggregate protocol lets different titles and different members proceed in parallel, and it is the shape you must use as soon as the aggregates live in different stores. What it leaves behind is a transient over-count (a false `LIMIT_REACHED`, safe and retryable) and a crash window between the title and the account update, which needs an audit now and a repair mechanism in production.

**Self-check for the rerun.** Your solution should satisfy these: title and copy are distinct; the fine uses calendar dates in the library zone and a cap that cannot overflow; exactly one place decides what a freed copy becomes; a rejected checkout leaves the member's count unchanged (the slot is released in `finally`); no code path holds two monitors; every test ends by asking the audit for violations; and your written note names the window between the two updates.

</details>

**Takeaway:** in a library, the model is right when each rule lives in the one aggregate that can enforce it atomically, and each rule that spans two is given a protocol, an audit, and a sentence that says what a crash would leave behind. Time is a calendar date in a named zone, injected, never read inside the aggregate.

Source: [`Library.java`](/examples/java-lld/src/main/java/lld/cases/library/Library.java), [`TitleRecord.java`](/examples/java-lld/src/main/java/lld/cases/library/TitleRecord.java), [`MemberAccount.java`](/examples/java-lld/src/main/java/lld/cases/library/MemberAccount.java), [`LibraryPolicy.java`](/examples/java-lld/src/main/java/lld/cases/library/LibraryPolicy.java), [`LibraryTest.java`](/examples/java-lld/src/test/java/lld/cases/library/LibraryTest.java), [`LibraryConcurrencyTest.java`](/examples/java-lld/src/test/java/lld/cases/library/LibraryConcurrencyTest.java). Run `mvn -Dtest='lld.cases.library.*Test' test` from `public/examples/java-lld`. Next: [an elevator controller](/java-lld/case-elevator-controller/), where the thread that owns the state is part of the design.

## References

[^jls17]: Oracle, [The Java Language Specification, Java SE 21, chapter 17](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html), section 17.4.5: an unlock on a monitor synchronizes-with every subsequent lock on that monitor.
[^vernon1]: Vaughn Vernon, [Effective Aggregate Design, Part I: Modeling a Single Aggregate](https://www.dddcommunity.org/wp-content/uploads/files/pdf_articles/Vernon_2011_1.pdf): model true invariants in consistency boundaries and avoid both oversized aggregates and aggregates too small to protect an invariant.
[^vernon2]: Vaughn Vernon, [Effective Aggregate Design, Part II: Making Aggregates Work Together](https://www.dddcommunity.org/wp-content/uploads/files/pdf_articles/Vernon_2011_2.pdf): a reference to another aggregate does not put it inside the consistency boundary; modifying several instances in one transaction may signal wrong boundaries or a need for eventual consistency.
[^fowler]: Martin Fowler, [DDD Aggregate](https://martinfowler.com/bliki/DDD_Aggregate.html): "Transactions should not cross aggregate boundaries."
[^localdate]: Oracle, [`java.time.LocalDate`, Java SE 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/LocalDate.html): `ofInstant(Instant, ZoneId)`.
[^chrono]: Oracle, [`java.time.temporal.ChronoUnit`, Java SE 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/temporal/ChronoUnit.html): `DAYS.between` counts whole days between two temporal values.
[^clock]: Oracle, [`java.time.Clock`, Java SE 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/Clock.html): applications should pass a `Clock` into any method that needs the current instant and time-zone.
[^barrier]: Oracle, [`java.util.concurrent.CyclicBarrier`, Java SE 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CyclicBarrier.html): a synchronization aid in which a fixed number of threads wait for each other at a barrier point.
