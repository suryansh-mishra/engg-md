---
title: "Tail latency and saturation"
subtitle: "Many slow requests are waiting rather than working, and waiting grows fastest just before a resource is full."
description: "Learn how queueing can turn high utilization into long tails, how fan-out can amplify rare slow calls, and why saturation, hedging, and deadlines have to be handled together."
readingTime: "7 min"
---

Many of the slowest requests are slow because they waited: behind other requests, for a lock, for a busy disk. Others are slow because their own work was large or variable, such as an expensive query, a cold cache, or a pause inside the process. Which one dominates is something to measure, not assume. Waiting is worth understanding first because, as a resource fills, it grows faster than the load does, so overload often shows in the tail before it shows in the average.

## Service time and response time

**Service time** is how long a request is actively processed. **Response time** is what the client sees: service time plus queueing and network delays.[^ddia] A few slow requests can hold up the ones queued behind them, called head-of-line blocking, so each later request looks slow even when its own work is small. Because of this, measure response time at the client, not only the server's service time.[^ddia] The measurement lessons cover percentiles in [latency, throughput, and percentiles](/system/learn/latency-throughput-and-percentiles/) and the arithmetic in [concurrency and capacity](/system/learn/concurrency-and-capacity/).

## Why saturation bends the curve

Even a lightly loaded server with random arrivals has an occasional short queue. As utilization rises, the chance that a new request finds the server busy rises with it, and the wait stretches. The textbook single-queue model, called M/M/1, assumes Poisson arrivals, exponentially distributed service times, one server, and a stable load where the arrival rate is below the service rate. In it, the *mean* response time is the mean service time divided by one minus utilization. That gives about 2x at 50%, 5x at 80%, 10x at 90%, and 20x at 95%. The formula describes the mean, not the p99, which sits higher. Those multipliers are illustrative and depend on the assumptions: real arrivals can be burstier, service times vary differently, and a real service has many queues. The shape is the point. Many systems degrade well before 100% utilization, so set a utilization target and watch the most constrained resource rather than the average across a fleet.[^sre]

<figure class="lesson-figure" tabindex="0" aria-label="Chart of response time rising steeply near full utilization">
  <a href="/images/lessons/operations/utilization-queueing-curve.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/utilization-queueing-curve.svg" width="960" height="540" loading="lazy" alt="Line chart for an illustrative M/M/1 queue, which assumes Poisson arrivals, exponential service times, and a stable load. The horizontal axis is utilization of the busiest resource and the vertical axis is mean response time as a multiple of service time. The curve is nearly flat at low utilization, then reaches 2 times at 50 percent, 5 times at 80 percent, 10 times at 90 percent, and 20 times at 95 percent, rising steeply toward 100 percent, which is capacity." />
  </a>
  <figcaption>Figure 1. Illustrative mean for an M/M/1 queue: the same extra 5% of load costs little at 50% utilization and a great deal at 90%.</figcaption>
</figure>

Saturation is also not one number. A service can be at 40% CPU and fully saturated on a connection pool, a lock, a thread pool, or a downstream quota. Pick the signal that actually runs out first, and measure how full it is.[^sre]

## Fan-out multiplies rare slowness

If one backend is slow in 1% of calls, a request that needs one such call is slow 1% of the time. If a request waits for 100 such calls in parallel and each is slow independently, it is slow with probability 1 − 0.99^100, about 63%. Independence is the key assumption: a shared cause such as a common dependency, a deploy, or a network event makes slow calls arrive together and changes the number. Dean and Barroso make the fan-out point with a system where each server has a one-second p99, and add that even one-in-10,000 slow responses becomes nearly one request in five at 2,000 servers.[^tail] This is why the p99 of a backend can become the typical experience of its caller, and why tail latency matters more as a system adds components.[^ddia][^sre]

## What helps, and what it costs

| Technique | How it works | Cost or limit |
|---|---|---|
| Per-request deadline | Propagate the remaining time so work nobody is waiting for is dropped | Needs deadline handling at every hop |
| Bounded queues | Reject early when waiting would exceed the deadline | Rejected requests must be handled; see [rate limits and load shedding](/system/learn/rate-limits-and-load-shedding/) |
| Hedged requests | Send a second copy after a delay near the p95; use the first response | Extra load, and only safe for work that can be duplicated |
| Tied requests | Send to two servers and cancel the other on start | Needs fast cancellation |
| Smaller partitions | Move load in small pieces to rebalance | More partitions to manage |

Hedging illustrates the trade-off. The paper reports a benchmark where a hedge after 10 ms cut the 99.9th percentile of a 1,000-key read from 1,800 ms to 74 ms with about 2% more requests.[^tail] That works because the delay was often caused by interference rather than the request itself. If the cause is that every replica is saturated, extra copies add load to an overloaded fleet and make things worse. Hedge only when there is spare capacity, only for requests that are safe to duplicate, and watch the extra-request rate.

A timeout bounds how long the caller waits. It does not stop the work, and it does not prove the callee did nothing; see [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

<details class="knowledge-check">
<summary>A service's p99 doubles during a traffic spike while average CPU stays at 60%. Give two explanations that fit, and one measurement for each.</summary>

One resource other than CPU may be near its limit, for example a connection pool or a lock; measure its utilization and its queue length. Or load may be uneven across instances, so some run hot while the average looks fine; measure per-instance utilization and response time. In both cases, response time includes queueing, so compare client-side response time with server-side service time.

</details>

**Takeaway:** queueing often dominates the tail, and it grows steeply near saturation, but service-time variance can too, so measure both. Fan-out turns rare slowness into common slowness when slow events are independent. Watch the resource that actually fills, propagate deadlines, and add hedging only with spare capacity.

## References

[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 2, "Describing Performance," printed pp. 38-42 (PDF pp. 62-66). Response time versus service time and queueing; head-of-line blocking and measuring on the client side; percentiles; tail latency amplification when a request needs several backend calls.
[^sre]: Betsy Beyer et al., Site Reliability Engineering, ch. 6, ["Monitoring Distributed Systems"](https://sre.google/sre-book/monitoring-distributed-systems/), read as fetched. The saturation signal emphasizes the most constrained resource; many systems degrade before 100% utilization so a utilization target is needed; per-service means hide imbalance; a 100 ms average at 1,000 requests per second can coexist with 1% of requests taking 5 seconds, and one backend's 99th percentile can become the frontend's median.
[^tail]: Jeffrey Dean and Luiz André Barroso, ["The Tail at Scale"](https://research.google/pubs/the-tail-at-scale/), Communications of the ACM 56(2), February 2013, read as the author-hosted PDF. Variability sources; fan-out probability (63% at 100 servers with a one-second p99; nearly one in five at 2,000 servers with one-in-10,000 slow); hedged requests after the 95th-percentile delay, a 1,000-key BigTable benchmark from 1,800 ms to 74 ms at 2% more requests; tied requests with cancellation; micro-partitions. The M/M/1 mean-response-time multipliers (Poisson arrivals, exponential service times, stable load) and the 1 − 0.99^100 fan-out arithmetic under independence are standard background used here as illustrations, not quotations from these sources.
