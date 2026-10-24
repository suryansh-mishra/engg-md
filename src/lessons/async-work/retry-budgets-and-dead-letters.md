---
title: "Retry budgets and dead letters"
subtitle: "Retry what might succeed, stop after a limit, and park the rest where someone must deal with it."
description: "Classify failures, set attempt and time limits with capped exponential backoff and jitter, and treat a dead-letter queue as an unresolved failure with an owner, not as completed work. Retries still do not give exactly-once effects."
readingTime: "7 min"
---

A price-sync job pushes 40,000 rows to a partner API. One row has a malformed SKU, and the partner rejects it every time. Retrying forever stalls the queue, and dropping it silently loses a price update.

## Decide what is worth retrying

A failure falls into one of three groups, and the group decides what to do.

- **Transient:** a timeout, a connection reset, or a `503`. A later attempt can succeed.
- **Permanent:** a validation error or an unknown account. Repeating the same message cannot change the answer.
- **Not yours to retry:** authorization failures, and calls that timed out and are not idempotent. An unknown outcome on a payment call, for example, can mean the charge happened, so a blind retry may charge twice.[^vit]

The malformed SKU is permanent. A message that fails every time is a **poison message**, and retrying it repeatedly wastes capacity and can block the messages behind it.[^ddia]

## Give retries a budget

A **retry budget** is the limit on how much extra work failures may create: a maximum number of attempts, a maximum elapsed time, or both. Without one, a long outage becomes a growing pile of retry traffic.

Space the attempts out. **Capped exponential backoff** waits `min(cap, base × 2^attempt)`. **Jitter** replaces the wait with a random value up to that ceiling, so many consumers do not retry at the same instant.[^vit] With a base of 1 s and a cap of 60 s, the ceilings for attempts 1 to 7 are 1, 2, 4, 8, 16, 32, and 60 s. Eight attempts therefore wait at most about two minutes in total, plus job time.

Retries also multiply across layers. If three layers each make up to 3 attempts, one failing call at the bottom can be attempted 3 × 3 × 3 = 27 times. Retry in one layer, and give lower layers a smaller budget or none.[^vit] See also [Errors and retry contracts](/system/learn/errors-and-retry-contracts/).

Brokers differ. SQS shows a failed message again after its visibility timeout. RabbitMQ's `requeue` can redeliver immediately, and its documentation warns that such loops cost bandwidth and CPU; count redeliveries and requeue after a delay.[^rabbit] A separate retry queue moves non-urgent work aside so fresh messages keep flowing.[^xu]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/async-work/retry-flow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/async-work/retry-flow.svg" width="960" height="540" loading="lazy" alt="A flowchart: process a message; on success ack; on a transient error with budget left wait with jittered backoff and try again; otherwise move to a dead-letter queue, alert an owner, then redrive or discard." />
  </a>
  <figcaption>The budget decides when retrying stops. The dead-letter queue holds what the budget could not finish.</figcaption>
</figure>

## A dead letter is a failure that still needs an owner

A **dead-letter queue** (DLQ) stores messages the system gave up on. SQS moves a message to the DLQ once it has been received more than the redrive policy's `maxReceiveCount` without being deleted.[^sqs] The DLQ keeps the queue moving and keeps the evidence. It does not complete the work.

Treat the DLQ as operational state:

- **Alert** on depth and age. Any message there is an error, and a person decides whether to fix, reproduce, or drop it.[^ddia]
- **Keep the reason** and attempt count.
- **Set retention** longer than the source queue. In SQS standard queues, expiry counts from the original enqueue time, so a short DLQ retention can delete a message soon after it arrives.[^sqs]
- **Redrive carefully.** A redriven message is a new delivery, and the consumer must be idempotent.
- **Mind order.** SQS advises against a DLQ on a FIFO queue when strict order matters.[^sqs]

A parked price update means the partner still has the old price. Report it as unfinished work.

## Retries do not make effects happen once

Retrying turns lost messages into duplicates. In payment systems, exactly-once behavior is described as at-least-once, from retries, plus at-most-once, from an idempotency check.[^xu] The retry half is the broker's job; the check is the consumer's, and it is the subject of [Idempotent consumers](/system/learn/idempotent-consumers/).

<details class="knowledge-check">
<summary>Knowledge check: a consumer gets a <code>400 invalid SKU</code> response, requeues the message immediately, and has no attempt limit. Name two problems, and say what to do with the message instead.</summary>

The error is permanent, so every retry fails, and an immediate requeue loop burns CPU and network while it may block messages behind it. With no limit, nothing ever surfaces the failure. Dead-letter it after recording the reason, alert an owner, and fix or discard the message by hand. Retry only transient errors, with backoff and a budget.

</details>

**Takeaway:** retry only failures that can succeed, bound them by attempts and time with backoff and jitter, and avoid stacking retries across layers. A message in the dead-letter queue is an unresolved failure that needs an alert, an owner, and an idempotent redrive. It is never counted as success, and retries alone do not give exactly-once effects.

## References

[^vit]: Vitillo, Understanding Distributed Systems, version 1.0.4 (February 2021), printed pp. 171-172 (PDF pp. 173-174). Capped exponential backoff and jitter formulas; retries only make sense for transient failures; authorization errors are not retried; a non-idempotent call that timed out should not simply be retried (payment example); retries across a chain of calls amplify load.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 495 (PDF p. 519). A message that always fails and is redelivered forms a loop; a dead-letter queue needs monitoring, any message in it is an error, and an operator can drop it, fix it, or reproduce it.
[^rabbit]: RabbitMQ, ["Consumer Acknowledgements and Publisher Confirms"](https://www.rabbitmq.com/docs/confirms), "Negative Acknowledgement and Requeuing of Deliveries." A requeue/redelivery loop can be costly in bandwidth and CPU, and consumers can track redeliveries and reject for good or schedule requeueing after a delay; with `requeue` false the message is dead-lettered if a dead letter exchange is configured, otherwise discarded.
[^xu]: Alex Xu and Sahn Lam, System Design Interview, Volume 2, ch. 11, "Payment System," printed pp. 330-332 (PDF pp. 331-333; scanned pages read by OCR). Retryable failures go to a retry queue, non-retryable failures are stored, messages exceeding a retry threshold go to a dead letter queue for investigation; exactly-once is at-least-once (retry) plus at-most-once (idempotency check); retry strategies include exponential backoff.
[^sqs]: Amazon SQS Developer Guide, ["Using dead-letter queues in Amazon SQS"](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/sqs-dead-letter-queues.html). `maxReceiveCount` in the redrive policy is the number of times a message can be received before it moves to the DLQ; for standard queues expiry is based on the original enqueue timestamp, so DLQ retention should exceed the source queue's; do not use a DLQ with a FIFO queue where exact order must be preserved; redrive moves messages back.
