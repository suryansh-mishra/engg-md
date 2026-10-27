---
title: "Adapter and facade at boundaries"
subtitle: "Translate a foreign interface once, at the edge, and offer one simple entry point to a busy subsystem without pretending either wrapper removes the complexity behind it."
description: "Wrap a legacy payment client in an adapter that converts units, naming limits, reply codes and exceptions, then put a checkout facade over stock, payment and shipping, with the compensation rule written down and the double-conversion bug demonstrated."
readingTime: "13 min"
---

Two structural patterns live at the edge of your code, and they are confused constantly because both are "a class that wraps other classes". An **Adapter** makes an interface you cannot change usable through an interface you want. A **Facade** gives clients a small entry point to a subsystem made of many objects. Refactoring.Guru puts the difference in one sentence: a facade defines a new interface for existing objects, whereas an adapter tries to make an existing interface usable, and an adapter usually wraps one object while a facade works with a whole subsystem.[^fac] This lesson builds one of each around a payment flow and shows what each one has to get right, because the interesting failures are in the translation rules, not in the wrapping.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/adapter-and-facade-at-boundaries.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/adapter-and-facade-at-boundaries.svg" width="960" height="540" loading="lazy" alt="A CheckoutFacade calling Stock, a PaymentPort implemented by LegacyGatewayAdapter that translates to a vendor LegacyGateway taking cents and returning coded strings, and Shipping, with the four possible checkout results and the rule that an unknown payment keeps stock reserved." /></a>
  <figcaption>Figure 1. The adapter translates one foreign interface into a port; the facade orders the subsystem calls and owns the compensation rule.</figcaption>
</figure>

## The foreign interface and the interface we want

Suppose the payment vendor ships a client we cannot edit. It takes an order reference of at most twelve upper-case characters and an amount in whole cents, answers with a coded string, and signals a slow network with a checked exception:

```java
public interface LegacyGateway {
    String submit(String orderRef, long cents) throws LegacyTimeoutException;
}
```

Replies look like `"00:AUTH42"` for approval, `"05:DO_NOT_HONOR"` or `"51:NO_FUNDS"` for a decline, and anything else is the vendor's problem. Our domain does not want any of that. It wants a `Charge` carrying a `BigDecimal` amount, and a result type that says what the caller can act on:

```java
public interface PaymentPort { Outcome charge(Charge charge); }

public sealed interface Outcome {
    record Approved(String reference) implements Outcome {}
    record Declined(String reason) implements Outcome {}
    record Unavailable(String detail) implements Outcome {}
}
```

`Unavailable` is not a synonym for `Declined`. A timeout means we do not know whether the vendor charged the card. That distinction is the whole reason the result is a sealed type instead of a boolean, and it is the first thing a careless adapter destroys.

## The adapter: every translation, once

`LegacyGatewayAdapter` is an *object adapter*: it holds a `LegacyGateway` by composition and implements `PaymentPort`. Java has single class inheritance, so a class adapter that extends the vendor class would also bind us to its concrete type and to everything it exposes. Refactoring.Guru's implementation steps describe the object form: a field holding the service object, initialised through the constructor.[^ada] The conversions are small, and each one is a decision:

```java
public Outcome charge(Charge charge) {
    String ref = charge.orderId().toUpperCase(Locale.ROOT);
    if (ref.length() > MAX_REF) {
        throw new IllegalArgumentException("order id longer than " + MAX_REF + " characters: " + charge.orderId());
    }
    long cents = toCents(charge.amount());
    String reply;
    try {
        reply = gateway.submit(ref, cents);
    } catch (LegacyGateway.LegacyTimeoutException e) {
        return new Outcome.Unavailable("gateway timeout: " + e.getMessage());
    }
    return translate(reply);
}

static long toCents(BigDecimal amount) {
    try {
        return amount.setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact();
    } catch (ArithmeticException e) {
        throw new IllegalArgumentException("amount has sub-cent precision or is too large: " + amount, e);
    }
}
```

Four rules sit in those lines. The amount must be exactly representable in cents, so `1.005` is rejected instead of rounded: `RoundingMode.UNNECESSARY` throws when rounding would be needed, and `longValueExact` throws on overflow. An over-long order id is rejected instead of truncated, because truncation could make two orders collide at the vendor. The checked timeout becomes a value, `Unavailable`, so no vendor exception type leaks into callers. And `translate` maps codes `00` to approved, `05` and `51` to declined, and every other or malformed reply to `Unavailable`, never to approved:

```java
return switch (code) {
    case "00" -> new Outcome.Approved(detail);
    case "05", "51" -> new Outcome.Declined(detail);
    default -> new Outcome.Unavailable("unknown code " + code + ": " + detail);
};
```

Failing closed matters: an unrecognised reply should never be read as success. The adapter is also the only place that knows the vendor exists, so a vendor change touches this file, and so does swapping vendors. The JDK has the same shape in places. `Arrays.asList` is documented as a bridge between array-based and collection-based APIs, and `InputStreamReader` as a bridge from byte streams to character streams;[^jdk] I am classifying those as adapter-shaped, which is my reading, not the documentation's wording.

### A failure trace: the double adapter

The tempting shortcut converts with a `double`. The demo class `FloatingAdapter` does `(long) (charge.amount().doubleValue() * 100)`, passes the id through untouched, and treats every non-approved reply as a decline. Trace a charge of `19.99`:

1. `new BigDecimal("19.99").doubleValue()` is the nearest binary value, slightly below 19.99.
2. Multiplied by 100 it becomes `1998.9999999999998`, and the `(long)` cast truncates toward zero to `1998`.
3. The vendor charges 19.98. The customer is undercharged by a cent, silently, with no exception and a green approval.
4. A timeout from the vendor is caught and reported as `Declined("timeout")`. The checkout code releases stock and tells the customer to try again, and the first attempt may have been charged. They are charged twice.

`floatingAdapterLosesACent` and `floatingAdapterTurnsTimeoutIntoDecline` pin both. The claim here is narrow and pinned by the test: binary floating point cannot represent 19.99 exactly, so the multiply-and-truncate loses a cent.

## The facade: one entry point, one written rule

Placing an order touches three subsystems: reserve stock, charge the card, schedule shipping. Every caller that does this by hand repeats the ordering and the cleanup. `CheckoutFacade` owns both:

```java
public CheckoutResult placeOrder(String orderId, String sku, int quantity, BigDecimal total) {
    if (quantity <= 0) { throw new IllegalArgumentException("quantity must be positive"); }
    Charge charge = new Charge(orderId, total);
    if (!stock.reserve(sku, quantity)) { return new CheckoutResult.OutOfStock(sku); }
    Outcome outcome;
    try {
        outcome = payments.charge(charge);
    } catch (RuntimeException e) {
        stock.release(sku, quantity);
        throw e;
    }
    return switch (outcome) {
        case Outcome.Approved a -> new CheckoutResult.Placed(a.reference(), shipping.schedule(orderId, sku, quantity));
        case Outcome.Declined d -> { stock.release(sku, quantity); yield new CheckoutResult.PaymentDeclined(d.reason()); }
        case Outcome.Unavailable u -> new CheckoutResult.PaymentUnknown(u.detail());
    };
}
```

Validation comes before any subsystem is touched, so a bad request leaves no reservation behind. The compensation rule is visible in one place: a decline releases stock, because we know nothing was charged; a programming error from the adapter releases stock and propagates; an `Unavailable` result does **not** release, because releasing would let the same units be sold to someone else while the first customer may have been charged. The facade returns `PaymentUnknown` and leaves the reservation for reconciliation. [Errors and retry contracts](/system/learn/errors-and-retry-contracts/) covers why an ambiguous timeout is retried with an idempotency key and not guessed at, and that mechanism is not built here, which is a stated limit: this facade cannot resolve the ambiguity, it can only avoid making it worse.

Refactoring.Guru recommends that a facade be responsible for initialising the subsystem and its lifecycle unless the client already does that, and warns that a facade can become a god object coupled to all classes of an app; its remedy is to extract part of the behaviour into a refined facade.[^fac] Here the facade receives its collaborators by constructor, so the composition root owns lifecycle. The facade is also not a wall: code that needs a partial refund still talks to `PaymentPort` directly.

## Which wrapper is it?

| Question | Adapter | Facade | Direct call |
| --- | --- | --- | --- |
| Do you control the target class? | No, or changing it is disproportionate | Usually yes | Yes |
| Interface relationship | Converts one interface to another | Invents a simpler one | None needed |
| Objects wrapped | Usually one | A subsystem | One |
| Main risk | Hiding semantic mismatch in a thin wrapper | Growing into a god object | Vendor types spread everywhere |
| Test it with | A fake vendor, per translation rule | Fakes for each subsystem, per branch | The target's own tests |
| Extra cost | An interface plus a class per foreign API | A class that must follow every subsystem change | None |

Refactoring.Guru's own cons agree: an adapter increases overall complexity with new interfaces and classes, and sometimes it is simpler to change the service class so that it matches the rest of your code.[^ada] That last clause is the decision rule when you own the service.

## Trade-offs and when not to use them

- **Do not write an adapter when the interfaces already match.** An adapter between two identical shapes is indirection with no translation to justify it. Call the object.
- **Do not write one for code you own and can change.** Change the class, as the source itself suggests.[^ada]
- **Do not let the adapter be "just forwarding".** If a vendor's semantics differ, say, a decline that actually means retry, a forwarding adapter hides that behind a friendly type. Every translation rule needs a test, and the unknown cases must fail closed.
- **Do not build a facade over one object.** If there is no subsystem, there is nothing to simplify.
- **Do not force every client through a facade.** The facade serves the common path; the subsystem stays reachable for the uncommon one.
- **Do not grow the facade.** When `placeOrder` gains refunds, gift cards, tax and fraud rules, split it: that is Refactoring.Guru's refined-facade advice, and it is also the signal that you may need a workflow object with its own state, covered in [state and mediator](/java-lld/state-and-mediator/).
- **A facade is not a transaction.** Stock and payment are different systems here. The compensation rule is best-effort in-process logic, and a crash between the charge and the shipment leaves the order half done. [Transaction boundaries](/system/learn/transaction-boundaries/) is where that gap is discussed.

## Exercise

1. Add a vendor reply `"91:ISSUER_DOWN"` that means the card issuer was unreachable. Decide whether it is `Declined` or `Unavailable`, write the test that justifies the choice from the vendor-style semantics above, and update `translate`.
2. Add a refund to `PaymentPort` with `Outcome refund(String reference)`; implement it in the adapter with a fake legacy method that takes cents. Show that `CheckoutFacade` does not need to change.
3. Make `CheckoutFacade` ask a `Fraud` subsystem for a verdict before reserving stock. Decide whether this still belongs in the facade, and say what size of facade would make you extract a second one.
4. Write a test that shows `FloatingAdapter` differs from the real adapter on at least two amounts other than 19.99.

**Acceptance criteria:** no test uses `Thread.sleep`; each translation rule has its own test; amounts are `BigDecimal`; `LegacyGatewayAdapter` still throws `IllegalArgumentException` for sub-cent amounts; and `CheckoutFacade` never releases stock on `Unavailable`.

<details class="knowledge-check">
<summary>What does an adapter translate, what does a facade simplify, and why does an unknown payment keep its stock reserved?</summary>

An adapter converts an interface you cannot change into the interface you want: units, naming limits, status codes and exceptions, with unrecognised cases failing closed. A facade offers one simple entry point to a subsystem and owns the order of calls and the cleanup rule, while leaving the subsystem reachable. An `Unavailable` payment means the vendor may have charged the card, so releasing stock could oversell units for a charge that happened; the order stays reserved for reconciliation.

For the exercise: `91:ISSUER_DOWN` is `Unavailable` if the vendor gives no guarantee about charging, since a decline implies no charge happened. A refund added to `PaymentPort` is implemented in the adapter with its own cents conversion, so the facade is untouched. A fraud check that runs before reservation belongs in the facade only while it stays one extra call; once the facade is a long script with branching policy, extract a refined facade or a workflow. Amounts like `0.29` (cents `28` under the double conversion) and `1.15` show the double path losing a cent where `BigDecimal` does not.

</details>

**Takeaway:** put each foreign convention behind one adapter that converts exactly and fails closed, put the common multi-step path behind one facade that owns its ordering and compensation, and skip both when the interfaces already fit or the class is yours to change.

Evidence: [LegacyGatewayAdapter.java](/examples/java-lld/src/main/java/lld/m05/adapterandfacadeatboundaries/LegacyGatewayAdapter.java), [LegacyGateway.java](/examples/java-lld/src/main/java/lld/m05/adapterandfacadeatboundaries/LegacyGateway.java), [PaymentPort.java](/examples/java-lld/src/main/java/lld/m05/adapterandfacadeatboundaries/PaymentPort.java), [Outcome.java](/examples/java-lld/src/main/java/lld/m05/adapterandfacadeatboundaries/Outcome.java), [CheckoutFacade.java](/examples/java-lld/src/main/java/lld/m05/adapterandfacadeatboundaries/CheckoutFacade.java), [CheckoutResult.java](/examples/java-lld/src/main/java/lld/m05/adapterandfacadeatboundaries/CheckoutResult.java), [FloatingAdapter.java](/examples/java-lld/src/main/java/lld/m05/adapterandfacadeatboundaries/demo/FloatingAdapter.java). Run `mvn -Dtest='lld.m05.adapterandfacadeatboundaries.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 14 tests, 0 failures. Related: previous lesson [command, visitor and the pattern budget](/java-lld/command-visitor-and-the-pattern-budget/), next lesson [bridge and independent variation](/java-lld/bridge-and-independent-variation/), and the boundary discussion in [monoliths and service boundaries](/system/learn/monoliths-and-service-boundaries/).

## References

[^ada]: Refactoring.Guru, [Adapter](https://refactoring.guru/design-patterns/adapter): intent, applicability, the implementation step that stores the service object in a field, the Decorator, Proxy comparison and the stated cons about added complexity and changing the service class instead. Secondary source; the sections named here were read.
[^fac]: Refactoring.Guru, [Facade](https://refactoring.guru/design-patterns/facade): intent, applicability, implementation steps on lifecycle and refined facades, the god-object con and the relations with Adapter and Mediator. Secondary source; the sections named here were read.
[^jdk]: Oracle, [InputStreamReader](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/io/InputStreamReader.html) and [Arrays.asList](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Arrays.html) (Java SE 21 API): the bridge wording quoted above. Primary sources; only the cited sentences were checked.
