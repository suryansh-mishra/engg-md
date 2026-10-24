---
title: "Canary rollouts and analysis"
subtitle: "A canary proves a difference only against a comparable control. It also needs absolute limits, enough traffic, and enough time."
description: "Run a canary as a time-limited comparison, choose a population and duration, read canary and control metrics correctly under a shared dependency, and know what an automated analysis can and cannot decide."
readingTime: "6 min"
---

A **canary** exposes a change to part of production, evaluates it, and decides whether to continue. The SRE workbook defines canarying as a partial and time-limited deployment of a change in a service and its evaluation, where the part that gets the change is "the canary" and the remainder is "the control."[^sre-canary] Its primary objective is release health: is this build safe to widen? That decision can be statistically planned, with thresholds, minimum samples, and a pre-set abort rule. It is not a causal product experiment, which estimates the effect of a change on a business outcome and is covered in [A/B testing and experiment validity](/deployments/#releases-and-experiments). It is a release practice, not a feature of one tool. Argo Rollouts itself notes there is "no agreed upon standard" for a canary, so the controller lets you define the steps.[^argo-canary]

## What a canary can and cannot prove

The value is the comparison. If errors rise during the rollout, the question is whether the canary is worse than the control **on comparable concurrent traffic populations**, not on literally duplicated requests, since many requests mutate state and cannot be run twice. A before/after comparison is risky, because time itself changes load and mix, and the workbook warns against relying on it.[^sre-canary]

That comparison is only fair when the two groups face comparable work:

- A canary that serves a different region, a different customer tier, or only internal users sees different requests from the control. A difference may be the workload, not the code.
- Averages hide small groups. In the workbook's example, a 5% canary with a 20% error rate yields roughly 1% errors overall, so aggregate metrics barely move. Break metrics down by canary versus control.[^sre-canary]
- Representative sampling needs size and duration. Ending a canary after a handful of queries gives no useful signal when requests are diverse, and the higher the request rate, the less time you need. Performance defects often appear only under heavy load, so an off-peak canary may miss them. Metrics like queue depth may need more time or a bigger canary than request success.[^sre-canary]

<figure class="lesson-figure" tabindex="0" aria-label="Canary against control with absolute limits">
  <a href="/images/notebooks/deployments/canary-vs-control.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/deployments/canary-vs-control.svg" width="960" height="540" loading="lazy" alt="Incoming traffic is split into a small canary population that runs the new version and a large control population that runs the current version, with comparable concurrent traffic. Both call one shared dependency such as a database. Three checks are shown: compare canary and control in the same time window; check absolute service level objectives, not just the difference; and watch the shared dependency for harm. A note says that no difference between canary and control does not clear a change that harms the shared dependency, and that missing or NaN data is not a pass." />
  </a>
  <figcaption>Figure 1. Compare the canary with a control, and also check absolute limits and the shared dependency that both groups use.</figcaption>
</figure>

## A zero difference is not a pass

The control only works if it is independent. In reality both groups often share a database, cache, or queue, and the workbook says isolation is imperfect: a bad canary can harm the control through that shared resource. It recommends absolute measures of health, such as service level objectives, instead of relative comparison alone.[^sre-canary] If the canary doubles load on a shared database, canary and control both slow down, and the difference between them stays near zero.

Other checks follow from the same idea, and are covered in [deployments, flags, and rollbacks](/system/learn/deployments-flags-and-rollbacks/) and [SLOs and error budgets](/system/learn/slos-and-error-budgets/):

- **One canary at a time**, or at least clearly attributable ones. The workbook advises that simultaneous canaries make the system's state harder to reason about.[^sre-canary]
- **Metric windows no longer than the canary.** A metric that needs an hour of data cannot judge a ten-minute canary.
- **Batch and queue systems** need a duration of at least one unit of work, since "success" arrives late.
- **Slow effects** (memory growth, data written in a new format) may not show in the first minutes. Bake time, not just the comparison, covers them.

## Staged rollout and automated analysis

A common design widens exposure in stages with a pause between them. Argo Rollouts expresses this as a list of steps such as `setWeight` and `pause`. Without a traffic manager, it makes a best-effort attempt to hit the percentage by scaling replicas, so 10% of 10 replicas is one canary replica, and exact percentages need a traffic router.[^argo-canary] Even then, a replica fraction is not a request fraction, because requests are not spread evenly across replicas, and a router applies configured weights, not the exact share that a finite sample or user cohort observes. Check the observed canary request count, not only the configured step.

```yaml
strategy:
  canary:
    steps:
      - setWeight: 10
      - pause: { duration: 10m }   # illustrative durations, not a recommendation
      - setWeight: 25
      - pause: { duration: 30m }
```

This is only an example of the configuration shape, and no cluster was used for this lesson. An analysis can run during the rollout. In Argo Rollouts, an `AnalysisRun` queries metrics and ends as Successful, Failed, or Inconclusive, which respectively lets the rollout continue, aborts it, or pauses it. A background analysis can run on an interval with a `successCondition` such as `result[0] >= 0.95` and a `failureLimit`, and a failed analysis aborts the rollout and returns traffic to the stable version.[^argo-analysis] An automated gate is only as good as its metric. It cannot see a harm you did not measure, and it may be "Successful" on a metric with too little data. Missing, `NaN`, or empty metric data must not promote by accident: Argo lets `successCondition` and `failureCondition` decide whether `NaN` counts as successful, inconclusive, or failed, and an Inconclusive run pauses the rollout for a human decision.[^argo-analysis] Treat error and inconclusive as different from success, and set a minimum sample before any success counts. Choose metrics that indicate problems, are representative, and are attributable to the canary.[^sre-canary]

<figure class="lesson-figure" tabindex="0" aria-label="Canary analysis run outcomes and what each does to the rollout">
  <a href="/images/notebooks/deployments/canary-analysis-gate-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/deployments/canary-analysis-gate-trace.svg" width="960" height="540" loading="lazy" alt="A rollout step sets a canary weight and pauses, then an analysis run ends Successful and continues, Failed and aborts to the stable version, or Inconclusive and pauses for a human decision." />
  </a>
  <figcaption>Figure 2. The three analysis outcomes at one rollout step. Weights and durations are illustrative; a pass is only as good as the metrics and sample behind it.</figcaption>
</figure>

For the topology that carries a canary, see [recreate, rolling, and blue-green deployments](/deployments/#releases-and-experiments). In its baseline variant, blue-green moves traffic in one switch, so the workbook calls it effectively a before/after canary.[^sre-canary]

<details class="knowledge-check">
<summary>A 2% canary shows error rates identical to the control for 15 minutes, so the team promotes to 100%. Within an hour the shared database saturates. What did the comparison miss?</summary>

Both groups call the same database. The canary added load that degraded everyone equally, so the canary and control looked alike while the whole service got worse. Absolute SLOs and dependency saturation would have shown it. The short window at 2% may also have been too little traffic and too early in the day's peak to reveal a load-dependent defect, and an empty or `NaN` result should have paused it, not passed it.

</details>

**Takeaway:** a canary compares a small exposed group with a comparable control. Back the comparison with absolute SLOs and shared-dependency health, give it enough traffic and time to be representative, and treat an automated "pass" as limited by the metrics you chose.

## References

[^sre-canary]: Alec Warner and Štěpán Davidovič, "Canarying Releases," *The Site Reliability Workbook* (O'Reilly, 2018; online edition CC BY-NC-ND 4.0), ch. 16, read 2026-10-24 UTC at [sre.google/workbook/canarying-releases](https://sre.google/workbook/canarying-releases/). Sections: [What Is Canarying?](https://sre.google/workbook/canarying-releases/#what-is-canarying) (definition), [Choosing a Canary Population and Duration](https://sre.google/workbook/canarying-releases/#choosing-a-canary-population-and-duration), [Selecting and Evaluating Metrics](https://sre.google/workbook/canarying-releases/#selecting-and-evaluating-metrics) (with [Metrics Should Indicate Problems](https://sre.google/workbook/canarying-releases/#metrics-should-indicate-problems) and [Representative and Attributable](https://sre.google/workbook/canarying-releases/#metrics-should-be-representative-and-attributable)), "Before/After Evaluation Is Risky" (no anchor on the page), [Dependencies and Isolation](https://sre.google/workbook/canarying-releases/#dependencies-and-isolation), [Canarying in Noninteractive Systems](https://sre.google/workbook/canarying-releases/#canarying-in-noninteractive-systems), and [Blue/Green Deployment](https://sre.google/workbook/canarying-releases/#blue-green-deployment). The 5%-at-20% example, absolute SLO measures, and one-canary-at-a-time advice appear there. The framing of a canary's release-health objective as statistically plannable, and the replica-versus-request-fraction caveat, are the author's analysis.
[^argo-canary]: Argo Rollouts documentation ("stable" docs; latest GitHub release at reading time was v1.10.1, 2026-10-12), [Canary Deployment Strategy: Overview](https://argo-rollouts.readthedocs.io/en/stable/features/canary/#overview) ("no agreed upon standard"; `setWeight`, `pause`) and [Mimicking Rolling Update / traffic routing](https://argo-rollouts.readthedocs.io/en/stable/features/canary/#dynamic-canary-scale-with-traffic-routing) (best-effort replica scaling without traffic management), read 2026-10-24 UTC.
[^argo-analysis]: Argo Rollouts documentation, [Analysis & Progressive Delivery](https://argo-rollouts.readthedocs.io/en/stable/features/analysis/), sections [Background Analysis](https://argo-rollouts.readthedocs.io/en/stable/features/analysis/#background-analysis), [Failure Conditions and Failure Limit](https://argo-rollouts.readthedocs.io/en/stable/features/analysis/#failure-conditions-and-failure-limit), [Inconclusive Runs](https://argo-rollouts.readthedocs.io/en/stable/features/analysis/#inconclusive-runs) (pauses the rollout at its current step), and [Handling Metric Results](https://argo-rollouts.readthedocs.io/en/stable/features/analysis/#handling-metric-results) (`NaN` and empty results handled through the conditions), read 2026-10-24 UTC. The YAML above is not copied from the page.
