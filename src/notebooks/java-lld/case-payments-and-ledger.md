---
title: "Case: payments and a ledger"
subtitle: "The hard case in payments is not the happy path. It is what you do when you do not know whether the charge happened. Record intent first, retry by asking, and keep money in an append-only balanced ledger."
description: "Build an in-process payment service with idempotency keys and request fingerprints, a payment state machine, a gateway port with unknown outcomes resolved by lookup instead of blind retry, and a double-entry ledger; every guarantee is scoped to one JVM and the crash window is named."
readingTime: "24 min"
---

Take the simplest payment: authorise a card for ten dollars. The service calls a payment processor over a network. The call may succeed, be declined, or **time out**. The first two are answers. The third is not: a timeout says only that *you did not receive an answer*. The processor may never have seen the request, or it may have charged the card and lost its reply on the way back. From where you stand, those two worlds look identical.

If your code treats the timeout as a failure and retries, then in the second world the customer is charged twice. If it treats it as success, then in the first world the order ships without payment. Most of what makes payment code hard is the discipline needed to avoid both mistakes, and the discipline is about state and identity more than it is about money.

This studio builds a bounded Java 21 version: a payment state machine, idempotency keys with request fingerprints, a gateway *port* whose outcomes include "unknown", a lookup-based resolution path, and an append-only double-entry ledger. Everything runs in memory against a scripted fake gateway. It is a teaching model of the control flow, **not** a payments system: real card handling, regulation, reconciliation with a processor, and durability are all out of scope, and the last section says where they begin.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-payments-and-ledger.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-payments-and-ledger.svg" width="960" height="540" loading="lazy" alt="Top: record the operation and a stable token, call the gateway which applies the charge, the response is lost, the operation is IN_DOUBT. A retry with the same key looks the token up: Found applies the outcome, NeverReceived resends with the same token, StillUnknown stays in doubt. A broken alternative with a fresh token per retry produces three charges. Bottom: a capture and a refund as balanced debit and credit postings with totals of 1400 each." /></a>
  <figcaption>Figure 1. Intent and its token are recorded before the call. After a timeout the service asks the processor what it knows instead of sending again.</figcaption>
</figure>

## S0. Scope

Six requirements:

1. `authorize`, `capture` and `refund` commands on a payment, with a legal-transition state machine.
2. Every command carries an **idempotency key**; repeating a key returns the first outcome and does not repeat the effect.
3. Reusing a key for a *different* request is rejected, not silently accepted.
4. A gateway timeout or exception is an **unknown outcome**, visible to the caller, and resolved by looking the operation up, never by sending it again blind.
5. Capture and refund post balanced double-entry journal entries to an append-only ledger.
6. Amounts are integers in minor units of one currency; no floating point.

Non-goals:

- No real processor, card data, 3-D Secure, chargebacks, partial captures or multi-currency.
- No persistence. The crash window between a processor approval and the local state update is the *named boundary*, not something this class solves.
- No asynchronous webhooks. Confirmation is synchronous in the model, and a prompt below asks you to argue about the alternative.
- No concurrency between payments beyond independence: different payments never contend, and one payment's commands are serialised.

## S1. Model

Money is `Money(Currency, long minor)`: a record that rejects negative amounts, uses `Math.addExact` and `subtractExact` so overflow throws instead of wrapping, and refuses to compare or add across currencies. Fowler's description of the Money pattern gives the motivation: mainstream languages have no first-class money type, which causes problems around currencies and, more subtly, rounding, since calculations are often rounded to the smallest currency unit and "it's easy to lose pennies".[^money] An integer count of the smallest unit side-steps the rounding question for amounts that are never divided; the [expense-splitting studio](/java-lld/case-expense-splitting/) deals with the cases that are.

The state is split across a few types. `PaymentStatus` has NEW, AUTHORIZED, CAPTURED, REFUNDED and DECLINED. `OperationKind` is AUTHORIZE, CAPTURE or REFUND. `OperationStatus` is IN_DOUBT, APPROVED or DECLINED. An **operation** is one attempt to make the processor do something. It has an idempotency key, a kind, an amount, a **stable token** and a status. A payment is a status, three money totals (authorised, captured, refunded) and a list of operations. The distinction between *payment* and *operation* is the point of the model: a payment's status describes what we know, while an operation's status says whether a particular request has a definite answer yet.

The gateway port encodes unknown outcomes in its types, which is a better place for them than in comments:

```java
sealed interface Outcome permits Approved, Declined, Unknown { }
record Approved(String providerRef) implements Outcome { }
record Declined(String reason) implements Outcome { }
record Unknown(String detail) implements Outcome { }

sealed interface Lookup permits Found, NeverReceived, StillUnknown { }
```

Because both are sealed, a `switch` over them must be exhaustive, so the compiler rejects code that forgets the unknown case. That is the [records, enums and sealed types lesson](/java-lld/records-enums-and-sealed-types/) used for a real purpose: make the dangerous state impossible to ignore.

The port's documentation states a **contract** the service depends on: `submit` is idempotent per token, so a repeated token never produces a second effect, and `lookup` reports what the processor knows about a token. This is an assumption about the outside world, and the lesson is explicit that the model is only as safe as the processor honouring it. Real processors expose exactly this kind of facility; Stripe's documentation describes saving the result of the first request made with a given idempotency key and returning the saved response to retries.[^stripe]

## S2. API

```java
public PaymentResult authorize(String key, Money amount)
public PaymentResult capture(String key, PaymentId id, Money amount)
public PaymentResult refund(String key, PaymentId id, Money amount)
public PaymentResult resolve(PaymentId id)
public Optional<Payment> payment(PaymentId id)
public List<Operation> operations(PaymentId id)
```

Six methods, plus the `Ledger` (append and balance queries). Decisions that callers will rely on:

- A `PaymentResult` carries the payment snapshot, the operation snapshot and a `replayed` flag, so the caller can tell a fresh execution from a replay of an earlier key.
- Keys are 1 to 255 non-blank characters. The limit is not arbitrary: Stripe documents keys of up to 255 characters, and a bounded key keeps the idempotency table's memory predictable.[^stripe]
- Commands never return "failure" for an unknown outcome. They return an operation with status IN_DOUBT and a detail string, because an exception would suggest the effect did not happen.
- `resolve(id)` is the explicit "go and ask the processor" call for a payment with an in-doubt operation; it throws if nothing is in doubt.

## S3. State and invariants

State machine: NEW to AUTHORIZED to CAPTURED to REFUNDED, with DECLINED terminal from NEW. A partial refund leaves the payment CAPTURED; the final refund that makes refunded equal captured moves it to REFUNDED.

Invariants:

- A payment has at most one in-doubt operation, and while it exists, new commands on that payment are refused with `OperationInDoubtException`. Without this rule, a capture could be issued against an authorisation whose own outcome is unknown.
- Captured never exceeds authorised, and refunded never exceeds captured.
- Every operation has a token assigned *before* the gateway is called, and the token never changes.
- A key maps to exactly one request fingerprint and one payment, forever.
- **Ledger:** total debits equal total credits, always; entries are never updated or deleted.

The last invariant is enforced where it cannot be forgotten, in the constructor of the entry type:

```java
if (debits != credits) {
    throw new IllegalArgumentException("unbalanced entry: debits " + debits + " != credits " + credits);
}
```

A `JournalEntry` also needs at least two postings and a single currency, so an unbalanced entry is not a bug that a test might catch later; it is a value that cannot be constructed. The `Ledger` itself is append-only and has no stored balance: `balance(account)` folds over the entries. A mutable `balance` field is the alternative, and a trade-off prompt below explains why it is the worse default.

## S4. Core mechanism

### Record intent and a token before calling out

```java
private OpState record(PaymentState payment, String key, OperationKind kind, Money amount) {
    String token = "pay-" + payment.id.value() + "-op-" + (payment.operations.size() + 1);
    OpState op = new OpState(key, kind, amount, token);
    payment.operations.add(op);
    return op;
}
```

The operation starts life as IN_DOUBT with detail "not yet sent". That seems odd until you see the invariant it protects: **an operation exists in the table before the network call**, so no code path can reach the network without a recorded token. If the process dies, or the call times out, or the response is lost, the next attempt finds the operation and the token. The token is derived from the payment id and the operation's position, so it is deterministic and stable.

### Submit, and treat every failure as unknown

```java
PaymentGateway.Outcome outcome;
try {
    outcome = gateway.submit(
            new PaymentGateway.GatewayRequest(op.token, op.kind, payment.authorizationRef, op.amount));
} catch (RuntimeException failure) {
    outcome = new PaymentGateway.Unknown("gateway call failed: " + failure);
}
apply(payment, op, outcome);
```

A `RuntimeException` from the gateway is *not* a decline. It means a transport failure of some kind (reset, timeout, a bug on the way), and from the caller's side it is exactly as informative as a timeout: it says nothing about whether the effect happened. The code maps it to `Unknown` and keeps the exception text as detail so it is visible to whoever calls `operations(id)`.

### Settle by looking up, never by resubmitting blind

When the same key arrives again, or when `resolve` is called, an IN_DOUBT operation is settled by asking the gateway about the **token**:

```java
switch (lookup) {
    case PaymentGateway.Found found -> apply(payment, op, found.outcome());
    case PaymentGateway.NeverReceived never -> submit(payment, op);
    case PaymentGateway.StillUnknown unknown -> op.detail = unknown.detail();
}
```

The three cases are the whole safety argument. `Found` means the processor has a definite outcome, which is applied locally with no second send. `NeverReceived` means the processor positively has no record of the token; resending is safe, and the resend uses the *same token*, so if the lookup was wrong, the processor's per-token idempotency still prevents a second effect. `StillUnknown` means the status endpoint itself is unavailable, so the operation *stays* in doubt and nothing is sent. The code never guesses.

Compare the broken version in `demo.NaiveRetryCharger`, which retries with a **fresh token** each time. Against a gateway that applies the request and then loses the reply, three attempts produce three effects.

### Idempotency: key, fingerprint, replay

A key is bound to a **fingerprint**, a SHA-256 hash of the kind, payment id, currency and amount. A repeated key with the same fingerprint replays the stored outcome. A repeated key with a different fingerprint throws `IdempotencyConflictException`. This matches the shape of what the documentation describes: Stripe's idempotency layer "compares incoming parameters to those of the original request and errors if they're not the same to prevent accidental misuse",[^stripe] and the IETF draft for an `Idempotency-Key` header describes a fingerprint generated from request payload data, which MAY be used with the key, and says reuse of a key with a different payload SHOULD be answered with a 422.[^ietf] Hashing instead of storing the full request keeps the table small and avoids retaining more than needed.

The draft is an Internet-Draft, a work in progress, and the service here borrows its *ideas*, not a claim of compliance. One difference is deliberate and worth stating. For a **concurrent** duplicate (a retry that arrives before the original completes) the draft says the resource SHOULD respond with a conflict error.[^ietf] This service instead makes the duplicate wait on the payment lock and then replay the finished outcome. That is a legitimate choice for an in-process API, because blocking is cheap and gives the caller a definite answer; it would be the wrong choice for a remote API with short timeouts, where an immediate conflict lets the client retry later.

## S5. Concurrency and failure

**Serialising one payment's commands.** Each payment has a `ReentrantLock`, and `command` takes it before checking in-doubt state, legality, and the key. Two concurrent captures of the same payment must not both pass the legality check, so the check and the state change must share a lock. The consequence is stated plainly in the class comment: **the gateway call happens while holding the payment lock**. That is deliberate. Releasing the lock around the network call would let a second command observe the payment in a half-updated state, and it would need a "pending" status with its own transitions. The cost is that a slow gateway blocks only commands for that payment, and the bounded risk is acceptable in a model; the first trade-off prompt below asks you to argue the alternative.

**A forced interleaving.** The test `duplicateArrivingWhileTheFirstCallIsInsideTheGatewayWaitsAndReplays` wraps the fake gateway in a port that pauses the first `submit` on a latch. The test starts a second thread with the *same key*, polls until that thread's state is `WAITING` (parked on the payment lock) with a bounded spin, asserts that **nothing has reached the gateway yet**, then releases the first call. Both results must agree: one fresh outcome and one replay, the same payment id, status APPROVED, exactly one gateway submission and one effect. No `sleep` is used and every latch wait has a ten-second bound.

**Repeated races.** Two `@RepeatedTest(50)` tests add sampling. `identicalConcurrentRequestsExecuteExactlyOnce` has eight threads call `authorize` with the same key behind a barrier and asserts a single payment id, exactly one non-replayed result and one gateway call. `concurrentRefundsCannotExceedTheCapturedAmount` races refunds against a captured amount. JUnit's `@RepeatedTest` runs each repetition as its own invocation and `@Timeout` fails a test that runs too long,[^junit] so a deadlock would fail within a bound.

**Failure windows that remain.** The honest inventory:

| Window | What happens | Covered? |
| --- | --- | --- |
| Gateway applies, reply lost | IN_DOUBT, resolved by lookup | Yes, tested |
| Request lost before processor | `NeverReceived`, resend with same token | Yes, tested |
| Status endpoint down | Stays IN_DOUBT, nothing sent | Yes, tested |
| Gateway approves, **process dies before local update** | Local state forgets the operation | **No**: needs durable storage |
| Ledger append fails after state change | Not modelled; in memory it cannot fail | **No**: needs one transaction |

The last two rows are the boundary. In a real system the operation record and the ledger entry are written in the same database transaction as the state change, and an outbox or reconciliation job repairs the gap between processor and database. The class comment says so rather than pretending otherwise.

## S6. Tests

The class has 118 invocations. The ideas behind them:

| Idea | Representative test | Protects |
| --- | --- | --- |
| Happy path and netting | `happyPathPostsBalancedEntriesAndNetsRefunds` | Ledger entries and balances |
| Declines | `declinedAuthorizationIsTerminalAndPostsNothing` | A decline is final and posts no ledger entry |
| Legality | `illegalTransitionsAndAmountsAreRejectedWithoutSideEffects` | Refusals change nothing |
| Replay | `repeatedKeyReplaysTheFirstOutcomeWithoutCallingTheGatewayAgain` | The gateway is not called twice |
| Key reuse | `reusingAKeyForADifferentRequestIsAConflict` | Fingerprint check |
| Unknown outcome | `timeoutAfterTheGatewayAppliedItNeverChargesTwiceOnRetry` | The headline guarantee |
| Lost request | `lostRequestIsResentWithTheSameTokenAfterLookupSaysNeverReceived` | Resend uses one token |
| Lookup down | `unavailableLookupKeepsTheOperationInDoubtWithoutResending` | No guessing |
| Negative control | `naiveFreshTokenRetryDoublesTheChargeWhichTheServiceAvoids` | Proves the test can see a double charge |
| Ledger shape | `journalEntriesMustBalance` | Constructor invariants |
| Randomised | `seededRandomWorkloadKeepsTheLedgerBalancedAndConvergesToTheGateway` | 600 seeded steps |
| Forced schedule and races | the latch test and two `@RepeatedTest(50)` tests | Concurrency |

The most important test body is short enough to read whole:

```java
gateway.enqueue(Script.APPLY_THEN_TIMEOUT);
PaymentResult first = service.authorize("auth-1", usd(1000));
// ... first.operation().status() is IN_DOUBT, first.payment().inDoubt() is true
PaymentResult retry = service.authorize("auth-1", usd(1000));
assertTrue(retry.replayed());
assertEquals(OperationStatus.APPROVED, retry.operation().status());
assertEquals(1, gateway.effects(), "exactly one real authorization");
assertEquals(1, gateway.submitCalls(), "the retry looked the token up instead of re-sending");
```

Two numbers carry the proof: `effects()` counts distinct applied approvals at the fake processor, which is the number of real charges, and `submitCalls()` shows the retry did not even send. The seeded test checks that total debits equal total credits after every step, then resolves every in-doubt operation and checks convergence: the captured and refunded totals held by the service equal what the fake gateway actually applied, and the clearing, revenue and refund balances in the ledger follow from those totals. The seed and step are in every assertion message.

## A concrete failure trace

Customer pays 1000 minor units. Gateway scripted `APPLY_THEN_TIMEOUT`.

1. `authorize("auth-1", 1000)` creates payment 1, records operation 1 with token `pay-1-op-1`, calls `submit`.
2. The fake gateway applies the request and stores an `Approved` outcome under the token, then returns `Unknown("timeout after send")`.
3. The service stores IN_DOUBT. The caller sees an in-doubt result. The payment is still NEW, because we do not know.
4. The caller tries `capture` with a new key. The service refuses with `OperationInDoubtException`: capturing an authorisation whose outcome is unknown is how you capture money that was never authorised.
5. The caller retries `authorize("auth-1", 1000)`. The key exists with the same fingerprint, so this is a replay. The operation is IN_DOUBT, so the service looks up `pay-1-op-1` and gets `Found(Approved)`. It applies it: the payment becomes AUTHORIZED.
6. Gateway effects: 1. Gateway submit calls: 1.

With the broken fresh-token version, step 5 sends `naive-2`; the gateway has no record of that token, applies it, and times out again; `naive-3` does the same; the final `effects()` is 3 for one purchase.

## Trade-offs, with the answers hidden

| Decision | Chosen here | Alternative | The deciding fact |
| --- | --- | --- | --- |
| After a timeout | Look up, then maybe resend with the same token | Retry immediately | Only the processor knows if it applied |
| Balance | Fold over append-only entries | Mutable balance column | An entry is evidence; a number is a claim |
| Concurrent duplicate | Wait, then replay | Immediate conflict error | In-process blocking is cheap |
| Confirmation | Synchronous result | Asynchronous webhook | Simplicity versus not holding a call open |

**Prompt 1.** What is safe to retry after a timeout?

<details class="tradeoff-answer">
<summary>Answer</summary>

A *read*, always. An *idempotent* write whose idempotency the other side enforces, such as a request with a stable token that the processor deduplicates, because repeating it has the same effect as doing it once; RFC 9110 defines an idempotent method as one where the intended effect of multiple identical requests is the same as for a single request.[^rfc9110] A non-idempotent write with a fresh identifier is **not** safe: it can double the effect. Note the qualifier: idempotence is a property the receiver must implement, not something the sender can assume. That is why the design depends on the port's per-token contract, records the token before sending, and falls back to lookup rather than trusting a retry.

</details>

**Prompt 2.** Ledger entries or a mutable balance?

<details class="tradeoff-answer">
<summary>Answer</summary>

A mutable balance is smaller and faster to read, but it records only the present: when it is wrong you cannot tell how it became wrong, and an update that is retried applies twice. An append-only ledger of balanced entries preserves the history, can be audited, and makes a balance recomputable; its invariant (debits equal credits) is checkable on every entry and in total. The price is read cost, usually addressed by derived, rebuildable balances or snapshots rather than by giving up the entries. For money, default to entries and derive balances.

</details>

**Prompt 3.** Should confirmation be synchronous or asynchronous?

<details class="tradeoff-answer">
<summary>Answer</summary>

Synchronous results are simple to reason about and match this studio's model, but they hold a caller's request open and force a decision on timeouts. Asynchronous confirmation (the processor calls back later) frees the request and models the real delay, at the cost of an additional state (pending), a way to authenticate and deduplicate callbacks, and ordering questions between callback and lookup. In practice both appear together: an asynchronous callback is the fast path and a lookup or reconciliation job is the safety net for callbacks that never arrive. The unknown-outcome handling here is exactly the safety net.

</details>

**Prompt 4.** Is it acceptable to call the gateway while holding the payment lock?

<details class="tradeoff-answer">
<summary>Answer</summary>

It is acceptable here because the lock is per payment, so a slow call blocks only commands for that one payment, and holding it removes the need for a half-updated pending state. It is a poor default for shared resources: network time under a lock lengthens critical sections and can pile up threads, and one stuck call can block every waiter. The alternative is to release the lock, mark the operation as sending, make the call, then re-acquire and apply the result, with the extra transitions and re-validation that implies. Choose the simple form for a bounded teaching model and the explicit-pending form when call latency matters; either way, put a timeout on the call.

</details>

## S7. Extensions

1. **Partial capture and multiple captures.** Today there is one capture per payment. Allowing several turns `captured` into a sum with its own invariant, makes `REFUNDED` a comparison against the sum, and makes the ledger posting depend on each capture. The idempotency design is unchanged; the legality rules are not.
2. **Void an authorisation.** A new operation kind that releases the hold at the processor. It needs the same token, in-doubt and lookup treatment, and a legal-transition rule from AUTHORIZED only, and it is a good test of whether the structure generalises or was specialised to three kinds.

## S8. Production boundary

State what the tests do and do not establish. In one JVM, against a gateway that honours per-token idempotency, a retried command does not repeat the effect, an unknown outcome is never treated as a decline, and the ledger stays balanced. They establish nothing about:

- **Durability.** Process death erases operations, tokens and the idempotency table. The token that would let a restart ask the processor "did you see this?" is gone. Persisting the operation row *before* the call, in a database, is the production form of "record intent first".
- **One transaction.** State change and ledger entries must commit together; otherwise a crash leaves a payment captured with no ledger entry. See [transaction boundaries](/system/learn/transaction-boundaries/) and the in-course bridge [in-process atomicity versus database transactions](/java-lld/in-process-atomicity-versus-database-transactions/).
- **The outbox.** Telling other systems about a capture reliably needs the pattern in [dedupe, outbox and side effects](/java-lld/dedupe-outbox-and-side-effects/).
- **Reconciliation, compliance, security.** Matching your records to the processor's settlement files, handling disputes, and handling card data are separate disciplines that this model does not touch.

For the system-level design see [design a payment system](/system/learn/design-a-payment-system/), and for the pieces this studio compresses see [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/), [idempotent consumers](/system/learn/idempotent-consumers/) and [sagas and compensation](/system/learn/sagas-and-compensation/). The in-process idempotent-command mechanics are the subject of [idempotent commands and request ids](/java-lld/idempotent-commands-and-request-ids/).

## Exercise: timed cold rerun

Set a 45-minute timer, close this page and the source. Rebuild a payment service with `authorize` and `capture` only.

Acceptance criteria:

- Integer money with a unit test that overflow throws.
- Idempotency keys bound to a fingerprint, with a conflict on reuse for a different amount.
- A fake gateway with scripts for approve, decline, apply-then-timeout and lose-request, and a port with a `lookup` that has three outcomes.
- The token recorded before the first call, and a test that two sends after a lost request carry the **same** token.
- A ledger entry type that cannot be built unbalanced, and a test that proves it.
- A forced-interleaving test with latches (no `sleep`), plus one `@RepeatedTest(50)` for concurrent duplicates, each with a `@Timeout`.

<details class="knowledge-check">
<summary>Why must the token be recorded before the call, and why does StillUnknown not trigger a resend?</summary>

If the token is created only after a successful call, a timeout leaves you with nothing to look up and nothing stable to resend, so the only option is a fresh send under a fresh identity, which is the double-charge path; recording operation and token first means every later attempt refers to the same identity. `StillUnknown` means the processor's status endpoint could not answer, which is a second unknown on top of the first. Sending under those conditions bets that the first attempt never applied; if it did, and the processor does not deduplicate on the token as the port contract requires, you charge twice. Leaving the operation IN_DOUBT, refusing new commands on that payment, and retrying `resolve` later converts uncertainty into delay instead of into duplicated money. Check both in tests: assert equal tokens across two submissions after a lost request, and assert `submitCalls()` stays 1 when lookup is unavailable.

</details>

**Takeaway:** a payment is a protocol with an unreliable channel. Record identity before you send, treat every ambiguous failure as unknown, resolve unknowns by asking, keep money as balanced append-only entries, and say plainly that a crash between the processor and your database needs durable storage this model does not have.

Evidence: source in [PaymentService.java](/examples/java-lld/src/main/java/lld/cases/payments/PaymentService.java), [PaymentGateway.java](/examples/java-lld/src/main/java/lld/cases/payments/PaymentGateway.java), [Ledger.java](/examples/java-lld/src/main/java/lld/cases/payments/Ledger.java), [JournalEntry.java](/examples/java-lld/src/main/java/lld/cases/payments/JournalEntry.java), [Money.java](/examples/java-lld/src/main/java/lld/cases/payments/Money.java) and the broken [NaiveRetryCharger.java](/examples/java-lld/src/main/java/lld/cases/payments/demo/NaiveRetryCharger.java); tests in [PaymentServiceTest.java](/examples/java-lld/src/test/java/lld/cases/payments/PaymentServiceTest.java) with the scripted [FakeGateway.java](/examples/java-lld/src/test/java/lld/cases/payments/FakeGateway.java). Run `mvn -Dtest='lld.cases.payments.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 118 invocations, 0 failures, including two `@RepeatedTest(50)` races and one latch-forced interleaving. The gateway is a scripted fake; no real processor was contacted. This is the author's own run, not an independent review.

## References

[^money]: Martin Fowler, [Money](https://martinfowler.com/eaaCatalog/money.html) (Patterns of Enterprise Application Architecture catalog): the lack of a money data type in mainstream languages causes problems with currencies and, more subtly, with rounding ("it's easy to lose pennies"); a Money class can handle them.
[^stripe]: Stripe documentation, [Idempotent requests](https://docs.stripe.com/api/idempotent_requests): the key lets a client safely retry without performing the same operation twice; Stripe saves the status code and body of the first request made with a key and returns it to retries; keys are up to 255 characters; the layer compares incoming parameters to those of the original request and errors if they differ; keys can be pruned after at least 24 hours.
[^ietf]: IETF Internet-Draft [draft-ietf-httpapi-idempotency-key-header-08](https://datatracker.ietf.org/doc/draft-ietf-httpapi-idempotency-key-header/), a work in progress: §2.4 Idempotency Fingerprint (a fingerprint MAY be used with the key; derived from request payload data); §2.6 (a retry that arrives before the original completes: the resource SHOULD respond with a resource conflict error); §2.7 (reuse of a key with a different payload: SHOULD reply 422).
[^rfc9110]: IETF RFC 9110, [§9.2.2 Idempotent Methods](https://www.rfc-editor.org/rfc/rfc9110.html#name-idempotent-methods): a method is idempotent if the intended effect on the server of multiple identical requests is the same as the effect for a single such request.
[^junit]: JUnit User Guide, [Repeated Tests](https://docs.junit.org/current/user-guide/#writing-tests-repeated-tests) and [Timeouts](https://docs.junit.org/current/user-guide/#writing-tests-declarative-timeouts): `@RepeatedTest` declares a fixed number of repetitions, each run as its own invocation; `@Timeout` fails a test that exceeds the declared duration.
