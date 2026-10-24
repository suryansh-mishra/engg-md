---
title: "Batching and partial results"
subtitle: "Many operations in one call, and what a 200 does not tell you."
description: "Design batch endpoints around per-item results: when a batch is atomic and when it is not, why the outer status does not describe the items, and how correlation, ordering, authorization, and retries work item by item."
readingTime: "7 min"
---

A client wants to create 50 reservations. Fifty separate calls cost fifty round trips. A batch endpoint sends them in one request. That saves time, but it creates a question single requests do not have: what does the response mean when some items succeed and others fail?

## Batch is a contract, not a default atomic operation

Nothing about the word "batch" makes it a transaction. An API can promise all-or-nothing, or it can process items independently and report each result. The contract has to say which.

Google's API guidance shows both choices. A batch get is atomic: it either returns all the requested resources or fails. A synchronous batch create must be atomic, so one failure undoes the whole batch. An asynchronous batch operation may support partial success and report failures by request index, and the caller opts in through an explicit `return_partial_success` flag.[^aip-233] Google also says APIs should generally avoid partial errors but acknowledges bulk operations sometimes need them.[^aip-193] These are one organization's conventions, not universal rules.

Atomic means the service must be able to make several changes succeed or fail together, which is the job of a [commit](/system/learn/reads-writes-and-commit/) inside one transaction. If the items span partitions or other services, an all-or-nothing promise is much harder to keep. Do not promise it unless the implementation can honor it.

## One envelope, many outcomes

Microsoft Graph's JSON batching shows the common non-atomic shape. The client posts a `requests` array. Each item has a unique `id`, a method, a URL, and optional headers and body. The outer response is `200` when the batch can be parsed and `400` when it cannot. A `200` does not mean the inner requests succeeded: each response has its own `status`.[^graph]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/interfaces/batch-item-results.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/interfaces/batch-item-results.svg" width="960" height="540" loading="lazy" alt="A batch request with three items on the left. The outer response is 200 on the right, listing item 2 as 403, item 1 as 201, and item 3 as 424 because it depends on item 2." />
  </a>
  <figcaption>The outer status describes the envelope. Each item carries its own status.</figcaption>
</figure>

Details from that design that apply broadly to batch contracts:

- **Correlation.** Responses may arrive in a different order than requests, so the client matches them by `id`. Graph rejects a batch with duplicate IDs as a whole.[^graph]
- **Dependencies.** An item can declare it depends on another. If the dependency fails, the dependent item returns `424 Failed Dependency` instead of running.[^graph]
- **Throttling.** Each item is evaluated individually, so one item may return `429` while others succeed.[^graph]
- **Size limits.** Graph caps a batch at 20 requests. That number is specific to that service; your API must publish its own.[^graph]

## Authorization is per item

A batch is not a single permission. Each item names its own resource, and each needs the object-level check from the [authorization lesson](/system/learn/authentication-and-authorization/), with the verified [tenant](/system/learn/tenant-boundaries/) applied. A batch API that checks only the first item, or only the outer endpoint, lets a caller reach items they could not request alone. One exception is a batch whose items all share one parent: Google's batch get lets one permission check on the parent cover the items.[^aip-231] Report a denied item as a denied item, and do not fail or leak details for the rest.

## Retries work item by item

If the response arrives, the client reads each status and retries only the failed items it has reason to retry: a `429` after waiting, not a `403`. Each retried item must be safe to repeat. Idempotent methods are safe to repeat, and a `POST` needs a request identifier or similar contract.[^vitillo-methods]

If the whole call times out, no item status arrives, and each item's outcome is unknown. A timeout does not show the work was not done, so a blind full retry can duplicate the items that already succeeded.[^ddia-tcp] Give each item its own request ID, or let the client list what exists before retrying.

<details class="knowledge-check">
<summary>A client sends a batch of 3 reservations. The response is <code>200</code> and includes <code>{"id":"2","status":403}</code>. Is the batch atomic, and what should the client do with items 1 and 3?</summary>

This is partial-result behavior, not atomic: an item failed with `403` while the envelope returned `200`. The client must read items 1 and 3 individually. If they report success, they committed, and resending them could duplicate them. If one failed, retry it only if repeating it is safe.

</details>

## Takeaway

Decide and document whether a batch is atomic or partial. For partial batches, return a status for every item, correlate by ID, authorize each item, and retry only the failed items that are safe to repeat.

## References

[^aip-233]: Google, ["AIP-233: Batch methods: Create"](https://google.aip.dev/233). Supports synchronous batch create being atomic, asynchronous batch operations optionally supporting partial success reported by request index, and the explicit return_partial_success opt-in.
[^aip-193]: Google, ["AIP-193: Errors"](https://google.aip.dev/193). Supports that APIs should not support partial errors but they are sometimes necessary in bulk operations.
[^graph]: Microsoft, ["Combine multiple HTTP requests using JSON batching"](https://learn.microsoft.com/en-us/graph/json-batching), Microsoft Graph documentation. Supports the requests array, unique ids, outer 200 versus per-item status, out-of-order responses, dependencies and 424, per-item throttling, and the Graph-specific limit of 20 requests.
[^aip-231]: Google, ["AIP-231: Batch methods: Get"](https://google.aip.dev/231). Supports batch get being atomic and the parent field allowing a single permission check.
[^vitillo-methods]: Roberto Vitillo, Understanding Distributed Systems, ch. 5 "APIs," "Request methods," printed pp. 45-46; supplied PDF pp. 47-48. Supports idempotent methods allowing safe retry when a response is lost, and POST not being idempotent by default.
[^ddia-tcp]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, supplied second edition, ch. 9 "The Trouble with Distributed Systems," "Unreliable Networks / The Limitations of TCP," printed pp. 348-349; supplied PDF pp. 372-373. Supports that a timeout leaves the outcome unknown and that retrying can duplicate application work.
