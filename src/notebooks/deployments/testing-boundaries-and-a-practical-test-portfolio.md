---
title: "Testing boundaries and a practical test portfolio"
subtitle: "Scope says how much of the system a test exercises. Intent says what question it answers. A portfolio is chosen from both, by risk."
description: "Separate test scope (unit, integration, contract, end-to-end) from test intent (smoke, regression, property, fuzz, security, performance), see why coverage percentage is not correctness, and pick evidence for a change by risk instead of by habit."
readingTime: "5 min"
---

"We need more tests" is not a plan. A useful test answers a specific question about a specific change, at a cost you can afford. Two separate choices hide inside that sentence, and mixing them up is how teams end up with a slow end-to-end suite that still misses the bug.

## Scope and intent are different axes

**Scope** is how much of the system a test runs: one function, a service with its real database, two services across an API, or the whole product through its user interface. **Intent** is the question being asked: does the basic path work, did an old bug come back, does a property hold for generated inputs, can the parser survive hostile bytes, is the system still fast enough.

The Google SRE book lists unit, integration, and system tests as the traditional kinds, and treats smoke, performance, and regression tests as kinds of system test.[^sre-kinds] That grouping already mixes the axes: "smoke" is an intent that can run at any scope. Terminology also differs between sources. A load-testing tool may call a short, low-load run a "smoke test," which is a different thing from a release smoke test, so state what a name means in your own team.[^k6]

<figure class="lesson-figure" tabindex="0" aria-label="Test scope against test intent">
  <a href="/images/notebooks/deployments/test-scope-vs-intent.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/deployments/test-scope-vs-intent.svg" width="960" height="540" loading="lazy" alt="A grid. Rows are four scopes: unit, integration, contract, and end-to-end. Columns are six intents: smoke, regression, property, fuzz, security, and performance. Marks show examples, such as a property test at unit scope, a fuzz test on a parser, a regression test at integration scope, and a smoke test at end-to-end scope. A note says that any intent can be chosen at several scopes and that no cell is mandatory." />
  </a>
  <figcaption>Figure 1. Scope and intent combine freely. Pick the cells that answer the risks of this change, and leave the rest empty.</figcaption>
</figure>

## Intents worth naming

| Intent | Question | Typical scope |
| --- | --- | --- |
| Smoke | Does the simplest critical path work at all? | Any, usually system-wide and fast |
| Regression | Did a bug we already fixed return? | Smallest scope that reproduces it |
| Property | Does an invariant hold for many generated inputs? | Unit or small integration |
| Fuzz | Does malformed input crash or corrupt? | A parser or decoder, with sanitizers |
| Security | Can an unauthorized caller get in? | Mixed, plus static and dependency checks |
| Performance | Is latency or cost still acceptable? | Service or system, see [load, stress, soak, and resilience testing](/deployments/#testing-and-delivery) |

A property-based test checks a stated invariant, such as "decode(encode(x)) equals x," against many generated inputs. Hypothesis describes this as a powerful addition to unit testing and says it is not always a replacement for it.[^hypothesis] A coverage-guided fuzzer such as libFuzzer feeds mutated inputs to one entry point and watches for crashes, typically with sanitizers enabled.[^libfuzzer]

## Coverage measures what ran, not what was checked

Suppose the written contract for `discount` says: `price` is not negative, `pct` must be from 0 to 100 inclusive, and anything else raises `ValueError`.

```python
def discount(price, pct):
    return price - price * pct / 100

def test_discount():
    assert discount(200, 10) == 180
```

This one test executes every line, so line coverage reads 100%. Yet the contract's rejection rule is not implemented: `discount(200, 150)` returns -100 instead of raising. Without that stated contract, 150 might even be a legitimate surcharge, and no test could call it a bug. Coverage tells you which code a test reached, not whether it checked the right behavior.

That does not make coverage useless. The SRE book relates more test coverage to lower uncertainty per change, and says to use coverage tools to shape where testing effort goes and to set explicit goals instead of repeating "we need more tests."[^sre-coverage] Treat the number as a map of untouched code, not a score.

## Build a portfolio from risk

1. **Name the risk.** A pricing function, a database migration, and a button color fail differently.
2. **Choose the cheapest test that would fail for that risk.** A bug in pure logic needs a unit or property test. A wrong SQL query needs a real database. A broken agreement between two teams needs a contract test, covered in [unit, integration, contract, and end-to-end tests](/deployments/#testing-and-delivery).
3. **Keep a few end-to-end journeys** for the paths whose failure costs the most, not one for every feature. This is author judgment, not a standard.
4. **Remember that tests cost time and resources**, and that a test that passes in a hermetic environment can still be wrong about production when configuration or binary versions differ there.[^sre-hermetic]

A change that only touches a label needs very little. A change to money movement needs more scopes and more intents. Production signals (see [SLOs and error budgets](/system/learn/slos-and-error-budgets/)) cover what tests cannot, and gradual releases (see [deployments, flags, and rollbacks](/system/learn/deployments-flags-and-rollbacks/)) limit the damage when they miss.

<details class="knowledge-check">
<summary>A team reports 95% line coverage and a green end-to-end suite, yet a negative total reached customers. The contract says discounts are 0 to 100 percent and other values are rejected. What went wrong, and what test would you add?</summary>

Coverage showed that the pricing code ran, not that anyone asserted the boundary. The end-to-end suite only walked the happy path. Add a regression test at unit scope that reproduces the failure, and consider a property test: for any non-negative price and any percentage from 0 to 100, the total is between 0 and the price, and any percentage outside that range raises `ValueError`. The property is only valid because the contract defines the range and the rejection policy. Neither test needs the browser.

</details>

**Takeaway:** scope and intent are separate choices. Pick the cheapest tests that would fail for the risk in front of you, keep end-to-end tests for the few journeys that justify them, and read coverage as a map of what was never run, not as proof that behavior is correct.

## References

[^sre-kinds]: Adkins et al. (eds.), *Site Reliability Engineering* (O'Reilly, 2016), ch. 17, "Testing for Reliability" (Perry and Luebbe). Sections read: [Types of Software Testing](https://sre.google/sre-book/testing-reliability/#types-of-software-testing), [Traditional Tests](https://sre.google/sre-book/testing-reliability/#traditional-tests), [Production Tests](https://sre.google/sre-book/testing-reliability/#production-tests), read 2026-10-23 and 2026-10-24 UTC. Unit, integration, and system tests; smoke, performance, and regression as system tests; configuration, stress, and canary as production tests. The scope-versus-intent framing is this lesson's own analysis.
[^k6]: Grafana k6 documentation, [Test types: "Different tests for different goals"](https://grafana.com/docs/k6/latest/testing-guides/test-types/#different-tests-for-different-goals) and the [test type cheat sheet](https://grafana.com/docs/k6/latest/testing-guides/test-types/#test-type-cheat-sheet), "latest" version read 2026-10-24 UTC. Names smoke, average-load, stress, soak, spike, and breakpoint tests; says there is "no consensus" on names and that the categories are relative to use cases. Its "smoke test" is a minimal-load performance check, which differs from a release smoke test.
[^hypothesis]: Hypothesis 6.170.9, [Introduction to Hypothesis, "When to use Hypothesis and property-based testing"](https://hypothesis.readthedocs.io/en/latest/tutorial/introduction.html#when-to-use-hypothesis-and-property-based-testing), read 2026-10-24 UTC: property-based testing "is a powerful addition to unit testing. It is not always a replacement." Round-trip properties are the first suggestion there.
[^libfuzzer]: LLVM documentation, [libFuzzer: a library for coverage-guided fuzz testing](https://llvm.org/docs/LibFuzzer.html), "latest" version read 2026-10-23 UTC. In-process, coverage-guided, evolutionary fuzzing engine, normally run together with sanitizers.
[^sre-coverage]: SRE book ch. 17, [Relationships Between Testing and Mean Time to Repair](https://sre.google/sre-book/testing-reliability/#relationships-between-testing-and-mean-time-to-repair) (more coverage reduces uncertainty per change; passing tests do not necessarily prove reliability) and [Creating a Test and Build Environment](https://sre.google/sre-book/testing-reliability/#creating-a-test-and-build-environment) ("use these tools to shape the focus of your testing"; "set explicit goals and deadlines"). The point that line coverage does not check assertions is this lesson's own reasoning, shown by the example.
[^sre-hermetic]: SRE book ch. 17, [Production Tests](https://sre.google/sre-book/testing-reliability/#production-tests) and [Configuration test](https://sre.google/sre-book/testing-reliability/#configuration-test): a system test can pass while its configuration version fails the configuration test, so the result is "valid hermetically, but not operationally." Under [Traditional Tests](https://sre.google/sre-book/testing-reliability/#traditional-tests) the chapter also says that "tests have a cost, both in terms of time and computational resources."
