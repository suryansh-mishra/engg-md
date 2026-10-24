---
title: "Bottlenecks and load tests"
subtitle: "Find the limit that sets goodput, and test in a way that does not hide the slow requests."
description: "Identify the saturated resource, separate offered, admitted, completed, and successful requests, avoid coordinated omission in load generators, and test past the point where goodput stops rising."
readingTime: "7 min"
---

An estimate says where to look; a load test shows what happens. A badly built test can still give a clean-looking, wrong answer.

## The bottleneck sets the limit

The **bottleneck** is the resource or limit that caps goodput right now: CPU, a worker pool, database connections, a lock, disk, or a downstream dependency. Removing it moves the limit to the next resource, so the work is a loop: find the limiting resource, change one thing, measure again. Design reviews likewise pick which components to examine in depth, sometimes by bottlenecks and resource estimates.[^xu]

Watch four signals together: latency, traffic, errors, and saturation, meaning how full the most constrained resource is.[^sre-monitoring] Many systems degrade before 100% utilization, and a high percentile of latency over a short window can warn of saturation early.[^sre-monitoring] Use the per-request cost model from [Concurrency and capacity](/system/learn/concurrency-and-capacity/) to predict which resource should saturate first, then test whether it does. If goodput stops rising while that resource is mostly idle, the model or the diagnosis is wrong.

## Four different counts

Under overload, "requests per second" is ambiguous. Keep these separate (illustrative numbers):

| Count | Meaning | Example per second |
| --- | --- | --- |
| Offered | Sent by clients | 600 |
| Admitted | Accepted for processing | 560 |
| Completed | Finished, successful or not | 540 |
| Goodput | Succeeded within the latency target | 450 |

The gaps are information: 40 rejected, 20 abandoned or still queued, 90 finished too slowly or with errors. Work completed after the caller has timed out is wasted, and retries add load exactly when capacity is short.[^aws-shed] If rejected requests return fast and go into the latency histogram, they make the median look better while users fail, so record them as errors separately.[^aws-shed]

## A load generator can hide the stall

A **closed-loop** generator sends a request, waits for the response, then sends the next. When the server stalls, the generator also stops sending, so it records few slow samples and many fast ones. This is called coordinated omission: the generator coordinates with the system and omits the measurements that matter.[^wrk2]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/measurement/coordinated-omission.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/measurement/coordinated-omission.svg" width="960" height="540" loading="lazy" alt="Two timelines of a 10-second test with a server stall from 1 to 3 seconds. A closed-loop driver records 81 samples with p99 of 2000 ms and p95 of 10 ms. Measuring from planned send times records 100 samples, including 20 that waited, with p95 of 1500 ms and p99 of 1900 ms." />
  </a>
  <figcaption>Same server, same stall. Counting from the planned send time includes the 20 requests that would have been sent during it.</figcaption>
</figure>

In the example, one connection plans 10 requests per second for 10 seconds, with 10 ms normal latency and a stall from 1.0 to 3.0 s. The closed-loop driver sends one request into the stall (2,000 ms) and 80 fast ones: p95 = 10 ms. Measuring from the intended send time counts all 100 planned requests, 20 of which waited 100 to 2,000 ms: p95 = 1,500 ms, p99 = 1,900 ms. A fixed-rate generator that measures latency from the intended send time, as wrk2 does, avoids this distortion, and it records into a histogram so percentiles can be read afterwards (see [Latency, throughput, and percentiles](/system/learn/latency-throughput-and-percentiles/)).[^wrk2] Closed-loop is still right when the real clients are closed-loop, such as a fixed pool of workers; match the model to the real traffic.

## Test past the break

Raise the offered load in steps, hold each step long enough to settle, and keep going beyond the point where goodput stops rising. Overload behavior, including whether goodput collapses, is only visible past that point.[^aws-shed]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/measurement/goodput-step-load.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/measurement/goodput-step-load.svg" width="960" height="540" loading="lazy" alt="Illustrative chart of goodput against offered load. Goodput follows offered load, peaks around 500 to 560 requests per second, then falls to about 320 at 800 offered. The text states the numbers are made up." />
  </a>
  <figcaption>An illustrative shape, not measured data. A test that stops at the first dots never sees the knee or the fall.</figcaption>
</figure>

A trustworthy test also checks:

- **Realistic mix and data size.** Test with production-like request mix, record counts, and cache state; empty tables and a single hot key mislead.
- **Driver headroom.** If the load generator's own CPU or network is saturated, you are measuring the generator.
- **Both viewpoints.** Record client-perceived latency and server-side metrics, and compare.[^aws-shed]
- **Real dependencies.** A stubbed downstream hides its limits.
- **One change at a time**, with environment and versions recorded.

**One useful question:** in a step-load test, goodput stops rising at 500 requests per second while CPU is at 40%. What does that say about the bottleneck, and what do you check next?

<details class="knowledge-check">
<summary>Show answer</summary>

The bottleneck is not CPU. Look at other saturated or limited resources: worker or connection pool size, lock contention, a slow downstream call, disk, or the load generator itself. Compare per-resource saturation at the 500 requests per second step, change one thing, and repeat.

</details>

## Takeaway

Find the saturated resource by comparing predicted and observed limits, keep offered, admitted, completed, and successful counts separate, measure from the planned send time when the real load is open-loop, and test past the point where goodput stops rising.

## References

[^xu]: Alex Xu, System Design Interview: An Insider's Guide, second edition, supplied PDF, ch. 3, step 3 "Design deep dive," supplied PDF p. 46 (no printed folio verified). Supports identifying and prioritizing components for a deep dive, with some discussions focusing on performance characteristics, bottlenecks, and resource estimation. The testing guidance in this lesson comes from the other sources.
[^sre-monitoring]: Betsy Beyer et al., Site Reliability Engineering, ["Monitoring Distributed Systems"](https://sre.google/sre-book/monitoring-distributed-systems/), "The Four Golden Signals." Supports latency, traffic, errors, and saturation as the signals to watch, that many systems degrade before 100% utilization, and that a high latency percentile over a small window can be an early saturation indicator.
[^aws-shed]: Amazon Builders' Library, ["Using load shedding to avoid overload"](https://aws.amazon.com/builders-library/using-load-shedding-to-avoid-overload/). Supports wasted work and retries amplifying overload, keeping fast-failed rejected requests out of latency metrics, load testing beyond the breaking point, and measuring client-perceived and server-side metrics.
[^wrk2]: Gil Tene, [wrk2 README](https://github.com/giltene/wrk2), "coordinated omission" description. Supports that a closed-loop generator which waits for each response omits measurements during slow periods, that wrk2 sends constant-throughput load and measures latency from the intended send time, and its use of HdrHistogram. The example in this lesson is original and uses invented numbers.
