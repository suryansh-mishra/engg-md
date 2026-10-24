---
title: "Concurrency and capacity"
subtitle: "Relate arrival rate, time in the system, and in-flight work, then derive capacity from per-request cost."
description: "Use Little's law as an exact accounting identity over a window, see how slow requests inflate in-flight work, and turn per-request cost into a capacity limit for a worker pool, CPU, or connection pool."
readingTime: "7 min"
---

How many requests are in flight decides how many threads, connections, and buffers a service needs. Little's law ties that number to two measurable quantities.

## An identity over a window

Pick a window and a clear system boundary, for example "from the load balancer accepting a request to it returning the response". Let λ be arrivals per second, W the average time a request spends inside the boundary, and L the average number of requests inside it. Then **L = λ × W**.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/measurement/littles-law-window.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/measurement/littles-law-window.svg" width="960" height="540" loading="lazy" alt="Six request bars on a 10-second timeline, and below them a step chart of requests in the system over time, peaking at 3. The area under the steps is 14 request-seconds, giving arrival rate 0.6 per second, average time 2.33 seconds, and average count 1.4." />
  </a>
  <figcaption>The area under the count curve is 14 request-seconds. Dividing by the window gives L; dividing by the number of requests gives W.</figcaption>
</figure>

In the figure, six requests arrive in 10 seconds, so λ = 0.6/s. Their times in the system add up to 14 request-seconds, so W = 14 / 6 = 2.33 s. The average count over the window is 14 / 10 = 1.4, and 0.6 × 2.33 = 1.4. The same area is simply counted by request and by moment.

Over a finite window that starts and ends empty, this is exact arithmetic, with no assumption about arrival pattern or queue order. It is an after-the-fact identity over measurements, not a forecast.[^little] Using it to predict needs one more assumption, that λ and W will stay roughly what you measured, and it fails if the system is falling behind. It also relates averages only: it says nothing about p99. Keep the boundary and the units consistent (requests per second times seconds).[^little]

## Slow requests inflate in-flight work

Service at 200 requests/s (illustrative): 99% of requests take 40 ms and 1% take 2 s. The mean time is 0.99 × 0.04 + 0.01 × 2 = 59.6 ms, so L = 200 × 0.0596 = 11.92 requests in flight. The fast requests contribute 7.92 of that, and the slow 1% contribute 4.0, about a third of the in-flight work from 1% of requests. What each in-flight request holds depends on the server model. In a blocking, thread-per-request server it holds a thread for its whole time; an event-loop or multiplexed server holds less per waiting request but still keeps state. Apply the relation per resource, using the time that resource is held as W. For blocking threads, a slow minority raises the thread count needed.[^vitillo]

## Capacity comes from cost per request

Requests per second alone is a poor capacity measure, because requests differ in cost; model capacity in the resource that runs out, such as CPU time.[^sre-overload] For a resource with k units that each serve one request at a time for s seconds, the most it can complete is k / s per second:

| Resource | Assumed cost | Limit |
| --- | --- | --- |
| 16 worker threads | 40 ms per request, each held for the full request | 16 / 0.040 = 400 requests/s |
| 4 CPU cores | 5 ms CPU per request | 4 / 0.005 = 800/s at 100% CPU; 480/s at a 60% target |
| 10 database connections | 12 ms per query | 10 / 0.012 ≈ 833 queries/s |

The 60% target is an assumption chosen for headroom, not a rule. Latency rises with utilization well before 100%, through contention, context switching, and queueing, so utilization targets need to be found by testing.[^ddia-perf][^aws-shed]

The relation also detects trouble. At 200 queries/s and 12 ms each, 200 × 0.012 = 2.4 connections are busy on average, comfortable for a pool of 10. If a database stall raises query time to 200 ms, keeping up with 200 queries/s would need 200 × 0.2 = 40 connections busy at once, a hypothetical steady demand. Only 10 exist, so busy connections are capped at 10, capacity is 10 / 0.2 = 50 queries/s, below the 200/s arriving, so a queue grows, response times climb, and callers time out. The system is no longer in the steady state that planning assumed (see [Server work and waiting](/system/learn/server-work-and-waiting/)). A fixed limit such as a maximum connection count goes stale as the workload changes, so check it against measurements.[^aws-shed]

**One useful question:** an endpoint averages 50 ms per request and receives 400 requests/s. How many requests are in flight on average, and which assumption did you use?

<details class="knowledge-check">
<summary>Show answer</summary>

L = 400 × 0.050 = 20 requests in flight on average. The identity needs a window that starts and ends empty, or a stable system measured over a long window (arrivals matching departures, no growing backlog), with λ and W taken at the same boundary. Using it for sizing also assumes the rates stay near what was measured. It says nothing about the peak count, which is higher when arrivals or times vary.

</details>

## Takeaway

L = λW is an accounting identity over a stated window and boundary, and it concerns averages. Use it to see how arrival rate and time in system set in-flight work, and derive capacity from per-request resource cost with explicit headroom, then verify under load.

## References

[^little]: John D. C. Little, "Little's Law as Viewed on Its 50th Anniversary," Operations Research 59(3):536–549 (2011), doi:10.1287/opre.1110.0940, pp. 536–539 read. Supports the definitions of L, λ, and W; the exact finite-window result when the system is empty at both ends; the lack of need for assumptions about the arrival process or queue discipline; and that it relates averages.
[^vitillo]: Roberto Vitillo, Understanding Distributed Systems, ch. 20, "Monitoring," printed p. 214 (supplied PDF p. 216; printed = PDF − 2). Applies Little's law to estimate the threads needed to serve a request rate, and notes that a slow minority of requests raises that number. The numbers in this lesson are original.
[^sre-overload]: Betsy Beyer et al., Site Reliability Engineering, ["Handling Overload"](https://sre.google/sre-book/handling-overload/). Supports that queries per second is a poor capacity metric because request cost varies, and that capacity can be modeled in resources such as CPU time.
[^ddia-perf]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, supplied edition, ch. 2, "Describing Performance," printed p. 37 (supplied PDF p. 61; printed = PDF − 24). Supports that response time rises sharply as a system approaches its capacity because of queueing.
[^aws-shed]: Amazon Builders' Library, ["Using load shedding to avoid overload"](https://aws.amazon.com/builders-library/using-load-shedding-to-avoid-overload/). Supports that latency rises with utilization (contention, context switching, garbage collection), that timeouts turn latency into an availability problem, and that static limits such as maximum connections become stale as workloads change.
