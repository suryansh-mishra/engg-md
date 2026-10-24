---
title: "Workers and bounded concurrency"
subtitle: "More workers help only until some resource runs out, so set the limit on purpose."
description: "Size a worker pool from job duration and the tightest shared resource, bound how much work each worker holds at once, and see how partitions, prefetch, and visibility timeouts limit parallelism."
readingTime: "7 min"
---

An export queue has a backlog, so someone raises the worker count from 8 to 200. The database falls over, and the exports get slower. Concurrency needs a ceiling.

## Pick the limit from the resource, not the backlog

A queue lets workers scale separately from the code that enqueues work: when the queue grows, add workers.[^xu] That holds only until a worker needs something finite. Each job might use a database connection, memory, CPU, or a rate-limited partner API. Whichever runs out first sets throughput.

Little's law links the numbers: the average number of jobs in progress equals arrival rate times time in the system (L = λW).[^little] See [Concurrency and capacity](/system/learn/concurrency-and-capacity/).

Take an export job that takes 2 s and holds a database connection for 1.5 s of that time. Workers have 24 slots and the database pool has 12 connections.

- Workers alone could finish 24 / 2 s = 12 jobs/s.
- Connections alone allow 12 / 1.5 s = 8 jobs/s.
- Throughput is 8 jobs/s. Reaching it needs 8 × 2 = 16 workers. The other 8 slots wait for a connection.

With 24 jobs in flight at 8 jobs/s, each job spends about 24 / 8 = 3 s in the system. Extra workers added latency without adding throughput. The same pool arithmetic appears in [Connection pools and database limits](/system/learn/connection-pools-and-database-limits/).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/async-work/worker-limits.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/async-work/worker-limits.svg" width="960" height="540" loading="lazy" alt="A queue feeds 24 worker slots that share 12 database connections. Worker slots could finish 12 jobs per second, connections allow 8, so throughput is 8 jobs per second." />
  </a>
  <figcaption>Throughput is the minimum over the stages. Workers beyond the tightest stage mostly wait.</figcaption>
</figure>

CPU-bound jobs cannot overlap on one core, so their useful pool size tracks the core count. Jobs that mostly wait on I/O can use more workers than cores. Measure which you have.

## Bound what each worker holds

A worker pool limits running jobs. A second limit applies to jobs that were *delivered* but are not yet running, and it matters because broker clocks start at delivery.

- **RabbitMQ prefetch** (`basic.qos`) caps unacknowledged deliveries per channel, and `0` means no limit. Auto-ack or unlimited prefetch lets a consumer take messages faster than it finishes them, which grows memory. The documentation reports 100 to 300 often works well, depending on workload.[^rabbit]
- **SQS visibility timeout** starts when a message is received. A consumer that receives more than it can start soon leaves later messages sitting while their timers run. If the timer expires, the message becomes visible and another consumer can receive it, so the work may happen twice. The documentation says there is no absolute guarantee against duplicates within the window, and it suggests extending the timeout for long tasks.[^sqs]

So keep the in-flight window near the worker count, with a small margin so workers do not idle between messages.

## Logs cap parallelism by partitions

In a log, one consumer group gives each partition to at most one member, so group parallelism cannot exceed the partition count. Ordering holds only inside a partition. A slow message holds up the records behind it on that partition, and a hot key can overload one partition while the others idle.[^ddia][^vit] Kafka's newer *share groups* let several consumers cooperatively consume a partition's records using time-limited per-record locks. Because a partition can then be assigned to multiple consumers, do not assume per-partition processing order there without checking the documentation.[^kafka]

| Limit | What it bounds | What happens past it |
|---|---|---|
| Worker pool size | Jobs running | Queueing inside the process, or memory growth |
| Prefetch / in-flight window | Delivered but unfinished messages | Buffers grow; timers expire on idle messages |
| Downstream connections or quota | Calls to a shared dependency | Timeouts, errors, retry load |
| Partitions (log) | Parallel readers in a group | Extra consumers sit idle |

<details class="knowledge-check">
<summary>Knowledge check: jobs take 0.5 s each and hold a database connection for 0.4 s. The pool has 10 connections, and the queue has a large backlog. Roughly how many jobs per second can the system finish, and how many workers are useful?</summary>

The connections allow 10 / 0.4 s = 25 jobs/s. At 25 jobs/s with 0.5 s per job, about 25 × 0.5 = 12.5, so roughly 13 workers keep the connections busy. Many more workers than that only wait for connections.

</details>

**Takeaway:** bound concurrency by the tightest shared resource, using job time and Little's law, then bound how many unfinished messages each worker holds. Past that, extra workers mostly add waiting. The next lesson, [Acknowledgments and redelivery](/system/learn/acknowledgments-and-redelivery/), covers what happens when a worker holding a message fails.

## References

[^xu]: Alex Xu, System Design Interview: An Insider's Guide, 2nd ed. (PDF p. 25; the copy read has no printed page numbers). A message queue decouples producers and consumers; workers scale independently, with more added when the queue grows.
[^little]: Little's law is derived in this course's [Concurrency and capacity](/system/learn/concurrency-and-capacity/); the arithmetic above applies it to an illustrative job, not a measured system.
[^rabbit]: RabbitMQ, ["Consumer Acknowledgements and Publisher Confirms"](https://www.rabbitmq.com/docs/confirms), "Channel Prefetch Setting (QoS)" and "Consumer Acknowledgement Modes, Prefetch and Throughput." Prefetch limits unacknowledged deliveries per channel; `0` means unlimited; automatic acknowledgement or unlimited prefetch increases memory use; values of 100 to 300 usually offer good throughput, and finding a suitable value is trial and error.
[^sqs]: Amazon SQS Developer Guide, ["Amazon SQS visibility timeout"](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/sqs-visibility-timeout.html). A received message becomes invisible to other consumers for the timeout; if not deleted before it expires it becomes visible again; no absolute guarantee that a message is not delivered more than once within the window; the timeout can be extended with `ChangeMessageVisibility`; in-flight messages are those received but not deleted, with a quota of about 120,000 for standard queues.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 496-497 (PDF pp. 520-521). Consumer-group parallelism is at most the number of partitions; one slow message holds up later messages in its partition (head-of-line blocking).
[^vit]: Vitillo, Understanding Distributed Systems, version 1.0.4 (February 2021), printed p. 122 (PDF p. 124). A partitioned channel with one consumer per sub-channel preserves order within it, and a hot partition can unbalance load.
[^kafka]: Apache Kafka documentation, "Design," section on share groups (read from the apache/kafka repository documentation source, trunk). Share-group consumers can outnumber partitions and cooperatively consume records; records are acquired with a time-limited acquisition lock; delivery attempts are counted. The caution about ordering is inferred from partitions being assignable to multiple consumers; the documentation text read does not state an ordering rule.
