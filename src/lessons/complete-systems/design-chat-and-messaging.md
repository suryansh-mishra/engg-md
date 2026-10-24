---
title: "Design chat and messaging"
subtitle: "A chat message is a row with a per-conversation sequence number, so a dropped socket, a retry, or a second device can never change what happened."
description: "A bounded chat design: a durable acknowledgment that is not a socket acknowledgment, a sender-scoped client message ID for retries, one transactionally allocated sequence per conversation that also orders joins and leaves, reconnecting from a contiguous cursor, expiring presence, and monotonic read cursors with authorization."
readingTime: "11 min"
---

A chat app looks like a WebSocket server. The socket is the fast path, and it is the least important part for correctness. The questions that decide whether users trust the app are smaller: when did "sent" become true, what does a retry do, and how does a phone that was offline for an hour learn exactly what it missed?

## Scope and invariants

Assume 1:1 chats and groups of at most a few hundred members, text only, several devices per user, and history that stays on the server. End-to-end encryption, media, and huge broadcast channels are out of scope. Xu's chat chapter makes a similar cut, with small groups handled by copying to each member's inbox and large groups needing different handling.[^xu1-chat]

Five invariants:

1. **Durable before acknowledged.** The sender sees "sent" only after the message is committed.
2. **At most one message per send.** Retrying the same send, with the same content, returns the same sequence. Reusing a client ID for different content is an error, not a harmless success.
3. **One order with no holes.** Each conversation has one sequence that covers messages, joins, leaves, and control events. Every committed event takes the next number.
4. **Membership is decided inside that order.** A send is accepted only if the sender is a member at its place in the sequence. Reads and pushes check membership again.
5. **A cursor means "everything I may see up to here is stored,"** and it never moves backward.

Presence ("online") is deliberately not an invariant. It is a guess.

| Access | Pattern | Needs |
|---|---|---|
| Send | append one event to one conversation | idempotent, ordered, membership checked under the same lock as the counter |
| Join or leave | append a membership event | same lock, same sequence |
| Live delivery | push to connected members | best effort, may be lost, re-authorized |
| Catch up | events of conversation C after sequence n | indexed range read, authorized |
| Mark read | advance a user's cursor in C | monotonic, one value per user |

## Minimal topology

Clients hold a WebSocket to a gateway. The gateway calls a chat service, which owns a relational database. After a commit, the service tells the gateways holding the other members' sockets, through a small publish channel. That channel carries wake-ups, not truth. A catch-up read repairs a dropped notification, as long as something makes the client run one; a later section covers that.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-connected-chat-ack-and-cursor.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-connected-chat-ack-and-cursor.svg" width="960" height="540" loading="lazy" alt="Sequence between a phone, the chat service with its database, and a laptop. The phone sends message c-91; in one transaction the service locks the conversation, checks for a duplicate and membership, and commits it as sequence 42; the acknowledgment is lost when the link drops; the phone resends c-91 and the service returns sequence 42 without a new row; the laptop reconnects with after-sequence 40 and receives 41 and 42, and its cursor becomes 42." />
  </a>
  <figcaption>Figure 1. The commit makes the message real. A lost acknowledgment leads to a retry that finds the same row, and a reconnect asks for everything after a contiguous cursor.</figcaption>
</figure>

## State and the send transaction

Four tables hold the authority:

- `conversations(id, last_seq, membership_version)`: the counter and a fence for membership changes.
- `events(conversation_id, seq, kind, actor_id, client_msg_id, payload_hash, body, created_at)`, with primary key `(conversation_id, seq)` and a unique key on `(conversation_id, actor_id, client_msg_id)`. `kind` is `message`, `join`, `leave`, or `control`.
- `member_intervals(conversation_id, user_id, from_seq, to_seq)`. A member is current while `to_seq` is null.
- `read_cursors(conversation_id, user_id, read_seq)`.

The client invents `client_msg_id` before the first attempt and reuses it for every retry. The sender comes from the authenticated session, never from the request body. The key is scoped to `(conversation, sender)` so that another user, or the same user elsewhere, cannot collide with it or read its result. The server computes `payload_hash` from the canonical content. The transaction is:

1. **Lock the conversation:** `SELECT last_seq FROM conversations WHERE id = $c FOR UPDATE`. Sends, joins, and leaves all take this lock first, so they run one at a time per conversation.
2. **Look for a duplicate** with this `(conversation, sender, client_msg_id)`. If the stored `payload_hash` matches, return the stored `seq`. If it differs, reject the send: the client reused an ID for different content, and silently returning the old message's success would hide a client bug.
3. **Check membership in a new statement:** is there an open interval for the sender? Under Read Committed, each statement sees data committed before that statement began, and the lock wait ended after any competing leave committed, so a removal that won the lock is visible here.[^pg-iso]
4. **Allocate and insert:** `UPDATE conversations SET last_seq = last_seq + 1 WHERE id = $c RETURNING last_seq`, insert the event with that `seq`, commit, then acknowledge `{client_msg_id, seq}`.

The duplicate check comes before the membership check on purpose. If the sender was removed after the original commit, the retry still gets the truthful answer that the message exists, and it learns nothing it did not already send.

The order of steps 1 and 3 is the point. A two-session test on PostgreSQL 16 shows it. With membership checked first and the counter locked second, a send passed the check, a leave then committed as sequence 2, and the send committed afterwards as sequence 3: a message ordered after the sender was removed.[^pg-iso] With the lock taken first, the same race produced either the send at 2 and the leave at 3, or a "not a member" rejection. Two retries racing now simply queue on the lock, and the second finds the first one's row in step 2; the unique key is the backstop, not the mechanism.

The counter is a row update on purpose. A transaction that updates the row holds a lock until it ends, and a concurrent update waits and then works on the new value, so sequence order equals commit order.[^pg-iso] A database sequence object would be simpler, but PostgreSQL documents that a value taken from a sequence is not returned if the transaction aborts, so sequences leave gaps.[^pg-seq] A reader who treats "I have seen 6" as "I have everything up to 6" could skip a smaller number that commits later; this follows from the documented behavior and is the lesson's inference. The price of the counter row is that one busy conversation serializes its senders. For a few hundred members that is a cost to measure, not a reason to avoid it.

## Joins, leaves, and what a member may see

A join or a leave takes the same lock and the next sequence number, and writes an event, so "was the sender a member when this message was ordered?" has one answer. `membership_version` increases in the same transaction.

The stream a member sees is the events inside their intervals. Two rules keep it gapless from their side:

- **A history floor.** A policy decides where a new member's first visible event is: the join event itself, or an earlier sequence if history is shared. The join response carries `start_after = from_seq - 1`, and the device starts its cursor there. A device that started at 0 and first received sequence 10 would wait forever for 1 to 9.
- **Skip markers.** If a user leaves at 50 and rejoins at 80, events 51 to 79 are not theirs to see. A catch-up read returns an authorized marker "51 to 79 not visible" in place of those events, and the client treats the range as covered.

The leave event is the last event the leaving user receives.

## What an acknowledgment means

A TCP acknowledgment only says the kernel received the bytes. DDIA notes that if a connection drops, the sender cannot tell whether the request was processed, and that deduplication in TCP is per connection, so a reconnect plus retransmit can deliver twice. A response from the application is needed.[^ddia-tcp] The same holds for a WebSocket frame: arriving at the gateway is not durable. The ack that matters comes from step 5. The client keeps a message in a **pending** state with its `client_msg_id` until that ack arrives, shows "sending," and retries with the same ID after any reconnect.

## Reconnect from a cursor

A device keeps one cursor per conversation: the **highest sequence `s` such that every event it may see up to `s` is stored on the device**. It is not the largest sequence it has seen. Suppose the cursor is 40 and the device's own send is acknowledged as 42 while 41, from someone else, never arrived. The device stores 42 but the cursor stays at 40, so the next catch-up asks for everything after 40 and receives 41. Xu's chat chapter syncs each device from its own maximum message ID;[^xu1-chat] a maximum can skip a hole, and a contiguous cursor cannot.

After reconnect the device sends its cursor for each active conversation, and the server returns the events after it, in order, in pages, including skip markers. Live pushes carry `seq`. The client applies a push only if it is the cursor plus one. A larger value means a gap, so it fetches the range, and a smaller or equal value is a duplicate. TCP ordering is therefore not relied on; the sequence is.

Every catch-up read checks the user's intervals again. Pushes are admitted the same way. A gateway keeps a socket subscribed to a conversation with the `membership_version` it saw when it authorized the socket. Each push carries the current version, and if it differs, the gateway re-reads membership before delivering. A removal bumps the version, so the first push after it is not delivered to the removed user's socket.

The boundary is explicit: removal takes effect for reads and pushes that start after it commits. Frames already written to a socket are not recalled. Retroactive revocation would need encryption keys, which this lesson leaves out.

Pushes use bounded queues per connection, because the WebSocket API itself has no backpressure and a slow client can otherwise exhaust memory.[^mdn-ws] A client too far behind is cut off and left to catch up with reads.

## When the last notification is lost

Gap detection runs when a later push arrives. If the notification for the **last** message of a burst is dropped, no later push exposes the gap, and an open, healthy connection can stay behind indefinitely. Two repairs work, and a small system needs only the first:

- **Head check.** Every N seconds the connection reports its cursors, or the server reports each active conversation's `last_seq`, and any difference triggers a catch-up. The worst-case delay is N seconds plus a round trip, and you choose N from the delay you can accept.
- **Reliable wake-ups.** The send transaction also writes an outbox row, which a relay publishes until it succeeds, as in [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/). Duplicate wake-ups are harmless, since each one only triggers a cursor-based read.

## Presence and receipts

Presence is a heartbeat that refreshes an expiring key. Xu's example uses a 5 second heartbeat and a 30 second timeout, and the timeout is an arbitrary choice.[^xu1-chat] No failure detector can be perfect: a missed heartbeat means "probably gone," not "gone."[^vit-fd] Show presence as a hint, and never use it to decide whether to store or deliver a message. Everything is stored; online users are merely faster.

Read receipts use one authoritative cursor per user and conversation, `read_cursors.read_seq`, not one per device. Advance it with a conditional write that names the authenticated user:

`UPDATE read_cursors SET read_seq = GREATEST(read_seq, $s) WHERE conversation_id = $c AND user_id = $me AND $s <= (SELECT last_seq FROM conversations WHERE id = $c) AND EXISTS (open interval for $me)`

A phone reporting 40 after a laptop reported 42 changes nothing. A client cannot claim to have read events that do not exist, or in a conversation it left, or for another user. Reading the counter without its lock is safe because `last_seq` only grows, so a slightly old value can only make the bound stricter. The device cursor from the previous section is a different thing: it lives on each device and says where to resume, while the receipt says what the person has read. See [Unread state and read cursors](/system/learn/unread-state-and-read-cursors/) for the counting side.

## Worked trace, with a failure

Conversation C has `last_seq = 41`. Ann is a member with a phone and a laptop. The laptop has been closed since sequence 40. Bob is another member.

| Step | What happens | State afterward |
|---|---|---|
| 1 | Ann's phone sends `c-91` | pending on the phone |
| 2 | Service locks C, finds no duplicate, finds Ann a member, counter 41→42, commits row `(C, 42, c-91)` | durable |
| 3 | The ack is lost because the link drops | phone still pending |
| 4 | An admin removes Ann: the leave event takes sequence 43 and bumps `membership_version` | Ann's interval closed at 43 |
| 5 | The phone resends `c-91`; the duplicate check finds sequence 42 with the same hash | returns `sent, 42`; no new row |
| 6 | The phone sends a new message `c-92` | lock, no duplicate, no open interval: rejected, no sequence used |
| 7 | The phone reuses `c-91` with different text | same key, different hash: rejected as a conflict |
| 8 | Bob sends sequence 44; the gateway sees the new `membership_version` for Ann's socket and re-reads membership | not delivered to Ann |
| 9 | Ann's laptop reconnects with its cursor at 40 | server returns 41, 42, 43 and stops |
| 10 | The laptop applies them in order | cursor 43 |

If step 2 had not committed, step 5 would have found nothing, checked membership, and, with Ann removed, rejected the send. The client would show a failure, which is correct because the message was never ordered before her removal. Either way, the stored history has exactly one `c-91` or none.

## Alternatives and tradeoffs

The plainest version has no WebSocket at all: clients poll `WHERE seq > cursor` every few seconds. It has the same correctness, because the push was always only a hint, and it is easier to run and test. Choose sockets when latency matters enough to pay for connection management; see [Polling, SSE, and WebSockets](/system/learn/polling-sse-and-websockets/).

If conversations grow into hundreds of thousands of members, or per-conversation write rates saturate one counter row, move the conversation to a partitioned log, which gives a per-partition order and consumer offsets, and accept that membership and receipts become harder.[^ddia-tcp]

<details class="knowledge-check">
<summary>Knowledge check: a device has cursor 40. It sends a message, receives its own acknowledgment as sequence 42, and never receives 41. Where should its cursor be, and what does the next catch-up ask for?</summary>

The cursor stays at 40, because it means that everything visible up to it is stored, and 41 is missing. The device stores event 42 anyway. The next catch-up asks for everything after 40 and receives 41, then the cursor moves to 42. Moving it to 42 on the acknowledgment would skip 41 for good.

</details>

**Takeaway:** acknowledge only after the commit, take the conversation lock before checking membership, scope retries to the sender and content, and let every device resume from a contiguous cursor over a stream that includes joins, leaves, and skip markers.

## References

[^xu1-chat]: Alex Xu, *System Design Interview: An Insider's Guide*, 2nd ed., ch. 12, "Design A Chat System," user-supplied PDF pp. 178–198 (no printed folios are visible, so only PDF pages are cited). Read for: WebSocket for send and receive, per-channel message sequence IDs and why `created_at` cannot order messages (PDF pp. 187–189), per-device `cur_max_message_id` sync (PDF p. 192), inbox copies for small groups (PDF p. 193), heartbeat presence with a 5 second heartbeat and 30 second timeout (PDF pp. 194–197). The contiguous cursor, sender-scoped retry key, and lock-before-membership order are this lesson's own design.
[^pg-iso]: PostgreSQL Global Development Group, ["Transaction Isolation,"](https://www.postgresql.org/docs/current/transaction-iso.html) section 13.2.1, Read Committed isolation level, PostgreSQL documentation (current), retrieved 2026-10-23. Each statement sees data committed before that statement began, and a concurrent `UPDATE` waits for the first updater to commit or roll back, then re-evaluates its `WHERE` clause against the updated row. The membership-check ordering race (check first, lock second) is this lesson author's own two-session test on PostgreSQL 16.14 in a scratch database, not a documented behavior.
[^pg-seq]: PostgreSQL documentation, ["Sequence Manipulation Functions,"](https://www.postgresql.org/docs/current/functions-sequence.html) retrieved 2026-10-23. A value from `nextval` is not reclaimed if the transaction aborts, so aborts and crashes leave gaps, and sequences cannot be used for gapless numbering.
[^ddia-tcp]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 9, TCP limits, printed pp. 348–349 (PDF pp. 372–373; PDF = printed + 24); ch. 12, log-based brokers, partition order and consumer offsets, printed pp. 496–498 (PDF pp. 520–522). TCP deduplication is per connection, so an application-level response is needed.
[^mdn-ws]: MDN Web Docs, ["WebSockets API,"](https://developer.mozilla.org/en-US/docs/Web/API/WebSockets_API) retrieved 2026-10-23. The `WebSocket` interface does not support backpressure; the page points to WebTransport for that.
[^vit-fd]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4 (Feb 2021, not a 2nd edition), ch. 7, failure detection, PDF pp. 59–60 (the chapter-opening page shows no printed folio, so only PDF pages are cited). A perfect failure detector is impossible; heartbeats and timeouts are guesses.
