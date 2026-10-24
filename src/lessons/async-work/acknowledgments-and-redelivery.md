---
title: "Acknowledgments and redelivery"
subtitle: "An acknowledgment tells the broker to stop tracking a message. It does not prove the work happened, or that it happened once."
description: "Compare acknowledging before and after the work, follow a crash through each gap, and see why timeouts, lost acknowledgments, and consumer rebalancing make duplicates and reordering normal in at-least-once delivery."
readingTime: "7 min"
---

A worker receives `send_receipt(order 8841)`, emails the customer, and crashes before acknowledging. The broker has no way to see the email.

## An ack is the consumer's claim, recorded by the broker

An **acknowledgment** (ack) is a message from the consumer to the broker meaning "stop tracking this delivery". Until it arrives, the broker keeps the message and may deliver it again. The broker cannot see what the consumer did with it, so ack timing is the consumer's choice, and it decides which failure you get.[^vit]

- **Ack after the work.** A crash before the ack triggers redelivery. The message is never lost, but the work may run twice. This is at-least-once.
- **Ack before the work.** A crash after the ack means the message is gone and the work never ran. This is at-most-once.

Kafka states the same trade with offsets: process then commit the offset gives at-least-once, and commit then process gives at-most-once.[^kafka] RabbitMQ's automatic acknowledgement mode treats a message as delivered once it is written to the socket, and its documentation calls this unsafe, since the message is lost if the connection closes first.[^rabbit]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/async-work/crash-windows.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/async-work/crash-windows.svg" width="960" height="540" loading="lazy" alt="Two rows of steps. Acknowledging after the work: a crash before the work gives redelivery and one run, a crash between work and ack gives redelivery and two runs. Acknowledging before the work: a crash between ack and work loses the message." />
  </a>
  <figcaption>A crash in each gap leads to redelivery, a duplicate, or loss, depending on where the ack sits.</figcaption>
</figure>

| Crash point | Ack after work | Ack before work |
|---|---|---|
| After receive, before anything else | Redelivered; work runs once | Redelivered; work runs once |
| Between ack and work | Not applicable | Message lost; work never runs |
| Between work and ack | Redelivered; work runs **twice** | Not applicable |

Notice that the email is outside the broker. Acknowledging does not commit it, and committing the email does not acknowledge the message.

## Redelivery has more triggers than a crash

The broker re-offers a message whenever it stops expecting an ack, and it cannot tell why:

- **Lost ack.** The work finished and the ack was dropped or the connection closed first. A redelivered message may go to a different consumer, and acknowledging safely would need atomic commit across the effect and the ack, or an idempotent effect.[^ddia]
- **Timeout while the first worker is still running.** SQS hides a received message for the visibility timeout. If the worker is slow, the message reappears and a second worker can start. The first is not cancelled, and the documentation gives no absolute guarantee against duplicates within the window.[^sqs]
- **Connection or channel loss.** RabbitMQ requeues every unacknowledged delivery when its channel or connection closes, sets a `redelivered` flag, and tells consumers to be idempotent. It also takes time to notice a dead client.[^rabbit]

Redelivery also breaks order. When messages are load-balanced across consumers and one is redelivered, it can be processed after later messages.[^ddia] If order matters, use ordered partitions or order-aware application state, not queue position.

## Receipt is not commit

Keep three events apart:

1. **Delivery.** The broker sent the message.
2. **Business commit.** The consumer's effect is durable in its own system.
3. **Ack.** The broker was told to stop tracking.

No ordering of these gives exactly-once across two systems. The only fix is in the consumer: make a second run harmless. The next lessons cover limiting redelivery loops ([Retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/)) and making the effect idempotent ([Idempotent consumers](/system/learn/idempotent-consumers/)). For a database effect you can also record the processed offset inside the same transaction as the effect.[^ddia]

For long jobs, extend the lease (SQS `ChangeMessageVisibility`, or a timeout set above the worst case) rather than letting the clock expire during healthy work.

<details class="knowledge-check">
<summary>Knowledge check: a consumer commits its Kafka offset first, then updates its database, and the process dies between the two. What happens on restart, and why is moving the commit after the update safer for this message?</summary>

The group resumes after the committed offset, so the database update for that record never happens: the message is lost to this consumer. Committing after the update turns that failure into a possible duplicate instead, where the update ran but the offset did not advance. A duplicate can be made harmless with idempotence; a lost update cannot be recovered.

</details>

**Takeaway:** an ack ends the broker's tracking, and it says nothing about your effect. Ack after the work for at-least-once, accept that crashes, lost acks, and timeouts cause duplicates and reordering, and make the consumer safe to run again.

## References

[^vit]: Vitillo, Understanding Distributed Systems, version 1.0.4 (February 2021), printed p. 123 (PDF p. 125). A queue with a visibility timeout is at-least-once; deleting before processing can lose a message, deleting after processing can duplicate it; exactly-once delivery is not available, and idempotent messages simulate it.
[^kafka]: Apache Kafka documentation, "Design," "Message Delivery Semantics" (read from the apache/kafka repository documentation source, trunk). A consumer that processes and then commits its position gives at-least-once; committing first and then processing gives at-most-once.
[^rabbit]: RabbitMQ, ["Consumer Acknowledgements and Publisher Confirms"](https://www.rabbitmq.com/docs/confirms), "Consumer Acknowledgement Modes and Data Safety Considerations" and "When Consumers Fail or Lose Connection: Automatic Requeueing." Automatic acknowledgement considers a message delivered once written to the socket and "should be considered unsafe"; unacknowledged deliveries are requeued when the channel or connection closes; consumers must handle redeliveries and be idempotent; a message can go to a different consumer; detecting an unavailable client takes time.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 494 and 527-528 (PDF pp. 518 and 551-552). An unacknowledged message is redelivered to another consumer, an acknowledgment can be lost, safe handling needs atomic commit or idempotence, and load balancing with redelivery reorders messages; exactly-once inside a stream framework does not cover external effects such as email, and storing the offset with the written value is a way to make a database write idempotent under stated assumptions.
[^sqs]: Amazon SQS Developer Guide, ["Amazon SQS visibility timeout"](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/sqs-visibility-timeout.html), "Handling failures" and "Understanding visibility timeout in standard and FIFO queues." A message not deleted before the timeout becomes visible again and can be received by the same or another consumer; no absolute guarantee against more than one delivery within the window; the timeout can be extended with `ChangeMessageVisibility`. That the first worker keeps running is a consequence, not a quoted statement.
