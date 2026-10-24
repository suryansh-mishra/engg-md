---
title: "SLOs and error budgets"
subtitle: "Define what counts as good, set a target over a window, and use the allowed failures as a budget."
description: "Define an SLI as good events over valid events, choose an SLO and window, compute an error budget in requests, and compare request-based and time-based accounting."
readingTime: "7 min"
---

"The API should be reliable" cannot be measured, so nobody can say whether last week met it. A service level objective makes the statement testable and gives the allowed failure a size.

## Indicator, objective, agreement

A **service level indicator (SLI)** is a measured aspect of service, such as the fraction of requests that succeed or finish under a threshold. A **service level objective (SLO)** is a target for an SLI over a stated period. A **service level agreement (SLA)** is an explicit contract with consequences if it is missed; an SLO is not automatically one.[^sre-slo][^vitillo]

An SLI works best as a ratio, good events divided by valid events, so 1 means everything worked and 0 means nothing did.[^workbook][^vitillo] That forces two decisions: which events are valid, and which valid events are good. Write both down as a rule. Example policy for the reservation API, measured at the load balancer:

- Valid: well-formed, authenticated requests. A 400, 401, or 403 is a client fault and is excluded.
- Good: a correct response, including a 409 reporting that someone else holds the copy, because the service did its job.
- Bad: a 5xx, a timeout, or the service's own 429 rejection under load.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/measurement/error-budget-flow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/measurement/error-budget-flow.svg" width="960" height="540" loading="lazy" alt="Flow chart: a request is excluded if not valid, bad if it ends in a server error, timeout, or the service's own rejection, and otherwise good. Below, the SLI is good divided by valid, and for 99.9 percent over 5,000,000 valid requests the budget is 5,000 bad requests; a 10-minute outage at 10 requests per second spends 120 percent of it." />
  </a>
  <figcaption>The classification policy decides what the number means. Decide it before an incident, not during one.</figcaption>
</figure>

Also record where the measurement is taken: a load-balancer log, a synthetic prober, and client instrumentation see different failures and cost different amounts.[^workbook][^vitillo] A server-side count misses requests that never arrived. Define the window too, for example a rolling 28 days: the same incident consumes a different share of a budget measured over a different period.[^sre-slo][^vitillo]

An SLO can use more than one threshold. For example: 99.9% of valid requests succeed, and 99% of valid requests complete within 300 ms (example values, chosen from user needs). Latency should use a distribution, not an average (see [Latency, throughput, and percentiles](/system/learn/latency-throughput-and-percentiles/)).[^sre-slo]

## The budget in requests

The **error budget** is the allowed bad events: (1 − SLO) × valid events.[^workbook] Over 28 days with 5,000,000 valid requests (about 2.07 per second; an assumption):

| SLO | Allowed bad requests | Time-based equivalent (28 days) |
| --- | --- | --- |
| 99% | 50,000 | 403.2 minutes |
| 99.9% | 5,000 | 40.32 minutes |
| 99.95% | 2,500 | 20.16 minutes |
| 99.99% | 500 | 4.03 minutes |

The right-hand column treats every minute as equal, which holds only when traffic is constant. Availability can be defined by time (uptime fraction) or by requests (successes over total). They give different answers when traffic is uneven. Google's SRE book uses the request success rate for globally distributed services, where a time-based uptime measure is usually not meaningful.[^risk] If an outage lasts 10 minutes at a busy 10 requests per second, 6,000 requests fail: 120% of the request budget, although the time view says 24.8% (10 / 40.32). The same outage overnight, at 1 request per second, would fail 600 requests, 12%.

Moving from 99.9% to 99.95% removes 2,500 allowed failures over the window. That may be worth a great deal for payments and little for a catalog page, and it has a cost: reliability gets more expensive with each increment, and 100% is the wrong target.[^risk][^workbook] Do not pick a target just from current performance, and start with a loose target that you can tighten rather than a strict one that must later be relaxed.[^sre-slo]

## Using the budget

A budget is useful only if someone acts on it. Decide ahead of time what happens at a threshold: when most of the budget is spent, pause risky releases and fix reliability; when plenty is left, ship faster. The budget turns an argument about reliability versus features into a shared number.[^risk][^sre-slo] Record incidents against it, so a single outage is judged as a fraction of the allowance.

**One useful question:** an API has a 99.9% SLO over 28 days and receives 2,000,000 valid requests in the window. A 3-minute total outage hits at 5 requests per second. How much budget is spent?

<details class="knowledge-check">
<summary>Show answer</summary>

Budget = 0.001 × 2,000,000 = 2,000 bad requests. The outage fails 180 s × 5 = 900 requests, which is 45% of the budget. A policy should say in advance what that consumption triggers.

</details>

## Takeaway

Define valid and good events, a measurement point, a target, and a window; compute the budget in the same units as the SLI; and decide beforehand how the remaining budget changes decisions. Request-based and time-based budgets are not interchangeable.

## References

[^sre-slo]: Betsy Beyer et al., Site Reliability Engineering, ["Service Level Objectives"](https://sre.google/sre-book/service-level-objectives/). Supports the definitions of SLI, SLO, and SLA; stating the measurement location and window; preferring distributions to averages for latency; not choosing targets from current performance, starting loose and tightening; and the error budget as a way to balance reliability with other work.
[^workbook]: Betsy Beyer et al., The Site Reliability Workbook, ["Implementing SLOs"](https://sre.google/workbook/implementing-slos/). Supports SLI as good events over total events, error budget as 100% minus the SLO, differences between measurement sources (server logs, probers, client instrumentation), multiple latency thresholds, and 100% as the wrong target.
[^risk]: Betsy Beyer et al., Site Reliability Engineering, ["Embracing Risk"](https://sre.google/sre-book/embracing-risk/). Supports the time-based and request-based availability definitions, Google's use of request success rate where uptime is not meaningful, the rising cost of each additional increment of reliability, and error budgets that gate release decisions.
[^vitillo]: Roberto Vitillo, Understanding Distributed Systems, ch. 20, "Monitoring," printed pp. 211–216 (supplied PDF pp. 213–218; printed = PDF − 2). Supports SLI as a good-over-total ratio, choosing the measurement point closest to user experience, and an SLO as a target over a time interval whose allowed failures form an error budget. Also supports an SLA as a contractual agreement stating what happens when an SLO is not met.
