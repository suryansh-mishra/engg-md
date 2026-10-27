---
title: "Case: a vending machine"
subtitle: "A state machine with money in it: exact change from a limited coin stock, a ledger that always balances, and the one outcome the hardware cannot tell you."
description: "Build a single-user vending machine in Java 21: three states, a transition matrix test, bounded exact change-making where greedy fails, cash conservation, and a dispense step with a known-failure path and an unknown-outcome escrow path."
readingTime: "28 min"
---

A vending machine is a state machine, but the state diagram is the easy part. The hard parts are arithmetic and hardware: which coins are in the machine, whether the change you owe can be paid with them, and what to do when the motor ran and the sensor never answered. This studio builds all three, and its distinctive rule is that nothing is hidden: the last case is modelled as a state, not wished away.

You should have done [the parking lot studio](/java-lld/case-parking-lot/) first. The loop is the same, and the package here, `lld.cases.vending`, is independent of the parking code. State machines are covered in [state machines and legal transitions](/java-lld/state-machines-and-legal-transitions/), and the transition-matrix test style comes from [table-driven and state-machine tests](/java-lld/table-driven-and-state-machine-tests/).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-vending-machine.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-vending-machine.svg" width="960" height="540" loading="lazy" alt="State diagram with IDLE, CREDITED and FAULT. A confirmed drop or a known failure returns to IDLE, an unknown outcome moves to FAULT with the inserted coins in escrow until the operator resolves it. Below, the cash ledger identity and a change example where greedy fails and a bounded search succeeds." /></a>
  <figcaption>Figure 1. Three states. The FAULT state exists because a dispenser timeout is neither a success nor a failure. The ledger identity holds in every state.</figcaption>
</figure>

## S0. Clarify and scope

**Requirements (six).**

1. A machine has named slots, each with a price in cents and a stock count.
2. It accepts coins of a fixed set of denominations and tracks the customer's credit, up to a maximum.
3. `select(slot)` sells the item when stock and credit allow, and pays back the correct change from the coins the machine actually holds.
4. `cancel()` returns the customer's coins.
5. If the item definitely did not drop, the customer gets the same coins back. If the outcome is unknown, the money is held and the machine stops selling.
6. Money is conserved: no coin appears or vanishes in any command.

**Non-goals.** Card or contactless payment; telemetry and remote monitoring; a restocking UI; multiple simultaneous customers; coin validation hardware. Each is a real feature that would change a different layer. Stating them keeps the model small.

**Assumptions.** Amounts are whole cents. The machine has one customer at a time. The float (the coins it starts with) is part of its state. The dispenser is a port; real motor control is out of scope.

## S1. Model

| Concept | Kind | Owner | Notes |
| --- | --- | --- | --- |
| `Coin` | value (record) | none | A denomination in cents, ordered by value. |
| `Coins` | value (record) | none | An immutable multiset: denomination to count. `plus`, `minus`, `value`. |
| `SlotSpec` | value (record) | the machine's catalog | Name, price, initial quantity. |
| `Outcome` | sealed interface | none | `Credited`, `Sold`, `Refunded`, `Held`, `Resolved`, `Rejected`. |
| `ChangeMaker` | strategy port | injected | `Optional<Coins> makeChange(long amount, Coins available)`. |
| `Dispenser` | hardware port | injected | Returns normally, or throws one of two checked exceptions. |
| `Ledger` | value (record) | derived on demand | Cumulative inserted, revenue, returned, escrow and credit. |
| `VendingMachine` | aggregate root | itself | Owns stock, session coins, state, quantities, pending sale. |

Commands return an `Outcome` instead of throwing. A refused command, such as selecting with no credit, is an ordinary event in a vending machine, not an exceptional one, and a sealed result type lets the caller (and the test) switch over every case. A sealed interface restricts which classes may implement it, which is why the compiler can check that a `switch` covers all outcomes.[^jls8-sealed] The earlier lesson on [commands, results and domain events](/java-lld/commands-results-and-domain-events/) discusses when a result type beats an exception.

The two hardware exceptions are the key modelling decision. `DispenseFailedException` means the item definitely did not drop (a jam reported before the spiral turned). `DispenseUncertainException` means nobody knows (the motor ran and the drop sensor timed out). A single `DispenseException` would force the machine to guess. Normal return means the drop sensor confirmed delivery.

## S2. API and contract

| Method | Precondition | Result | Notes |
| --- | --- | --- | --- |
| `insertCoin(coin)` | not FAULT, coin accepted, credit within limit | `Credited(total)` or `Rejected(reason)` | Moves IDLE to CREDITED. |
| `select(slot)` | state CREDITED, known slot, stock, credit, change possible | `Sold`, `Refunded`, `Held` or `Rejected` | The only command that calls the dispenser. |
| `cancel()` | state CREDITED | `Refunded(coins, CANCELLED)` | |
| `resolveFault(delivered)` | state FAULT | `Resolved(delivered, coins)` | Operator action. |
| `state()`, `quantity(slot)`, `ledger()` | none | snapshots | Read-only. |
| `coinStock()`, `coinsHeldValue()` | none | snapshots | Audit queries used by tests and an operator screen. |

That is nine public methods, one over the studio's cap of eight. The two audit queries could be folded into one `audit()` snapshot; they are kept separate because the tests read them independently, and the overshoot is stated rather than hidden.

**Thread-safety statement.** Every public method is `synchronized`, so commands from different threads are serialized. A synchronized instance method acquires the monitor of the object it is invoked on and releases it on exit, and unlock-to-lock gives a happens-before edge,[^jls17] so each command sees the complete effect of the previous one. Serializing is correct here because the stated stance is a single customer. It is not a concurrency design for a fleet of users, and the lesson does not pretend it is.

## S3. State and invariants

The three states are `IDLE` (no credit), `CREDITED` (coins inserted, no sale yet) and `FAULT` (a dispense had an unknown outcome and the money is held). The matrix below is not decoration. The code tests every state and event pair, so an impossible transition is a failing test rather than a code-review judgment.

| State | `insertCoin` | `select` | `cancel` | `resolveFault` |
| --- | --- | --- | --- | --- |
| IDLE | Credited, to CREDITED | Rejected `NO_CREDIT` | Rejected `NO_CREDIT` | Rejected `NO_FAULT` |
| CREDITED | Credited, stays | Sold, Refunded or Held; or Rejected `INSUFFICIENT_CREDIT` and others | Refunded, to IDLE | Rejected `NO_FAULT` |
| FAULT | Rejected `OUT_OF_SERVICE` | Rejected `OUT_OF_SERVICE` | Rejected `OUT_OF_SERVICE` | Resolved, to IDLE |

| # | Invariant | Enforced by |
| --- | --- | --- |
| V1 | Cash conservation: `inserted == revenue + returned + escrow + credit` | `Ledger.balanced()`, asserted after every command in the matrix and random tests |
| V2 | Stock never negative; decremented only on a confirmed sale | `commitSale`; `quantities.merge(..., -1, ...)` is reached only after `dispense` returned or an operator confirmed |
| V3 | Change paid is always available | `makeChange` receives `stock + session` coins; `requireValidPlan` re-checks the plan before any hardware call |
| V4 | Inserted coins enter the stock only when a sale commits | `commitSale`; refunds return `session` untouched |
| V5 | A rejected command changes nothing | each `Rejected` return precedes any assignment; checked by the matrix test |
| V6 | In FAULT no command except `resolveFault` proceeds | the first line of each command |

The ledger record states the conservation law in its own documentation: every accepted cent is either earned, paid back, held in escrow, or still credit in the open session.

```java
public record Ledger(long inserted, long revenue, long returned, long escrow, long credit) {
    public boolean balanced() {
        return inserted == revenue + returned + escrow + credit;
    }
}
```

## S4. Core mechanism: change from a limited stock

### Why greedy is not the algorithm

The intuitive rule is to repay with the largest coin that fits, then repeat. For many real currencies that is optimal, but not for every coin system. The standard example is denominations 25, 10 and 1: to make 40, greedy takes 25, 10 and five 1s (seven coins) while four 10s is better. A coin system where greedy is always optimal is called canonical.[^change] That is the first reason not to rely on greedy.

A vending machine has a second, more important problem: its stock is *limited*. Suppose the machine holds one 25-cent coin and three 10-cent coins and owes 30. Greedy takes the 25, is left owing 5, has no 5, and reports that change is impossible. Three 10s would have worked. Greedy fails here even in a canonical system, because it commits to a coin that the remaining stock cannot complete. Two tests pin both effects:

```java
    @Test
    void greedyIsNotOptimalForANonCanonicalCoinSystem() {
        Coins plenty = coins(25, 10, 10, 10, 1, 10);
        Coins greedyAnswer = greedy.makeChange(40, plenty).orElseThrow();
        Coins minimalAnswer = minimal.makeChange(40, plenty).orElseThrow();
        assertEquals(7, greedyAnswer.size());
        assertEquals(4, minimalAnswer.size());
        assertEquals(coins(10, 4), minimalAnswer);
    }
```

The source of the 25/10/1 example is a secondary reference. The limited-stock failure is the studio's own test, which is why the machine's behaviour on it is asserted directly, not cited.

### The exact bounded algorithm

`GreedyChangeMaker` stays in the package as an exhibit and as a test oracle. The machine uses `MinCoinChangeMaker`, which solves the bounded problem exactly with dynamic programming: for each denomination in turn, for each partial sum, try using 0 up to *stock* coins of that denomination and keep the fewest total coins. The change-making problem is weakly NP-hard but solvable in pseudo-polynomial time by dynamic programming,[^change] which is why the cost is stated in the class documentation as O(D·A·C) for D denominations, amount A and at most C usable coins per denomination, and why the amount is capped (`MAX_AMOUNT` is 1,000,000 cents). The machine's maximum credit is far below that.

```java
        for (int i = 0; i < usable.size(); i++) {
            int value = usable.get(i).cents();
            int stock = available.count(usable.get(i));
            int[] current = new int[target + 1];
            for (int sum = 0; sum <= target; sum++) {
                int best = UNREACHABLE;
                for (int k = 0; k <= stock && (long) k * value <= sum; k++) {
                    int coinsBefore = previous[sum - k * value];
                    if (coinsBefore != UNREACHABLE && coinsBefore + k < best) {
                        best = coinsBefore + k;
                        chosenCount[i][sum] = k;
                    }
                }
                current[sum] = best;
            }
            previous = current;
        }
```

`previous` holds the best coin count for each sum using only the denominations processed so far; `chosenCount` records how many coins of denomination *i* produced that best, so the answer is rebuilt by walking back from the last denomination. A fifth test compares it against exhaustive search on seeded random instances and asserts it never uses more coins than are in stock.

One non-obvious choice: the pool passed to the change maker is `stock.plus(session)`, not just `stock`. The customer's own inserted coins may be paid back as change, which matters for a machine with an empty float. A test builds that case: float empty, customer inserts 25, 25, 10, 10, 5 for a 65-cent item, and receives a 10 back.

### Ordering inside `select`

The distinctive rule of the machine is the order of work in `select`:

```java
        Coins pool = stock.plus(session);
        Optional<Coins> plan = changeMaker.makeChange(credit - spec.price(), pool);
        if (plan.isEmpty()) {
            return new Outcome.Rejected(Reason.CANNOT_MAKE_CHANGE);
        }
        Coins change = plan.get();
        requireValidPlan(change, credit - spec.price(), pool);

        PendingSale sale = new PendingSale(slot, spec.price(), session, change);
        try {
            dispenser.dispense(slot);
        } catch (DispenseFailedException e) {
            return refundSession(RefundReason.DISPENSE_FAILED);
        } catch (DispenseUncertainException e) {
            return hold(sale);
        } catch (RuntimeException e) {
            hold(sale);
            throw e;
        }
        return commitSale(sale);
```

Everything that can be refused is refused first: state, slot, stock, credit, whether change can be made. The change plan is computed and *validated* before the hardware moves, so a buggy change maker is caught with no physical effect. Only then does the machine call the dispenser. After a confirmed drop, `commitSale` does nothing but reassign fields:

```java
    private Outcome commitSale(PendingSale sale) {
        stock = stock.plus(sale.inserted()).minus(sale.change());
        quantities.merge(sale.slot(), -1, Integer::sum);
        revenue += sale.price();
        returned += sale.change().value();
        session = Coins.empty();
        state = State.IDLE;
        return new Outcome.Sold(sale.slot(), sale.price(), sale.change());
    }
```

The method cannot fail halfway, because the only step that could fail was `minus`, and that cannot underflow because the plan was drawn from the pool. This is the same compute-then-commit shape as the parking lot, applied to cash instead of spots, and [failure atomicity](/java-lld/failure-atomicity-and-exception-guarantees/) names the idea.

## S5. Concurrency and failure

### The three dispenser outcomes

The failure behaviour is three different state changes for three different pieces of knowledge:

| The hardware says | The machine knows | The machine does | State after |
| --- | --- | --- | --- |
| returns normally | item dropped | `commitSale`: take coins into stock, pay change, decrement stock | IDLE |
| `DispenseFailedException` | item did not drop | `refundSession`: return exactly the inserted coins, nothing else changes | IDLE |
| `DispenseUncertainException` | nothing | `hold`: keep the coins as escrow, stop accepting commands | FAULT |
| any other `RuntimeException` | nothing, and a bug | `hold`, then rethrow | FAULT |

The last row is easy to miss. An unexpected crash in the dispenser code is also an unknown outcome, so the machine holds the money and still propagates the exception, rather than catching it and returning a cheerful result. Swallowing it would break the rule that errors are never converted into success-shaped fallbacks.

### A concrete failure trace

Float: 4 nickels, 4 dimes, 4 quarters. The customer inserts two 100-cent coins for a 150-cent cola, and the dispenser reports an uncertain outcome. These are the actual assertions from `anUnknownDispenseOutcomeHoldsEscrowUntilTheOperatorDecides`:

| Step | Event | State | Ledger (inserted, revenue, returned, escrow, credit) | Cola stock |
| --- | --- | --- | --- | --- |
| 1 | two 100 coins inserted | CREDITED | 200, 0, 0, 0, 200 | 2 |
| 2 | `select("A1")`, dispenser uncertain | FAULT | 200, 0, 0, 200, 0 | 2 |
| 3 | `resolveFault(true)` | IDLE | 200, 150, 50, 0, 0 | 1 |

At step 2 the stock is not decremented and the revenue is not recorded, because the machine does not know yet whether either is true. The conservation identity holds at every row: at step 2 the 200 cents are in the escrow column. The operator then looks inside the machine. If the item was delivered, `resolveFault(true)` completes the sale and pays two quarters change. If it was not, `resolveFault(false)` refunds both coins. The test runs both paths and asserts the ledger after each.

This is the heart of the studio's distinctive risk. The machine cannot determine the truth, so it does not invent it. In larger systems the same shape appears whenever a call times out after the other side may have acted; the HLD lesson on [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) explains why a timeout is not a failure. Here the "resolution" is a human operator, in a payment system it is a reconciliation query or an idempotent retry.

### Which guard, and the dispenser under the lock

The machine's monitor guards every field. The dispenser is called while holding it, on purpose: no other command may observe a half-finished sale. That has a cost, which is that a slow motor blocks `state()` calls too, and the docs say so. For a single-user machine the cost is zero. If you want an `insertCoin` during the dispense to be rejected rather than blocked, that is a different design, with an explicit `DISPENSING` state, and S7 treats it as an extension.

**The concurrency tests.** Because commands are serialized, every interleaving is equivalent to some sequential order, so the tests assert properties that hold for all of them. In the two-thread test, two workers are released together by a `CountDownLatch` and each inserts 500 nickels; afterwards the ledger must be exactly `Ledger(5000, 0, 0, 0, 5000)` and the held value 5,000, so no insertion was lost. A seeded random test runs 4,000 random commands (inserts, selects, cancels, resolves) for each of four seeds against randomly behaving hardware, asserts conservation and non-negative stock after each step, puts the seed and step in every failure message, and asserts that every outcome kind occurred, so the test cannot pass by never exercising a path.

## S6. Tests

The package has 37 test methods in three classes (and a scripted fake dispenser used by all of them). The two-thread test carries `@RepeatedTest(50)`, so one run executes 36 + 50 = 86 test cases.

| Class | Tests | Covers |
| --- | --- | --- |
| `VendingMachineTest` | 30 | 20-row transition matrix (parameterized), sale and change, change-impossible refusal, exact versus greedy machine, known failure, unknown outcome with both resolutions, dispenser crash, lying change maker, rejections without side effects, construction rules |
| `ChangeMakerTest` | 5 | greedy non-optimality, limited-stock failure, truly impossible amounts, bounds, exhaustive-search comparison |
| `VendingInvariantTest` | 2 | seeded random command sequences, two-thread serialization |

The matrix test is generated from one table and checks the same four things per row: the outcome, the resulting state, that the ledger balances, and, for rejections, that ledger, held value and coin stock are all unchanged. A representative row is:

```java
                Arguments.of(Setup.FAULT, Event.INSERT_25, "Rejected:OUT_OF_SERVICE", State.FAULT),
```

The tests use no mock library. `ScriptedDispenser` is a hand-written fake that replays a planned list of results (normal, failed, uncertain or crash) and records the slots it was asked to dispense, so a test can assert that *no* dispense happened when change was impossible.

**Evidence from the run that produced this lesson.** JDK 21.0.13, JUnit 6.1.3, from `public/examples/java-lld`:

```bash
mvn -Dtest='lld.cases.vending.*Test' test
```

Result: 86 test executions from 37 methods, 0 failures, 0 errors, 0 skipped, a fraction of a second of test time. The two-thread test ran 50 times with no failure; the random-sequence test is seeded and deterministic, so repeating it would add nothing.

## S7. Extensions and what they break

1. **A `DISPENSING` state so other commands are refused instead of blocked.** The machine would release its monitor around the hardware call, so the matrix gains a row and V2 and V4 must hold across a window where state is `DISPENSING`. Cancel during dispensing needs a rule. Every new state multiplies the test matrix, which is the cost the table test makes visible.
2. **Cashless payment alongside coins.** A card authorization is an external call with its own unknown outcome, so "money in" is no longer a coin multiset and V1 needs a second ledger. It is the beginning of the later payments studio, where idempotency keys and a double-entry ledger take over.

## S8. Production boundary

On a real machine the two exceptions are the whole truth you will get from the hardware, and the escrow state would be persisted so a power loss in FAULT does not lose the held money. With networked machines the settlement becomes a message with a request id, which is the subject of [idempotent commands and request ids](/java-lld/idempotent-commands-and-request-ids/); see also the system-design lessons on [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) and [idempotent consumers](/system/learn/idempotent-consumers/), and how [sagas and compensation](/system/learn/sagas-and-compensation/) undo a step that cannot be rolled back.

## Trade-off prompts

Write your own answer first; the hidden answers are in the check block below.

1. **State pattern or transition table.** The machine uses an enum and `if` statements per command. When would you replace that with the state pattern, and when with a table of transitions?
2. **When is greedy change-making correct, and when is it not?** Give both conditions, and say what you would test to know which situation you are in.
3. **The motor fails after money is accepted. What is the state?** Distinguish a known failure from an unknown outcome and say what the ledger shows.
4. **Dispense under the lock or outside it.** What does each choice cost, and what extra state would you need to hold the dispenser call outside the monitor?

| Decision | Chosen here | Alternative | What the alternative costs |
| --- | --- | --- | --- |
| State representation | Enum plus per-command checks | State pattern (one class per state) | More classes; wins when states carry behaviour and data of their own |
| Change algorithm | Bounded DP | Greedy | Not optimal on some coin systems and wrong on limited stock |
| Failure representation | Two checked exceptions | One exception | Machine would have to guess |
| Result style | Sealed `Outcome` | Exceptions for refusals | Refusals are normal events; exceptions add noise |
| Dispenser call | Under the monitor | Outside, with a `DISPENSING` state | Extra state, more matrix rows |

## Exercise: rerun it from a blank file in 45 minutes

Start from an empty `VendingMachine.java`. Time-box: 45 minutes. You are done when your tests satisfy every criterion.

**Acceptance criteria.**

1. Six requirements and at least three non-goals written before coding.
2. States `IDLE`, `CREDITED` and `FAULT`, with a parameterized transition-matrix test covering every state and event pair (at least 15 rows) that also asserts the ledger balances.
3. A `ChangeMaker` port with a greedy implementation and a bounded exact implementation. Tests show a case where they differ and a case with limited stock where greedy reports impossible.
4. A `Dispenser` fake with three outcomes (confirmed, known failure, unknown). A known failure refunds the same coins and changes no stock; an unknown outcome holds escrow and blocks other commands until resolved.
5. A test showing that when change is impossible the dispenser is never called.
6. A seeded random test with the seed in its failure messages, asserting the conservation identity after every command.
7. Money is `long` cents; no `double` appears.
8. A written note listing which of the nine or fewer public methods are commands and which are queries.

<details class="knowledge-check">
<summary>Answers to the four trade-off prompts, and a self-check for the rerun</summary>

**1. State pattern or transition table.** With three states and four commands, an enum and per-command checks are the clearest option, and the matrix test makes the table explicit. Move to the state pattern when each state has its own data and behaviour that would otherwise be scattered across `if` chains, for example a `DISPENSING` state with a timer. A pure transition table (state and event to next state and action) fits when transitions are numerous and configurable, such as a protocol; it is weak when the action needs rich arguments, as `select` does. The decision rule is where the variation lives: in behaviour (pattern), in data (table), or hardly at all (enum).

**2. Greedy change-making.** Greedy is correct only when the coin system is canonical (such as typical real currencies) and the machine has enough of every coin that the greedy choice can always be completed. It is wrong for a non-canonical system (25, 10 and 1 for 40 cents yields seven coins instead of four) and wrong for limited stock (one 25 and three 10s for 30 yields "impossible" although 10+10+10 works). The test that tells you: compare greedy against an exhaustive or DP oracle on random stocks; any disagreement shows the machine must use the exact algorithm.

**3. The motor fails after money is accepted.** It depends on what the hardware knows. If it reports the item definitely did not drop, the state returns to IDLE, the same coins are refunded and the ledger shows them as returned. If the outcome is unknown, the state is FAULT, the inserted money is escrow in the ledger, stock is not decremented and revenue is not recorded, and an operator resolves it with `resolveFault`. Treating "unknown" as either success or failure would either lose the customer's money or give away stock.

**4. Dispense under the lock or outside it.** Under the monitor is simple: no command can see a half-finished sale, and the invariant argument is one sentence. The cost is that every other call waits for the motor, which is irrelevant for one user. Outside the lock needs an explicit `DISPENSING` state with its own transitions (what does `cancel` mean now?), plus a rule for the stock and credit reserved during the call, and the matrix grows. Choose it only if responsiveness during the dispense is a requirement.

**Self-check for the rerun.** Your solution should satisfy these: all refusal checks come before the dispenser call; `commitSale` only assigns fields; the pool for change includes the session coins; `inserted == revenue + returned + escrow + credit` holds after every command, including `Held`; a rejected command leaves ledger, stock and held value untouched; the unexpected-exception path holds escrow and rethrows.

</details>

**Takeaway:** a vending machine is correct when every cent is accounted for in every state and every step that can fail happens before any state changes. Greedy change-making is an exhibit, not an algorithm. The dispenser's "I do not know" is a state of the machine, not an exception to be swallowed.

Source: [`VendingMachine.java`](/examples/java-lld/src/main/java/lld/cases/vending/VendingMachine.java), [`MinCoinChangeMaker.java`](/examples/java-lld/src/main/java/lld/cases/vending/MinCoinChangeMaker.java), [`Ledger.java`](/examples/java-lld/src/main/java/lld/cases/vending/Ledger.java), [`VendingMachineTest.java`](/examples/java-lld/src/test/java/lld/cases/vending/VendingMachineTest.java). Run `mvn -Dtest='lld.cases.vending.*Test' test` from `public/examples/java-lld`. Next: [a library](/java-lld/case-library-system/), where one real-world thing is two different things in the model.

## References

[^jls8-sealed]: Oracle, [The Java Language Specification, Java SE 21, chapter 8, section 8.1.6 "Permitted Direct Subclasses"](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html): sealed classes and interfaces, and the implicit finality of records and enum classes that implement a sealed interface.
[^jls17]: Oracle, [The Java Language Specification, Java SE 21, chapter 17](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html), sections 17.1 (a synchronized instance method locks the monitor of the receiver) and 17.4.5 (an unlock synchronizes-with subsequent locks of the same monitor).
[^change]: Wikipedia, [Change-making problem](https://en.wikipedia.org/wiki/Change-making_problem), sections "Methods of solving" and "Greedy method" (secondary source): greedy is optimal for many real coin systems but not arbitrary ones, the 25/10/1 example for 40 cents, canonical coin systems, and weakly NP-hard with a pseudo-polynomial dynamic-programming solution.
