---
title: "Case study: Stripe idempotency"
subtitle: "A caller-chosen key lets a server recognize a retry, but the contract around the key defines what is guaranteed."
description: "How Stripe's 2017 idempotency article frames failures before, during, and after remote processing, and what the current API v1 documentation says about saved results, parameter mismatch, key retention, and concurrent requests."
readingTime: "9 min"
---

If a client loses a response, it cannot know whether the server did the work. Stripe's 2017 idempotency article answers by having the caller attach a unique key to each operation, so a retry can be recognized and answered from the first attempt's recorded outcome.

## What was reported, and when

The article, dated February 22, 2017 in its page metadata, separates three failures: the connection fails before the server does anything, the call fails partway through the work, or the work succeeds but the connection breaks before the client hears about it.[^article-failures] The first is the one case the article treats as clear-cut, and it holds only when the client can confirm that no request was sent. A generic connection error or timeout does not say which of the three happened, so it should be treated as ambiguous. The other two failures always leave the client unsure.

Its answer for mutating requests is a client-generated unique ID. The client reuses the ID on every retry of one operation, and the server decides what to do with it. The article says Stripe's API implemented this with an `Idempotency-Key` header on `POST` endpoints, and that the official Ruby client retried automatically with increasing waits and random jitter.[^article-keys]

That is a 2017 account. The retention, mismatch, and concurrency rules below come from the current API v1 documentation, retrieved 2026-10-24, and should not be read back into the article's date.[^docs]

## Four failure points, four server answers

| Failure | What the client knows | What the article says a same-key retry does |
| --- | --- | --- |
| Connection never established, confirmed by the transport or library that nothing was sent | The request did not run | The server sees the key for the first time and processes it |
| Generic connection error or timeout, no confirmation of what was sent | Cannot tell which row applies | Retry with the same key; the server's record decides among the rows below |
| Failure partway through | Nothing certain | Depends on the implementation: if an ACID database rolled the work back, retry from the start; otherwise recover state and continue |
| Success, response lost | Nothing certain | The server replies with the cached result of the original success |

The article states the middle row as implementation-dependent, so the key alone is not the mechanism. The mechanism is a server-side record linked to the key, plus an execution that either finishes atomically or can be resumed.[^article-keys]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/case-stripe-idempotent-retry.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/case-stripe-idempotent-retry.svg" width="960" height="540" loading="lazy" alt="Sequence between client, API server, and key record plus effect. The client posts with key K and parameters P, the server begins and saves K with P, the effect completes and the status and body are saved, the response is lost, the client retries with the same key and parameters, the server finds K with matching parameters and replays the saved status and body. A box lists API v1 cases for different parameters, pruned keys, validation failure, and concurrent conflicts." />
  </a>
  <figcaption>Figure 1. The retry is answered from a saved record, so the effect runs once for this key. The box lists cases where that does not hold.</figcaption>
</figure>

## What the current API v1 contract says

The current documentation describes behavior that the 2017 article does not spell out:[^docs]

- **Saved result.** The documentation says Stripe saves the status code and body of the first request made with a key, after endpoint execution begins. A retry with the same key returns that saved response, including a `500`. The page does not describe the internal record. Our reading is that the key is admitted before execution as an in-progress record, and the status and body can only be stored once the endpoint has produced them. Between those two moments a concurrent same-key request meets the in-progress state, which is the conflict case below.
- **Parameter check.** The incoming parameters are compared with those of the original request, and a mismatch produces an error.
- **Retention.** Keys can be removed automatically once they are at least 24 hours old, so 24 hours is a minimum retention period, not a fixed expiry. A key that is still retained keeps replaying its saved response. A key that has been pruned yields a new request when reused.
- **Nothing saved.** If parameters fail validation, or the request conflicts with another that is executing concurrently, no result is saved because no endpoint began. These can be retried.
- **Scope.** In API v1, all `POST` requests accept keys. `GET` and `DELETE` do not need them. API v2 has different semantics, so this lesson makes no claim about it.

Two of these surprise people. A saved `500` means retrying with the same key replays the server error instead of trying again. And 24 hours is a guaranteed minimum, not an expiry. A client that retries days later is outside the guaranteed window: the key may still replay, or it may have been pruned and the retry may run as a new request, and the client cannot tell which. For an old ambiguous operation, reconcile first by looking up the outcome from your own record of the intent or from the object's state, before sending anything under a fresh key. See [Errors and retry contracts](/system/learn/errors-and-retry-contracts/) for how a client should classify such replies.

## "Exactly once" needs a boundary

The article's heading uses the phrase "exactly once," and its example is a charge that must not happen twice. A careful reading is narrower. For one key, within the minimum retention period, and for operations the server records under that key, a repeated request does not repeat the recorded effect. That is a useful guarantee, and it is not an unqualified distributed one:

- **A different key is a different operation.** A client that loses its key after a timeout and generates a new one can create a second effect. The key must be saved with the client's record of the intent before the first attempt.
- **Acknowledgment is not completion.** A transport-level acknowledgment does not prove the application finished the work, so the application layer needs its own request identity.[^ddia-tcp]
- **Effects outside the recorded unit are not covered.** If the key record and the effect do not commit together, a crash between them reopens the unknown-outcome problem inside the server. Checkpoint-style replay can hide duplicates in framework output but cannot retract an email or an independent write; repeated external updates need durable identity and controlled concurrency.[^ddia-idem]
- **A retry path needs bounds.** Retrying delivery and recognizing an already-applied operation are separate jobs, and repeated failures need a bounded retry path and a place for investigation.[^xu2]

## A minimal server-side design

This part is our design analysis, not a description of Stripe's implementation. Keep one row per `(caller, key)`, enforced by a uniqueness constraint, holding a fingerprint of the request, a state of `started` or `done`, and the saved status and body. The caller is part of the identity so one tenant's key cannot replay another's response; see [Tenant boundaries](/system/learn/tenant-boundaries/).

On a request, insert the row if it is absent and run the operation. If the row exists with a different fingerprint, reject. If it is `done`, replay. If it is `started`, either wait for the first attempt or answer with a retryable error. When the effect lives in the same database as the row, write both in one transaction so they commit or fail together. When the effect is in another system, the key must also be passed to that system, or you need a reconciliation step. See [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) and [Idempotent consumers](/system/learn/idempotent-consumers/).

The article also tells clients to back off exponentially with jitter, because simultaneous retries can overload a struggling server; see [Retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/).[^article-retries]

<details class="knowledge-check">
<summary>A client times out on a charge request, crashes, restarts, and generates a fresh key for the retry. Which part of the contract no longer protects it, and what should it have done?</summary>

The key is what lets the server recognize "the same operation," so a fresh key looks like a new operation and the server may run it again. The client should have stored the key, or derived it from a stored intent such as an order ID, before sending the first request, and reused it after the restart.

</details>

**Takeaway:** an idempotency key is only an identifier. The guarantee comes from the server's recorded outcome, the parameter check, the retention window, and the handling of concurrent and failed attempts. State those boundaries, including the minimum retention period, and do not say "exactly once" without them.

## References

[^article-failures]: Brandur Leach, ["Designing robust and predictable APIs with idempotency,"](https://stripe.com/blog/idempotency) Stripe blog, published February 22, 2017 (date and title from the page's structured metadata). Article body sections "Planning for failure," "Making liberal use of idempotency," and "Guaranteeing 'exactly once' semantics" were read in full on retrieval, 2026-10-24. Supports the three failure points and the ambiguity of the second and third.
[^article-keys]: Same article, "Guaranteeing 'exactly once' semantics": a client-generated unique ID sent with the payload, per-failure server behavior (including "heavily dependent on implementation"), the `Idempotency-Key` header on `POST` endpoints, and the Ruby library's automatic retries with the same key.
[^article-retries]: Same article, "Being a good distributed citizen": exponential backoff and random jitter to avoid hammering a degraded server and the thundering-herd effect.
[^docs]: Stripe, ["Idempotent requests,"](https://docs.stripe.com/api/idempotent_requests) API reference, retrieved 2026-10-24. Current API v1 behavior: saved status code and body of the first execution including `500` errors, parameter comparison and error on mismatch, removal of keys at least 24 hours old, no saved result for validation failures or concurrent conflicts, and `POST`-only use. The page also notes different API v2 behavior. The page is undated, so these rules are not dated to 2017.
[^ddia-tcp]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed., ch. 9, "Unreliable Networks" / "The Limitations of TCP," printed pp. 348–349 (PDF pp. 372–373). Supports that transport acknowledgment does not show the remote application completed a request and that application-level identity is needed.
[^ddia-idem]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., ch. 12, "Fault Tolerance" including "Microbatching and checkpointing," "Atomic commit revisited," and "Idempotence," printed pp. 527–528 (PDF pp. 551–552). Supports the limit on exactly-once claims and the need for idempotent updates with durable identity.
[^xu2]: Alex Xu and Sahn Lam, *System Design Interview – An Insider's Guide (Volume 2)*, ch. 11, "Payment System," retry and dead-letter flow and the decomposition of exactly-once execution, printed pp. 330–332 (PDF pp. 331–333). Supports separating retrying delivery from recognizing an applied operation. It is a design-interview treatment, not evidence about Stripe.
