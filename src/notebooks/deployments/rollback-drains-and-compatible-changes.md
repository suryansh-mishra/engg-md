---
title: "Rollback, drains, and compatible changes"
subtitle: "Rolling back returns code, not data. Safe changes keep every version that might run compatible with the data that exists, and shut down in an orderly way."
description: "Plan a rollback floor, change shared data with expand and contract, backfill under guard, and drain old instances properly, including what Kubernetes termination does and does not promise about work in flight."
readingTime: "7 min"
---

"We can always roll back" is a claim about code. Production also contains data that was written, messages that were sent, and requests still being served. Rollback is only as safe as the compatibility between the version you return to and everything the newer version already did.

## What a rollback does and does not undo

Kubernetes is explicit about its scope. Revisions are created only when the Pod template changes, so rolling back to an earlier revision restores only the Pod template.[^k8s-rollback] Scaling, configuration held elsewhere, database contents, and external calls are untouched. The same holds for a blue-green switch or a flag turn-off, as [deployments, flags, and rollbacks](/system/learn/deployments-flags-and-rollbacks/) describes. Emails sent and payments captured stay done; see [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

AWS's engineers say the most common reason they cannot roll back is a protocol change. In their example, new code starts compressing the data it persists, and the old version cannot read it, so rollback stops being an option.[^aws]

## Expand, migrate, contract

The remedy is to split an incompatible change into steps that stay compatible with the versions that can still run, up to the final contract. Fowler's description of **parallel change** (also called expand and contract) has three phases: expand the interface to support both old and new, migrate clients to the new one, and only then contract by removing the old.[^fowler-pc] AWS calls its version a two-phase deployment: *prepare* (every server can read the new format but still writes the old) and *activate* (servers write the new format).[^aws] The same pattern governs a database column, a message format, and an API field, and the details for SQL are in [safe schema migrations and backfills](/system/learn/safe-schema-migrations-and-backfills/).

<figure class="lesson-figure" tabindex="0" aria-label="Rollback floor moving up as steps complete">
  <a href="/images/notebooks/deployments/rollback-floor-and-contract.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/deployments/rollback-floor-and-contract.svg" width="960" height="540" loading="lazy" alt="A timeline with four steps. Expand: new code reads old and new shapes, writes old. Activate: new code writes the new shape. Backfill: old records are rewritten into the new shape under guard and checked. Contract: the old shape and the old code path are removed, and this step is one-way. Below the timeline, a stepped line shows the rollback floor, the oldest version that can still be run safely given what it must read, what it writes, and which versions run together. It stays at the pre-expand version until activate, rises after activate, and rises again after contract, where it can no longer go back. A bake period is marked between expand and activate." />
  </a>
  <figcaption>Figure 1. Early steps can be undone, but the rollback floor only moves up and contract is one-way. Plan which step you are on before deploying the next.</figcaption>
</figure>

Four ideas make the pattern work:

- **Readers before writers when rolling forward.** Every reader of the new shape must exist before any writer produces it. AWS adds that the order reverses when rolling back: writers go before readers.[^aws]
- **Verify the prepare step reached everything.** A straggler that cannot read the new format fails after activate. AWS checks that every server picked up the first phase, since tools often count a rollout as successful at a minimum number of healthy hosts.[^aws]
- **Know the rollback floor.** It depends on reads, writes, and the schema together: whether the older version can read every shape that now exists, whether what it writes is still accepted by the versions and schema running with it, and what mixed-version overlap occurs during the roll. After activate, rolling back past the prepare version is unsafe, because data in the new shape exists. AWS lets days pass between phases as a *bake period* while confidence builds.[^aws]
- **Contract only from a valid source.** Removing the old read path is safe only after every record exists in the new shape, which AWS achieves by *backfilling* every object while the service runs.[^aws] Verify counts and checksums first; contract is a one-way door.

## Backfill under guard

A backfill competes with production for the same database, and it needs two kinds of guard. **Overload guards** run it in small, idempotent batches that pause and resume, throttle on replica lag and error rates, and keep a durable checkpoint. **Logical guards** protect the data: write with a compare-and-set or version check so a batch never overwrites a newer value the live code wrote, and reconcile mismatches, not only fill empty (NULL) fields, with a comparison query before contract. The details are in [safe schema migrations and backfills](/system/learn/safe-schema-migrations-and-backfills/). See [online indexing and read drains](/system/learn/online-indexing-and-read-drains/) and [rate limits and load shedding](/system/learn/rate-limits-and-load-shedding/).

AWS also tests rollback directly: deploy to about half of a multi-server environment so both versions coexist, finish, then roll back, because single-server or all-at-once test deploys hide the mixed-version case.[^aws]

## Drains: finishing work before stopping

Replacing an instance also means ending its life, and abrupt ends lose work. In Kubernetes, deleting a Pod sets a grace period (default 30 seconds). The kubelet runs a `preStop` hook if there is one, then the runtime sends the stop signal (normally `SIGTERM`, unless the image sets `STOPSIGNAL` or the alpha `lifecycle.stopSignal` feature is enabled) to process 1 of each container, and after the grace period expires `SIGKILL` goes to whatever is still running. A slow `preStop` consumes the same grace period, and the docs describe only a small one-off 2-second extension if it overruns. The control plane evaluates removing the Pod from EndpointSlices at the same time, and terminating endpoints are not removed immediately. They show `ready=false` but expose a `serving` condition, so a load balancer can still use them for draining if it chooses.[^k8s-term] A slow-shutting-down Pod "should not continue to serve regular traffic and should start terminating and finish processing open connections."[^k8s-term]

Two consequences matter:

1. **Routing changes are not instant.** Some requests can still arrive after SIGTERM, and existing connections are not moved by the endpoint change. A server should fail its readiness check, keep serving in-flight work, and stop accepting new work in an orderly way.[^k8s-tutorial]
2. **The grace period is a limit, not a guarantee.** It bounds how long graceful shutdown is meant to take, apart from the documented extension, and then the process is killed. It is not an exact wall-clock promise, and a write that takes longer than the remaining grace is cut off, so make handlers idempotent and rely on durable commits or queue acknowledgements after the work, not before.

[sigterm_drain.py](/examples/deployments/sigterm_drain.py) is a small, loopback-only demonstration (Python 3.14.5 standard library, no Kubernetes involved). In a run, an event confirmed the first `/work` request was admitted, then the process signalled itself with SIGTERM. Afterward `/ready` returned 503, a new `/work` request returned 503, the old request finished with `(200, b'done')`, and no requests were abandoned at the deadline. The signal handler only sets a flag. A lock serializes admission with the drain transition, responses close connections, and every wait is bounded. It shows the shape of a drain, not Kubernetes behavior.

<details class="knowledge-check">
<summary>A release changes an order's status from a number to a string. The team deploys it, sees errors, and rolls back, and now old servers crash on new rows. What would have prevented it, and where is the floor now?</summary>

Use expand and contract: first deploy a version that reads both forms and still writes numbers, verify every instance runs it, bake, then write strings, backfill old rows if needed, and only then remove number handling. Now that strings exist, the floor is the reader that understands both. Fix forward with that reader, or convert the strings back with a guarded job, before rolling back further.

</details>

**Takeaway:** rollback restores code, not data or outside effects. Make changes in small steps, know your rollback floor (contract is one-way), backfill under guard and verify before contracting, and drain instances knowing that a grace period bounds shutdown without guaranteeing in-flight work finished.

## References

[^k8s-rollback]: Kubernetes documentation, [Deployments: Rolling Back a Deployment](https://kubernetes.io/docs/concepts/workloads/controllers/deployment/#rolling-back-to-a-previous-revision), read 2026-10-24 UTC (live site; no version number). A revision is created if and only if the Pod template changes, so a rollback restores only the Pod template.
[^aws]: Sandeep Pokkunuri, ["Ensuring rollback safety during deployments,"](https://aws.amazon.com/builders-library/ensuring-rollback-safety-during-deployments/) Amazon Builders' Library, published 5 December 2019, read 2026-10-24 UTC (the URL redirects to builder.aws.com). Sections "Problems with protocol changes," "Two-phase deployment technique," "Precautions with two-phase deployments" (including the bake period, backfilling, and `minimumHealthyHosts`), and "Verifying that a change is safe for rollback"; the page has no fragment anchors I could verify. It describes Amazon's practice and says its guidelines are not applicable to all applications.
[^fowler-pc]: Danilo Sato, ["Parallel Change,"](https://martinfowler.com/bliki/ParallelChange.html) martinfowler.com, 13 May 2014, read 2026-10-23 UTC. Expand, migrate, contract; the downside of keeping both during migrate and of never executing contract.
[^k8s-term]: Kubernetes documentation, Pod Lifecycle, live site read 2026-10-24 UTC: [Termination of Pods](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/#pod-termination), [Stop Signals](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/#pod-termination-stop-signals) (image `STOPSIGNAL`, else the runtime default, SIGTERM for containerd and CRI-O), [Defining custom stop signals](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/#defining-custom-stop-signals) (Alpha since v1.33, disabled by default, `ContainerStopSignals` feature gate), and [Pod Termination Flow](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/#pod-termination-flow) (default grace 30 s; `preStop` hook and its one-off 2 s extension; TERM to process 1; concurrent EndpointSlice evaluation; `ready=false` and `serving` for terminating endpoints). That `preStop` time counts against the grace period is the author's reading of that flow.
[^k8s-tutorial]: Kubernetes documentation, [Explore Termination Behavior for Pods And Their Endpoints](https://kubernetes.io/docs/tutorials/services/pods-and-endpoint-termination-flow/) (tutorial), read 2026-10-24 UTC. Walks through the termination flow and endpoint conditions with an nginx example. It was read but not executed here. The advice to fail readiness and stop accepting new work is this lesson's synthesis.
