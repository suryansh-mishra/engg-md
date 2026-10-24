---
title: "Queue lag and backpressure"
subtitle: "Depth says how much is waiting. Age and growth say whether you are in trouble."
description: "Measure a backlog by depth, age of the oldest message, and consumer lag; compute how fast it grows and drains; and choose among dropping, buffering, and backpressure when producers outpace consumers."
readingTime: "7 min"
---

A dashboard shows 12,000 messages waiting. Is that an incident? It depends on how fast they drain and how old the oldest one is.

## Three measures, three questions

- **Depth:** how many messages are waiting. Twelve thousand tiny jobs and twelve large ones are very different loads.
- **Age of the oldest message:** how long the longest-waiting work has been delayed. This maps to a promise such as "receipts go out within 5 minutes", the kind of target covered in [SLOs and error budgets](/system/learn/slos-and-error-budgets/).
- **Growth:** whether depth is rising. A steady 12,000 is a steady state. A rising 500 is a problem forming.

For a log, the usual measure is **consumer lag**: the distance between the newest offset in a partition and the consumer group's committed offset. A log is a buffer of fixed size, and a slow consumer only hurts itself, so monitor its lag.[^ddia] Lag in offsets can also be converted to lag in time, which is easier to compare with a deadline.

## Backlog arithmetic

When arrivals exceed completions, the backlog grows by the difference. When completions exceed arrivals, it shrinks by that difference.

Suppose workers finish 100 messages/s and 120/s arrive for 600 s. The backlog grows by 20/s, reaching 20 × 600 = 12,000. A new message at the back waits 12,000 / 100 = 120 s. Then arrivals fall to 60/s, so the backlog drains at 100 − 60 = 40/s, and 12,000 / 40 = 300 s clears it.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/async-work/backlog-chart.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/async-work/backlog-chart.svg" width="960" height="540" loading="lazy" alt="A line chart of backlog over 900 seconds: it rises to 12,000 by 600 seconds, then falls to zero by 900 seconds. The numbers are illustrative." />
  </a>
  <figcaption>Illustrative numbers. The queue does not recover when load dips unless completions exceed arrivals by enough, for long enough.</figcaption>
</figure>

If arrivals stay above capacity, the backlog never drains. Retries count as arrivals, so a failing downstream can push demand up exactly when completions drop (see [Retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/)).

## When producers outpace consumers

There are three options: drop messages, buffer them, or apply backpressure to the producer.[^ddia2]

| Option | Behavior | Risk |
|---|---|---|
| **Drop** | Discard some work | Lost work; fine only if the work is disposable |
| **Buffer** | Queue it | Growing delay and storage; a bounded buffer eventually overflows or expires |
| **Backpressure** | Slow or block the producer | Callers see delay or errors and must handle them |

A queue is a buffer, and buffers are finite. Plan what happens at the limit:

- **Retention can drop work.** A log removes old segments. A consumer that falls further behind than the retention period misses records.[^ddia3] Alert on lag well before that point.
- **Cap the producer side.** A service can bound its in-memory queue and reject new work, for example with `429` or `503` and a `Retry-After` header, as described in [Errors and retry contracts](/system/learn/errors-and-retry-contracts/). Callers then decide whether to wait or give up, instead of a queue silently growing.
- **Use broker flow control.** RabbitMQ's bounded prefetch stops delivery while unacknowledged messages are outstanding, whereas auto-ack removes that limit.[^rabbit] Kafka consumers pull records and can fall behind and later catch up.[^kafka]
- **Respect the downstream limit.** Adding consumers helps only until the shared resource or the partition count is the bottleneck, as in [Workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/). During catch-up, a fast drain can overload the dependency that caused the backlog, so rate-limit it.

Batching also affects delay. Larger producer batches raise throughput and add waiting time before messages are sent.[^xu]

What to alert on: age of the oldest message above the target, depth growing for several consecutive intervals, and consumers that have stopped committing.

<details class="knowledge-check">
<summary>Knowledge check: workers finish 50 jobs/s. For 10 minutes, 80 jobs/s arrive, then arrivals drop to 30/s. How big is the backlog at the end of the peak, and how long does it take to clear?</summary>

During the peak, the backlog grows by 80 − 50 = 30/s for 600 s, so 18,000 jobs. After that it drains at 50 − 30 = 20/s, so 18,000 / 20 = 900 s, or 15 minutes. The newest job at the peak waits 18,000 / 50 = 360 s.

</details>

**Takeaway:** judge a backlog by the age of its oldest message and by whether it is growing, not by depth alone. Backlog changes at arrivals minus completions. When producers outpace consumers, choose deliberately among dropping, buffering, and backpressure, and alert before retention or memory runs out.

## References

[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Stream Processing," printed p. 499 (PDF p. 523). A log is effectively a bounded buffer; consumer lag can be monitored; a slow consumer affects only itself because other consumers keep reading.
[^ddia2]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 489 (PDF p. 513). If producers send faster than consumers can process, the system can drop messages, buffer them in a queue, or apply backpressure.
[^ddia3]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 498 (PDF p. 522). Consumers record offsets and resume from them; the broker deletes old segments, so a consumer that is too slow can miss messages.
[^rabbit]: RabbitMQ, ["Consumer Acknowledgements and Publisher Confirms"](https://www.rabbitmq.com/docs/confirms), "Channel Prefetch Setting (QoS)" and acknowledgement-mode sections. RabbitMQ stops delivering on a channel when the prefetch count of unacknowledged deliveries is reached; automatic acknowledgement has no such limit, so consumers can accumulate an in-memory backlog.
[^kafka]: Apache Kafka documentation, "Design," pull-based consumption (read from the apache/kafka repository documentation source, trunk). Consumers pull from brokers at their own rate, so one that falls behind can catch up later.
[^xu]: Alex Xu and Sahn Lam, System Design Interview, Volume 2, ch. 4, printed p. 103 (PDF p. 110; scanned page read by OCR). Producer batching trades throughput against latency.
