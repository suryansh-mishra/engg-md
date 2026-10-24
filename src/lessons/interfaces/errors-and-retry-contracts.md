---
title: "Errors and retry contracts"
subtitle: "An error classifies the failure. It does not prove whether side effects happened."
description: "Design error responses that machines can act on, and separate three things clients conflate: an error format, a status code, and permission to retry. Covers problem details, idempotency, Retry-After, and retry amplification."
readingTime: "7 min"
---

A client calls `POST /v1/reservations` and gets back `503`. Should it send the request again? The status code alone does not answer that. Three things are involved: what the error says, whether repeating the request is safe, and how much retrying the system can absorb.

## What an error response should carry

A useful error is machine-readable and stable. RFC 9457 defines one JSON shape for HTTP APIs, called problem details, with these members: `type` (a URI identifying the kind of problem), `status`, `title`, `detail`, and `instance`. APIs may add extension members, and clients must ignore extensions they do not recognize.[^rfc9457]

Some rules matter in practice:

- Branch on `type`, not on `detail`. The `detail` text is for people, and consumers should not parse it.
- `status` is advisory. It should match the HTTP status, but an intermediary can change the HTTP status, so the two may disagree.
- Do not return stack traces or other implementation details.[^rfc9457]

Problem details describe a failure. They do not say whether a retry is safe. A field such as `retryable` would be your own API's contract, to document and test.

## Retrying is a separate decision

Whether a retry is safe depends on the operation. HTTP defines `PUT`, `DELETE`, and the safe methods as idempotent, meaning repeating the request has the same intended effect on the server. A client should not automatically retry a non-idempotent method unless it knows the method is idempotent in this case or that the original request was never applied.[^rfc9110] `POST` is not among the idempotent methods.

Idempotence concerns the intended server state, not identical responses: a repeated `DELETE` may return `404` the second time and still be idempotent. To make `POST` safe to repeat, an API can accept a client-supplied request ID and return the earlier result for a duplicate. In Google's convention this works only when the client provides the ID, and the service chooses how long it remembers it.[^aip-194]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/interfaces/retry-decision.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/interfaces/retry-decision.svg" width="960" height="540" loading="lazy" alt="Decision diagram with three failure categories: no response, a refusal or conflict (400, 401, 403, 404, 409, 422), and a request to wait (429, 503). A refusal ends with no retry of the same request. No response and wait cases can be retried only through a gate requiring a safe repeat, remaining budget, and backoff with jitter." />
  </a>
  <figcaption>A refusal is not retried unchanged. No-response and "wait" outcomes can be retried only through the gate.</figcaption>
</figure>

| Situation | Typical response | Retry unchanged? | Reason |
| --- | --- | --- | --- |
| Invalid input | `400`, `422` | No | The same input fails again |
| Not authenticated or not permitted | `401`, `403` | No | The same credentials get the same decision |
| State conflict | `409` | Not blindly | Re-read state and decide again |
| Rate limited | `429` | Later | May include `Retry-After` |
| Temporarily unavailable | `503` | Later | May include `Retry-After` |
| No reply | timeout | Only if safe to repeat | The request may have been applied |

`401` responses include a challenge, `403` tells the client not to repeat with the same credentials, and `409` signals a conflict with current resource state.[^rfc9110] `429` indicates rate limiting and may include `Retry-After`; `503` can as well.[^rfc6585] Treat the table as a default. The API's own contract decides.

For gRPC-style services, Google's retry guidance applies only to unary calls that are safe to repeat and are not part of a transaction. It treats `UNAVAILABLE` as retryable but not `DEADLINE_EXCEEDED`, `INVALID_ARGUMENT`, or `DATA_LOSS`.[^aip-194] A timeout hides whether the operation ran, as the [timeout lesson](/system/learn/timeouts-and-unknown-outcomes/) explains.

## Retries cost capacity

A retry is more load, sent when the dependency is already struggling. Capped exponential backoff spaces retries out, and random jitter keeps many clients from retrying together. Retrying an authorization error is pointless, and retrying a non-idempotent operation after an ambiguous timeout can repeat its effect.[^vitillo-retry]

Retries also multiply across layers. As an example, if three layers each make up to three attempts, the bottom service can receive up to 27 calls for one user action. Retry at one layer, give retries a budget (attempt count and overall deadline), and honor `Retry-After`.[^vitillo-retry]

<details class="knowledge-check">
<summary>An API returns <code>{"type": "https://example.com/probs/busy", "status": 503}</code> for a payment request with no request ID. Does the error body tell the client it may retry?</summary>

No. The body identifies the problem; it does not promise a retry is safe. Whether the payment was already applied depends on the operation. Without a request ID or another way to detect repeats, an automatic retry could charge twice. The API contract has to define that, for example by requiring an idempotency key.

</details>

## Takeaway

An error format describes the failure and a status code classifies it, but neither grants permission to retry. Retry only when the operation is safe to repeat, the attempt budget allows it, and the wait is spread out.

## References

[^rfc9457]: IETF, ["RFC 9457: Problem Details for HTTP APIs"](https://www.rfc-editor.org/rfc/rfc9457.html), section 3 (members, status, extensions) and section 5 (security considerations). Supports the members, ignoring unknown extensions, not parsing detail, status as advisory, and avoiding implementation details in responses.
[^rfc9110]: IETF, ["RFC 9110: HTTP Semantics"](https://www.rfc-editor.org/rfc/rfc9110.html), sections 9.2.2 (idempotent methods and automatic retries), 15.5.2 (401), 15.5.4 (403), 15.5.10 (409), and 15.6.4 (503 and Retry-After).
[^aip-194]: Google, ["AIP-194: Automatic retry configuration"](https://google.aip.dev/194) and ["AIP-155: Request identification"](https://google.aip.dev/155). Supports retrying only unary, non-transactional, safe-to-repeat requests, the listed status codes, and that a request ID gives idempotency only when provided, with a service-chosen retention window. These are one organization's conventions.
[^rfc6585]: IETF, ["RFC 6585: Additional HTTP Status Codes"](https://www.rfc-editor.org/rfc/rfc6585.html), section 4 (429 Too Many Requests, optional Retry-After).
[^vitillo-retry]: Roberto Vitillo, Understanding Distributed Systems, ch. 16 "Downstream resiliency," "Retry / Exponential backoff / Retry amplification," printed pp. 171-172; supplied PDF pp. 173-174. Supports capped backoff with jitter, pointless retries of authorization errors, risk of retrying non-idempotent operations after an ambiguous timeout, and retry amplification across layers. The 27-call figure is the lesson's own arithmetic example.
