---
title: "Circuit breakers and bulkheads"
subtitle: "Retries absorb brief failures; breakers and bulkheads keep a failing dependency from using up the caller."
description: "Learn how bounded retries, circuit breakers, and bulkheads limit the damage a failing dependency does to its callers, and why none of them proves the remote work has stopped."
readingTime: "7 min"
---

When a dependency gets slow or fails, its callers are often hurt more than the dependency is. Each waiting call holds a thread, a connection, and memory, and each retry adds load to something that is already struggling. Three tools limit that damage: disciplined retries, circuit breakers, and bulkheads. All three protect the caller. None of them changes what the remote system has already done.

## Retries come first, and have limits

A retry is a bet that a failure was transient. It is also **selfish**: the client spends more of the server's time to improve its own chance of success, and under overload that can keep the load high after the original problem is gone.[^awsretry] A safe retry policy has several parts:

- **Capped exponential backoff with jitter.** Backoff alone makes failed callers return together; random jitter spreads them out.[^vitillo-retry][^awsretry]
- **A total deadline.** Attempts share one overall time limit, so retrying cannot stretch a request beyond what the user will wait.
- **A budget.** Google's overload chapter describes at most three attempts per request plus a per-client limit where retries are no more than about 10% of requests, which keeps worst-case growth near 1.1x instead of near 3x.[^sreoverload]
- **One layer.** If a frontend, a backend, and a client each make four attempts, one user action can become 4^3 = 64 attempts at the database.[^cascade]
- **Idempotency.** Do not retry errors that cannot succeed later, such as authorization failures, and do not retry a non-idempotent operation after a timeout unless it is protected by an idempotency key.[^vitillo-retry][^awsretry] A key helps only if the server actually honors the same intent: it must store the key with the first outcome, return that outcome for a repeat with the same request, reject a reused key with a different request, and keep the record at least as long as clients may retry. A header the server ignores protects nothing. A timeout leaves the outcome unknown; see [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) and [errors and retry contracts](/system/learn/errors-and-retry-contracts/).

A 503 response is a retryable signal, and `Retry-After`, if present, says how long to wait. It does not prove the effect did not happen, because a server can fail after committing and before replying, and it is not permission for an unsafe or unbudgeted retry. Retry only when the operation is idempotent or protected as above, within the total deadline and retry budget, after the `Retry-After` delay if one was given.[^rfc9110]

## Circuit breakers: stop sending

A **circuit breaker** wraps calls to a dependency and tracks outcomes over a window. In the *closed* state calls pass through. When failures or slow calls pass a threshold it *opens*, and calls fail immediately without touching the network. After a wait it goes *half-open* and lets a few trial calls through: if they succeed it closes, and if one fails it opens again.[^vitillo-breaker] Failing fast frees the caller's threads and gives the dependency room to recover.

Breakers have costs. They add a mode that is hard to test and can lengthen recovery. AWS notes this and prefers a local token bucket for retries in its SDK, which lets calls retry while tokens last and then at a fixed low rate.[^awsretry] Each caller instance usually has its own breaker, so instances open and close at different times, and the open state needs a fallback: an error, a stale cached value clearly marked as stale, or a reduced response. See [cache failure and database fallback](/system/learn/cache-failure-and-database-fallback/).

<figure class="lesson-figure" tabindex="0" aria-label="State diagram of a circuit breaker">
  <a href="/images/lessons/operations/circuit-breaker-states.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/circuit-breaker-states.svg" width="960" height="540" loading="lazy" alt="State diagram with three states. In the closed state calls pass through. When failures or slow calls pass a threshold it moves to open, where calls fail fast and nothing is sent. After a wait period it moves to half-open, which allows a few trial calls. If trial calls succeed it returns to closed. If a trial call fails it opens again. A note says an open breaker stops this caller from sending new calls but does not prove that earlier requests stopped running remotely." />
  </a>
  <figcaption>Figure 1. An open breaker controls what this caller sends, not what the remote system is already doing.</figcaption>
</figure>

An open breaker does not prove that remote effects stopped. Requests sent before it opened may still be running, and a request that timed out may have been committed. Trial calls in the half-open state can themselves be real writes. The breaker says only that this caller has stopped sending new calls.

## Bulkheads: separate the pools

A **bulkhead** partitions a shared resource so that exhausting one part cannot exhaust the rest. Common forms are one bounded connection pool or concurrency limit per dependency, a separate queue for each priority, and separate capacity per tenant. The name comes from the compartments of a ship's hull.[^vitillo-breaker] For example, calls to a slow recommendations service share one bounded pool dedicated to that dependency, so the checkout path keeps its own threads. The bound must cover waiting too: if callers can queue without limit for the recommendations pool, or submit work to it without limit, the request threads that do the waiting still all block. Give the pool a small bounded queue and a short wait, and fail or fall back when it is full.

<figure class="lesson-figure" tabindex="0" aria-label="Shared pool compared with per-dependency bounded pools">
  <a href="/images/lessons/operations/bulkhead-pools-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/bulkhead-pools-trace.svg" width="960" height="540" loading="lazy" alt="Two panels: with one shared pool, slow recommendations calls hold every slot and checkout waits; with a bounded pool per dependency, the recommendations pool fills and fails fast or falls back while checkout keeps free slots." />
  </a>
  <figcaption>Figure 2. A bulkhead limits the blast radius of one slow dependency, but work already running in the full pool keeps running. Pool sizes are invented.</figcaption>
</figure>

Dedicating a partition per client wastes capacity and still lets a bad client take down everyone in its partition. Vitillo describes **virtual partitions**: each client is mapped to a random subset of instances, so two clients rarely share exactly the same set, and one client's problem rarely affects all of another's capacity. The assignment should be stable per client, for example derived from a client id, so one client's subset does not change from request to request and spread its trouble across the fleet. Too many partitions leave each too small to be useful.[^vitillo-breaker] Bulkheads limit blast radius, but work already running in a partition keeps running.

| Mechanism | What it protects | What it does not do |
|---|---|---|
| Bounded retries | Dependency from retry amplification | Make the operation idempotent |
| Circuit breaker | Caller's threads and the dependency's recovery room | Cancel work already sent |
| Bulkhead | Other callers and paths from shared exhaustion | Shrink demand inside the partition |
| Load shedding at the dependency | The dependency itself | Protect callers that keep waiting |

<details class="knowledge-check">
<summary>A payment client's circuit breaker opens after repeated timeouts. A teammate says that confirms the charge requests were not processed. What is wrong with that conclusion?</summary>

The breaker only reports that calls timed out or failed from this caller's point of view, and then stops new calls. Earlier requests may have reached the provider and been committed, with the reply lost or late. Reconcile with the provider, or retry only with an idempotency key that the provider honors, before assuming no charge happened.

</details>

**Takeaway:** retry within a total deadline, with jitter, a budget, at one layer, and only where the server honors idempotency; open a breaker to stop piling load on a failing dependency; and give each dependency one bounded pool, with bounded waiting, so it cannot consume every resource. None of these tells you that remote work has stopped.

## References

[^awsretry]: ["Timeouts, retries, and backoff with jitter"](https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/), Amazon Builders' Library, read as fetched. Retries are "selfish" and can delay recovery under overload; backoff and jitter to avoid correlated retries; circuit breakers introduce modal behavior that is hard to test, with a local token bucket as the mitigation in the AWS SDK; APIs with side effects are not safe to retry unless idempotent; HTTP client errors versus server errors, blurred by eventual consistency.
[^vitillo-retry]: Roberto Vitillo, Understanding Distributed Systems, v1.0.4 (February 2021; not a verified numbered edition), ch. 16, "Downstream resiliency," retries, printed pp. 170-173 (PDF pp. 172-175). Capped exponential backoff, random jitter, not retrying authorization errors, and not retrying non-idempotent calls without idempotency; retrying at one level to avoid amplification.
[^vitillo-breaker]: Vitillo, Understanding Distributed Systems, v1.0.4, ch. 16, circuit breaker, printed pp. 173-175 (PDF pp. 175-177), and ch. 17, "Upstream resiliency," bulkhead and virtual partitions, printed pp. 184-186 (PDF pp. 186-188). Closed, open, and half-open states and threshold within a time interval; the bulkhead as fault isolation named after ship compartments; virtual partitions assigning clients to random instance subsets; the cost of too many partitions. The idempotency-key server obligations, the bounded-waiting advice, and stable subset assignment are this lesson's own engineering reasoning.
[^sreoverload]: Betsy Beyer et al., Site Reliability Engineering, ch. 21, ["Handling Overload"](https://sre.google/sre-book/handling-overload/), "Deciding to Retry," read as fetched. A per-request budget of up to three attempts, a per-client budget keeping retries below about 10% of requests, worst-case growth near 3x reduced to about 1.1x, and an overloaded-don't-retry response to avoid combinatorial retry explosion.
[^cascade]: Betsy Beyer et al., Site Reliability Engineering, ch. 22, ["Addressing Cascading Failures"](https://sre.google/sre-book/addressing-cascading-failures/), read as fetched. A server-wide retry budget; retries at multiple layers multiply, so 3 retries at each of 3 layers gives 4^3 = 64 attempts at the database; separate retriable from non-retriable errors.
[^rfc9110]: R. Fielding et al., ["RFC 9110: HTTP Semantics"](https://www.rfc-editor.org/rfc/rfc9110.html), June 2022, sections 15.6.4 (503 Service Unavailable) and 10.2.3 (Retry-After), read as fetched. 503 indicates temporary overload or maintenance, may carry Retry-After, and the server is not required to use it when overloaded.
