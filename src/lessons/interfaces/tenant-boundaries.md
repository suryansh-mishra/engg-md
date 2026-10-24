---
title: "Tenant boundaries"
subtitle: "Keeping one customer's data out of another customer's requests."
description: "Derive tenant context on the server from verified identity, carry it through queries, caches, queues, and limits, and see why a tenant ID in a request, an ORM filter, or a row-level policy is not enough alone."
readingTime: "7 min"
---

A library platform serves many library organizations from one deployment. Each organization is a **tenant**. When tenant Acme calls `GET /v1/reservations/981`, the system must be sure that reservation 981 belongs to Acme, and that the caller belongs to Acme as well. A single missed check shows one customer another customer's data.

## Tenant context comes from the server

A request often names a tenant: `/tenants/acme/reservations`, an `X-Tenant` header, or a `tenant_id` field. That value is a claim by the caller. OWASP's multi-tenant guidance says to treat it only as a selector: verify that the authenticated principal is a member of that tenant, then propagate the verified tenant context through the rest of the request instead of trusting the client's value again.[^owasp-mt]

This is [authorization](/system/learn/authentication-and-authorization/) with one more question. Authentication says who the caller is. Membership says which tenants they may act in. The object check then says whether this object is in that tenant and the caller may use it. Making object IDs random does not replace any of these. Tenant scope belongs in the lookup and in the authorization decision.[^owasp-mt]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/interfaces/tenant-context.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/interfaces/tenant-context.svg" width="960" height="540" loading="lazy" alt="A client sends a credential and a tenant name. The server authenticates, checks tenant membership, and creates a verified tenant context passed to the database, cache, queue message, and rate limits. A dashed arrow leads to a 403 or 404 response for non-members." />
  </a>
  <figcaption>The tenant in the request is a claim. The verified context is what every layer uses.</figcaption>
</figure>

## Every place data can cross the boundary

The tenant has to be carried everywhere the request leaves the handler:

- **Queries.** Include the tenant in the `WHERE` clause or access rule, not just the object ID.
- **Caches.** The cache key must include the tenant. Authorize before returning a cached value, so a hit does not bypass the check.
- **Queues.** A shared queue is not a tenant boundary. Put the tenant ID in the message, and have the consumer re-establish and check tenant context before it acts.
- **Idempotency keys and deduplication state.** Scope them per tenant, so one tenant's key cannot collide with or reveal another's.
- **Limits.** Apply per-tenant rate limits and quotas so one tenant cannot starve the others.[^owasp-mt]

All of these are places where a service that works for one tenant leaks across two.

## Database policies are a second layer

PostgreSQL row-level security (RLS) lets the database filter rows by policy. With RLS enabled and no policy, access is denied by default. The exceptions matter: table owners are normally exempt unless the table uses `FORCE ROW LEVEL SECURITY`, and superusers and roles with `BYPASSRLS` always bypass policies. Some operations, such as `TRUNCATE` and referential-integrity checks, are not subject to RLS.[^pg-rls]

The application usually tells the policy which tenant is active through a setting. A transaction-scoped setting (`SET LOCAL`, or `set_config(..., true)`) is cleared when the transaction ends. A session-level setting on a pooled connection can leak to the next request that borrows that connection.[^owasp-mt] OWASP also recommends testing with the role the application actually uses, and checking that it is neither a superuser nor `BYPASSRLS`. ORM-level tenant filters help, but are defense in depth rather than the only barrier.[^owasp-mt]

Storage-level isolation designs, from shared tables to separate databases, are outside this lesson. The interface rule applies to all of them: the request does not get to choose its own tenant.

## When it is denied

A caller outside the tenant should be refused without confirming the resource exists. A `404` or a deliberately uniform `403` avoids revealing that another tenant's object is real; this matches HTTP's allowance to use `404` to hide existence.[^http-403] Log the attempt with the verified identity, and do not return details of the other tenant's data.[^owasp-authz]

<details class="knowledge-check">
<summary>A handler reads <code>tenant_id</code> from the JSON body, runs <code>SELECT ... WHERE tenant_id = :tenant_id AND id = :id</code>, and caches the result under key <code>reservation:981</code>. Name two problems.</summary>

First, the tenant comes from the client, so a caller can name any tenant; the server must verify membership and use its own context. Second, the cache key lacks the tenant, so a later request from another tenant can be served Acme's data. Include the tenant in the key and authorize before returning a hit.

</details>

## Takeaway

Treat the tenant in a request as a request to act there, verify it against the caller's membership on the server, and carry the verified context through queries, caches, queues, and limits. Database policies help, but only as one layer.

## References

[^owasp-mt]: OWASP Cheat Sheet Series, ["Multi-Tenant Security Cheat Sheet"](https://cheatsheetseries.owasp.org/cheatsheets/Multi_Tenant_Security_Cheat_Sheet.html), sections on tenant identification and context, data access, caching, queues and messaging, noisy neighbors, and database row-level security. Supports tenant ID as a selector only, membership verification and propagation of server-verified context, tenant scope in lookups, tenant-aware cache keys and authorization before cache reads, per-tenant consumers and idempotency state, per-tenant limits, transaction-scoped settings versus pooled sessions, testing with the deployed role, and ORM filters as defense in depth.
[^pg-rls]: PostgreSQL Global Development Group, ["5.9. Row Security Policies"](https://www.postgresql.org/docs/current/ddl-rowsecurity.html), PostgreSQL documentation (current). Supports default-deny with no policy, owner exemption unless forced, superuser and BYPASSRLS bypass, and operations not subject to RLS.
[^http-403]: IETF, ["RFC 9110: HTTP Semantics"](https://www.rfc-editor.org/rfc/rfc9110.html), section 15.5.4 (403 Forbidden, including the option to respond 404 to hide existence).
[^owasp-authz]: OWASP Cheat Sheet Series, ["Authorization Cheat Sheet"](https://cheatsheetseries.owasp.org/cheatsheets/Authorization_Cheat_Sheet.html). Supports logging authorization failures and not leaking sensitive details in errors.
