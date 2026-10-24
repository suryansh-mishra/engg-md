---
title: "Backpressure"
description: "Work out why a bounded queue only protects a system when the producer reacts to being refused, using capacity arithmetic and a deterministic simulation of retrying, shedding, and deadline-based admission."
readingTime: "8 min"
---

A queue absorbs a mismatch between arrival and service for a while. Backpressure is what keeps that mismatch from becoming permanent. It is a loop with two parts: a **signal** from the slow stage that says "no more for now", and a **reaction** by the producer that actually sends less. Remove either part and you have a buffer, not backpressure.

## Capacity, headroom, and the signal

Start with arithmetic. Workers *W*, each needing *S* time per job, give an ideal capacity of *W / S* jobs per unit time. Real capacity is lower, because service times vary and workers share a database or a lock. If arrivals stay below capacity, a queue is a smoothing buffer. If they stay above it, the backlog grows by the difference for as long as it lasts, and no buffer size fixes that. Sustained operation therefore needs headroom: load well below the measured capacity. See [queue lag and backpressure](/system/learn/queue-lag-and-backpressure/) for measuring backlog and [concurrency and capacity](/system/learn/concurrency-and-capacity/) for the arithmetic behind *W / S*.

The signal can be implicit or explicit. A full bounded buffer blocks the writer, TCP's advertised window is derived from the receiver's available buffer space, a reactive subscriber requests a number of items, and an overloaded HTTP server can answer 503 with a `Retry-After`.[^deep-backpressure-node] [^deep-backpressure-rfc9293] [^deep-backpressure-rs] [^deep-backpressure-rfc9110] When producers outrun consumers, the choices are to drop work, buffer it, or apply backpressure.[^deep-backpressure-ddia]

## One load, five policies

[backpressure.py](/examples/terms/backpressure.py) is a deterministic tick-based simulation, with no threads and no timing luck. Four workers need 2 ticks per job, so capacity is 2 jobs per tick, while 3 jobs arrive per tick for 100 ticks. A job is *late* if it finishes more than 8 ticks after it arrived. This is a model of queueing, not a benchmark of any broker.

```python
def admit(policy, depth, busy):
    if policy == "unbounded":
        return True
    if policy in ("bounded, retry at once", "bounded, producer sheds"):
        return depth < LIMIT
    # Deadline admission: accept only if the job can finish inside the deadline, counting the
    # batches of WORKERS jobs ahead of it and the workers that are already busy.
    batches = -(-(depth + busy + 1) // WORKERS)
    return batches * SERVICE <= DEADLINE
```

```text
policy                              done  lost attempts max depth max latency  late
unbounded                            300     0      300       100          52   259
bounded, retry at once               300     0     6580         9          52   259
bounded, producer sheds              209    91      300         9           7     0
deadline admission                   212    88      300        12           8     0
admission + 40 already accepted      212   128      300        36          20    24
```

<figure class="lesson-figure">
  <a href="/images/terms/backpressure.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/backpressure.svg" width="960" height="440" loading="lazy" alt="A producer feeds a bounded queue of 10 slots drained by 4 workers with capacity 2 per tick. A dashed signal returns from the full queue to the producer. Three outcomes follow: a reacting producer keeps latency bounded and refuses excess work, a producer that ignores the signal retries thousands of times, and an unbounded queue makes most jobs late." /></a>
  <figcaption>The dashed arrow is the part that is easy to leave out. The numbers come from the simulation, not a real system.</figcaption>
</figure>

Reading the rows:

- **Unbounded** accepts everything, so the backlog reaches 100, the last job waits 52 ticks, and 259 of 300 miss the deadline. Nothing failed, and almost everything is useless.
- **Bounded, retry at once** keeps the queue short, but the producer ignores the refusal and sends again. It makes 6,580 attempts for 300 jobs, and the waiting simply moves to the producers: the same 259 late jobs. A bounded queue is not backpressure by itself.
- **Bounded, producer sheds** is the reaction working. Depth stays under 10, and the worst latency is 7, which equals the limit divided by capacity plus the service time. The price is explicit: 91 jobs are refused, and their callers must handle that.
- **Deadline admission** goes further and refuses a job when the estimate says it would finish late. Everything accepted meets its deadline.

## The case admission cannot fix

The last row starts with 40 jobs already accepted before the limit existed. Admission control now refuses 128 new arrivals, and still 24 of the old jobs finish late, since refusing the new ones cannot make the old ones faster. This is the difference between rejecting at the door and having already promised. A job that was durably accepted, for example enqueued and answered with an acknowledgment, can no longer be refused. It can only be served late, skipped when its deadline has passed, prioritized, or helped by extra capacity. Put the bound before the durable acceptance, and decide what the system does with work it can no longer finish.

Backpressure also has to reach the edge of the system. Each hop with its own bounded queue and no signal upstream just moves the pile one stage back. The caller then needs a retry policy that honors the signal; see [rate limits and load shedding](/system/learn/rate-limits-and-load-shedding/) and [workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/) for the producer and consumer sides.

<details class="knowledge-check">
<summary>8 workers each take 0.5 s per job. 20 jobs per second arrive, the queue holds 50, and a full queue returns an immediate refusal. What is the steady-state outcome, and what would make it worse?</summary>

Capacity is 8 / 0.5 = 16 jobs per second, so about 4 per second, 20% of arrivals, are refused. The worst-case wait for an admitted job is about 50 / 16 ≈ 3.1 s in the queue plus 0.5 s of service. If refused callers retry at once, the refused 4 per second come back and raise the attempts, so retries must back off or be dropped.

</details>

## Takeaway

Backpressure is a signal plus a reaction. Compute capacity as workers over service time, keep load below it with headroom, bound every stage, and decide what a refusal means for the caller before the queue fills. Refuse before you durably accept, because accepted work can no longer be refused.

## References

[^deep-backpressure-node]: Node.js, ["Backpressuring in Streams"](https://nodejs.org/en/learn/modules/backpressuring-in-streams). Supports backpressure as the effect of a buffer filling behind a slow consumer, with Unix pipes and TCP as flow-control examples.
[^deep-backpressure-rfc9293]: W. Eddy, ed., [RFC 9293, "Transmission Control Protocol (TCP)"](https://www.rfc-editor.org/rfc/rfc9293.html), §3.8.6 "Managing the Window." The window the receiver sends is the range of sequence numbers it is prepared to accept, assumed to relate to the buffer space available.
[^deep-backpressure-rs]: Reactive Streams, [specification v1.0.4](https://github.com/reactive-streams/reactive-streams-jvm/blob/v1.0.4/README.md). Supports subscribers signalling demand so that publishers send no more than requested.
[^deep-backpressure-rfc9110]: R. Fielding et al., [RFC 9110, "HTTP Semantics"](https://www.rfc-editor.org/rfc/rfc9110.html), §15.6.4 "503 Service Unavailable" and §10.2.3 "Retry-After." A 503 indicates a temporary overload or maintenance and may carry a suggested wait.
[^deep-backpressure-ddia]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (2026), ch. 12, printed p. 489 (PDF p. 513). If producers send faster than consumers can process, the system can drop messages, buffer them in a queue, or apply backpressure. The simulation numbers and the deadline-admission rule are this page's own model.
