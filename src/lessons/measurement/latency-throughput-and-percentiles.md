---
title: "Latency, throughput, and percentiles"
subtitle: "Describe a latency distribution with the right statistic, and combine measurements without averaging percentiles."
description: "Separate latency from response time, throughput from goodput, and learn why a mean hides the tail, why p99 needs enough samples, and why percentiles from different instances must be merged as histograms."
readingTime: "7 min"
---

"Fast" means nothing until a measurement defines it. This lesson defines the terms and gives the rule for combining measurements from several servers.

## Terms that are easy to blur

**Response time** is what the caller sees: the time from sending a request to receiving the response, including network delays and time spent waiting in queues. **Service time** is the time the server spends actually working on the request. **Latency**, strictly, is time a request spends waiting to be handled; people also use it loosely for response time, so state which one you mean.[^ddia-perf] A server can have a constant service time and a growing response time, because queued requests wait behind others (see [Server work and waiting](/system/learn/server-work-and-waiting/)).

**Throughput** is how many requests are completed per unit of time. It is not the same as **goodput**, the number that completed usefully, for example successfully and before the caller gave up.[^aws-shed] Response time rises sharply as a system approaches its capacity, because of queueing, so a throughput figure with no latency beside it says little.[^ddia-perf]

Measure at the caller's side when you can: queueing delay and network time are invisible to a timer inside the handler, so a server-side figure can look healthy while users wait.[^ddia-perf][^sre-slo][^vitillo]

## One sample, several statistics

Response time varies from request to request even for identical requests, so describe a *distribution*, not a number. Take 20 requests, sorted (illustrative values, in ms): 12, 13, 14, 14, 15, 16, 16, 17, 18, 18, 19, 20, 21, 22, 24, 27, 31, 46, 420, 950.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/measurement/latency-sorted-sample.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/measurement/latency-sorted-sample.svg" width="960" height="540" loading="lazy" alt="Bar chart of 20 sorted latencies. Eighteen bars are at most 46 ms and two are 420 and 950 ms. A dashed line marks the mean at 86.65 ms. A table lists p50 18 ms, p90 46 ms, p95 420 ms and p99 950 ms." />
  </a>
  <figcaption>Eighteen of twenty requests are at most 46 ms; the mean is 86.65 ms and describes none of them.</figcaption>
</figure>

The mean is 86.65 ms, roughly five times the typical request and far below the slowest two. A percentile p is a value that at least p% of requests are at or below. Using the nearest-rank method, p is the smallest sample at rank ceil(p/100 × n) in the sorted list, giving p50 = 18, p90 = 46, p95 = 420 and p99 = 950. With ties, "at or below" matters: the median is 18 ms, yet only 8 requests are faster than 18 and 10 of 20 are at or below it. (The usual even-sample median, (18 + 19) / 2, is 18.5.)

The sample also shows a limit. With n = 20, "p99" is the maximum, so it is one observation. A p99 needs at least 100 samples to mean more than the maximum, and p99.9 needs at least 1,000. Report how many requests a percentile summarizes.

Means suit capacity arithmetic, as the next lesson shows. To describe what users experience, use percentiles over a stated window, because a mean can look acceptable while many requests are very slow.[^sre-monitoring][^sre-slo]

## Combine histograms, not percentiles

Instance A served 900 requests and instance B served 100; each reports its own p95. Their combined p95 depends on the full shape of both distributions, which a single number discards. Averaging the two percentiles can land far from the pooled value; add the underlying histograms instead.[^ddia-perf]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/measurement/percentile-merge.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/measurement/percentile-merge.svg" width="960" height="540" loading="lazy" alt="Table of latency bucket counts for instance A, instance B, and their sum. A's p95 falls in the 100 ms bucket, B's in the 1000 ms bucket, and the merged p95 is in the 100 ms bucket. Averaging the two gives 550 ms and weighting by requests gives 190 ms; both are wrong." />
  </a>
  <figcaption>Merge bucket counts, then read the percentile. Averaging the instance percentiles gives 550 ms or 190 ms; neither describes the combined traffic.</figcaption>
</figure>

A histogram stores counts of requests per latency bucket, so histograms with the same bucket bounds, from different instances or aligned time windows, can be added. Buckets set the resolution: the result is "between 50 and 100 ms", not an exact value, so choose bounds near the thresholds you care about.[^sre-monitoring] Pre-aggregation saves storage but discards detail: finer time windows, dimensions, or raw values that were not kept cannot be recovered later (an hourly aggregate cannot be split into five-minute ones).[^vitillo]

## Fan-out turns a rare slow call into a common one

Suppose a user request needs all of N parallel backend calls, so it takes at least as long as the slowest. Assume each call independently exceeds a common threshold, its p99, with probability 1% (an assumption; real calls are often correlated). Then P(at least one call exceeds it) = 1 − 0.99^N: 9.6% for N = 10, 39.5% for N = 50, and 63.4% for N = 100. That is the chance of meeting at least one tail call, not a front-end objective by itself. Under these identical, independent assumptions and all calls required, the front-end time exceeds that backend p99 for at least half of requests once N ≥ 69, so a backend tail can become the front end's median.[^ddia-perf][^sre-monitoring]

Count failures separately from successes. A fast error response lowers latency percentiles, and a slow error is worse than a fast one, so track the latency of successful and failed requests separately.[^sre-monitoring]

**One useful question:** server A has p99 = 100 ms and server B has p99 = 1000 ms, each from 100 requests. What does the pooled p99 of all 200 requests have to be? And if both had p99 = 200 ms?

<details class="knowledge-check">
<summary>Show answer</summary>

With nearest-rank percentiles on raw samples, the pooled p99 must lie between 100 and 1000 ms, but the two numbers do not fix it. Counterexample, checked by code: A = 98 requests at 10 ms and 2 at 100 ms; B = 98 at 20 ms and 2 at 1000 ms. Pooled p99 = 100 ms. Now let A's slowest two be 100 and 5000 and B's be 1000 and 9000: both cohort p99s are unchanged (100 and 1000) but the pooled p99 is 1000 ms.

If both cohorts have exactly p99 = 200 ms, the pooled p99 is exactly 200 ms, because in each cohort fewer than 99% of requests are below 200 and at least 99% are at or below it, and pooling keeps both inequalities. That special case does not rescue averaging in general. Merge histogram counts or raw samples and read the percentile from the total.

</details>

## Takeaway

Say which time you measure and where; pair throughput with latency and with how many requests succeeded in time; report percentiles with their sample size and window; and combine percentiles by merging histograms or raw samples, because averaging per-server percentiles does not give the pooled percentile.

## References

[^ddia-perf]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, supplied edition, ch. 2, "Describing Performance," printed pp. 37–42 (supplied PDF pp. 61–66; printed = PDF − 24). Supports the definitions of response time, service time, and latency; the rise in response time near capacity from queueing; measuring on the client side; mean versus median and percentiles; tail latency amplification; and that averaging percentiles is mathematically meaningless and histograms should be added instead.
[^sre-monitoring]: Betsy Beyer et al., Site Reliability Engineering, ["Monitoring Distributed Systems"](https://sre.google/sre-book/monitoring-distributed-systems/), "Worrying About Your Tail (or, Instrumentation and Performance)" and "The Four Golden Signals." Supports that a mean can hide a slow tail (a 100 ms mean at 1,000 requests per second can hide 1% of requests at 5 s), the use of bucketed histograms, a tail of one backend dominating a fan-out, and measuring the latency of successful and failed requests separately.
[^sre-slo]: Betsy Beyer et al., Site Reliability Engineering, ["Service Level Objectives"](https://sre.google/sre-book/service-level-objectives/), "Indicators in Practice." Supports preferring distributions over averages for latency indicators (a 200 requests/s average can hide bursts), and that where and over what window a metric is measured must be stated, since client-side and server-side latency differ.
[^aws-shed]: Amazon Builders' Library, ["Using load shedding to avoid overload"](https://aws.amazon.com/builders-library/using-load-shedding-to-avoid-overload/). Supports the distinction between throughput and goodput: work completed that is still useful to the caller, versus work finished after the caller timed out.
[^vitillo]: Roberto Vitillo, Understanding Distributed Systems, ch. 20, "Monitoring," printed pp. 211–213 (supplied PDF pp. 213–215; printed = PDF − 2). Supports choosing the measurement point that best represents user experience (the client), representing response times as a right-skewed distribution, an average being skewed by outliers, and that pre-aggregated metrics cannot be re-aggregated over finer periods (for example hourly to five-minute) without the original events.
