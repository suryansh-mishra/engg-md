---
title: "Reactions and live counters"
subtitle: "Store each reaction as a unique row of desired state, and treat the displayed count as a derived number with a stated freshness."
description: "Design reactions as idempotent desired state with a unique actor, post, and type, choose between transactional and asynchronous counts, and push absolute counts to live viewers."
readingTime: "7 min"
---

A reaction is a fact about one person and one post: this actor currently has this reaction on this post. The number next to the post is a summary of those facts, and it can be exact, slightly stale, or both at different times, depending on how you maintain it.

## Reactions are desired state

Incrementing a counter is not idempotent: repeating it adds twice. Deleting a key is idempotent: repeating it has no further effect.[^ddia-idem] So do not model a tap as "add one". Model it as setting state. The key must match the API. If a user may hold several reaction types on a post, make the resource type-scoped: `PUT /posts/9/reactions/me/like` and `DELETE` on the same path, with one row per reaction under a unique key on `(actor_id, post_id, type)`. This lesson uses that multi-type model. If a user may hold only one current reaction, `PUT /posts/9/reactions/me` with a type describes it, and the key is `(actor_id, post_id)`; changing from like to love then replaces the row and moves one count from the old type to the new in a single transaction. See [Keys, constraints, and invariants](/system/learn/keys-constraints-and-invariants/).

If a retry arrives because the first response was lost, the row already exists, so the second request changes nothing and the count must not move. See [Errors and retry contracts](/system/learn/errors-and-retry-contracts/) and [Idempotent consumers](/system/learn/idempotent-consumers/).

**Checked example.** A post shows 5 likes. Alice taps like and the response is lost, so the app retries. With an increment API the count becomes 6, then 7. With the row model, the first request inserts `(alice, 9, like)` and the count becomes 6; the retry finds the row and the count stays 6.

Reordering is a separate hazard. If a quick like, unlike pair arrives as unlike, like, the final state is "liked" although the user's last action was "unlike". Serializing requests on one client does not guarantee server order after a timeout and retry, or when two devices act. Have the server apply compare-and-set on a version, and keep the version through a delete by storing a tombstone (a deleted row with its generation) for a while; otherwise a stale `PUT` arriving after the delete finds no row and resurrects the reaction. This is like the max rule in [Unread state and read cursors](/system/learn/unread-state-and-read-cursors/).

## Keeping the count

| Method | Freshness | Failure mode |
| --- | --- | --- |
| `COUNT(*)` over reaction rows | Exact at read time | Slow for popular posts |
| Counter updated in the same transaction as the row | Exact | One hot row serializes concurrent reactions |
| Asynchronous aggregator and cached count | Approximate, lags | Drift from lost or duplicated events |
| Sharded counters, summed on read | Exact if all shards are read consistently | More reads, more code |

For the transactional version, update the counter only when the insert or delete actually changed a row, inside one transaction. See [Transaction boundaries](/system/learn/transaction-boundaries/) and [Isolation and anomalies](/system/learn/isolation-and-anomalies/).

For the asynchronous version, events carry at-least-once delivery, so the aggregator must deduplicate by event ID, or by the reaction key plus a version or state. Deduplicating by the reaction key alone is wrong: a like, an unlike, and a re-like share one key, so the legitimate unlike and re-like would be dropped as duplicates and the count would stay at +1 after the user unliked. Without any deduplication it counts a redelivered event twice. Recomputing the count from rows repairs drift. The news-feed design in the source keeps separate Action and Counters caches, one for whether a user liked or replied to a post and one for counts of likes and replies, which matches the split between per-actor state and derived totals.[^xu-cache] See [Freshness and invalidation](/system/learn/freshness-and-invalidation/).

When counters are replicated across leaders, merging is not adding two replicas' totals: if replica B already includes A's 3 likes, summing the totals counts them twice. A PN-counter keeps per-replica increment and decrement components that only grow, merges them by taking the maximum of each component, and reads the value as the sum of increments minus the sum of decrements. Another approach is to apply each uniquely identified operation once.[^ddia-counter][^shapiro-pn] That fixes convergence but not whether any one reader's number is current.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/realtime/reaction-state-and-counts.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/realtime/reaction-state-and-counts.svg" width="960" height="540" loading="lazy" alt="A client sends a PUT of its desired reaction to a reactions table with a unique key on actor, post, and type. One path updates a counter row in the same transaction, exact but contended on hot posts. A dashed path goes through an event and aggregator to a cached count, approximate and lagging. Both feed a live push carrying the absolute count and a version." />
  </a>
  <figcaption>Rows are the source of truth; the exact and approximate paths are two ways to derive the count from them.</figcaption>
</figure>

## Pushing live counts

When viewers watch a post, push the new total with a version, not "+1". A missed delta leaves the viewer's number wrong forever, whereas an absolute value repairs itself on the next push, and the client should reject any push whose version is older than the one it shows, so a delayed message cannot move the number backwards. Coalesce updates to at most one per post per short interval, so a viral post does not send one message per tap. After a reconnect, fetch the current count rather than expecting a replay; see [Polling, SSE, and WebSockets](/system/learn/polling-sse-and-websockets/).

For ranked lists such as most-reacted posts, a Redis sorted set keeps unique members ordered by score and supports leaderboards, which makes it a plausible derived index. It is still derived from the rows.[^redis-zset] Do not treat it as the source of truth.

Show the viewer's own reaction from their own state immediately, while the total is allowed to lag.

<details class="knowledge-check">
<summary>Knowledge check: why does `PUT /reactions/me` with the desired type survive a retry, while `POST /like` with "add one" does not?</summary>

PUT on the type-scoped path sets state keyed by actor, post, and type, so a repeated request finds the same row and changes nothing. "Add one" is a relative change, so each delivery of the request moves the count again. Making the relative operation safe would need extra metadata such as a unique request ID.

</details>

**Takeaway:** keep one unique row per actor, post, and reaction, update counts only when that row changes, say whether the count is exact or approximate, and push absolute, versioned values.

## References

[^ddia-idem]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Idempotence," printed p. 528 (PDF p. 552). Deleting a key is idempotent, incrementing a counter is not, and non-idempotent operations can be made idempotent with metadata such as the offset of the triggering message.
[^xu-cache]: Alex Xu, System Design Interview: An Insider's Guide, Volume 1, 2nd ed., ch. 11 "Design a News Feed System," cache architecture, PDF p. 175 (printed page numbers were not recoverable from the PDF used). The Action cache stores whether a user liked or replied to a post; the Counters cache stores counts of likes, replies, followers, and following.
[^ddia-counter]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 6, "Automatic conflict resolution," printed p. 227 (PDF p. 251). The merge algorithm can tell how many increments and decrements happened on each sibling and add them so the result does not double-count and does not drop updates; the book's likes-on-a-post example.
[^shapiro-pn]: Marc Shapiro, Nuno Preguiça, Carlos Baquero, and Marek Zawirski, ["Conflict-free Replicated Data Types"](https://inria.hal.science/inria-00609399v1/document), INRIA Research Report RR-7687 (2011), section 4.1 "Integer vectors and counters," printed p. 11 (PDF p. 14). Vector payloads merged by per-index maximum; an increment-and-decrement counter is two increment-only counters whose value is the difference of their sums.
[^redis-zset]: Redis documentation, ["Redis sorted sets"](https://redis.io/docs/latest/develop/data-types/sorted-sets/), read 23 Oct 2026. Unique members ordered by score; leaderboards are a listed use case.
