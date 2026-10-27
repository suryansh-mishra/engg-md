---
title: "Idempotent commands and request IDs"
subtitle: "Name each logical attempt with a key, return the stored result for a repeat, reject the same key with a different request, and decide how long you remember."
description: "Implement an in-memory idempotent charge: a key table with in-progress and completed phases, fingerprint comparison, an immutable stored receipt, an explicit retention window, and tests that show exactly what in-process dedupe cannot survive."
readingTime: "15 min"
---

A network call can fail in a way that hides whether it worked. The request may have been lost before arriving, or processed and the response lost on the way back. A client that retries a charge after a timeout cannot tell which, so a safe retry needs help from the server. An **idempotent** operation is one where repeating it has the same effect as doing it once; many writes are not naturally idempotent, so APIs add a **request ID** or **idempotency key**: a caller-chosen identifier for the logical attempt, so the server can recognize a repeat. This lesson builds the in-process version of that mechanism, step by step, and is deliberately precise about its limits.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/idempotent-commands-and-request-ids.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/idempotent-commands-and-request-ids.svg" width="960" height="540" loading="lazy" alt="State diagram of one idempotency key: absent, then in progress, then completed with a stored receipt, then expired after retention; branches show a repeat returning the same receipt, a different request getting a conflict, a concurrent duplicate told to retry, and a gateway failure releasing the claim." /></a>
  <figcaption>Figure 1. Lifecycle of one key: each transition and each rejected path maps to a test; the final arrow, expiry, is where the service forgets and can no longer detect reuse.</figcaption>
</figure>

## What the key promises

Stripe's documentation describes the contract in a form many APIs imitate: a client generates a unique key that the server uses to recognize subsequent retries of the same request; the server saves the status and body of the first request made with a key, and retries with the same key return the saved response; keys can be up to 255 characters; and the idempotency layer compares incoming parameters to those of the original request and returns an error if they differ, to prevent accidental misuse.[^stripe] An IETF Internet-Draft proposes an `Idempotency-Key` header with similar rules (it is a draft and not a standard, so treat it as a design reference). It suggests a 422 response when a key is reused with a different payload and a 409 for a retry that arrives before the original finished, and it says the service should publish its expiration policy.[^ietf]

Those statements translate into four rules for the code in this lesson:

1. **The same key with the same request returns the same result** and does not run the side effect again.
2. **The same key with a different request is a conflict**, never a silent replay and never a second execution.
3. **A duplicate that arrives while the first is still running** is told to retry, not run in parallel.
4. **The key is remembered for a stated period**, after which it is forgotten.

## The data structure

`ChargeRequest` is a record that carries the key plus the business fields. Its constructor validates them, including that the key is 1 to 255 characters, mirroring the documented limit. The important method is `fingerprint()`: a record of every field except the key. "Same request" means "same fingerprint", so the key identifies the attempt while the fingerprint says what the attempt asked for.

`ChargeService` keeps a `Map<String, Entry>` where each `Entry` holds the fingerprint, a phase (`IN_PROGRESS` or `COMPLETED`), the stored receipt and an expiry instant. The receipt, `ChargeReceipt`, is a record, so it is immutable and a replay returns the identical object: a caller cannot edit the stored answer, and the test uses `assertSame` to prove the second call returned the first call's object rather than a recomputed look-alike.

```java
private synchronized Entry claimOrReplay(ChargeRequest request) {
    String key = request.idempotencyKey();
    Entry existing = entries.get(key);
    if (existing != null && existing.phase == Phase.COMPLETED && !clock.instant().isBefore(existing.expiresAt)) {
        entries.remove(key);
        existing = null;
    }
    if (existing == null) {
        Entry fresh = new Entry(request.fingerprint());
        entries.put(key, fresh);
        return fresh;
    }
    if (!existing.fingerprint.equals(request.fingerprint())) {
        throw new IdempotencyConflictException(key);
    }
    if (existing.phase == Phase.IN_PROGRESS) {
        throw new RequestInProgressException(key);
    }
    return existing;
}
```

Reading top to bottom: an expired completed entry is removed first, so the key is new again; a missing entry is claimed atomically as `IN_PROGRESS`; an entry whose fingerprint differs is a conflict, checked before the phase so that a different request is rejected even while the first is running; an in-progress entry with the same fingerprint is a duplicate in flight; and a completed one is returned for replay. The `charge` method then either returns the stored receipt or calls the gateway and completes the entry.

## Do not hold the lock across the side effect

The method `claimOrReplay` is `synchronized`, but the gateway call is not inside it. That is deliberate. If the monitor were held during a slow network call, every other key would queue behind it. Instead the service claims the key under the lock, releases the lock, calls the gateway, and re-acquires the lock to complete. The claim is the mutual exclusion for that key: the first caller to write the `IN_PROGRESS` entry owns the attempt, and every later arrival sees the entry and returns a conflict or an in-progress failure. The test `manyConcurrentDuplicatesProduceExactlyOneGatewayCall` releases eight threads at once from a latch and asserts the gateway ran once.

## Retention is part of the contract

Remembering forever is not free. The key table grows with each distinct key, so the service keeps completed entries for a configured `retention` and then drops them. Stripe documents that keys may be removed once they are at least 24 hours old and that a new request is generated if a key is reused after pruning.[^stripe] Our service uses the same shape, and the boundary is tested exactly. The test `retentionLifecycleReplaysBeforeExpiryAndTreatsTheKeyAsNewAtExpiry` advances an adjustable clock to 24 hours minus one nanosecond and asserts a replay; advancing one more nanosecond makes the key new, so the gateway runs a second time. Expiry is inclusive (`!now.isBefore(expiresAt)`), a decision the Javadoc and test both state. The injected `Clock` is why the test needs no sleeping; the next module's [clocks as dependencies](/java-lld/clocks-as-dependencies-and-monotonic-time/) lesson explains the pattern.

The second consequence is less obvious. `conflictCheckEndsWithTheRetentionWindow` sends the same key with a different amount after expiry and the service accepts it. After pruning, the service has nothing to compare against, so it cannot tell a misused key from a new one. Retention therefore bounds not only replay but also misuse detection, which is why the draft asks servers to publish the policy and why clients must not reuse keys. `purgeExpired()` removes expired completed entries, and the test confirms it leaves in-progress ones alone.

## A failure trace: the lost response

The honest limit of this design appears in `gatewayFailureReleasesTheClaimButCannotKnowIfTheProviderActed`. The first gateway call records that it ran, then throws a timeout as if the response were lost after the provider had already captured the money. The service cannot know that. It releases the claim and rethrows. The caller retries with the same key; the table has no entry, so the service calls the gateway again. The provider has now been asked twice, and the test asserts the count is 2.

In-process dedupe protects against duplicate calls to the service, not against an unknown outcome at the dependency. To close that gap the key must also reach the provider, which must honor it, or the service must record intent durably and reconcile later; both are the territory of the later lessons on [dedupe tables and outbox](/java-lld/dedupe-outbox-and-side-effects/) and [crash recovery](/java-lld/crash-recovery-and-partial-failure-in-lld/). A related edge case is a restart: `restartForgetsEverythingSoTheSameKeyChargesAgain` builds a second service instance over the same gateway and shows the same key charging again, because the table lived in one JVM's memory. Stripe's note that idempotent results are saved only once execution begins, so validation failures can be retried, is mirrored here by validating in the `ChargeRequest` constructor before any key is claimed.[^stripe]

## Trade-offs

| Decision | Benefit | Cost |
| --- | --- | --- |
| Caller-chosen key | Client controls what counts as one attempt | Client must generate unique keys and reuse them correctly |
| Fingerprint comparison | Catches accidental key reuse | Must define exactly which fields count |
| Store the result | Replay returns identical answer | Memory per key; must be immutable |
| Retention window | Bounded memory | Forgotten keys can be reused or double-charged |
| In-progress claim | No parallel execution of one key | Duplicates get a retry error instead of an answer |
| In-process table | Simple, fast | Lost on restart, not shared between instances |

When not to build this: an operation that is already naturally idempotent, such as setting a field to a value, needs no key. Do not add keys to reads. And an in-memory table is a teaching model; a production service would store keys in the same durable transaction as the effect it guards.

## Exercise

Make `ChargeService` safe for a `refund(refundKey, chargeReceiptId, amount)` command.

1. Decide which fields belong in the fingerprint and justify excluding the key.
2. Reuse the claim, replay, conflict and in-progress logic for the new command, and keep the lock out of the gateway call.
3. Write tests for replay (`assertSame`), a different amount under the same key, a duplicate during an in-flight call, and expiry at exactly the retention boundary using an adjustable clock.
4. Write a test showing what happens when the first call throws after the provider acted, and state in a comment what would be needed to fix it.

**Acceptance criteria:** receipts are immutable records; the retention boundary is tested at one nanosecond below and at equality; no `Thread.sleep`; every concurrent test has bounded waits.

<details class="knowledge-check">
<summary>What does the service do for a repeated key, a changed request and a duplicate in flight, and what can it not protect against?</summary>

A repeat with the same fingerprint returns the stored immutable receipt without calling the gateway. The same key with a different fingerprint throws `IdempotencyConflictException` and never executes. A duplicate that arrives while the first is in progress gets `RequestInProgressException`, because the claim already belongs to the first caller. It cannot protect against an unknown outcome at the gateway (a timeout after the provider acted leads to a second call on retry), against a restart (the table is in memory), or against reuse after retention expires.

For the exercise: the fingerprint is every field except the key; the unknown-outcome test shows two provider calls, and fixing it needs the key forwarded to the provider or a durable record of intent.

</details>

**Takeaway:** an idempotency key names one logical attempt; store the first result immutably, compare a fingerprint to catch misuse, claim before executing, state the retention, and remember that in-process dedupe cannot answer for a provider whose outcome you do not know.

Evidence: [ChargeService.java](/examples/java-lld/src/main/java/lld/m06/idempotentcommandsandrequestids/ChargeService.java), [ChargeRequest.java](/examples/java-lld/src/main/java/lld/m06/idempotentcommandsandrequestids/ChargeRequest.java), [ChargeReceipt.java](/examples/java-lld/src/main/java/lld/m06/idempotentcommandsandrequestids/ChargeReceipt.java), [Gateway.java](/examples/java-lld/src/main/java/lld/m06/idempotentcommandsandrequestids/Gateway.java), [IdempotentChargeTest.java](/examples/java-lld/src/test/java/lld/m06/idempotentcommandsandrequestids/IdempotentChargeTest.java). Run `mvn -Dtest='lld.m06.idempotentcommandsandrequestids.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 109 test executions, 0 failures; each of the two concurrency tests runs 50 times. Repetition is evidence, not proof. Related: [idempotent consumers](/system/learn/idempotent-consumers/), [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/), [errors and retry contracts](/system/learn/errors-and-retry-contracts/).

## References

[^stripe]: Stripe, [Idempotent requests](https://docs.stripe.com/api/idempotent_requests): clients generate a unique key to recognize retries; keys are up to 255 characters; for API v1 the first result is saved and retried with the same key returns it, including 500 errors; keys may be pruned after at least 24 hours and a reused pruned key creates a new request; incoming parameters are compared with the original and an error is returned if they differ; results are saved only after execution begins.
[^ietf]: [The Idempotency-Key HTTP Header Field](https://datatracker.ietf.org/doc/draft-ietf-httpapi-idempotency-key-header/), Internet-Draft draft-ietf-httpapi-idempotency-key-header-08 (work in progress, not a standard): resources must publish an idempotency specification including expiration policy; a different payload under a reused key should receive 422; a retry before the original completes should receive a resource conflict error, shown as 409.
