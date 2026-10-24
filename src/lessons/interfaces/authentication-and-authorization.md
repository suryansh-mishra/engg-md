---
title: "Authentication and authorization"
subtitle: "Who is calling, and what may they do to this object?"
description: "Separate authenticating a caller from authorizing a specific action on a specific object, enforce both on the server for every request, and see why hard-to-guess IDs and client checks are not access control."
readingTime: "7 min"
---

A member calls `GET /v1/reservations/981`. Two questions decide the response. First, who is making the call? Second, may that caller read reservation 981? These are different checks, and mixing them up produces one of the most common API vulnerabilities.

## Two questions, two failures

**Authentication** establishes who the caller is, for example by verifying a session or token. **Authorization** decides whether that caller may perform an action on a resource. OWASP states the distinction directly, and notes that public resources need no authentication at all.[^owasp-authz]

HTTP uses different status codes for the two failures. `401 Unauthorized` means the request lacks valid authentication, and the response includes a challenge saying how to authenticate. `403 Forbidden` means the server understood the request and refuses it; a client should not automatically repeat it with the same credentials. A server may answer `404 Not Found` instead of `403` to hide that a resource exists.[^http-auth]

TLS is not the same thing. In a typical connection, TLS lets the client verify the server's certificate, which protects the channel.[^vitillo-auth] It does not tell the server which member is calling, and it does not decide what that member may read. For the mechanics, see the [TLS note](/notebook/tls/).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/interfaces/authn-authz-checks.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/interfaces/authn-authz-checks.svg" width="960" height="540" loading="lazy" alt="A request flows from client through an authenticate step, an authorize step, and the handler. Dashed arrows lead to a 401 error from the first step and a 403 or 404 error from the second." />
  </a>
  <figcaption>Authentication produces an identity. Authorization checks that identity against the specific object.</figcaption>
</figure>

## Authorization must be per request and per object

Checking only that the user is logged in is not enough. If the handler loads whatever ID appears in the URL, any member can read any reservation by changing the number. OWASP calls this Broken Object Level Authorization (BOLA): every function that receives an object ID and acts on it needs an object-level check. Comparing the session user ID with the ID in the request is insufficient on its own, because the object also has to be one the caller may access.[^owasp-bola]

Random IDs do not fix this. A hard-to-guess identifier makes enumeration harder, but if the check is missing, a leaked or shared ID still works. OWASP recommends validating permissions on every request, for the specific object, and treating obscurity as no substitute.[^owasp-authz]

The same rule applies to everything that points at an object:

- Path and query IDs, and IDs inside a request body.
- Pagination cursors and tokens: they locate a position and do not grant access. The [pagination lesson](/system/learn/resources-and-pagination/) returns to this.
- Cached results and retried requests: authorize again before returning them.

The default should be denial. If no rule allows the action, refuse it. Grant the least privilege needed, and distinguish horizontal limits (another member's data) from vertical ones (an administrator function).[^owasp-authz] BOLA concerns individual objects. A related failure, broken function level authorization, is calling an operation your role should not reach at all.[^owasp-bola]

## Where the check lives

Enforce authorization on the server, or at a gateway the client cannot bypass. A client that hides the Delete button has not removed the Delete endpoint.[^owasp-authz] The credential identifies the caller; the server decides what that identity may do, using its own records of roles, ownership, or relationships.

Keep the details of a denial out of the response, and log it for investigation. Error bodies that reveal why access failed or whether an object exists help an attacker map the system.[^owasp-authz] Tenant context is part of this decision; [tenant boundaries](/system/learn/tenant-boundaries/) covers it.

<details class="knowledge-check">
<summary>A handler checks that the token is valid, then runs <code>SELECT * FROM reservations WHERE id = :id</code> using the ID from the URL. Which question went unanswered, and what is one way to fix it?</summary>

The authorization question: may this caller see this reservation? A valid token only proves identity. Fix it by scoping the lookup or adding a check that the reservation belongs to the caller (or that a role rule allows it), and by returning the same denial whether the row is missing or forbidden if existence should stay hidden.

</details>

## Takeaway

Authentication says who is calling; authorization decides, on the server and for every request, whether that identity may act on this particular object. Hard-to-guess IDs and client-side checks do not replace it.

## References

[^owasp-authz]: OWASP Cheat Sheet Series, ["Authorization Cheat Sheet"](https://cheatsheetseries.owasp.org/cheatsheets/Authorization_Cheat_Sheet.html). Supports the authentication/authorization distinction, that public resources need no authentication, deny by default, least privilege (horizontal and vertical), validating permissions on every request for the specific object, that obscure identifiers are not sufficient, server-side or gateway enforcement over client-side checks, and not leaking sensitive details in errors while logging failures.
[^owasp-bola]: OWASP, ["API1:2023 Broken Object Level Authorization"](https://owasp.org/API-Security/editions/2023/en/0xa1-broken-object-level-authorization/). Supports that every endpoint receiving an object ID needs an object-level check, that comparing the session user ID with the requested ID is not sufficient by itself, and that BOLA is distinct from function-level authorization failures.
[^http-auth]: IETF, ["RFC 9110: HTTP Semantics"](https://www.rfc-editor.org/rfc/rfc9110.html), sections 15.5.2 (401 Unauthorized, with the WWW-Authenticate challenge) and 15.5.4 (403 Forbidden, including the option to respond 404 to hide existence).
[^vitillo-auth]: Roberto Vitillo, Understanding Distributed Systems, ch. 3 "Reliable links," section 3.2 "Authentication," printed p. 31; supplied PDF p. 33. Supports that TLS lets the client authenticate the server through its certificate.
