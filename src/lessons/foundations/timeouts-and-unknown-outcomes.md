---
title: "Timeouts and unknown outcomes"
subtitle: "A timeout says you stopped waiting, not that the work did not happen."
description: "Learn what a client can and cannot conclude from a timeout, why TCP does not settle it, and how a server-enforced idempotency contract with bounded, backed-off retries makes a retry safe."
readingTime: "7 min"
---

The reservation request times out. Was the book reserved? The client cannot know, and retrying without a plan can reserve it twice.

## A timeout limits waiting, nothing else

A **timeout** is how long a caller waits before giving up. A **deadline** is the time by which a result is still useful; a per-call timeout can be derived from the time remaining. Timeouts matter because waiting holds memory, threads, and connections.[^builders] But a caller that stops waiting has not shown that the work stopped. Unless the protocol carries a deadline or cancellation and the server acts on it, a request that was sent may still be queued, processed, or completed after the client gave up.[^ddia] Even when cancellation is attempted, the caller cannot assume it took effect in time.

## Three situations, one symptom

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable sequence diagram of three causes of a timeout">
  <a href="/images/lessons/foundations/unknown-outcome-causes.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the unknown-outcome sequence diagram at full size">
    <img src="/images/lessons/foundations/unknown-outcome-causes.svg" alt="Sequence diagram with a client and a server. Case A: the request is lost in transit and never arrives. Case B: the request arrives and work starts, some effects may be applied, and the server fails, stalls, or is slow. Case C: the work completes but the reply is lost. In all three the client sees only its timeout expire." width="840" height="450" loading="lazy" />
  </a>
  <figcaption>Figure 1. Three different server-side states look identical to the client.</figcaption>
</figure>

In case A nothing happened. In case B some of the work may have happened. In case C all of it did. The client holds one fact, that no reply arrived, and a timeout cannot separate the three.[^ddia]

## TCP does not settle it

[TCP](/notebook/tcp/) acknowledges that the peer's operating system received the bytes. It does not say the application read, processed, or committed them, and after a connection error the client does not know how much was processed. TCP's duplicate detection works within one connection, so a client that reconnects and resends can cause the request to be processed twice. Only an application-level response can confirm the outcome.[^ddia]

## Retrying safely needs the server

Sending the same request again is **idempotent** if repeating it has the same effect as doing it once. The `INSERT` from the previous lesson is not, because its table has no uniqueness constraint: sending the request a second time creates a second reservation. A client-generated key helps only if the server enforces it:

```http
POST /reservations HTTP/1.1
Idempotency-Key: 5d2f0c9e-3b1a-4e7d-9a65-0c8b1f4e2a10
Content-Type: application/json

{"bookId":42,"customerId":7}
```

`Idempotency-Key` is the header name Stripe's API uses, so it is a concrete API convention, not a guarantee defined by HTTP.[^stripe] A header alone guarantees nothing; the server must enforce a contract. One design, whose invariants must all hold:

- The same caller sending the same key and the same request gets a semantically equivalent response for a defined retention period.[^idem]
- The server records the key and the reservation in one atomic transaction, so it cannot record the key without creating the reservation or the reverse.[^idem] Storing the request's parameters or a fingerprint of them, and the result to replay, belongs in that same record.
- The same key with different parameters is rejected with a validation error, not silently treated as a duplicate.[^idem] Stripe's API v1 does the same.[^stripe]
- A retry that arrives while the first attempt is still running must be coordinated by the server, for example by waiting for the first attempt or rejecting the retry as retryable, so no second copy runs. This is a design decision. Stripe API v1, for example, does not save a result for a request that conflicts with one still executing, and lets you retry it.[^stripe]
- Key records are kept for a limited time. After that the guarantee ends: Stripe API v1 may remove keys after 24 hours and treats a reused key as a new request.[^stripe]

Where all of these hold, the server creates at most one reservation per key within the retention window. That is a narrower claim than "exactly-once" delivery, which this does not provide: the client can still be unsure, and it resolves that by retrying with the same key.

## Retry with limits

Retries add load to a dependency that may already be struggling, so every caller must bound them. Use a limited number of attempts, an increasing delay (**backoff**), and randomness (**jitter**) so clients do not retry in step. Choose the timeout from observed latency percentiles rather than a guess.[^builders]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable retry decision flowchart">
  <a href="/images/lessons/foundations/retry-decision-flow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the retry decision flowchart at full size">
    <img src="/images/lessons/foundations/retry-decision-flow.svg" alt="Flowchart. After a timeout, ask whether the operation has an idempotency contract. If not, do not retry blindly and report that the outcome is unknown. If so, ask whether attempts and deadline remain. If not, stop and report outcome unknown, not failed. If so, wait with backoff plus jitter, retry with the same key, and check for a definitive result. If one arrives, done. If not, including a 202, a 5xx, or an in-progress reply, return to the attempts check." width="840" height="570" loading="lazy" />
  </a>
  <figcaption>Figure 2. Retry only with a contract; stop only on a definitive result, and report "unknown" when attempts run out.</figcaption>
</figure>

A reply ends the loop only if it is a definitive result: success, or a failure the contract treats as final. A `202`, a `5xx`, or an in-progress reply is not final by itself, and some APIs replay a saved `500` for the same key (Stripe API v1 does[^stripe]), so read the API's contract. Without a definitive result, the outcome stays unknown and needs reconciliation, such as looking up the reservation by key. When attempts are exhausted, report the outcome as unknown, not as failed. Reporting failure invites the user to start a new request, which would have a new key and could reserve the book twice.

<details class="knowledge-check">
<summary>The server lost its idempotency-key record after the retention period, and the client retries with the same key. Is the retry safe?</summary>

No. The server can no longer recognize the key, so it treats the retry as a new request and creates a second reservation. A retry is safe only while the server still holds the record, so the retention period must exceed the longest time a client may keep retrying.

</details>

**Takeaway:** a timeout leaves the outcome unknown. TCP does not resolve it. Retry only against a server-enforced idempotency contract, with bounded, backed-off attempts. Then report "unknown", not "failed". The final lesson applies this to a minimal deployment: [One application, one database](/system/learn/one-application-one-database/).

## References

[^builders]: Amazon Builders' Library, ["Timeouts, retries, and backoff with jitter"](https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/), "Failures Happen" and "Timeouts." Timeouts bound waiting, waiting holds resources, side effects can still occur after a timeout, retries add load, and backoff, jitter, and limited attempts reduce it; timeouts can be chosen from latency percentiles.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 9, "Unreliable Networks" and "The Limitations of TCP," printed pp. 348-349 (PDF pp. 372-373). With no response the outcome is ambiguous; a timed-out request may still be delivered later; a TCP acknowledgment shows the peer's kernel received the data; a connection error does not say how much was processed; TCP's duplicate suppression is per connection, so a reconnect and resend can duplicate; an application-level response is needed.
[^idem]: Amazon Builders' Library, ["Making retries safe with idempotent APIs"](https://aws.amazon.com/builders-library/making-retries-safe-with-idempotent-APIs/), read in full. "Reducing client complexity with idempotent API design": a unique caller-provided request identifier; recording the identifier and all mutating work must be one atomic (ACID) operation so neither happens without the other. "Semantic equivalence": a semantically equivalent response to retries from the same caller with the same identifier for some interval; the "at most once" commitment. Retention: knowledge of the request cannot be kept indefinitely. "Same client request ID, different intent": a parameter mismatch returns a validation error, and the original parameters are stored to check it. The article does not address concurrent in-flight retries; that bullet is this lesson's design decision.
[^stripe]: Stripe, ["Idempotent requests"](https://docs.stripe.com/api/idempotent_requests). One API's concrete convention: an `Idempotency-Key` request header; for API v1 the first request's status code and body are saved and returned on retries with the same key, including `500` errors; different parameters under the same key are an error; keys may be removed after at least 24 hours; a request that conflicts with one executing concurrently has no result saved and can be retried. Stripe's rules are not an HTTP standard.
