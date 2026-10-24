---
title: "Logs, metrics, and traces"
subtitle: "Metrics say that something is wrong, traces say where the time went, and logs say what happened in one case."
description: "Learn what metrics, logs, and traces each answer, why percentiles cannot be averaged but compatible histograms can be merged, and how shared identifiers connect the three signals."
readingTime: "7 min"
---

A system you cannot see into is a system you can only guess about. Three kinds of telemetry cover most of what you need, and each answers a different question. Metrics tell you that something is wrong and how widely. Traces tell you where one request spent its time. Logs tell you what a component did in a specific case.

## Metrics: aggregates with labels

A **metric** is a measurement captured at runtime together with its time and metadata. A counter only increases within one continuous stream, though it can reset when a process restarts. A gauge reports a current value, and a histogram counts observations into buckets.[^otelmetrics] A metric is cheap to store because it is already aggregated, and it is the right basis for alerts and service level indicators.

The cost to watch is **cardinality**, the number of distinct label combinations. Each combination is a separate series, so a label such as user id or raw URL path multiplies memory and storage. OpenTelemetry's SDK caps the number of combinations per metric and folds the rest into one overflow point. For additive data such as counters and histogram bucket counts, the overall total across all series stays right, but a query that filters by a label that was folded away undercounts. A gauge's last value is not additive, so folding several gauges together has no meaningful total.[^otelmetrics]

Start with four signals for anything user-facing: latency, traffic, errors, and saturation. Track the latency of failed requests separately, because a fast error and a slow error mean different things.[^sre]

## Percentiles cannot be averaged

An average hides the tail, and a percentile reported by each instance cannot be combined by averaging. Suppose, with illustrative numbers, instance A served 100 requests and its exact p99 is 100 ms, while instance B served 100 requests and its exact p99 is 300 ms. The average of the two is 200 ms. If A's slowest two requests were 100 ms and the rest 10 ms, and all of B's were 300 ms, the pooled p99 over all 200 requests is 300 ms. DDIA says plainly that averaging percentiles is mathematically meaningless and that response-time data should be combined as histograms.[^ddia]

There is one narrow exception: if every cohort's exact nearest-rank p99 is the same value, the pooled nearest-rank p99 equals that value. Otherwise the cohort percentiles do not determine the pooled one. Histograms avoid the problem. If instances use the same bucket boundaries, add the counts bucket by bucket and read the percentile from the merged histogram. The answer is only as precise as the buckets, and once observations are folded into pre-aggregated values the lost detail cannot be recovered.[^ddia][^vitillo-metrics]

## Logs: one structured event per unit of work

A **log** is a record of an event. Free text is hard to query, so emit structured events, ideally one wide event per unit of work with a request id, the operation, the outcome, the duration, and the important parameters. Logs cost in proportion to volume and field count, so teams sample, and they must sanitize what goes in.[^vitillo-obs]

## Traces: causality across services

A **trace** is a set of causally related **spans**. When service A calls service B, A passes a trace id and its own span id, and B creates a child span in the same trace. OpenTelemetry's default propagator carries these in the W3C `traceparent` header.[^otelctx] Propagation must cross threads and network hops, which is hard to retrofit into code that never passed an id along.[^vitillo-obs]

You rarely keep every trace. **Head sampling** decides at the start, which is cheap but cannot know a request will turn out slow or failed. **Tail sampling** decides after the spans arrive, so it can select error or slow traces from the traces it receives, at the price of buffering and more machinery. It does not guarantee that every error is kept: an upstream head sampler may already have dropped the trace, exports can fail, spans can arrive after the decision window, and an overloaded sampler may fall back to cheaper rules.[^otelsampling]

<figure class="lesson-figure" tabindex="0" aria-label="Diagram of metrics, logs, and traces describing one request">
  <a href="/images/lessons/operations/three-signals-one-request.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/three-signals-one-request.svg" width="960" height="540" loading="lazy" alt="One request passes through a frontend, an API, and a database. It is described by three signals. Metrics show whether and how widely something is wrong, using counts and histograms by label. Logs show what happened in one case, as a structured event per unit of work. Traces show where the time went, as spans linked by a trace id. Shared identifiers such as trace id and request id join the three." />
  </a>
  <figcaption>Figure 1. Each signal answers one question and is blind to another; shared identifiers connect them.</figcaption>
</figure>

## Using them together

| Question | Start with | Then |
|---|---|---|
| Is the user experience degraded? | Metrics measured as close to the user as possible | Compare against the latency objective |
| Which dependency is slow? | Trace of a slow request | Metrics for that dependency |
| What exactly failed for this request? | Log lines carrying the trace id | The trace for surrounding spans |
| Did the last deploy change anything? | Metrics split by version | Logs from the new version |

Measure latency where the user experiences it, because server-side numbers miss queueing before the request is accepted.[^ddia] None of these signals proves causation. A graph that moves with a deploy is a lead, and a trace shows a slow span without saying why it was slow.

<details class="knowledge-check">
<summary>Three instances each report a p99 of 120 ms, 200 ms, and 280 ms over equal traffic. A dashboard shows the average, 200 ms, as the service p99. What is wrong, and what should be collected instead?</summary>

Percentiles are not additive, so the average of three p99 values is not the p99 of the combined traffic and can be well below it. Collect a histogram with the same bucket boundaries on every instance, add the counts bucket by bucket, and read the p99 from the merged histogram. Its accuracy is limited by the bucket width.

</details>

**Takeaway:** use metrics to detect, traces to localize, and logs to explain, and join them with shared ids. Never average percentiles; merge compatible histograms instead.

## References

[^otelmetrics]: OpenTelemetry, ["Metrics"](https://opentelemetry.io/docs/concepts/signals/metrics/), read as fetched. Metric events carry a measurement, time, and attributes; instrument kinds include counter, gauge, and histogram; cardinality is the number of unique attribute combinations; a counter is described as only ever going up, with asynchronous counters reporting an accumulated value; the SDK's default cardinality limit is 2000 and overflow measurements fold into a point marked `otel.metric.overflow=true`, which keeps the metric's overall total correct but makes queries that filter by a folded attribute undercount. The reset-on-restart remark and the gauge-is-not-additive remark are this lesson's own.
[^sre]: Betsy Beyer et al., Site Reliability Engineering, ch. 6, ["Monitoring Distributed Systems"](https://sre.google/sre-book/monitoring-distributed-systems/), read as fetched. The four golden signals (latency, traffic, errors, saturation); error latency should be tracked separately from success latency; bucketed counts rather than raw latencies reveal a tail; white-box versus black-box monitoring.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 2, "Describing Performance," printed pp. 38-42 (PDF pp. 62-66). Response time versus service time and queueing, measuring on the client side, tail latency amplification, and "averaging percentiles ... is mathematically meaningless" with histograms as the remedy (printed p. 42). The equal-p99 pooled equality and the numeric example above are this lesson's own derivation, not quotations.
[^vitillo-metrics]: Roberto Vitillo, Understanding Distributed Systems, v1.0.4 (February 2021; not a verified numbered edition), ch. 20, "Monitoring," printed pp. 207-216 (PDF pp. 209-218). Metrics, labels, and high cardinality; pre-aggregated metrics cannot be re-aggregated differently later; the mean is skewed by outliers; SLIs as a good-over-total ratio.
[^vitillo-obs]: Vitillo, Understanding Distributed Systems, v1.0.4, ch. 21, "Observability," PDF pp. 227-234 (printed pp. 225-232; the chapter-opening page shows no folio). Logs, metrics, and traces; structured events per unit of work with a request id; log cost, sampling, and sanitizing; traces as causally related spans whose id must propagate across threads and the network and is hard to retrofit.
[^otelctx]: OpenTelemetry, ["Context propagation"](https://opentelemetry.io/docs/concepts/context-propagation/), read as fetched. Trace id and span id are passed in context and carried by propagators; the default uses the W3C TraceContext `traceparent` header; SDKs can inject trace and span ids into log records.
[^otelsampling]: OpenTelemetry, ["Sampling"](https://opentelemetry.io/docs/concepts/sampling/), read as fetched. Head sampling decides early, for example by trace id and a percentage, and cannot ensure that all traces with an error are sampled; tail sampling decides after considering the spans, for example to sample traces containing errors or with high latency, at the cost of implementation difficulty, stateful operation, and compute; a tail sampler may need to fall back to cheaper sampling when it cannot keep up, and head and tail sampling are sometimes combined, in which case head-dropped traces never reach the tail sampler.
