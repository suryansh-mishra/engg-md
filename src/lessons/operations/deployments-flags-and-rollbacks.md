---
title: "Deployments, flags, and rollbacks"
subtitle: "A release is a controlled experiment, and a rollback only returns code, not data or outside effects."
description: "Learn how canaries, bake time, feature flags, and two-phase rollouts limit the blast radius of a change, and why rolling back code does not undo migrations or external effects."
readingTime: "7 min"
---

Changes are a risk worth managing deliberately. Operator configuration changes were the leading cause of outages in one study that Kleppmann and Riccomini cite, which says that configuration is a hazard, not that most outages start with a change.[^ddia] A release process is a way of limiting how much of the system a mistake can touch before someone notices. The goal is not to avoid every bad release. It is to find out cheaply that a release is bad, and to have a move that is safe when you do.

## Roll out gradually, and compare

A canary sends a small share of traffic to the new version while the rest stays on the old one. The old version is the **control**. You compare the canary against the control over the same period, on the same signals you use in production: error rate, latency, and saturation.[^canary] Comparing to the control matters because a spike in traffic or a bad dependency hurts both groups, and only a difference between them points at the change. The comparison is only fair when the two groups see comparable traffic, hardware, and workload; a canary in one zone or on newer machines is not a clean test.

A zero difference does not clear a release. A new version can harm a shared dependency, such as a database or a cache, in a way that hurts canary and control alike, so a difference of zero hides it. Watch absolute service-level objectives and the health of shared state as well, track request volume and delayed effects such as growth in queue depth, and keep watching after the canary looks fine, since some bugs appear only later.

A pipeline typically widens the rollout in steps, such as one instance, one zone, then everything. Between steps it waits a **bake time**, long enough for problems to show up, and it watches the health of dependent services as well as the service being deployed. If a signal degrades, it stops and either rolls back automatically or pages the on-call engineer to decide.[^vitillo-cd] Bake time must be longer than the failure you are looking for: a bug that appears once a cache expires or at the daily peak will not show in ten quiet minutes.

## Flags separate deploy from release

A **feature flag** ships code switched off and enables it later, for a fraction of users or tenants, without a new deploy. That makes the fast move, turning the flag off, independent of the slow one. Flags have limits:

- Evaluation is distributed. Instances, caches, and mobile or browser clients see a change at different times, so for a while old and new behavior run together.
- A flag that is off hides behavior but not data. If the new path already wrote records in a new shape, turning the flag off does not remove them, and old code must cope with them.
- Flags are configuration, and configuration changes cause outages. Roll them out gradually, record who changed them, and remove flags when finished so that untested combinations do not pile up.

## A rollback returns code, not the world

Redeploying the previous binary is quick, and it is the right first move when the cause is a code bug that wrote nothing durable. It does not undo:

- **Data written in a new format.** Old code may not read it.
- **Completed migrations.** A dropped column stays dropped.
- **External effects.** Emails sent, payments captured, and messages published are done. See [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).
- **Messages and requests in flight** produced by the new version and consumed by older ones.

AWS calls irreversible steps one-way doors and says that protocol or serialization changes are the most common reason a rollback is not possible.[^awsrollback] During any rolling update, old and new code run side by side against the same data, so every change must be compatible in both directions for the overlap.[^ddia-compat] See [encoding, versioning, and compatibility](/system/learn/encoding-versioning-and-compatibility/).

<figure class="lesson-figure" tabindex="0" aria-label="Three-stage two-phase rollout">
  <a href="/images/lessons/operations/two-phase-rollout.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/two-phase-rollout.svg" width="960" height="540" loading="lazy" alt="Three stages left to right. Current: reads and writes the old format. Prepare: new code reads old and new formats but still writes the old format, and rollback is safe because no new data exists. Activate: new code reads both and writes the new format, and rollback is only to the prepare stage. A note says to start writing the new format only after every reader, including workers and jobs, can read it." />
  </a>
  <figcaption>Figure 1. Teach every reader the new format first; start writing it later; move back one stage at a time.</figcaption>
</figure>

The safe pattern is a **two-phase** change. In *prepare*, every reader of the new format learns to read it while writers still write the old one. Readers are not only request servers: background workers, batch jobs, stream consumers, analytics exports, caches, and other services that read the same data all count, and so do older clients you cannot upgrade. Only when no old reader remains do you *activate* writing the new format. Vitillo gives the same prepare, activate, and cleanup order, with cleanup removing the old format only when a rollback no longer needs it.[^vitillo-cd][^awsrollback] The database version of this is in [safe schema migrations and backfills](/system/learn/safe-schema-migrations-and-backfills/).

| Move | Good when | Risk to check |
|---|---|---|
| Roll back code | A code bug wrote nothing durable | Is new-format data already out there? |
| Turn off a flag | The change is isolated behind it | Stale clients, old writers, data already written |
| Roll forward with a fix | Rollback is unsafe or the fix is small and understood | The fix gets less testing under pressure |
| Stop the rollout and hold | Impact is limited and cause is unknown | Mixed versions keep running |

<details class="knowledge-check">
<summary>A release starts writing orders in a new JSON shape. Errors rise, and the team redeploys the previous version, but now old servers fail on some orders. What went wrong in the rollout?</summary>

New-format writing was activated before every reader could parse it, including workers and jobs and not only servers, or the rollback went back too far. Old code met data it did not understand. Safe order: ship readers for the new shape everywhere, confirm none of the old version remains, then write the new shape, and roll back one stage at a time.

</details>

**Takeaway:** roll out gradually, compare the canary with a comparable control, and also watch absolute SLOs and shared state, since zero difference does not clear a release. Decide in advance which moves are reversible. Rollback undoes code, not data or external effects, so make every reader compatible before writers change.

## References

[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (O'Reilly, 2026), faults and operability, printed pp. 43-44 and 53 (PDF pp. 67-68 and 77). Configuration changes by operators as the leading cause of outages in the cited study (not a general majority claim about all outages) and the value of blameless review of them. DDIA PDF offset is printed plus 24.
[^canary]: Alec Warner and Štěpán Davidovič, "Canarying Releases," in The Site Reliability Workbook, ch. 16, [sre.google/workbook/canarying-releases](https://sre.google/workbook/canarying-releases/), read as fetched. Canary versus control population, comparing canary and control on the same metrics, and stopping or rolling back when the canary drifts. The bake-time point about delayed failures, the comparable-population requirement, and the shared-dependency caveat are this lesson's own reasoning.
[^vitillo-cd]: Roberto Vitillo, Understanding Distributed Systems, v1.0.4 (February 2021; not a verified numbered edition), ch. 19, continuous delivery and deployment, printed pp. 200-206 (PDF pp. 202-208). Pre-production checks with the same signals as production, staged rollout, bake time between steps, monitoring dependent services, automatic or on-call-directed rollback, and the prepare, activate, and cleanup sequence for backward-incompatible changes.
[^awsrollback]: ["Ensuring rollback safety during deployments"](https://aws.amazon.com/builders-library/ensuring-rollback-safety-during-deployments/), Amazon Builders' Library, read as fetched. One-way doors, serialization and protocol changes as the most common cause of unsafe rollback, and a two-phase deployment that first reads the new format and later writes it.
[^ddia-compat]: Kleppmann and Riccomini, Designing Data-Intensive Applications, 2nd ed., rolling upgrades and compatibility, printed pp. 162 and 192 (PDF pp. 186 and 216). Old and new code run at the same time during a rolling upgrade, so backward and forward compatibility are both needed.
