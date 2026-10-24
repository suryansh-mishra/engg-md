---
title: "API contracts and validation"
subtitle: "What a caller may send, what comes back, and who checks it."
description: "Define an API contract as inputs, outputs, errors, invariants, caller identity, and compatibility, then separate parsing, field, meaning, authorization, and state checks so each runs at the right place."
readingTime: "7 min"
---

A library service accepts `POST /v1/reservations` to hold a book for a member. The client and the server only work together if both sides agree on exactly what that request means. That agreement is the **API contract**.

## What the contract covers

A contract is more than a URL and a JSON shape. It states the resource and method, accepted inputs and limits, the successful output, the invariants the server will not break, expected errors, how caller identity is established, and what the provider may change without breaking callers. Definition languages such as OpenAPI and Protocol Buffers describe much of this in machine-readable form and can generate clients and documentation.[^idl]

Those schemas describe fields and types, not the whole domain. The Protocol Buffers and Avro schema languages, for example, do not express the richer validation rules that JSON Schema can.[^schema-limits] A schema can say `end` is a date. It cannot say the book must exist, the member may reserve it, or that no one else holds it.

## Validation is several different checks

```http
POST /v1/reservations
Content-Type: application/json

{"book_id": 42, "start": "2026-11-03", "end": "2026-11-17"}
```

The request body has no `member_id`. The member comes from the authenticated credentials, so the caller cannot ask to reserve on someone else's behalf.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/interfaces/validation-stages.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/interfaces/validation-stages.svg" width="960" height="540" loading="lazy" alt="Row of six steps for a reservation request: parse, authorize, check fields, check meaning, write, reply. Dashed arrows lead from the first five steps to the error each can return." />
  </a>
  <figcaption>Each check has its own failure and its own error. Only a committed write earns the success reply.</figcaption>
</figure>

Each stage answers a different question:

| Check | Question | Example failure |
| --- | --- | --- |
| Parse | Can the bytes be read within size and nesting limits? | Truncated JSON |
| Fields (syntax) | Do types, formats, and ranges match? | `"start": "tomorrow"` |
| Meaning (semantics) | Does the value make sense for this operation? | `end` before `start` |
| Authorization | May this caller do this to this resource? | A valid `book_id` the member may not reserve |
| State | Is the system in a state that allows it? | The copy is already held |

OWASP separates the first two kinds of checks: syntax is the expected type and format, semantics is whether the value makes sense, and a valid account identifier does not mean the caller may use that account.[^owasp-input] Apply size limits before parsing, because a schema check afterward cannot protect a parser that already ran out of memory.[^owasp-input]

A request that is malformed gets `400 Bad Request`. A request whose syntax is correct but which cannot be processed can get `422 Unprocessable Content`, and a conflict with the current state of the target resource can get `409 Conflict`.[^http-codes] The contract should say which of these your API uses and what the error body contains.

## Where each check must run

Validate on the server even if the browser already did. Client-side checks give fast feedback and nothing more; any caller can skip them. Data from internal services and queues also needs validation when it crosses a trust boundary.[^owasp-input]

Bind only the fields the contract names. If a framework copies every JSON field onto a database object, a caller can send `"status": "approved"` or someone else's `owner_id` and have it stored. Declare allowed and required fields explicitly.[^owasp-input]

State checks need extra care. A read-only check at stage 4 can pass for two concurrent requests for the same copy. Only the write path can decide which request wins, so the invariant has to be enforced where the data changes, inside the same [commit](/system/learn/reads-writes-and-commit/) that records the reservation. A lost race is then a `409`, not a duplicate row.

Also decide what a failed check may reveal. Google's API guidelines, a convention rather than a universal rule, require authorization before validation, and a permission-denied message worded so it does not reveal whether the resource exists.[^aip-authz] The [next lesson](/system/learn/authentication-and-authorization/) covers caller identity and permissions.

<details class="knowledge-check">
<summary>The server confirms the book exists, the dates are valid, and no reservation overlaps, then inserts the row. Two identical requests arrive at once. Why can both pass those checks, and where must the rule actually be enforced?</summary>

Each request reads the state before either has written, so both see no overlap. The check and the write are separate steps. The rule has to be enforced in the write itself, for example by a database constraint or a transaction that makes the check and the insert one decision, so the second request fails with a conflict.

</details>

## Takeaway

Validate every request on the server in distinct layers (parse, fields, meaning, authorization, state), and enforce invariants in the write path, because a check that happened earlier does not hold when requests race.

## References

[^idl]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, supplied edition, ch. 5, "Dataflow Through Services: REST and RPC," printed pp. 180-183; supplied PDF pp. 204-207. Also Roberto Vitillo, Understanding Distributed Systems, ch. 5 "APIs," section 5.5 "OpenAPI," printed pp. 48-49; supplied PDF pp. 50-51. Support that services expose application-specific APIs with predetermined inputs and outputs, and that an interface definition language such as OpenAPI or Protocol Buffers describes endpoints, schemas, and can generate documentation and client libraries.
[^schema-limits]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, supplied edition, ch. 5, "Avro," printed p. 172; supplied PDF p. 196. Supports that the Protocol Buffers and Avro schema languages specify fields and their types and do not support complex validation rules like those in JSON Schema.
[^owasp-input]: OWASP Cheat Sheet Series, ["Input Validation Cheat Sheet"](https://cheatsheetseries.owasp.org/cheatsheets/Input_Validation_Cheat_Sheet.html). Supports the syntax/semantics distinction, that authorization is checked separately from a valid identifier, request size and parser limits before parsing, server-side validation despite client-side checks, validation of data from internal sources at trust boundaries, and binding only intended fields (mass assignment).
[^http-codes]: IETF, ["RFC 9110: HTTP Semantics"](https://www.rfc-editor.org/rfc/rfc9110.html), sections 15.5.1 (400 Bad Request), 15.5.10 (409 Conflict), and 15.5.21 (422 Unprocessable Content). Supports the status-code meanings used here.
[^aip-authz]: Google, ["AIP-211: Authorization checks"](https://google.aip.dev/211). Supports Google's API convention (AIP-211, "Guidance") that services must check authorization before validating a request and use a permission-denied message such as "(or it might not exist)" to avoid leaking resource existence; this is one organization's guidance, not an HTTP requirement.
