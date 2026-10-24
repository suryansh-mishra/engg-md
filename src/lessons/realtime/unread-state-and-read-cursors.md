---
title: "Unread state and read cursors"
subtitle: "Track a stable position per user and stream, move it forward only, and treat any unread number as a derived value."
description: "Design per-stream read cursors with monotonic max updates for multiple devices, and see why position arithmetic and denormalized counters give approximate unread counts."
readingTime: "7 min"
---

"Unread" is not a property of a message. It is the relationship between a stream of messages and how far one user has read. Store that position, not a flag per message, and treat any count as something computed from it.

## What a cursor needs

A read cursor is a pair `(user, stream) → position`. For it to mean anything, positions must be:

- **Per stream.** Order is defined inside one conversation or channel, not across all of them. A log's ordering is per partition, and a consumer's position is an offset within it.[^ddia-offsets] The chat design in the source makes the same choice: message IDs must be unique and sortable by time, and a local sequence within a one-to-one or group channel is sufficient.[^xu-ids]
- **Assigned by the server at append time.** Client clocks disagree, so a client timestamp is a poor position. See [Clocks and causality](/system/learn/clocks-and-causality/).
- **Stable.** A position never changes or gets reused. A message that arrives later with a lower position than the cursor would be treated as already read, so assign positions in the order messages become visible.

## Moving the cursor safely

A user may have a phone, a laptop, and several tabs, and requests can arrive out of order or twice. Make the update a maximum: set the cursor to the larger of the stored value and the new one, in one atomic statement or compare-and-set. This update is idempotent, because repeating it changes nothing, and it commutes, because order does not matter. Authorize the request against the stream, and bound the new cursor to the committed, published prefix of that stream: reject or clamp a position above the head, or a client could mark messages that do not exist yet as read.

**Checked example.** The phone sends position 120, then the laptop's delayed request sends 118. With "overwrite", the cursor ends at 118 and messages 119 and 120 reappear as unread. With max, it stays 120. See [Idempotent consumers](/system/learn/idempotent-consumers/).

Keep three positions apart. The source gives each device a `cur_max_message_id` to fetch messages newer than it has synced; that is a delivery position per device.[^xu-sync] The read cursor is per user and shared across devices. A delivery acknowledgment, a persistence acknowledgment, and a read receipt answer different questions: the device has it, the store has it, the client claims it displayed or read it. A receipt is that claim, not proof of human attention. See [Acknowledgments and redelivery](/system/learn/acknowledgments-and-redelivery/) and [Polling, SSE, and WebSockets](/system/learn/polling-sse-and-websockets/).

## Counts are derived

With a cursor, the unread messages are those with a position above it. Subtracting the cursor from the last position gives the exact count only if positions are consecutive. They are not when messages are deleted, hidden by moderation or by user, filtered by permissions, or when failed writes consumed a number.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/realtime/read-cursor-with-gaps.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/realtime/read-cursor-with-gaps.svg" width="960" height="540" loading="lazy" alt="A stream with positions 101 to 110 where 101, 102, 105, 106, and 110 are visible messages and the rest are gaps. The read cursor is after 102, so three messages are unread, but 110 minus 102 is 8. A second box shows a phone sending 120 and a laptop sending a delayed 118, with the cursor taking the maximum, 120." />
  </a>
  <figcaption>Positions 103, 104, 107, 108, and 109 are gaps, so last minus cursor overstates unread messages.</figcaption>
</figure>

Positions 101 to 110 with visible messages at 101, 102, 105, 106, and 110 and a cursor of 102 have 3 unread messages, yet 110 − 102 = 8. The honest options are:

| Approach | Behavior | Cost or risk |
| --- | --- | --- |
| Count visible messages above the cursor | Exact for that viewer | A query per stream; cap it and show "99+" |
| Denormalized per-viewer counter, updated transactionally with every event that changes it | Exact if all those changes commit together | Write contention; per-viewer counters fan out on each insert |
| Counter updated asynchronously | Approximate and eventually repaired | Badge may briefly be wrong |
| Position arithmetic | Exact only for gapless positions | Wrong with deletions and filters |

A denormalized counter stored separately from the messages invites a known anomaly: a listing shows an unread message while the counter still says zero, because the increment has not happened yet. Making the insert and the counter change one transaction prevents that anomaly for the insert.[^ddia-counter] That alone does not make the counter exact. A cursor advance, a delete, and a visibility or membership change also alter each viewer's unread number, so each must update the counters in a transaction too, or the counter is repaired later and is approximate. Atomicity also does not put two separate read-committed statements on the same snapshot: a listing and a count read one after the other can disagree. If the badge must match the list, read both in one transaction under a common read snapshot. See [Transaction boundaries](/system/learn/transaction-boundaries/) and [Isolation and anomalies](/system/learn/isolation-and-anomalies/).

Counts are also per viewer: a muted conversation, a message deleted for one user, or a restriction for one tenant member changes what that person should count. For a total badge across many streams, add the per-stream counts, and accept that the total may lag.

## Resetting and edge cases

- **Mark all read** sets each cursor to the stream's current last position, using the same max rule.
- **New member** of a stream starts with the cursor at the position when they joined, so history is not counted as unread.
- **Deleted tail:** if the last message is deleted, the cursor can sit above the last visible message, which is fine because comparison is by position.

<details class="knowledge-check">
<summary>Knowledge check: a stream's last position is 500 and a user's cursor is 480, but 12 of the 20 positions in between were deleted. What does "500 − 480" report, and what should the badge show?</summary>

It reports 20, but only 8 messages remain visible, so the badge should show 8 (assuming no other filters). Position arithmetic counts gaps. Count visible messages above the cursor, or maintain a counter that is updated together with inserts and deletes.

</details>

**Takeaway:** store a per-stream, server-assigned read position that only moves forward by a max update, and derive the unread number from visible messages, not from position subtraction.

## References

[^ddia-offsets]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, log-based messaging (partition order and consumer offsets), printed pp. 497-498 (PDF pp. 521-522). Log order is within a partition; a consumer resumes from its last recorded offset.
[^xu-ids]: Alex Xu, System Design Interview: An Insider's Guide, Volume 1, 2nd ed., ch. 12 "Design a Chat System," message ID generation, PDF p. 189 (printed page numbers were not recoverable from the PDF used). IDs must be unique and sortable; a sequence local to a channel is sufficient.
[^xu-sync]: Alex Xu, System Design Interview: An Insider's Guide, Volume 1, 2nd ed., ch. 12, message synchronization across multiple devices, PDF p. 192. Each device keeps `cur_max_message_id` and fetches messages for the user with larger IDs.
[^ddia-counter]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 8, "What Exactly Is a Transaction?" printed pp. 284-285 (PDF pp. 308-309). The email example with a separately stored unread counter, the dirty-read anomaly, and atomicity.
