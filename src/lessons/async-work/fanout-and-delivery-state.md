---
title: "Fanout and delivery state"
subtitle: "One event becomes many deliveries, and each delivery needs its own state, retries, and end condition."
description: "Fan one event out to independent consumers and to individual recipients, record each delivery as its own row, and treat provider acceptance and dead deliveries honestly."
readingTime: "8 min"
---

A product's price drops. The search index must update, and 40,000 users who watch the product should get a push notification or an email. One event, many separate outcomes.

## Two kinds of fan-out

**Fan-out across consumers.** Several independent consumers each need every event. In a log, this comes cheaply: consumers read the log independently, and reading does not delete the message.[^log] With Kafka consumer groups, a message goes to one consumer in each group, so two groups subscribed to the same topic each see every message.[^ddia] Each group has its own offsets and its own lag, so a slow notifier does not hold back the search indexer. See [Task queues and event logs](/system/learn/task-queues-and-event-logs/) and [Queue lag and backpressure](/system/learn/queue-lag-and-backpressure/).

**Fan-out to recipients.** Inside the notifier, one event expands into many deliveries: one per recipient and channel. Offsets cannot track these. One offset says "this event was read", not "38,100 of 40,000 sends succeeded". The notifier needs state per delivery.

## One row per delivery

```sql
CREATE TABLE deliveries (
  event_id   text NOT NULL,
  recipient  text NOT NULL,
  channel    text NOT NULL,
  state      text NOT NULL DEFAULT 'pending',
  attempts   int  NOT NULL DEFAULT 0,
  PRIMARY KEY (event_id, recipient, channel)
);

INSERT INTO deliveries (event_id, recipient, channel)
SELECT 'evt-77', user_id, 'push'
FROM watchers WHERE product_id = 'p-9' AND user_id > :cursor
ORDER BY user_id LIMIT 1000
ON CONFLICT DO NOTHING;
```

The primary key gives each delivery an identity. If the expansion job crashes and re-reads the event, `ON CONFLICT DO NOTHING` skips rows that already exist,[^pg] so the redo creates no duplicates. Expanding in chunks with a stored cursor lets the job resume instead of holding one huge transaction. This is the same dedup idea as [Idempotent consumers](/system/learn/idempotent-consumers/), applied to the fan-out.

Delivery workers then claim `pending` rows as in [Scheduling and work claims](/system/learn/scheduling-and-work-claims/), call the provider, and record the result, passing the delivery key (`evt-77:user-12:push`) as an idempotency key if the provider supports one.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/async-work/fanout-delivery-state.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/async-work/fanout-delivery-state.svg" width="960" height="540" loading="lazy" alt="Left: one event in a topic read by two independent consumer groups, with the notifier expanding the event in chunks into a deliveries table keyed by event, recipient, and channel. Right: the states of one delivery row, from pending through accepted to delivered or bounced, with failed sends retried and then marked dead when the budget is spent." />
  </a>
  <figcaption>Consumer groups track the event. The deliveries table tracks each recipient. A row ends accepted, delivered, bounced, or dead.</figcaption>
</figure>

## State per delivery

| State | Meaning | Next |
|---|---|---|
| `pending` | Not yet sent, or waiting to retry | Worker claims it |
| `accepted` | The provider took the request | Wait for a report, if the provider gives one |
| `delivered` / `bounced` | The provider reported the final outcome | Terminal |
| `failed` | An attempt failed | Back to `pending` after a delay |
| `dead` | Retry budget spent | A person or rule decides |

Three points follow from this table.

**Accepted is not delivered.** A provider's `200` says it accepted the request. It does not say the phone received the push or the user read the email. Record what you actually learned, and do not display "delivered" without a report that says so.

**Failures are per delivery.** One invalid address must not block the other 39,999. Retry with backoff and a budget for each row, and park exhausted rows as `dead`, as in [Retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/). A dead row is an operational state, not a success. The event is finished when every row is terminal, and the report should say how many ended dead.

**A retry may duplicate a send.** If a worker crashes after the provider accepted but before it wrote `accepted`, the row is retried. Without a provider-side idempotency key, the user can get two notifications. That is a product decision to weigh against missing one.

## Fan-out on write or on read

Creating all 40,000 rows when the event happens is fan-out on write: reads and sends are simple, but the write is large and a popular event creates a burst. The alternative is to resolve recipients when each is served and keep little per-recipient state. The choice follows from how many recipients one event reaches and whether you need per-recipient delivery records. This is a design trade-off, not a rule from the sources.[^design]

<details class="knowledge-check">
<summary>Knowledge check: the expansion job crashes after inserting 12,000 of 40,000 delivery rows, then restarts from the beginning of the event. What prevents duplicate deliveries, and what can still go wrong at the provider?</summary>

The primary key `(event_id, recipient, channel)` with `ON CONFLICT DO NOTHING` makes the re-run skip the existing 12,000 rows and add the rest. The database stops duplicate rows, not duplicate sends: a worker that crashed after the provider accepted a request but before recording it will retry, so the provider call needs an idempotency key or the duplicate must be accepted.

</details>

**Takeaway:** fan out across consumers with independent groups, then track each recipient's delivery as its own row with a unique key, retries, and a terminal state. Provider acceptance is not delivery, and a dead delivery is an unresolved failure.

## References

[^log]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Logs compared to traditional messaging," printed p. 495 (PDF p. 519). The log-based approach supports fan-out because several consumers can independently read the log without affecting one another, and reading does not delete the message.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Load balancing" and "Fan-out," printed p. 489 (PDF p. 513). In fan-out each message is delivered to all consumers; with Kafka consumer groups, two separate groups on the same topic each get every message, one consumer per group.
[^pg]: PostgreSQL documentation, "INSERT," ON CONFLICT clause. `ON CONFLICT DO NOTHING` avoids inserting a row that would violate a unique constraint instead of raising an error. The chunked cursor and key layout are this lesson's example.
[^design]: This comparison of fan-out on write and on read is the lesson's own reasoning, not taken from a cited book page. The statement that provider acceptance differs from delivery is also an inference; check your provider's documentation for what its responses and delivery reports promise.
