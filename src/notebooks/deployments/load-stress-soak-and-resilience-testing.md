---
title: "Load, stress, soak, and resilience testing"
subtitle: "Each shape of load or fault asks a different question. All of them need a bounded, approved target and a way to stop."
description: "Distinguish load, stress, spike, soak, and breakpoint tests from fault-injection and chaos experiments, state a hypothesis before each one, and run them only where the blast radius is bounded and someone has approved them."
readingTime: "5 min"
---

A functional test asks whether the answer is right. A performance or resilience test asks what happens to the answers when there are too many requests, too much time, or something breaks. These tests can hurt the thing they test and its neighbors, so the safety rules matter as much as the technique.

## Different shapes ask different questions

k6's guide separates the common types by the load pattern they apply: smoke (minimal load, to check the script and baseline), average-load, stress (above-average load), soak (extended duration), spike (sudden short surge), and breakpoint (rising load until the limit).[^k6] Its own cheat sheet calls the ranges "broad comparisons," and test-type names differ between tools and teams, so define each in your plan.

<figure class="lesson-figure" tabindex="0" aria-label="Load shapes over time">
  <a href="/images/notebooks/deployments/load-test-shapes.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/deployments/load-test-shapes.svg" width="960" height="540" loading="lazy" alt="Six small charts of load over time. Smoke: a low flat line for a short time. Average load: a flat line at the expected production level. Stress: a flat line above the expected level. Soak: a flat line at the expected level for a long time, with resource trends compared against stated bounds. Spike: a sudden narrow peak above a steady level. Breakpoint: a steadily rising line that stops when the system fails. A note says each shape answers a different question and that exact names and ranges vary between tools." />
  </a>
  <figcaption>Figure 1. Shapes of load. The question you want answered chooses the shape, not the other way around.</figcaption>
</figure>

| Test | Question | What a pass means |
| --- | --- | --- |
| Average load | Does the system meet its targets at expected demand? | Latency and errors stay within the objective |
| Stress | How does it behave above expected demand? | It degrades in a way you chose, for example by shedding load |
| Spike | Does it survive a sudden surge and recover? | Recovery without manual action |
| Soak | Do leaks or slow drift appear over hours? | Memory, connections, and disk stay within bounds you stated in advance |
| Breakpoint | Where is the limit? | You learn a number, and what fails first |

The SRE book frames stress tests as a way to learn limits, because components often "catastrophically fail" instead of degrading gracefully beyond a certain point, and asks questions such as how full a database can get before writes fail.[^sre-stress] Not every rising line is a leak: caches warm up, garbage collectors reach a steady sawtooth, and data legitimately grows. Write the expected trend and its ceiling before the run, then judge the observed one against it. Finding where the system fails, and what the user sees there, links directly to [bottlenecks and load tests](/system/learn/bottlenecks-and-load-tests/) and to [rate limits and load shedding](/system/learn/rate-limits-and-load-shedding/), which are the behaviors you hope to see at the limit.

### Report the workload model, not one number

A closed-model generator runs a fixed number of virtual users that each wait for a response before sending the next request, so a slow system receives fewer requests and "the target system's response time can influence the throughput of the test," which can hide overload. An open model starts iterations at a chosen arrival rate regardless of response time.[^k6-model] Report the scheduled or offered load, the completed load (goodput), errors, and latency percentiles together. "Sustained 2,000 RPS" alone does not say which model produced it or what the users experienced.

## Resilience tests inject faults, not load

A resilience or chaos experiment changes conditions: kill an instance, add latency to a dependency, sever a connection. The Principles of Chaos Engineering describe it as an experiment with four steps: define steady state as a measurable output, hypothesize it continues in control and experimental groups, introduce real-world events, and try to disprove the hypothesis by finding a difference.[^chaos] The property under test is a stated expectation such as "checkout error rate stays under its objective while one zone is unavailable," not "see what happens."

Random fault testing has a replay problem. Statistical techniques such as fuzzers, Chaos Monkey, and Jepsen "aren't necessarily repeatable tests," so rerunning after a fix does not prove the fault is gone. The SRE book suggests logging the random choices, for example the random number generator seed, so that a failing run can be replayed and turned into a release test.[^sre-stat] A seed repeats the generator's choices, not necessarily the thread interleaving, timing, or environment, so record those too and expect a replay to reproduce a failure only sometimes.

## Where and how to run them

These are rules for this course's guidance and not requirements from a single standard:

1. **Bound the blast radius.** Use an isolated environment, a capped load generator, a time limit, and a stop condition that aborts the test automatically. Never aim a load test at a system you do not own or have permission to test, and never at a shared dependency whose owner has not agreed.
2. **Get approval first.** Tell the owners of the target and of anything it calls. A stress test on a staging system that shares a database or a third-party API with production is a production test.
3. **Keep side effects inert.** Synthetic load is especially dangerous on mutable systems. The SRE workbook warns that artificial load on a billing system could trigger callouts to credit card providers that then charge customers, and that synthetic load gives code coverage but not state coverage.[^sre-synth] Use sandbox payment, email, and messaging endpoints.
4. **Say what the environment represents.** An environment with one tenth of production's hardware may reveal bottlenecks but not the real limit. Record the data volume, cache state, and configuration beside the result, so nobody quotes a limit from an unrepresentative setup.
5. **Move to production only on purpose.** The chaos principles say that systems behave differently by environment and traffic, and "strongly prefer" experiments on production traffic, while insisting that blast radius be minimized and contained.[^chaos] Treat that as a destination for mature teams with automatic abort and rollback, not a first step.

A failure trace shows why rule 2 exists. A soak test at expected load runs overnight against "staging." Staging shares an inventory service with the live site. By morning, the live service's connection pool is exhausted by test traffic, and the team gets paged for an incident that no test case predicted.

<details class="knowledge-check">
<summary>A team wants to prove that its service "can handle Black Friday." What would you ask before they run a test?</summary>

Which question: average load at the expected peak, stress beyond it, or a spike? What is the target number, and what pass criterion goes with it, such as a latency objective? Is the environment representative, are payments and email inert, who has approved it, and what aborts the test automatically? Without those answers the result is a number without meaning, and the test may hurt someone else.

</details>

**Takeaway:** choose the load shape or fault from the question you need to answer, write the hypothesis and pass criterion first, and run the test only in a bounded, approved environment with inert side effects and an automatic stop.

## References

[^k6]: Grafana k6 documentation, [Test types: "Different tests for different goals"](https://grafana.com/docs/k6/latest/testing-guides/test-types/#different-tests-for-different-goals) and the [test type cheat sheet](https://grafana.com/docs/k6/latest/testing-guides/test-types/#test-type-cheat-sheet), "latest" version (no number shown) read 2026-10-24 UTC. Lists smoke, average-load, stress, soak, spike, and breakpoint tests and describes the cheat-sheet ranges as broad comparisons. The table of questions in this lesson is the author's summary, as is the advice to state expected resource trends for a soak test.
[^k6-model]: Grafana k6 documentation, [Open and closed models](https://grafana.com/docs/k6/latest/using-k6/scenarios/concepts/open-vs-closed/), sections [Closed model](https://grafana.com/docs/k6/latest/using-k6/scenarios/concepts/open-vs-closed/#closed-model), [Drawbacks of using the closed model](https://grafana.com/docs/k6/latest/using-k6/scenarios/concepts/open-vs-closed/#drawbacks-of-using-the-closed-model) (quoted: "the target system's response time can influence the throughput of the test"; coordinated omission is discussed there) and [Open model](https://grafana.com/docs/k6/latest/using-k6/scenarios/concepts/open-vs-closed/#open-model), "latest" version read 2026-10-24 UTC. The list of numbers to report is the author's recommendation.
[^sre-stress]: SRE book ch. 17, "Testing for Reliability," [Production Tests](https://sre.google/sre-book/testing-reliability/#production-tests), subsection [Stress test](https://sre.google/sre-book/testing-reliability/#stress-test), read 2026-10-24 UTC: components can fail catastrophically beyond a limit, and stress tests find the limits of a web service.
[^chaos]: [Principles of Chaos Engineering](https://principlesofchaos.org/) (page shows "Last Update: 2019 March"), read 2026-10-23 UTC. The four experiment steps ([Build a hypothesis around steady state behavior](https://principlesofchaos.org/#build-a-hypothesis-around-steady-state-behavior), [Vary real-world events](https://principlesofchaos.org/#vary-real-world-events)); [Run experiments in production](https://principlesofchaos.org/#run-experiments-in-production) ("strongly prefers"); [Minimize blast radius](https://principlesofchaos.org/#minimize-blast-radius). The advice to start in an isolated environment is this lesson's own and is not stated by the source.
[^sre-stat]: SRE book ch. 17, [Using Statistical Tests](https://sre.google/sre-book/testing-reliability/#using-statistical-tests), read 2026-10-24 UTC: fuzzing, Chaos Monkey, and Jepsen "aren't necessarily repeatable tests"; logging the random seed lets a run be replayed as a release test. The note that a seed does not fix interleavings or environment is the author's own caveat.
[^sre-synth]: Warner and Davidovič, "Canarying Releases," *The Site Reliability Workbook* (O'Reilly, 2018; online edition licensed CC BY-NC-ND 4.0), ch. 16, section [Artificial Load Generation](https://sre.google/workbook/canarying-releases/#artificial-load-generation), read 2026-10-24 UTC: good code coverage but not good state coverage; dangerous on a billing system.
