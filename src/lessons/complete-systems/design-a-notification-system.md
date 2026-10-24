---
title: "Design a notification system"
subtitle: "Record the intent in the same commit as the business change, then deliver conditionally through states that never claim more than the provider told you."
description: "A bounded notification system: an atomic notification row as outbox, conditional delivery with preference and expiry checks at send time, provider idempotency and unknown outcomes, and ordered states that stop short of claiming delivery."
readingTime: "12 min"
---

"Send an email when the order ships" sounds like one function call. It is really two separate promises: if the order shipped, a notification must not be forgotten, and if the user has since opted out, it must not be sent. Those promises are kept by different mechanisms in different places.

## Scope and invariants

Assume push and email, and two kinds of message: transactional ("your order shipped") and marketing, which respects an opt-in. The numbers are illustrative: tens of thousands of notifications per hour with brief spikes after a sale.

1. **No lost intent.** A notification row exists if and only if the specific business transition committed, and one transition creates one intent.
2. **At most one row** per `(event, user, channel)`, so retried producers cannot create duplicates of the intent.
3. **Conditional delivery.** Before a send, the system re-checks the user's current preference and the message's expiry.
4. **Honest states.** A row's state records what we know. "Provider accepted" is not "delivered."
5. **Bounded retries,** with a place for failures to be investigated.

The reference design adds practical parts to this: a notification log for persistence and retry, separate queues per channel, and rate limiting toward providers.[^xu1-notify] Separately, it says exactly-once delivery is not achievable, so a receiver dedupes by event ID.[^xu1-notify]

## Minimal topology

The business service writes to its database. A dispatcher moves pending rows to a queue per channel. Send workers read the queue, check the user's preference, and call the push or email provider. The notification table is the authority for "what did we intend, and what do we know happened." The queue is transport.

```sql
CREATE TABLE notifications (
  id                  uuid PRIMARY KEY,
  event_id            text   NOT NULL,           -- stable, e.g. 'order:481:shipped'
  payload_hash        text   NOT NULL,           -- fingerprint of the intended message
  user_id             bigint NOT NULL,
  channel             text   NOT NULL,           -- 'push' or 'email'
  kind                text   NOT NULL,           -- 'transactional' or 'marketing'
  state               text   NOT NULL DEFAULT 'pending',
  attempts            int    NOT NULL DEFAULT 0,
  claim_gen           int    NOT NULL DEFAULT 0, -- increases on every claim
  lease_until         timestamptz,
  next_attempt_at     timestamptz NOT NULL DEFAULT now(),
  expires_at          timestamptz NOT NULL,
  provider_message_id text,
  UNIQUE (event_id, user_id, channel)
);
```

## Atomic intent: the table is the outbox

If the order service updates its row and then publishes to a queue, a crash between the two loses the notification. If it publishes first and the database commit fails, users get a message about something that did not happen. This is the dual-write problem, and the fix is in [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/): write the intent in the same transaction as the business change.

An unconditional `UPDATE` followed by an `INSERT` is not enough. If the order was already shipped, or does not exist, the `UPDATE` changes zero rows and the `INSERT` would still create an intent for a change that never happened. So the insert is gated on the update having really changed a row, using the same data-modifying `WITH` pattern as in [Idempotent consumers](/system/learn/idempotent-consumers/):

```sql
BEGIN;
WITH changed AS (
  UPDATE orders SET status = 'shipped'
   WHERE id = :order AND status = 'packed'
  RETURNING id
), intent AS (
  INSERT INTO notifications (id, event_id, payload_hash, user_id, channel, kind, expires_at)
  SELECT :nid, :event, :hash, :user, 'push', 'transactional', now() + interval '1 day'
    FROM changed
  ON CONFLICT (event_id, user_id, channel) DO NOTHING
  RETURNING id
)
SELECT (SELECT count(*) FROM changed) AS order_changed,
       (SELECT count(*) FROM intent)  AS intent_created;
-- the transaction stays open: the application decides how it ends
```

```text
-- application control flow (pseudocode)
(order_changed, intent_created) = result of the statement above
if order_changed = 1 and intent_created = 1:  COMMIT              -- first run
elif order_changed = 0:
    stored = SELECT payload_hash FROM notifications
             WHERE event_id = :event AND user_id = :user AND channel = 'push'
    if stored exists and stored = :hash:      COMMIT              -- duplicate producer, nothing changed
    elif no such order (or wrong prior state): ROLLBACK; report an error
    else (same event, different payload):     ROLLBACK; alert
else:                                          -- order changed, intent conflicted
    ROLLBACK; alert                            -- the event ID was already used
```

`(1, 1)` is a real transition with a new intent. `(0, 0)` means no transition happened in this transaction: either an earlier run did it (a matching stored intent, so a harmless duplicate), or the order is missing or in the wrong state (an error). The case `(1, 0)` means the order changed but the intent already existed under that event ID, so something reused an ID, and committing would leave an order change without its own intent. The stable event ID plus the payload fingerprint is what separates a retry from a different message sharing an ID. The unique constraint makes a retried producer harmless: the second insert reports a conflict instead of creating a second intent.[^pg-insert] A relay or dispatcher later finds eligible rows and enqueues them.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-core-notification-intent-and-states.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-core-notification-intent-and-states.svg" width="960" height="540" loading="lazy" alt="Path from a business transaction that writes the state change and a notification row, to a dispatcher that claims with a lease and sweeps stale rows, a channel queue, a send worker that re-checks preference and expiry, and a provider. Below are ordered row states: pending, sending with a lease and claim generation, provider accepted, with branches to suppressed or expired, to unknown, which is retried within a budget and then becomes needs review, or to failed for a definite rejection. A box notes that accepted is not delivered, that a crashed worker's lease expires and a sweeper re-offers the row, that completion must match the claim generation, and that an opt-out does not stop a message already admitted." />
  </a>
  <figcaption>Figure 1. The intent is written once, atomically. Everything after the first commit is conditional and may be retried; the row records only what the system knows.</figcaption>
</figure>

## Conditional delivery

Delivery happens later, and the world changes in the meantime. A claim must expire, otherwise a worker that crashes after claiming leaves the row stuck forever. The send worker does these steps for each message:

1. **Claim with a lease.**

   ```sql
   UPDATE notifications
      SET state = 'sending', attempts = attempts + 1,
          claim_gen = claim_gen + 1, lease_until = now() + interval '2 minutes'
    WHERE id = :nid
      AND ( (state IN ('pending', 'unknown') AND next_attempt_at <= now()
             AND attempts < :max_attempts)
         OR (state = 'sending' AND lease_until < now()
             AND attempts < :max_attempts) )
   RETURNING claim_gen;
   ```

   The attempt limit is enforced here, before any send: a row at the limit cannot be claimed. A row comes back with `claim_gen`, which this attempt must present when it finishes. Zero rows is not one answer. If the row is already terminal (`provider_accepted`, `suppressed`, `expired`, `failed`, `needs_review`), acknowledge the queue message: it is a redelivery. If the row is `sending` with a live lease, or `unknown` but not yet due, leave the message to be redelivered later instead of removing the only queue copy. A separate **sweeper** (the dispatcher can do this) periodically re-offers rows that are due: `pending`, `unknown` past `next_attempt_at`, or `sending` past `lease_until`, in each case only below the limit. The sweeper is what recovers the row even when a duplicate's acknowledgment already removed the queue copy. The same sweeper closes rows that ran out of attempts:

   ```sql
   UPDATE notifications SET state = 'needs_review'
    WHERE attempts >= :max_attempts
      AND ( state = 'unknown' OR (state = 'sending' AND lease_until < now()) )
   RETURNING id;
   ```

   The `RETURNING` is informational; nothing depends on it. `needs_review` means the provider outcome is still unknown after the budget. It is terminal for automatic retry: it is acknowledged like the other finished states and never claimed or swept again. It is not ignored, though. The `needs_review` rows are themselves the durable manual review queue, because the state change is the only write and a crash after it loses nothing. A review poller or dashboard simply queries `WHERE state = 'needs_review'`, so the next run re-discovers every such row. A definite provider rejection stays `failed`. See [Scheduling and work claims](/system/learn/scheduling-and-work-claims/).
2. **Check expiry.** If `expires_at` has passed, finish as `expired` and stop. "Your driver arrives in 5 minutes" is useless an hour later.
3. **Check preference.** Read the user's current opt-in for this kind and channel from the authoritative source. If it is off, finish as `suppressed` and stop. The reference design likewise checks opt-in settings before sending.[^xu1-notify]
4. **Call the provider,** with a request key derived from the notification ID if the provider supports one.
5. **Record the result, guarded.**

   ```sql
   UPDATE notifications
      SET state = :result, provider_message_id = :pid, next_attempt_at = :retry_at
    WHERE id = :nid AND claim_gen = :gen
      AND ( state = 'sending'
         OR (state = 'needs_review' AND :result IN ('provider_accepted', 'failed')) );
   ```

   `:result` is `provider_accepted` on acceptance (with the provider's message ID), `failed` on a permanent rejection such as an invalid device token, or `unknown` on a timeout. The guard matters: a worker that paused past its lease and wakes later still carries an old `claim_gen`, so its late `unknown` cannot overwrite a newer attempt's `provider_accepted`, and a finished row is never reopened. The one deliberate exception is `needs_review`: the sweeper does not change `claim_gen`, so the attempt that was in flight when the row was closed may still report a definite outcome, and the predicate above lets only `provider_accepted` or `failed` replace `needs_review`. A late `unknown` changes zero rows, so the row stays in the review queue. A definite result moves the row out of `needs_review`, so the review query stops returning it.

The generation check protects our row, not the provider. Our database cannot fence an external send: the old worker may already have made the call, so a duplicate message is still possible, and the stable request key plus a provider that honors it is the only protection. Design as if duplicates can happen.

### Revocation has a floor

Suppose the worker's preference check runs at 09:59:59, the user opts out at 10:00:00, and the worker's provider call goes out at 10:00:01. The message was admitted by a check that was true when it ran. Checking right before the call shrinks the gap, and a short lease and fast sending keep it small, but nothing closes it: the call sits outside our database, and an already admitted message can start its provider call after the opt-out. So the honest contract is narrower than "not yet handed to the provider": *a message not yet admitted at its serialized preference check will not be sent after the opt-out; a message already admitted can still reach the provider afterward.* To make "admitted" precise, perform the preference check in the same transaction that takes the claim, or immediately before the call, and record the check time. If you cache preferences, the cache lifetime adds to the window. For consent that has legal weight, the exact rule is a requirement to confirm with the people who own it, not something this design can settle.

## Provider outcomes are uncertain

The provider is a remote system, so the usual unknown-outcome problem applies; see [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

- **Accepted is not delivered.** Firebase Cloud Messaging's documentation says that receiving a message ID means the message was accepted for delivery, not that it reached the device. It may be stored while a device is offline or dozing, and by default is kept for up to four weeks unless a time-to-live is set.[^fcm] So for a time-sensitive push, set a short lifetime; and when a newer message replaces an older one, use the provider's collapse mechanism if it has one. FCM documents a collapse key for this, but a collapse key replaces a waiting message with a newer one; it is not deduplication of retries and not an idempotency key.[^fcm] The FCM page read for this lesson documents lifespan and collapse, not request idempotency, so this design makes no claim that FCM deduplicates a repeated send.
- **Timeout means unknown.** If the call times out, the provider may have accepted the message. A retry with the same request key is safe only if the provider honors that key. For providers that do not publish idempotency behavior, assume a retry can produce a duplicate. That is an assumption of this design, not a documented provider fact.
- **Choose the failure per kind.** For a password-reset message, a possible duplicate is better than silence, so allow a generous attempt budget. For a marketing push, a skipped message is cheaper than a repeated one, so give it a budget of one or two attempts. Either way the end is the same explicit state: when the budget is spent and the provider outcome is still unknown, the row becomes `needs_review`, not `failed`, because we do not know that it failed.
- **Queue redelivery.** Message queues commonly deliver at least once; Amazon SQS standard queues say outright that a message can be received again and tell applications to be idempotent.[^sqs] The conditional claim handles the finished case: a redelivered message for a row that has already finished (`provider_accepted`, `suppressed`, `expired`, `failed`, or `needs_review`) matches nothing and is acknowledged without a send. It must not silently swallow a row that is merely in progress, which is why the lease and the sweeper exist. See [Idempotent consumers](/system/learn/idempotent-consumers/) and [Acknowledgments and redelivery](/system/learn/acknowledgments-and-redelivery/).

The most a system can do about delivery is the end-to-end form of the same argument: retries make duplicate arrival possible, so correctness comes from identity (the notification ID) and idempotent handling, not from the transport promising once.[^ddia-eo]

## Worked trace

1. Order 481 ships. The order service runs the gated statement: the order was `packed`, so `(1, 1)` comes back, and it commits `status = 'shipped'` with a `pending` push notification. A retried producer would get `(0, 0)` and a matching stored fingerprint, and commit nothing new.
2. The dispatcher enqueues it to the push queue. A worker claims it (`sending`, attempt 1, `claim_gen = 1`, a 2-minute lease), finds it unexpired and the user opted in, and calls the provider.
3. The provider call times out. The worker records `unknown` with `WHERE claim_gen = 1 AND state = 'sending'`, and sets `next_attempt_at` a little later.
4. A second worker claims it (attempt 2, `claim_gen = 2`) and sends again with the same request key. If the provider honors the key, it replays the first outcome and the row becomes `provider_accepted`. If not, the user may get two pushes. The design accepts that, because the alternative for a transactional message is possibly none.
5. Failure variant: a worker claims a message and crashes. The row stays `sending`. A duplicate queue copy finds a live lease and is left for later. After the lease expires, the sweeper re-offers the row and a new worker claims it with `claim_gen = 2`. If the first worker was only paused and wakes up, its guarded update with `claim_gen = 1` changes zero rows and cannot overwrite the newer result; its provider call may still have gone out, which is the duplicate the design accepts.
6. Meanwhile the user turns off push. A later marketing notification to the same user is `suppressed` at step 3 and never reaches the provider. A message that had already passed the check before the opt-out can still be sent.
7. After the attempt budget, the sweeper moves a row whose provider outcome is still `unknown` to `needs_review`, which is the review queue a person works from; a definitely `failed` row stays `failed` and goes to a dead-letter path for investigation. See [Retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/).

## Alternatives and tradeoffs

- **Send directly from the request path.** Simple, but a slow provider slows the order and a failed send has nowhere to be retried from.
- **Publish to a queue, no table.** Fewer moving parts, but the dual write loses or invents notifications and you cannot answer "what happened to this message?"
- **Per-user ordering.** Queues do not give you a global order across messages. If order matters (for example, "shipped" before "delivered"), carry a sequence number and collapse or skip older messages rather than relying on arrival order.
- **Fan-out.** One event to a million users is a different shape; see [Fanout and delivery state](/system/learn/fanout-and-delivery-state/).

<details class="knowledge-check">
<summary>A user opts out of marketing pushes at 10:00:00. Which messages can still arrive, and why can't the system promise otherwise?</summary>

Messages that a worker had already admitted at its preference check before the opt-out, even if the provider call starts after 10:00:00, and any the provider stored for later delivery. The send worker re-checks preference right before the call, which shrinks the window, but the provider call is outside the system's database, so the check and the call cannot be one atomic step. The promise can only be that a message not yet admitted at its check will not be sent.

</details>

**Takeaway:** write the notification intent in the same transaction as the real state transition, make delivery conditional on current preference and expiry through a leased, generation-guarded claim with a sweeper, and record states that say only what the provider told you: accepted, failed, or unknown, and `needs_review` when unknown outlasts the attempt budget, never "delivered" by assumption.

## References

[^xu1-notify]: Alex Xu, *System Design Interview: An Insider's Guide*, 2nd ed., ch. 10, "Design A Notification System," user-supplied PDF pp. 151–165 (no printed folios). Separate queues per channel and the notification log (PDF p. 159), exactly-once not achievable and dedupe by event ID (PDF p. 160), opt-in checks before sending, rate limiting toward providers, and retry (PDF p. 161). The book's scale numbers are its own and are not used here.
[^pg-insert]: PostgreSQL documentation, ["INSERT,"](https://www.postgresql.org/docs/current/sql-insert.html) `ON CONFLICT` clause, retrieved 2026-10-23. `ON CONFLICT DO NOTHING` skips the row when an arbiter unique index or constraint would be violated.
[^fcm]: Firebase, ["Setting the lifespan of a message,"](https://firebase.google.com/docs/cloud-messaging/customize-messages/setting-message-lifespan) Firebase Cloud Messaging documentation, retrieved 2026-10-23. A returned message ID means accepted for delivery, not delivered; a collapse key replaces an older waiting message with the same key; the default storage period is four weeks unless a `ttl` is set. This documents FCM only; other providers must be checked separately.
[^sqs]: Amazon Web Services, ["Amazon SQS at-least-once delivery,"](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/standard-queues-at-least-once-delivery.html) Amazon SQS Developer Guide, retrieved 2026-10-23. A message copy may be received again, so applications should be idempotent.
[^ddia-eo]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 12, atomic commit, idempotence, and the limits of exactly-once claims, printed pp. 527–528 (PDF pp. 551–552; PDF = printed + 24).
