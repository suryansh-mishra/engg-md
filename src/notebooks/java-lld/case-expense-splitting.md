---
title: "Case: expense splitting"
subtitle: "Splitting a bill sounds like division and is really a conservation problem. Integer minor units, a deterministic largest-remainder rule, balances derived from an append-only log, and a settlement plan that provably zeroes everyone."
description: "Build an in-process expense-splitting group in Java 21: equal, exact and percent splits that always sum to the total, a deterministic rounding rule, overflow that throws instead of wrapping, derived balances that sum to zero, a greedy settlement plan with an honest bound, and a forced-interleaving test."
readingTime: "22 min"
---

Three friends share a 100 dinner. Each owes one third, which is 33.333... of whatever the currency's smallest unit is. Nobody can pay a third of a cent, so somebody pays 34 and the others pay 33, and the whole design question is *who*, *by what rule*, and *how you know nothing was lost*. Small as it is, the domain has every difficulty of money-shaped code: representation, rounding, validation at the boundary, a derived view that must stay consistent with the facts beneath it, and a group several people edit at once.

This studio builds a bounded Java 21 group that records who paid for what and who owes whom, and it is built around one invariant: **every expense moves exactly its total, no more and no less, so the balances of the group always sum to zero**. As in every studio in this section, the guarantee is **in-process**. It holds for threads sharing one `ExpenseGroup` object, and the last section says where a database has to take over.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-expense-splitting.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-expense-splitting.svg" width="960" height="540" loading="lazy" alt="Two worked allocations of 100 minor units: an equal split over three members where every floor is 33 and the single leftover unit goes to the lowest id, and a percent split of 3333, 3333 and 3334 basis points where the leftover goes to the largest remainder. Below, two expenses fold into balances of plus 50, 0 and minus 50 that sum to zero, and one transfer settles the group." /></a>
  <figcaption>Figure 1. Floors first, then hand out the leftover units by largest remainder with a fixed tie-break; balances are folded from the log and always sum to zero.</figcaption>
</figure>

## S0. Scope

Requirements:

1. A fixed group of members. Any member can record an expense they paid, for a positive total.
2. The expense is divided among some members by one of three rules: **equal** among a listed set, **exact** amounts stated by the caller, or **percent** stated in basis points (one percent is one hundred basis points).
3. The shares of an expense are non-negative and add up to exactly the total.
4. The group exposes each member's net balance. Positive means the group owes that member.
5. Members can record settlements (one member paying another), and the group can suggest a plan that would leave every balance at zero.
6. Invalid input (unknown member, duplicate participant, shares that do not add up, overflow) is rejected and leaves *no* partial state.

Non-goals:

- **One currency.** Amounts are a `long` count of minor units. Mixed currencies need an exchange-rate story that this studio does not tell.
- No editing or deleting an expense, no persistence, no notifications.
- No claim that the settlement plan uses the *fewest* transfers. It is correct and bounded, not minimal; S4 and the trade-offs explain why that distinction is deliberate.


## S1. Model

**Representation.** Money is a `long` of minor units. Fowler's description of the Money pattern states the underlying difficulty plainly: mainstream languages have no first-class money data type, which causes trouble with currencies and, more subtly, with rounding, because monetary calculations are often rounded to the smallest currency unit, and then "it's easy to lose pennies".[^money] Integers make the unit explicit: there is no fractional part to round at all, because the *only* place a fraction appears is inside the allocation function, and that function is built to hand every unit out. The [money and minor units lesson](/java-lld/money-minor-units-and-bigdecimal/) compares this with `BigDecimal`, which is also an immutable decimal with an explicit scale and documented rounding modes.[^bigdecimal] A `long` is simpler and faster for a single currency with a known unit; `BigDecimal` becomes the better tool once scale, multiple currencies or fractional units matter.

**Types.** Three small ones carry the domain:

- `Expense` is a record: id, payer, total, a map of shares, a description. Its compact constructor enforces conservation, so an `Expense` that violates it cannot exist.
- `Transfer` is a record: `from`, `to`, `amount`. It rejects paying yourself and non-positive amounts. The same type represents a recorded settlement and a suggestion.
- `SplitStrategy` is a *sealed* interface with three record implementations, `Equal`, `Exact` and `Percent`. A sealed hierarchy means the set of rules is closed and visible, in the style of the [records, enums and sealed types lesson](/java-lld/records-enums-and-sealed-types/); the strategy is a value, not behaviour injected from outside.

Here is the invariant, written once, in the place where it cannot be bypassed:

```java
public record Expense(long id, String payer, long total, Map<String, Long> shares, String description) {
    public Expense {
        if (total <= 0) {
            throw new IllegalArgumentException("total must be positive: " + total);
        }
        long sum = 0;
        for (long share : shares.values()) {
            if (share < 0) {
                throw new IllegalArgumentException("negative share");
            }
            sum = Math.addExact(sum, share);
        }
        if (sum != total) {
            throw new IllegalArgumentException("shares sum to " + sum + " but total is " + total);
        }
        shares = Collections.unmodifiableMap(new TreeMap<>(shares));
    }
}
```

Three details matter. The sum uses `Math.addExact`, documented to throw `ArithmeticException` on overflow where the plain operator wraps.[^math] The shares are copied into a sorted, unmodifiable map, so a caller cannot change a recorded expense afterwards. And the check is *independent of how the shares were produced*: even a buggy strategy cannot create an expense that does not conserve, the [invariants and illegal states](/java-lld/invariants-and-illegal-states/) idea of making the bad state unconstructible.

## S2. API

```text
ExpenseGroup(Set<String> members)
Expense  addExpense(String payer, long total, SplitStrategy strategy, String description)
void     settle(String from, String to, long amount)
Map<String, Long> balances()
List<Expense>     expenses()
List<Transfer>    settlements()
List<Transfer>    suggestSettlements()
```

`addExpense` takes the strategy as a value and returns the recorded `Expense`, including its id. Failures are `IllegalArgumentException` for bad input (an unknown payer, a duplicate participant, shares that do not sum, a non-positive total) and `ArithmeticException` for overflow. Both are unchecked and both leave the group unchanged. `balances()` returns an ascending-id `TreeMap` copy. `suggestSettlements()` records nothing: a plan is a proposal, and executing it means calling `settle` for each transfer.

Returning copies and records, never the internal lists, means no caller holds a reference that outlives the lock.

## S3. State and invariants

The group has exactly three pieces of mutable state, all guarded by one `ReentrantLock`:

- the **expense log**, an append-only list;
- the **settlement log**, an append-only list;
- the **next id**, a counter.

It deliberately has *no* stored balance. Balances are recomputed from the logs on demand. The invariants:

- **I1. Conservation per expense.** The shares of every recorded expense sum to its total. Enforced in the `Expense` constructor.
- **I2. Zero-sum balances.** The balances of all members sum to zero after every operation. This follows from I1 plus a second fact: an expense adds `total` to the payer and subtracts shares summing to `total`, and a settlement adds `amount` to one member and subtracts it from another. Each event is zero-sum, so the fold is zero-sum.
- **I3. Closed membership.** Every payer, participant and settlement party is a member of the group. Checked before anything is recorded.
- **I4. Unique ids.** Expense ids are assigned under the lock from a counter, so no two expenses share one.
- **I5. Append-only.** Entries are never mutated or removed, so any balance a reader computed was true for some prefix of history.

Storing no balances has a price: a read costs time proportional to the log. A stored running balance would make reads constant time but introduce a second copy of the truth, and every bug in its update makes I2 false. The trade-offs section returns to that.

## S4. Core mechanism

### The allocation function

All the rounding policy lives in one private function, and the contract is written in the Javadoc of `SplitStrategy`: every strategy is a pure function of its inputs; each member first gets the floor of an exact proportional share; the units left over go one each to the members with the largest fractional remainder, ties broken by ascending member id.

```java
private static Map<String, Long> proportional(long total, Map<String, Long> weights, long denominator) {
    if (total <= 0) {
        throw new IllegalArgumentException("total must be positive: " + total);
    }
    record Slot(String id, long floor, long remainder) { }
    List<Slot> slots = new ArrayList<>();
    long assigned = 0;
    for (Map.Entry<String, Long> entry : weights.entrySet()) {
        long scaled = Math.multiplyExact(total, entry.getValue());
        long floor = scaled / denominator;
        slots.add(new Slot(entry.getKey(), floor, scaled % denominator));
        assigned += floor;
    }
    long leftover = total - assigned;
    List<Slot> byPriority = new ArrayList<>(slots);
    byPriority.sort(Comparator.comparingLong(Slot::remainder).reversed().thenComparing(Slot::id));
    Set<String> bonus = new HashSet<>();
    for (int i = 0; i < leftover; i++) {
        bonus.add(byPriority.get(i).id());
    }
    Map<String, Long> shares = new TreeMap<>();
    for (Slot slot : slots) {
        shares.put(slot.id(), slot.floor() + (bonus.contains(slot.id()) ? 1 : 0));
    }
    return shares;
}
```

Read it as arithmetic. Member *i* has an integer weight `w_i`, and the exact share is `total * w_i / denominator`. For an equal split every weight is one and the denominator is the number of participants; for a percent split the weights are basis points and the denominator is 10 000. The integer division gives the floor and the modulus gives the remainder, expressed as a numerator over the same denominator, so remainders are directly comparable as integers with no floating point anywhere.

Why does the leftover always fit? Each exact share is at most one unit above its floor, and the exact shares sum to the total, because the weights sum to the denominator. So the floors sum to at least the total minus (members minus one) and at most the total, and the leftover is a whole number smaller than the number of members. Handing one unit each to the `leftover` highest-remainder members therefore never runs out of members, and every share ends up within one unit of its exact value. This is the *largest remainder method*, and the [allocation, rounding and conservation lesson](/java-lld/allocation-rounding-and-conservation/) develops the general version and the alternatives.

### Determinism is a requirement, not a nicety

The tie-break `thenComparing(Slot::id)` is not decoration. Without it, an equal split of 100 among three members has three equal remainders and the sort order of equal elements would decide who pays 34. Two runs, or two replicas, or two orderings of the same participant list could give different answers. The weights live in a `TreeMap`, so listing order never reaches the algorithm. The parameterised test pins the rule: 100 over three is `34, 33, 33`; 101 over three is `34, 34, 33`; 1 over three is `1, 0, 0`; 10 over four is `3, 3, 2, 2`.

### Overflow throws

`total * weight` is the only multiplication that can leave the range of a `long`. It goes through `Math.multiplyExact`, which throws `ArithmeticException` instead of wrapping to a wrong, possibly negative, number.[^math] The test `invalidSplitsAreRejected` feeds `Long.MAX_VALUE / 2` into a two-way percent split and expects the exception. A wrapped product would give plausible shares that do not sum to the total; failing loudly is the only safe behaviour, and the group is unchanged because the exception comes before the lock is taken.

### The three strategies and their validation

`Equal` rejects an empty list, blank ids and duplicates in its constructor. `Percent` rejects negative basis points and any set that does not total exactly 10 000, and it does so when it is *constructed*, so an invalid percentage never reaches `allocate`. `Exact` cannot know the total until `allocate` is called, so it checks there: negative amounts are rejected, and the sum (again with `addExact`) must equal the total. In all three cases invalid input is caught at the boundary and nothing downstream has to wonder whether the numbers make sense.

### Derived balances

```java
for (Expense expense : expenses) {
    net.merge(expense.payer(), expense.total(), Math::addExact);
    expense.shares().forEach((member, share) -> net.merge(member, share, (a, b) -> Math.subtractExact(a, b)));
}
for (Transfer transfer : settlements) {
    net.merge(transfer.from(), transfer.amount(), Math::addExact);
    net.merge(transfer.to(), transfer.amount(), (a, b) -> Math.subtractExact(a, b));
}
```

The net balance of a member is what they paid, minus what they owe, plus settlements they paid, minus settlements they received. The worked example in the test: `a` pays 90 split equally among `a, b, c`, and `b` pays 30 split exactly as `a` 10 and `c` 20. Then `a` is at 90 minus 30 minus 10, which is plus 50; `b` is at 30 minus 30, which is 0; `c` is at minus 30 minus 20, which is minus 50. They sum to zero. Recording that `c` paid `a` 50 brings every balance to zero.

### Settlement suggestions

`suggestSettlements()` puts debtors and creditors into two priority queues ordered largest first, then repeatedly lets the largest debtor pay the largest creditor the smaller of the two amounts, re-queuing whoever still has a remainder. Each step fully clears at least one member, so a group of *n* members gets at most *n minus 1* transfers; the test `settlementPlanHasAtMostMembersMinusOneTransfers` checks that bound on 200 random groups. After the plan is performed, every balance is zero, which the seeded workload test confirms.

What the plan does *not* do is minimise the number of transfers. Finding the fewest transfers means partitioning members into the most groups that each sum to zero, a combinatorial search. The Javadoc says "not claimed to be minimal" on purpose: an untested claim is worse than a documented limit.

## S5. Concurrency and failure

**One lock, small critical sections.** `addExpense` does its expensive and failure-prone work *before* the lock: it checks the payer, runs `strategy.allocate` (which can throw on overflow or bad input) and checks that every participant is a member. Only then does it lock, take the next id, construct the `Expense` and append it. A failed call therefore leaves the logs untouched, which is the "no partial state" requirement, and it holds the lock for just an id increment and a list append. `settle` validates the transfer first and appends under the lock. The lock follows the usual shape: `lock()`, then `try`, then `unlock()` in `finally`.[^lock]

**Why a lock rather than concurrent collections.** The logs and the id counter must change together from a reader's point of view. Concurrent collections make individual operations atomic, not compound ones; see [concurrent collections and compound actions](/java-lld/concurrent-collections-and-compound-actions/). One lock gives every reader and writer a consistent view, and visibility comes with it: whatever a thread did before releasing a lock is visible to the next thread that acquires it.[^conc][^jls]

**Readers take the lock too.** `balances()` iterates the logs, so it must not run while an append is happening. It takes the same lock and returns a fresh map. This is simple and correct, and it is the first thing to revisit if reads dominate (S7).

**A deterministic interleaving.** Latches and a thread-state poll replace guessing. The test `readerCannotObserveAnExpenseUntilTheWriterLeavesTheCriticalSection` uses a package-private test seam, an `afterAppendHook` that runs *inside* the lock right after the expense is logged. The writer thread's hook counts down a latch to say "I am inside" and then blocks on a second latch. The test then starts a reader that calls `balances()`, polls until the reader's thread state is `WAITING` (parked on the group lock) with a bounded spin of ten seconds, and only then releases the writer. The asserted outcome is that the reader sees the *whole* expense (`a` plus 66, `b` minus 33, `c` minus 33), never an absence and never half of one. There is no sleep; had the lock not blocked the reader, the poll would fail rather than pass by luck.

**Edges.** Strategies run before the lock, so a throwing strategy never holds it, and the `finally` releases it on every path. `Equal`, `Exact` and `Percent` copy their inputs immutably in their constructors, and `Expense` copies again, so a caller who mutates the map they passed changes nothing.

## S6. Tests

Everything lives in `ExpenseGroupTest`, and it is organised by what each test is *for*:

- **Table and order.** `equalSplitGivesTheRemainderToTheLowestIds` (five rows plus the sum) and `equalSplitIsIndependentOfParticipantOrder`.
- **Percent.** `percentSplitUsesLargestRemainderAndConserves`: 100 at 3333, 3333, 3334 basis points gives `33, 33, 34`; one unit between two equal halves goes to the lowest id.
- **Rejection.** `invalidSplitsAreRejected`: a percentage sum of 9 999, a negative share, duplicate and empty participants, exact amounts with the wrong sum, zero total, overflow.
- **No partial state.** `groupRejectsUnknownMembersAndLeavesNoPartialState` fires four bad calls, then asserts both logs empty and every balance zero.
- **Worked example.** `balancesAndSettlementsWorkedExample`, the 90 and 30 example above.
- **Seeded model-style workload.** `seededRandomWorkloadConservesAndSettlementPlanZeroesEveryBalance` runs 400 random expenses (random payer, total, participants and rule) from a fixed `SplittableRandom` seed. After every step it asserts that the shares sum to the total and that the balances sum to zero; at the end it performs the suggested plan and asserts every balance is zero. The seed and the step number are in every assertion message, so a failure is reproducible.
- **Bound.** `settlementPlanHasAtMostMembersMinusOneTransfers`, 200 random groups.
- **Race.** `concurrentExpensesNeverLoseUpdatesOrBreakConservation` is a `@RepeatedTest(50)` with `@Timeout(30)`: six threads released by one `CyclicBarrier` each record 20 expenses of 100 split three ways while also reading `balances()`, checked to sum to zero on every read. Afterwards the log has exactly 120 expenses, 120 distinct ids, and balances of plus 7 920, minus 3 960 and minus 3 960 for `a`, `b`, `c` (a nets 66 per expense because the extra unit goes to the lowest id). All waits are finite and the pool is shut down in `finally`.
- **Forced interleaving.** The latch-and-state-poll test described in S5.

The `@RepeatedTest(50)` is fifty invocations inside one Maven run.[^junit] A repeated race test makes a lost update likely to show up if the lock were missing; it can never prove the lock right. The forced-interleaving test proves one *specific* schedule is handled, and the reasoning in S5 covers the rest.

## A concrete failure trace

Suppose the leftover units were assigned by *iterating the participants in input order* instead of by remainder and id. Splitting 100 equally among `[a, b, c]` gives `34, 33, 33`; among `[c, b, a]` it gives `c` 34, `b` 33, `a` 33. Both conserve, both look fine in a demo, and the two groups now disagree about who owes what: the same dinner entered by two members in different orders produces different balances. After a few hundred expenses nobody can say why `a` is 12 units poorer than expected. Conservation was never violated, so no sum check notices; only the order-independence test and a deterministic tie-break catch it.

A second trace: no `multiplyExact`. A large total times 10 000 wraps in 64 bits, the floors come out small or negative, and `leftover` becomes huge or negative. With `multiplyExact` the whole bad call fails before any state changes.

## Trade-offs, with the answers hidden

| Decision | Chosen here | Alternative | The deciding fact |
| --- | --- | --- | --- |
| Representation | `long` minor units | `BigDecimal` | One currency, known unit; no fractional part to round |
| Rounding | Largest remainder, ties by id | Round each share, absorb the error in the payer | Must conserve and be deterministic |
| Balances | Derived from the log | Stored running totals | One source of truth; reads cost log length |
| Settlement | Greedy, at most n minus 1 transfers | Search for the minimum | Correct and cheap beats optimal and exponential |

**Prompt 1.** Why not just round each share to the nearest unit and give the payer the difference?

<details class="tradeoff-answer">
<summary>Answer</summary>

Rounding every share to the nearest unit can make the shares miss the total by a few units, and "fix the payer" then silently moves money between payer and everyone else. For one dinner that is a unit; across thousands of expenses it is a systematic bias against whoever pays most often. Largest remainder keeps every share within one unit of exact and distributes the unavoidable error by an explicit rule. "The payer absorbs the rounding" is acceptable only as a named business rule, not as an accident of arithmetic.

</details>

**Prompt 2.** Is deriving balances on every read acceptable?

<details class="tradeoff-answer">
<summary>Answer</summary>

Yes, while the log is short and reads are not hot: cost is linear in events and I2 holds by construction. When the log grows, use a cached running balance updated inside the same critical section as the append, or periodic snapshots plus a replay of the tail. Both need a test comparing the cached figure to a full recomputation, as in [model-based and differential testing](/java-lld/model-based-and-differential-testing/). Until measurements show the read cost matters, the derived view is safer.

</details>

**Prompt 3.** Why a greedy settlement plan instead of the minimum number of transfers?

<details class="tradeoff-answer">
<summary>Answer</summary>

Minimising transfers means finding the most disjoint subsets of members whose balances each sum to zero, a search over subsets that grows exponentially with group size. The greedy plan runs in about *n log n*, is deterministic, guarantees at most *n minus 1* transfers and always zeroes everyone. For friends the difference is usually one or two payments; a product might add exhaustive search only for small groups. The real mistake would be to claim optimality; this studio tests the weaker statement it can prove.

</details>

**Prompt 4.** Should `settle` reject an amount larger than the debt?

<details class="tradeoff-answer">
<summary>Answer</summary>

Here it does not. Overpaying is recorded as given and flips the sign of a balance, because the log records what people did, not what they should do. Rejecting it fails in practice: two members settle from stale screens, or one rounds up, and the system refuses a fact that already happened. A confirmation step is reasonable; the model should still hold the fact. If you do reject, read the balance under the same lock as the append, otherwise it is a check-then-act race of the kind in the [race conditions lesson](/java-lld/race-conditions-check-then-act-and-read-modify-write/).

</details>

## S7. Extensions

1. **Weighted shares.** "Two adults and one child pay 2, 2 and 1 parts" is a fourth strategy supplying integer weights and a denominator equal to their sum. It reuses `proportional` unchanged, the payoff of keeping all rounding in one function.
2. **Multiple currencies.** One `ExpenseGroup` per currency, or balances keyed by currency. Converting is a policy about *when* a rate is fixed and belongs outside this class.
3. **Read-heavy groups.** A snapshot or cached balance as in prompt 2, keeping full recomputation as a test oracle.
4. **Undo.** A reversal event that negates an earlier expense, keeping the log append-only. Shares are non-negative here, so this needs signed shares or a dedicated event type; decide which first.

## S8. Production boundary

Inside one JVM and one `ExpenseGroup`, the tests show conservation per expense, zero-sum balances, deterministic rounding and consistent reads. They show nothing about:

- **Several application instances.** Each would hold its own logs. Two instances need one shared, durable log; see [in-process atomicity versus database transactions](/java-lld/in-process-atomicity-versus-database-transactions/), [transaction boundaries](/system/learn/transaction-boundaries/) and [keys, constraints and invariants](/system/learn/keys-constraints-and-invariants/). A database can express "each expense's shares sum to its total" as part of a single transaction that inserts the expense and its share rows together.
- **Retries.** A mobile client that times out on `addExpense` and retries will add the dinner twice. Expense creation needs a client-supplied request id and a unique constraint, as in the [idempotent commands lesson](/java-lld/idempotent-commands-and-request-ids/) and the payments studio, which spells that out for money.
- **Restarts.** The logs are memory. A restart forgets every expense and settlement.
- **Authorisation.** Anyone with a reference can record an expense as anyone.
- **Ledger of record.** A settlement tool among friends is not one; the [payments and ledger studio](/java-lld/case-payments-and-ledger/) shows what a balanced ledger adds.

For the key-and-invariant view of the same model, see [requirements and invariants](/system/learn/requirements-and-invariants/). The in-process version taught here is what you write inside the aggregate; the database transaction is what makes it true across processes.

## Exercise: timed cold rerun

Set a 45-minute timer, close this page and the source, and rebuild expense splitting for one currency.

Acceptance criteria:

- Integer minor units; an `Expense` that cannot be constructed unless its shares sum to the total.
- Equal and percent splits with a deterministic largest-remainder rule, a table test (100 over three, 101 over three, a one-unit total) and a test that participant order does not matter.
- `Math.multiplyExact` or equivalent, with a test that an overflowing total throws and leaves the group unchanged.
- Derived balances and a seeded random workload asserting after every step that balances sum to zero, with the seed in the message.
- A settlement plan with a tested bound on its length and a written sentence saying it is not minimal.
- One `@RepeatedTest(50)` race test with a `@Timeout`, and one deterministic forced-interleaving test with latches and no `sleep`.

<details class="knowledge-check">
<summary>Why do the leftover units go to the largest remainders with a tie-break on id, and why must the `Expense` constructor check the sum even though the strategy already allocated correctly?</summary>

Floors alone lose units: the floors of the exact shares sum to less than the total by a whole number smaller than the number of members. Largest remainder distributes exactly that many units one at a time to the members whose exact share was furthest above their floor, so every share is within one unit of exact and the sum is restored. Equal remainders are common (an equal split has all of them equal), so a fixed tie-break on member id is what makes the result a function of the inputs rather than of list order or sort stability; without it two replicas could disagree about who pays the extra unit. The constructor check is a second, independent line of defence: strategies are code and can be wrong, `Exact` takes numbers straight from a caller, and a future strategy might be added, but an `Expense` that does not sum to its total would break the zero-sum balance invariant for the whole group. Putting the invariant in the type means it holds for every expense however produced.

</details>

**Takeaway:** keep money in integer minor units, put all rounding in one deterministic function that hands out every unit, let a type constructor enforce conservation so no strategy can bypass it, derive balances from an append-only log so the zero-sum property holds by construction, and claim only the settlement bound you can test.

Evidence: source in [SplitStrategy.java](/examples/java-lld/src/main/java/lld/cases/expenses/SplitStrategy.java), [Expense.java](/examples/java-lld/src/main/java/lld/cases/expenses/Expense.java) and [ExpenseGroup.java](/examples/java-lld/src/main/java/lld/cases/expenses/ExpenseGroup.java); tests in [ExpenseGroupTest.java](/examples/java-lld/src/test/java/lld/cases/expenses/ExpenseGroupTest.java). Run `mvn -Dtest='lld.cases.expenses.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 63 invocations, 0 failures, including one `@RepeatedTest(50)` race and one forced-interleaving test. This is the author's own run, not an independent review.

## References

[^money]: Martin Fowler, [Money](https://martinfowler.com/eaaCatalog/money.html): mainstream languages have no first-class money data type; this causes problems with currencies and, more subtly, with rounding; "Monetary calculations are often rounded to the smallest currency unit. When you do this it's easy to lose pennies"; a Money class can fix these problems.
[^bigdecimal]: Oracle, Java SE 21 API, [`BigDecimal`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/math/BigDecimal.html): immutable, arbitrary-precision signed decimal numbers made of an unscaled value and a 32-bit integer scale, with operations for arithmetic, scale manipulation and rounding, and eight rounding modes.
[^math]: Oracle, Java SE 21 API, [`Math`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html): "the methods whose names end with Exact throw an ArithmeticException when the results overflow", so `addExact`, `subtractExact` and `multiplyExact` fail loudly where the plain operators wrap.
[^lock]: Oracle, Java SE 21 API, [`ReentrantLock`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/ReentrantLock.html): a lock is owned by the thread that last successfully locked it and has not yet unlocked it; the documented usage pattern calls `lock()` and then `unlock()` in a `finally` block.
[^jls]: Java Language Specification, Java SE 21, [§17.4.5 Happens-before Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5): an unlock on a monitor happens-before every subsequent lock on that monitor.
[^conc]: Oracle, Java SE 21 API, [`java.util.concurrent` package summary, Memory Consistency Properties](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/package-summary.html): actions in a thread prior to releasing a `Lock` happen-before actions following a successful lock acquisition in another thread.
[^junit]: JUnit User Guide, [Repeated Tests](https://docs.junit.org/current/user-guide/#writing-tests-repeated-tests) and [Timeouts](https://docs.junit.org/current/user-guide/#writing-tests-declarative-timeouts): `@RepeatedTest` declares a fixed number of repetitions, each run as its own invocation; `@Timeout` fails a test that exceeds the declared duration.
