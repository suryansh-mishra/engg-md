---
title: "Task queues and event logs"
subtitle: "A queue hands out work and forgets it; a log keeps records and lets each reader track its own place."
description: "Compare a task queue with an append-only event log by who deletes data, where read position lives, and what replay, ordering, and fan-out cost. Then separate what an accepted publish does and does not promise."
readingTime: "7 min"
---

A shop publishes `order_placed` messages. One consumer renders an invoice PDF for each order. Others update search, score fraud, and feed a report. These are two different jobs, and they want two different structures.

## Two shapes of async storage

A **task queue** holds units of work. A worker receives a message, does the job, and acknowledges it, and the broker then removes it. Position state is kept per message: waiting, in flight, or deleted. Several workers can share one queue, and each message goes to one of them.

A **log** is an append-only sequence. Records get increasing offsets and stay until retention removes them. Reading deletes nothing. A reader's position is a single offset, so two readers can be far apart without affecting each other.[^ddia]

Real products blur the line. Kafka consumer groups load-balance partitions across members, and RabbitMQ and SQS add per-message acknowledgement state. The distinction below describes the data model each is built around.

| Question | Task queue | Event log |
|---|---|---|
| Who removes data? | The broker, after an ack | Retention (time or size) |
| Where is position kept? | Per message | One offset per consumer group and partition |
| Replay old data? | Not after deletion | Yes, within retention |
| Add a second consumer for the same data? | It competes for messages | It reads independently |
| Order | Not guaranteed once messages are redelivered or consumers compete | Within one partition only |
| Parallelism | Add workers | At most one group member per partition |

A slow log reader only hurts itself: it falls behind, and if it falls behind retention, records are gone before it reads them.[^ddia] A slow message in a partition also blocks the records behind it for that consumer.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/async-work/queue-vs-log.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/async-work/queue-vs-log.svg" width="960" height="540" loading="lazy" alt="Left: a producer feeds a queue and two workers each receive a different message, after which it is deleted. Right: an eight-record log where consumer group A will next read offset 5 and group B offset 2, with no record removed by reading." />
  </a>
  <figcaption>A queue tracks the state of each message and deletes it. A log keeps records, and each consumer group keeps one offset.</figcaption>
</figure>

For the shop, invoice rendering fits a queue: one job, one worker, done. Search, fraud, and reports fit a log: each needs every order and each runs at its own speed. Many systems use both, with a log as the record and a queue of derived jobs.

## Where "accepted" stops meaning "done"

A producer's success response is one boundary. It is not durable-to-disk, replicated, consumed, or applied. These are separate events, and each product ties its acknowledgement to a different subset.

- **Kafka.** A producer picks `acks` 0, 1, or all. With `acks=1` the leader has the write, and no follower is waited for. `acks=all` waits for the current in-sync replicas, so a one-replica in-sync set can still lose data unless `min.insync.replicas` forbids the write. Kafka writes into the OS page cache and does not require an fsync per write, so `acks=1` does not promise the record reached stable media.[^kafka] Its durability design relies on replication and on a rejoining replica resynchronizing.
- **RabbitMQ.** A publisher confirm is sent once the queues accepted the message; for persistent messages on durable queues, after persisting to disk. Confirms can be delayed, and a client without them cannot assume delivery.[^rabbit]
- **SQS.** `SendMessage` stores the message redundantly across availability zones before it acknowledges.[^sqs]

Beyond the broker, a consumer receiving a message is a fifth boundary, and the consumer committing its own business effect is a sixth. A producer ack tells you nothing about either. Producer-side batching trades latency for throughput, and the ack level trades latency for durability.[^xu]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/async-work/delivery-boundaries.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/async-work/delivery-boundaries.svg" width="960" height="540" loading="lazy" alt="A chain of boundaries: producer ack, local flush, replication, consumer receipt, business commit, with a note on what each does not show and that Kafka acks=1 does not promise a flush to stable media." />
  </a>
  <figcaption>A signal at one boundary says nothing about the ones after it.</figcaption>
</figure>

A producer that never gets an ack cannot tell whether the message was stored, which is the unknown-outcome problem from [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/). Publishing it again can create a duplicate unless the system suppresses repeats.

<details class="knowledge-check">
<summary>Knowledge check: a producer sends an order event with Kafka <code>acks=1</code> and receives success. The leader's machine then loses power. Can you say the event is on disk or on another broker?</summary>

No. `acks=1` means the leader accepted the write. Kafka does not promise the record was flushed to stable media or copied to followers at that point, so a leader failure can lose it. `acks=all` with a suitable `min.insync.replicas` closes the replication gap, and it still does not show that any consumer has processed the event.

</details>

**Takeaway:** a queue deletes work after acknowledgement, while a log keeps records and gives each reader its own offset. In both, a producer ack, a disk flush, replication, consumer receipt, and a business commit are separate boundaries. Check which one each product's setting actually gives you.

## References

[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Stream Processing," printed pp. 495-499 (PDF pp. 519-523). Message broker acknowledgements and redelivery; log-based brokers with append-only partitions, offsets, ordering within a partition only, fan-out through independent readers, consumer-group parallelism at most the number of partitions, head-of-line blocking, consumer offsets, retention deleting old segments so a slow consumer can miss messages, and the log as a fixed-size buffer.
[^kafka]: Apache Kafka documentation, "Design" ([kafka.apache.org/documentation/#design](https://kafka.apache.org/documentation/#design)) and "Implementation: Log." The site blocked automated fetching, so the text was read from the documentation Markdown source in the apache/kafka repository (trunk). Writes go to the persistent log "without necessarily flushing to disk," meaning the page cache; flush frequency is configured separately; `acks` of 0, 1, or all; `acks=all` waits for the current in-sync replicas; the minimum in-sync replica setting applies only with `acks=all`; Kafka does "not want to require the use of fsync on every write for our consistency guarantees." The text may differ from a specific release.
[^rabbit]: RabbitMQ, ["Consumer Acknowledgements and Publisher Confirms"](https://www.rabbitmq.com/docs/confirms), "Publisher Confirms" and "When Will Published Messages Be Confirmed by the Broker?" Confirms are separate from consumer acknowledgements; a client that wrote to a socket cannot assume the message reached the server; no guarantee on how soon a message is confirmed; for persistent messages routed to durable queues the confirm "means persisting to disk," written in batches that can add a few hundred milliseconds; for quorum queues it means a quorum of replicas accepted the message; a node can lose persistent messages written before a flush if confirms are not used.
[^sqs]: Amazon SQS Developer Guide, ["Amazon SQS standard queues"](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/standard-queues.html). SendMessage redundantly stores the message in multiple Availability Zones before acknowledging; standard queues deliver at least once and can deliver out of order.
[^xu]: Alex Xu and Sahn Lam, System Design Interview, Volume 2, ch. 4, "Distributed Message Queue," printed pp. 103 and 115 (PDF pp. 110 and 120; scanned pages read by OCR). Batching trades throughput against latency; `ACK=1` returns once the leader persists the message and the message is lost if the leader fails before followers replicate; `ACK=all` waits for the in-sync replicas. The book's statement that the leader "persists" is read here with the Kafka documentation's caveat about flushing.
