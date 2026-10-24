---
title: "Social graphs and edge storage"
subtitle: "Store each relationship once, index it for the two directions you query, and remember that every derived copy inherits its privacy rules."
description: "Model follows and friendships as edges, choose indexes for the two lookup directions, bound multi-hop query fanout, and handle unfollow, block, and deletion across derived copies."
readingTime: "7 min"
---

A social graph is a set of people and the relationships between them, and a feed system asks it two questions many times: whom does this user follow, and who follows this author. Edge storage should make both answers cheap, keep the relationship rules enforceable, and make removals reach every copy.

## Edges, not matrices

Graphs can be stored as an adjacency list, where each vertex holds the IDs of its neighbors, or as an adjacency matrix with one cell per pair of vertices. Adjacency lists suit traversals.[^ddia-graph] A matrix grows with the square of the user count: 1,000,000 users need 10^12 cells, almost all empty (my arithmetic). In a property graph each edge has an identifier, a tail vertex, a head vertex, a label, and properties, which maps directly onto a row such as `(follower_id, followee_id, created_at, state)`.[^ddia-graph]

A relational or key-value table can hold such rows, so a dedicated graph database is a choice, not a requirement. The news-feed design in the source reads friend IDs from a graph database before fanning out.[^xu-fanout] See [Model data around queries](/system/learn/model-data-around-queries/).

## Directed follows and mutual friendships

A follow is directed: A follows B says nothing about B following A. A friendship is symmetric. Store it either as two directed rows written together, or as one canonical row with the smaller ID first and queries that check both positions. Two rows make lookups symmetric and simple but double the writes, so they must be committed atomically or repaired.

A unique constraint on `(follower_id, followee_id)` makes "follow" safe to retry: a duplicate request fails or is ignored instead of creating a second edge. See [Keys, constraints, and invariants](/system/learn/keys-constraints-and-invariants/).

## Two indexes for two questions

The primary key above answers "does A follow B" and "whom does A follow". The reverse question, "who follows B", needs an index on `followee_id`, which costs an extra write on every follow and unfollow. See [Indexes and write cost](/system/learn/indexes-and-write-cost/).

| Question | Lookup | Used by | Watch for |
| --- | --- | --- | --- |
| Whom does U follow? | Edges by follower | Pull-style feed reads | Users who follow thousands |
| Who follows X? | Edges by followee | Push-style fanout | Accounts with millions of followers |
| Do A and B follow each other? | Two point lookups | Permissions, suggestions | Block and private-account state |
| Friends of friends | One lookup per friend | Suggestions | Multiplication per hop |

## Query fanout and hot accounts

One hop is a range scan. Each extra hop multiplies the work. A user following 200 accounts, each of which follows 200 others, gives 200 × 200 = 40,000 edge rows for friends of friends before removing duplicates; a third hop would reach 8,000,000 (illustrative numbers, the 200 follows echo the source's example).[^ddia-timeline]

Follower lists are the opposite problem. Partitioning edges by `followee_id` puts all of a popular account's followers on one partition, and listing them must be paginated by a key cursor rather than an offset. See [Partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/) and [Resources and pagination](/system/learn/resources-and-pagination/). [Feed generation: push, pull, and hybrid](/system/learn/feed-generation-push-pull-and-hybrid/) shows how a feed uses these lists.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/realtime/edge-table-and-derived-copies.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/realtime/edge-table-and-derived-copies.svg" width="960" height="540" loading="lazy" alt="An edge table with follower, followee, created time, and state feeds two indexes: by follower, used by pull feeds, and by followee, used by push fanout. A dashed box shows derived copies such as feed caches, search indexes, analytics tables, logs, and backups that also hold edge facts and must be updated or filtered after unfollow, block, or deletion." />
  </a>
  <figcaption>The edge table is the source of truth; every derived copy is a place a removed relationship can survive.</figcaption>
</figure>

## State, blocks, and deletion

Add a `state` to the edge for cases such as pending approval on a private account. Do not use the edge row to record a block. Block state must persist independently of follow edges, in a separate `blocks(blocker_id, blocked_id)` table, because a block has to outlive the deletion of the follow edges it removes; otherwise the delete also erases the block and a new follow slips through. A block deletes the follow edges in both directions and the follow path must refuse to create one while a block exists in either direction.

A follow and a block can race. Suppose B's follow request checks that no block exists, then A's block transaction inserts the block and deletes the (absent) edges, then B's request inserts the edge. Both steps looked correct and the result is a follow edge across a block. Check-then-insert is not enough. Make the follow insert and the block check one authoritative transaction, for example by locking or serializing on the user pair, or by a constraint that makes the two rows mutually exclusive, and have the block transaction take the same guard.

Unfollowing stops future fanout but does not by itself remove what was already copied into feed caches. The source's fanout filters by user settings such as muting, and stores post and user IDs in a feed cache.[^xu-fanout] Those copies hold IDs, so the read path can check the current edge, block, and the author's visibility before showing an item. A fresh check against the authoritative store, with a defined revocation boundary such as "no item is returned after the block commits", is what makes removal effective at read time. A cache or replica can lag, and bytes already sent to a client or buffered on an open connection cannot be unsent.

Deletion is harder. A right to erasure conflicts with append-only logs and derived datasets, because the data survives in every copy.[^ddia-erasure] Decide per store whether to delete, tombstone, or let retention expire, and write that down. The pattern is the one from [Raw events and derived views](/system/learn/raw-events-and-derived-views/): the source of truth is small, and each derived view has an owner and a removal path.

<details class="knowledge-check">
<summary>Knowledge check: user A blocks user B. The edge B→A is deleted, but B still sees A's old posts in B's cached feed. What was missed?</summary>

The block removed the source-of-truth edge but not the derived feed copy, and the read path did not check the current relationship. Remove or filter A's items from B's feed and re-check the block state against the authoritative store on each read, so that no read after the block commits returns A's posts. Also delete A→B, store the block separately so the edge deletions do not erase it, and guard against a concurrent follow from B. Items B's client already received cannot be recalled.

</details>

**Takeaway:** keep one authoritative edge row, index it for both lookup directions, cap multi-hop work, and make every removal either reach each derived copy or be enforced when the copy is read.

## References

[^ddia-graph]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 3 "Data Models and Query Languages," "Graph-Like Data Models" and "Property Graphs," printed pp. 85-86 (PDF pp. 109-110). Adjacency list versus adjacency matrix; vertex and edge structure in a property graph.
[^ddia-timeline]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 2, "Case Study: Social Network Home Timelines," printed pp. 34-36 (PDF pp. 58-60). The book's illustrative figures include users following about 200 accounts.
[^xu-fanout]: Alex Xu, System Design Interview: An Insider's Guide, Volume 1, 2nd ed., ch. 11 "Design a News Feed System," feed publishing and fanout service, PDF p. 173 (printed page numbers were not recoverable from the PDF used). Friend IDs fetched from a graph database; friends filtered by settings such as muting; post and user IDs stored in a feed cache.
[^ddia-erasure]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 1, printed p. 24 (PDF p. 48). The tension between the right to erasure and append-only logs and derived datasets.
