---
title: "Decorators, chains and pipelines"
subtitle: "Wrap one interface in layers that add behavior, or link handlers that may answer early, and treat the order of the layers as part of the design."
description: "Build a price quote stack with Decorator and a validate, limit and audit request chain with Chain of Responsibility, show with tests that reordering changes results, and separate a decorator that must always delegate from a link that may short-circuit."
readingTime: "14 min"
---

Two patterns share one shape: an object that holds another object with the same interface and passes calls through it. The **Decorator** adds behavior around the wrapped object while keeping its contract. The **Chain of Responsibility** passes a request along handlers, any of which may answer it or let it continue. Refactoring.Guru notes that the two have very similar class structures and that both use recursive composition, but that chain handlers can run arbitrary operations and stop passing the request on, while decorators extend behavior consistently with the base interface and are not allowed to break the flow.[^rg-dec] That difference of intent is the lesson. The shape is the same, the order of the layers matters in both, and a pipeline built from either is only as correct as the order you chose.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/decorator-chain-and-pipelines.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/decorator-chain-and-pipelines.svg" width="960" height="540" loading="lazy" alt="Two stacks of wrappers. On the left a price quote stack where discount then surcharge gives 19.00 and surcharge then discount gives 18.90. On the right a request chain of validate, limit and terminal where a bad request is stopped at validate, and a reordered chain where it uses up the limiter quota first." /></a>
  <figcaption>Figure 1. Same layers, different order, different result. Left: decorators over a price. Right: a request chain in which a rejection may happen before or after a counter has consumed the request.</figcaption>
</figure>

## Decorator: wrap one interface, add one behavior

A price quote has one method:

```java
public interface QuoteService {
    BigDecimal quote(String sku);
}
```

`CatalogQuote` is the real object. `Discounted`, `Surcharge`, `RoundedToCents` and `CountingQuote` are decorators: each implements `QuoteService`, holds another `QuoteService` and calls it.

```java
public BigDecimal quote(String sku) {
    return inner.quote(sku).multiply(factor);   // Discounted: factor = (100 - percentOff) / 100
}
```

Because the wrapper has the same interface as the wrapped object, the client cannot tell them apart, and a wrapper may be wrapped again. Refactoring.Guru describes exactly this: the wrapper implements the same interface, accepts any object that follows it, and so you can cover an object in multiple wrappers and the client code does not care whether it works with the pure object or the decorated one.[^rg-dec] Money uses `BigDecimal` throughout, and unknown SKUs pass through every layer as `IllegalArgumentException`: a decorator does not swallow its component's failures.

### Order changes the price

With a base price of 20.00, take a 10% discount and a flat 1.00 fee:

| Stack, outermost first | Computation | Result |
|---|---|---|
| `Surcharge(Discounted(base, 10), 1.00)` | 20.00 × 0.90, then + 1.00 | 19.00 |
| `Discounted(Surcharge(base, 1.00), 10)` | (20.00 + 1.00) × 0.90 | 18.90 |

The test `decoratorOrderChangesThePrice` asserts both. Neither is wrong; they are different business rules, and only the order of construction says which one you have. Rounding shows the worse side of this. `RoundedToCents` is only correct as the **outermost** layer. With a base price of 9.99 and a 10% discount, `RoundedToCents(Discounted(base))` returns 8.99, but `Discounted(RoundedToCents(base))` returns 8.9910, because the rounding happened before the discount and so did nothing to the final value. `roundingMustBeTheOutermostLayer` pins both results. Refactoring.Guru lists the cost plainly: it is hard to implement a decorator so that its behavior does not depend on the order in the stack, it is hard to remove a specific wrapper from the stack, and the initial configuration code of layers might look ugly.[^rg-dec] The practical answer is to build stacks in one place, name the intended order there and test it.

## Chain of Responsibility: handlers that may answer

Now the request side. A `Request` carries a user and a payload, a `Response` carries a status and body, and a `Handler` turns one into the other. A `Middleware` is one link: it receives the request and the rest of the chain and may either answer itself or call `next`.

```java
public static Handler build(List<Middleware> middlewares, Handler terminal) {
    List<Middleware> copy = List.copyOf(middlewares);
    Handler head = terminal;
    for (int i = copy.size() - 1; i >= 0; i--) {
        Middleware m = copy.get(i);
        Handler next = head;
        head = request -> m.handle(request, next);
    }
    return head;
}
```

The chain is built from the end, so each link captures the next one, and nothing is mutated afterwards. Refactoring.Guru says concrete handlers are usually self-contained and immutable, and that the pattern lets a handler decide to stop passing the request along.[^rg-cor] There are three links in this lesson:

- `Validate` returns 400 for a blank user or a payload over 100 characters, and does not call `next`: a **short-circuit**.
- `RateLimit` allows `maxPerWindow` requests per user per window, using an injected `Clock`. It consumes a slot before calling `next`, and returns 429 once the quota is spent. It tracks at most `maxTrackedUsers` users: when full it evicts expired windows, and if it is still full it answers 503, so its memory is bounded.
- `Audit` wraps the rest of the chain in `try`, logs the status after `next` returns and logs `error <ExceptionName>` before rethrowing a `RuntimeException`.

The order of execution is outside-in on the way down and inside-out on the way back. The test `middlewareRunsOutsideInAndUnwindsInside_Out` records `a-in, b-in, terminal, b-out, a-out`, which is why `Audit` placed first can see the outcome of everything after it.

## Failure trace: the same three links, reordered

Take a limit of 2 requests per minute for user `bob`, and requests: two bad ones (payload of 101 characters) followed by one good one.

**Order A: `Validate`, then `RateLimit`.**
1. Bad request 1 hits `Validate`, which returns 400 and never reaches the limiter. Quota used: 0.
2. Bad request 2 does the same. Quota used: 0.
3. The good request passes `Validate`, takes a slot and reaches the terminal handler. Status 200, terminal called once.

**Order B: `RateLimit`, then `Validate`.**
1. Bad request 1 takes a slot first, then `Validate` returns 400. Quota used: 1.
2. Bad request 2 takes the second slot and gets 400. Quota used: 2.
3. The good request is refused by the limiter: **429**. The terminal handler is called zero times.

The tests `validatingBeforeLimitingKeepsBadRequestsFromUsingUpTheQuota` and `reorderingTheSameLinksChangesTheOutcome` assert these two sequences with the same links. A caller whose retries of a malformed request lock out their later valid request is a real incident, and the fix is a one-line reordering, which is exactly why the order must be tested and not left to whoever last edited the list. Neither order is universally right. If limiting must also protect against floods of invalid traffic, order B is correct and the 429 for the good request is the price.

`Audit` has the same sensitivity. Placed outermost, it logs the 400 for a blank user (`  -> 400`). Placed after `Validate`, it logs nothing, because the request never reaches it. `auditOutermostSeesRejectionsAuditInnermostDoesNot` shows both. Decide what "audit" means before choosing the position.

### Two quieter chain failures

A link that neither answers nor calls `next` drops the request silently and the caller still sees a success. The test `aLinkThatNeitherAnswersNorCallsNextDropsTheRequestSilently` builds one, receives status 200 and observes zero terminal calls. The pipeline cannot detect this, because it cannot know whether stopping was intended. The defence is a test per chain that sends a valid request all the way to the terminal handler. And an exception thrown by a link or by the terminal handler propagates up through every outer link: `Audit` records it and rethrows (`auditRecordsAndRethrowsTerminalFailures`), and nothing converts it into a fake response.

## Decorator or chain?

| Question | Decorator | Chain link |
|---|---|---|
| Intent | Add behavior to one object | Pass a request until someone handles it |
| May it skip the wrapped object | No: it must preserve the contract | Yes: short-circuit is normal |
| Typical return | Same type and meaning as the component | May be an early rejection |
| Order sensitivity | Yes (discount and fee, rounding) | Yes (limiter and validator) |
| What to test | The result of each intended stack | Each ordering, the early exit and the full path |

The two share code here: `Pipeline` composes functions, and `Discounted` composes objects. Use whichever the contract suggests. If an outer layer must always call the inner object and keep its meaning, it is a decorator. If it may answer in place of the rest, it is a chain link.

## Trade-offs

| Choice | Gain | Cost |
|---|---|---|
| Layers by wrapping | Add behavior without editing the core or its tests | Order bugs; debugging through several frames; hard to remove one layer |
| Immutable chain built from the end | Safe to share between threads; no cycles | Reordering means building a new chain |
| Short-circuit rejection | Cheap early exit | Later links (such as `Audit`) may never see the request |
| Counter before validation | Protects the system from floods | Penalises callers sending bad data |

## When not to use them

- **One fixed concern.** If every request is always validated, limited and logged in that order, three calls in one method are easier to read than a pipeline.
- **Behavior that depends on the inner state.** A decorator can only use the public interface. If a layer needs to read or change the private state of the component, it is part of the component.
- **A deep stack nobody can draw.** If you cannot list the layers and their order in one place, the stack is hiding behavior.
- **Many requests that need a result from every handler.** A chain stops at the first handler that answers; if you need all of them, use a list of observers or a composite.
- **Generic "middleware" for a single use.** The abstraction pays off when order or membership changes; if neither changes, a plain method is enough.

## Exercise

Add a `Surcharge`-style layer and a chain link, then prove the order matters for both.

1. Add a `Cached` decorator for `QuoteService` that stores results in a bounded map (at most 100 SKUs) and a test that the inner service is called once for two quotes of one SKU.
2. Add an `Authenticate` link that rejects an empty `user` with 401 before everything else, but only for a request flagged as external.
3. Write a test that places `Cached` outside `Discounted` and another that places it inside, using a `CountingQuote`, and show which one recomputes the discount.
4. Write down which of your two additions is a decorator and which is a chain link, and the evidence from your tests.

**Acceptance criteria:** the cache cannot grow beyond its bound; each ordering has a test with explicit expected values; no test uses `Thread.sleep`; and the note names the contract (always delegates versus may short-circuit) for each addition.

<details class="knowledge-check">
<summary>How do Decorator and Chain of Responsibility differ, and why must the order of layers be tested?</summary>

A decorator wraps an object with the same interface and adds behavior while preserving the component's contract, so it always delegates. A chain link receives a request and may either answer it, which is a short-circuit, or pass it on. Both are built by composition and in both the order changes the outcome: discount then fee gives 19.00 while fee then discount gives 18.90, rounding is only correct outermost, and validating before rate-limiting stops bad requests from consuming the quota while the reverse order refuses a later valid request with 429. Order is a business rule, so each intended order needs a test with explicit expected values, plus a test that a valid request reaches the terminal handler.

For the exercise: `Cached` is a decorator (it must return what the inner service would), `Authenticate` is a chain link (it answers 401 itself), and the cache-outside versus cache-inside test with `CountingQuote` shows that an outer cache skips the discount computation on a hit while an inner cache does not.

</details>

**Takeaway:** wrapping and chaining are cheap to write and easy to get wrong in order; decide whether a layer must delegate or may answer, build the stack in one place and test every ordering that matters.

Evidence: [QuoteService.java](/examples/java-lld/src/main/java/lld/m05/decoratorchainandpipelines/QuoteService.java), [Discounted.java](/examples/java-lld/src/main/java/lld/m05/decoratorchainandpipelines/Discounted.java), [RoundedToCents.java](/examples/java-lld/src/main/java/lld/m05/decoratorchainandpipelines/RoundedToCents.java), [Pipeline.java](/examples/java-lld/src/main/java/lld/m05/decoratorchainandpipelines/Pipeline.java), [Validate.java](/examples/java-lld/src/main/java/lld/m05/decoratorchainandpipelines/Validate.java), [RateLimit.java](/examples/java-lld/src/main/java/lld/m05/decoratorchainandpipelines/RateLimit.java), [Audit.java](/examples/java-lld/src/main/java/lld/m05/decoratorchainandpipelines/Audit.java). Run `mvn -Dtest='lld.m05.decoratorchainandpipelines.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 12 tests, 0 failures. Related: previous lesson [observer and event listeners](/java-lld/observer-and-event-listeners/), next [command, visitor and the pattern budget](/java-lld/command-visitor-and-the-pattern-budget/), [proxy and controlled access](/java-lld/proxy-and-controlled-access/), [adapter and facade at boundaries](/java-lld/adapter-and-facade-at-boundaries/), [errors and retry contracts](/system/learn/errors-and-retry-contracts/).

## References

[^rg-dec]: Refactoring.Guru, [Decorator](https://refactoring.guru/design-patterns/decorator): intent; the wrapper with the same interface and stacking of wrappers; applicability; the cons (hard to remove a wrapper, order dependence, ugly configuration code); the comparison with Chain of Responsibility (same structure, handlers may stop the flow, decorators may not). Secondary source; read in full.
[^rg-cor]: Refactoring.Guru, [Chain of Responsibility](https://refactoring.guru/design-patterns/chain-of-responsibility): intent; handlers that decide to process or pass on; stopping the chain; immutable handlers; applicability to ordered and runtime-changing handlers; the drawback that some requests may not reach the end of the chain. Secondary source; read in full.
