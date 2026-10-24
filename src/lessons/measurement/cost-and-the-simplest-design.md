---
title: "Cost and the simplest design"
subtitle: "Weigh each added component by the failure it removes and the failures, work, and money it brings."
description: "Use measured requirements to choose the simplest design that meets them: compare candidate changes by added failure modes and operating cost, and know when reliability beyond the objective is not worth paying for."
readingTime: "7 min"
---

Every component fixes something and adds something: another thing that can fail, state to keep consistent, deployment to maintain, and money to pay.

## Cost has two parts

Reliability and speed cost money in two ways: extra machines and redundancy, and the engineering time spent on them instead of on features. The cost does not rise in a straight line; one SRE source notes that an increment in reliability may cost many times more than the previous one (it gives 100x as an example).[^risk] The same source's aim is a service "reliable enough, but no more reliable than it needs to be" because surplus reliability uses effort that could go elsewhere.[^risk] Vitillo likewise notes that high availability targets beyond three nines get costly.[^vitillo]

Start from the objective in [SLOs and error budgets](/system/learn/slos-and-error-budgets/). If the design already meets it with measured margin, the right amount of new infrastructure is zero.

## Start small, deliberately

For a new product with a small number of users, a common view is that the goal is to keep the system as simple and flexible as possible, because investing in hypothetical future scale can be wasted effort or lock in an inflexible design.[^ddia-scale] That is a default, not a law: the same source says whether it applies depends on the application, and "scalability" is not one thing but a question of how the system will cope with a particular kind of growth.[^ddia-scale] A single application and database, as in [One application, one database](/system/learn/one-application-one-database/), is the baseline to measure against. Its known gaps, such as losing the database host, are requirements to write down, not reasons to add parts by default.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/measurement/simplest-design-loop.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/measurement/simplest-design-loop.svg" width="960" height="540" loading="lazy" alt="A loop: is a requirement violated by measurement; if no, keep the current design. If yes, find the bottleneck, list the cheapest changes, compare added failure modes and cost, change one thing, re-measure with the same test, and return to the first question." />
  </a>
  <figcaption>The loop adds one change at a time and stops when the measured objective is met.</figcaption>
</figure>

An interview-style design walk-through has a similar order: scope, a high-level design checked against scale, deep dives, then bottlenecks, failures, monitoring, rollout, and the next scale step.[^xu]

## Compare changes by what they add

Suppose measurement under the load test shows that catalog reads miss their latency target at peak, and the bottleneck is the database. Candidate responses differ in what they add (design reasoning for this example, not measurements):

| Change | Relieves | Adds | Verify by measuring |
| --- | --- | --- | --- |
| Index or query rewrite | Query cost | Slower writes, more storage | Query time, write latency, index size |
| Larger database host | CPU or memory limit | Money; the single host remains | The same load test |
| Copy for reads (replica) | Read load on the primary | A copy that can lag behind; failover to operate | Lag, correctness of read-after-write paths |
| Cache in front | Repeated reads | Stale data, invalidation, load surge when empty | Hit rate, staleness, behavior when empty |

Try the cheapest change that plausibly meets the objective, then re-run the test from [Bottlenecks and load tests](/system/learn/bottlenecks-and-load-tests/); require that the same measurement improves.

## A break-even check

Compare a reliability change's cost with the failures it prevents, using chosen numbers. Assume (illustrative) that a standby costs $120 per month plus 4 engineer-hours of upkeep at $60/hour, so $360 per month. In [SLOs and error budgets](/system/learn/slos-and-error-budgets/), moving from 99.9% to 99.95% over 5,000,000 requests removes 2,500 allowed failures per 28 days. Break-even is $360 / 2,500 = $0.144 per failed request, and only if the standby truly prevents those failures; it also adds failure modes of its own. A reservation that loses a member's place may be worth more than that, and a missing cover image far less. The calculation fails where the consequence is not money: a rule that must never be violated is an invariant (see [Requirements and invariants](/system/learn/requirements-and-invariants/)), and it is not traded against cost like a target.

**One useful question:** the cache in the table gets a 95% hit rate in testing, but the database is fine today at the measured peak. Should the team add it?

<details class="knowledge-check">
<summary>Show answer</summary>

Not on that evidence. The objective is met, so the cache's staleness, invalidation, and cold-start risks buy nothing now. Record the measured margin and the load at which the objective would be violated, and revisit when load or goals change.

</details>

## Takeaway

Choose the simplest design that meets measured objectives, add one change at a time in response to a measured bottleneck, and judge each by the failure modes, work, and money it adds. Invariants are not traded away for savings.

## References

[^risk]: Betsy Beyer et al., Site Reliability Engineering, ["Embracing Risk"](https://sre.google/sre-book/embracing-risk/), "Managing Risk." Supports that reliability cost is nonlinear (an increment may cost 100x the previous one), has equipment and opportunity-cost dimensions, and that the goal is a service reliable enough but no more than it needs to be. The break-even numbers here are original and illustrative.
[^vitillo]: Roberto Vitillo, Understanding Distributed Systems, ch. 20, "Monitoring," printed pp. 214–216 (supplied PDF pp. 216–218; printed = PDF − 2). Supports that 100% reliability does not give users a 100% reliable experience, that SLO targets should start comfortable and tighten, and that anything above three nines of availability is very costly with diminishing returns.
[^ddia-scale]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, supplied edition, ch. 2, "Scalability," printed p. 49 (supplied PDF p. 73; printed = PDF − 24). Supports keeping a small-user product simple and flexible, that scalability investment can be wasted or restrictive, that applicability depends on the application, and that scalability is not one-dimensional.
[^xu]: Alex Xu, System Design Interview: An Insider's Guide, second edition, supplied PDF, ch. 3, supplied PDF pp. 43–44 (scope; high-level design, scale check with back-of-the-envelope calculations), p. 46 (deep-dive prioritization), and p. 49 (wrap-up: bottlenecks, failure cases, monitoring and rollout, next scale step); no printed folios verified. The walk-through is an interview framework, used here only as a review order.
