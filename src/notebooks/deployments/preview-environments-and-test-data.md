---
title: "Preview environments and test data"
subtitle: "A preview environment runs unreviewed code. Give it its own data, secrets, tenant, and auth, and assume the code in it may be hostile."
description: "Design per-change preview environments with isolated data, credentials, and identity, handle pull requests from forks without exposing production secrets, and keep shadow traffic from triggering real payments, emails, or writes."
readingTime: "5 min"
---

A preview environment is a temporary deployment of one change, usually one per pull request, so reviewers can try it before merge. It is a powerful feedback loop, and also a place where code nobody has reviewed yet runs next to real infrastructure. The design question is not "how do we make it look like production" but "what is the worst thing this code can touch."

## Isolate four things

Treat a preview as a separate tenant of your platform and isolate each of these on purpose:

| Isolate | Why | Example |
| --- | --- | --- |
| **Data** | A bug or a hostile test could read, change, or delete it | A fresh database seeded with synthetic records, deleted with the preview |
| **Secrets** | Anything in the preview can be read by its code | Preview-only credentials with the least privilege that works |
| **Tenant** | Shared quotas and queues let one preview hurt another | A separate namespace, account, or project with resource limits |
| **Auth** | Real identities should not log in to unreviewed code | A test identity provider or test users, not the production login |

A Kubernetes namespace is a mechanism for isolating groups of resources, scoping names and dividing cluster resources among users through resource quotas.[^k8s-ns] It is a useful grouping, and the Kubernetes guidance on Secrets recommends separate namespaces to isolate access to mounted secrets.[^k8s-secrets] A namespace alone does not give you separate network reachability, separate data stores, or separate identities, so check each of those explicitly. That limit is the lesson's analysis and not a quotation from the Kubernetes docs.

<figure class="lesson-figure" tabindex="0" aria-label="Preview environment isolation boundary">
  <a href="/images/notebooks/deployments/preview-isolation-boundary.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/deployments/preview-isolation-boundary.svg" width="960" height="540" loading="lazy" alt="Two regions separated by a thick boundary. On the left, a preview environment for one pull request containing the app, a synthetic-data database, preview-only secrets, a test identity provider, and sandbox payment and email endpoints. On the right, production containing the production database, production secrets, real identity provider, and real payment and email services. Crossed-out arrows from the preview to production show that nothing in the preview may reach production data, secrets, accounts, or real third-party effects. A pull request from a fork is shown reaching only the unprivileged build, with no secrets." />
  </a>
  <figcaption>Figure 1. The preview boundary has four walls. Nothing inside reaches production data, secrets, identities, or real third-party effects.</figcaption>
</figure>

## Test data

Do not copy production data into previews. It spreads personal data to a place with weaker controls and more access. Prefer **synthetic data** generated from a seed so every preview is reproducible, with realistic shapes (long names, empty fields, large accounts) rather than realistic people. If a masked copy of production is unavoidable, treat the masked copy as sensitive, because masking is easy to get wrong. Delete previews and their data when the pull request closes, and set a time limit as a backstop.

## Fork pull requests run untrusted code

Anything a pull request supplies is code that your build and test logic will execute: build scripts, test files, and package install hooks. The GitHub Security Lab's analysis states that "any automated processing of PRs from an external fork is potentially dangerous and such PRs should be treated like untrusted input."[^pwn]

GitHub's own defaults reflect this. For a workflow triggered by a pull request from a fork, secrets other than `GITHUB_TOKEN` are not passed to the runner, and the `GITHUB_TOKEN` is read-only.[^gh-events] The `pull_request_target` trigger relaxes that by running in the context of the base repository, and GitHub says to avoid it if you need to build or run code from the pull request. Using it together with an explicit checkout of the untrusted pull request is called out as a way to expose the repository to compromise.[^gh-events][^gh-secure] If a privileged step must follow an unprivileged build, GitHub's guidance is to keep the untrusted code in an unprivileged workflow and hand only data, such as test results as artifacts, to a later privileged `workflow_run` workflow.[^pwn] That data is still untrusted: GitHub says `workflow_run` workflows "should treat artifacts uploaded from other workflows with caution."[^gh-secure] In the privileged step, check that the run, repository, and head commit are the ones you expect, parse only a small expected schema (the Security Lab example reads one number and rejects anything that is not an integer), extract outside the workspace, and never execute artifact content or interpolate it into a shell command.[^pwn]

So for forks: build and test without secrets, deploy a preview only for pull requests from people with write access, or require a maintainer to approve each preview. Approval is not sandboxing, because a reviewer can miss a malicious install hook. Even an approved preview should run least-privilege, isolated, and ephemeral, with egress controls. A preview of a fork's code must never receive production credentials, and should not receive useful preview credentials either. Self-hosted runners add risk because they are not guaranteed to be ephemeral and clean.[^gh-secure]

## Real effects must stay inert

Previews, staging, and **shadow traffic** (copying real requests to a new version while discarding its responses) all have the same hazard: a request that was harmless to read becomes harmful to execute. The SRE workbook warns that generating artificial load on a billing system could trigger callouts to credit card providers that then charge customers, and that traffic teeing does not suit stateful systems because copies can influence the supposedly independent deployments, for example through a shared cache.[^sre-tee] Rules that follow:

- Replay only reads, or send writes to a sandbox copy of the data store.
- Point payments, email, SMS, and webhooks at sandbox endpoints or capture-only fakes.
- Block outbound network access to anything not on an allowlist.
- Mark the traffic so downstream systems can recognise and ignore it.

<details class="knowledge-check">
<summary>A team shadows 5% of production checkout requests to a new service, which is a "read-only test." The new service calls the real payment API. What is wrong, and how do you fix it?</summary>

A copied request still executes whatever the new code does with it, and a payment call is a real effect, so customers may be charged twice. Run the shadow service against a sandbox payment endpoint or a fake that records calls, block real outbound access, and assert in a test that the shadow path cannot reach production effects.

</details>

**Takeaway:** a preview environment is untrusted code with infrastructure access. Give it its own data, secrets, tenant, and identity, give fork pull requests no secrets at all, and make sure shadow or test traffic cannot trigger real payments, emails, or writes.

## References

[^k8s-ns]: Kubernetes documentation, [Namespaces: When to use multiple namespaces](https://kubernetes.io/docs/concepts/overview/working-with-objects/namespaces/#when-to-use-multiple-namespaces), read 2026-10-24 UTC (live site; no version number shown). Namespaces isolate groups of resources, scope names, and divide cluster resources between users via resource quota. The statement that namespaces alone are not sufficient isolation is the author's analysis.
[^k8s-secrets]: Kubernetes documentation, [Good practices for Kubernetes Secrets: Least privilege](https://kubernetes.io/docs/concepts/security/secrets-good-practices/#least-privilege-secrets), read 2026-10-24 UTC. Least-privilege access and the recommendation to use separate namespaces to isolate access to mounted secrets.
[^pwn]: Jaroslav Lobačevski, ["Keeping your GitHub Actions and workflows secure Part 1: Preventing pwn requests,"](https://securitylab.github.com/resources/github-actions-preventing-pwn-requests/#preventing-pwn-requests) GitHub Security Lab, 3 August 2021 (page shows an updated example dated 2026), read 2026-10-24 UTC. Untrusted-input quote; `pull_request` default withholds secrets from forks; the unprivileged-build plus privileged `workflow_run` pattern; the example downloads with an explicit `run-id`, saves outside the workspace ("do not extract in the workspace dir that may contain executable scripts"), and rejects a non-integer PR number. Checking repository and head commit is the author's extension of that example, not in the page.
[^gh-events]: GitHub Docs, [Events that trigger workflows](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows), sections [Workflows in forked repositories](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#workflows-in-forked-repositories) (secrets other than `GITHUB_TOKEN` are not passed; the token is read-only) and [pull_request_target](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#pull_request_target) ("Avoid using this event if you need to build or run code from the pull request"), read 2026-10-24 UTC (no version shown).
[^gh-secure]: GitHub Docs, [Secure use reference: Mitigating the risks of untrusted code checkout](https://docs.github.com/en/actions/reference/security/secure-use#mitigating-the-risks-of-untrusted-code-checkout) (`pull_request_target` and `workflow_run` with untrusted checkout; `workflow_run` workflows "should treat artifacts uploaded from other workflows with caution") and [Hardening for self-hosted runners](https://docs.github.com/en/actions/reference/security/secure-use#hardening-for-self-hosted-runners), read 2026-10-24 UTC.
[^sre-tee]: Warner and Davidovič, "Canarying Releases," *The Site Reliability Workbook* (O'Reilly, 2018; CC BY-NC-ND 4.0 online edition), ch. 16, sections [Artificial Load Generation](https://sre.google/workbook/canarying-releases/#artificial-load-generation) and [Traffic Teeing](https://sre.google/workbook/canarying-releases/#traffic-teeing), read 2026-10-24 UTC.
