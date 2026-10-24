---
title: "Threat models, secrets, and abuse"
subtitle: "Ask what can go wrong before it does, keep credentials short-lived and narrow, and bound what any caller can consume."
description: "A defensive introduction to lightweight threat modeling, secrets lifecycle and least privilege, and abuse controls such as resource limits, using OWASP guidance."
readingTime: "7 min"
---

Reliability work assumes things fail by accident. Security work adds a caller who may not be accidental. This lesson is a defensive overview: how to think about threats, how to handle credentials, and how to limit what any caller can spend. It is educational content, not an audit of any particular system, and it contains no attack instructions.

## Threat modeling in four questions

OWASP summarizes the Threat Modeling Manifesto as four questions: what are we working on, what can go wrong, what are we going to do about it, and did we do a good enough job?[^threat] You can answer them in an hour with a whiteboard:

1. **What are we working on?** Draw a data flow diagram: external actors, processes, data stores, the flows between them, and **trust boundaries**, the lines where the level of trust changes, such as between the internet and your API, or between one tenant and another. Boundaries and flows are where problems tend to appear.[^threat]
2. **What can go wrong?** Walk each flow and store with a checklist. STRIDE, which stands for spoofing, tampering, repudiation, information disclosure, denial of service, and elevation of privilege, is a common one.[^threat] Prompts matter more than the acronym.
3. **What will we do about it?** For each threat choose a response: mitigate, eliminate by removing the feature, transfer (which does not itself reduce harm and needs a named owner), or accept.[^threat] Turn the choices into tickets.
4. **Did we do well enough?** Review against the model after changes and incidents. A threat model is a living document, and it goes stale when the architecture changes.[^threat]

<figure class="lesson-figure" tabindex="0" aria-label="Data flow diagram with a trust boundary">
  <a href="/images/lessons/operations/threat-model-flows.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/threat-model-flows.svg" width="960" height="540" loading="lazy" alt="A client outside a dashed trust boundary sends requests to an API inside it, which calls a service, which uses a database and a secrets store. Four numbered flows each have a defensive question about identity and abuse, tenant checks, least privilege, and secrets." />
  </a>
  <figcaption>Figure 1. Mark the boundary and number the flows, then ask the same questions at each one.</figcaption>
</figure>

## Secrets: short-lived, narrow, rotatable

A **secret** is any credential that grants access: passwords, API keys, tokens, and private keys. Certificates need care. A public certificate is designed to be shared, so it is not a secret, and presenting one proves nothing about who holds it; what authenticates is proof of possession of the matching private key, and that private key is the secret. OWASP's cheat sheet lists certificates among the things to manage, including revocation for TLS certificates; read that as covering the keys behind them. See [TLS](/notebook/tls/). OWASP's guidance is to centralize and standardize storage and auditing, automate rotation, and limit visibility by least privilege. It also wants secrets to be revocable, expiring, and never logged.[^secrets] In practice:

| Practice | Why |
|---|---|
| Keep secrets out of source, images, and logs | Copies spread and are hard to recall; see [logs, metrics, and traces](/system/learn/logs-metrics-and-traces/) |
| One secret per service and purpose | OWASP notes that shared secrets make the source of a leak harder to identify; a per-service secret narrows it[^secrets] |
| Short lifetimes and automatic rotation | A stolen value stops working on its own |
| Dynamic, per-session credentials where possible | Reduces reuse; restarting an app does not by itself revoke a stolen credential[^secrets] |
| Rehearse revocation | You need to know the rotation path works before an emergency |
| Detect leaks | Scan repositories and watch for use of revoked secrets[^secrets] |

**Least privilege** applies to people and services alike: a worker that only reads one queue should not hold database admin rights. Permissions you never use are risk you carry for free. Authentication and authorization are covered in [authentication and authorization](/system/learn/authentication-and-authorization/), and a leaked credential should be part of your [incident response](/system/learn/incident-response-and-learning/) practice. Remember that backups and key recovery interact: secrets needed to restore must be reachable without the system being restored.

## Abuse: bound what a caller can consume

Abuse is not only break-ins. A legitimate-looking client can use up CPU, memory, storage, or your budget. OWASP's API list names this as unrestricted resource consumption, and its list of missing limits includes execution timeouts, memory, upload size, operations per request, records per page, and spending limits on third-party services.[^api4] It also notes that a flow which sends a paid message each time it is invoked can cost real money.[^api4]

Defenses are the controls from earlier lessons, now with an adversary in mind:

- **Quotas and rate limits per identity**, tuned per endpoint, with stricter limits where one request is costly or sensitive. See [rate limits and load shedding](/system/learn/rate-limits-and-load-shedding/).
- **Cost limits** inside a request: page sizes, batch sizes, query depth, and timeouts. See [resources and pagination](/system/learn/resources-and-pagination/).
- **Tenant isolation**, so one tenant's abuse cannot spend another's capacity; see [tenant boundaries](/system/learn/tenant-boundaries/). Logical authorization, which stops a tenant reading another's data, is not resource isolation by itself: tenants who pass every permission check still share the same CPU, connections, and queues. Per-tenant budgets and separate pools or queues are what partition capacity.
- **Alerts on spending and anomalies**, so a cost spike reaches a human.

Limits can be bypassed by spreading requests over many identities, so treat them as friction and containment, not a guarantee.

<details class="knowledge-check">
<summary>A team's only credential for a payment provider is one long-lived key shared by five services. List two risks and two improvements.</summary>

Risks: a leak affects every service and is harder to attribute to one of them, though access logs, request metadata, and other audit data may still narrow it, and rotating the key means coordinating all five at once. Improvements: give each service its own narrowly scoped key, and use short lifetimes with automated rotation and detection of use.

</details>

**Takeaway:** draw the flows and boundaries, ask what can go wrong at each, keep secrets, including private keys but not public certificates, narrow and short-lived, and cap what each caller can consume with budgets and partitions as well as permission checks.

## References

[^threat]: OWASP, ["Threat Modeling Cheat Sheet"](https://cheatsheetseries.owasp.org/cheatsheets/Threat_Modeling_Cheat_Sheet.html), read as fetched. The four questions from the Threat Modeling Manifesto; data flow diagrams, trust boundaries, and STRIDE named as a technique (the expansion of the acronym in this lesson is standard background, not quoted from the page); responses of mitigate, eliminate, transfer, and accept, with the note that transfer does not itself reduce likelihood or harm; keeping the model current.
[^secrets]: OWASP, ["Secrets Management Cheat Sheet"](https://cheatsheetseries.owasp.org/cheatsheets/Secrets_Management_Cheat_Sheet.html), read as fetched. Centralizing and standardizing secrets; least privilege; automatic rotation, revocation (including certificate revocation), and expiration; never logging secrets; services often share secrets, which makes identifying the source of a compromise challenging; dynamic secrets with short leases; restarting an application does not itself revoke stolen credentials; detection tooling. The public-certificate versus private-key distinction, the proof-of-possession point, and the resource-isolation point are this lesson's own explanations.
[^api4]: OWASP, ["API4:2023 Unrestricted Resource Consumption"](https://owasp.org/API-Security/editions/2023/en/0xa4-unrestricted-resource-consumption/), OWASP API Security Top 10, 2023, read as fetched. Limits on execution time, memory, upload size, operations per request, records per page, and third-party spending; per-client rate limiting tuned to business needs; a paid-SMS flow as a cost example. The summary of defenses in this lesson is its own synthesis, not an audit.
