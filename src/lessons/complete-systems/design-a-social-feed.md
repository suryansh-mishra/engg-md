---
title: "Design a social feed"
subtitle: "A feed timeline stores pointers, not permissions, so every page re-reads the post and the viewer's right to see it."
description: "A bounded social feed design: a posts table as the source of truth, push fanout for ordinary authors and pull for very large ones with explicit transitions, a fail-closed current-state check that never reads a stale hydration cache, keyset paging with a scanned-key cursor, duplicate-safe delivery, and why shards do not cool a celebrity hot key."
readingTime: "11 min"
---

The famous question about a feed is push versus pull. The more useful question is what a feed entry *is*. If it is a copy of a post, then delete, block, and visibility changes must chase every copy. If it is only a pointer, those changes take effect the next time anyone reads.

## Scope and invariants

Assume a reverse-chronological home feed of the accounts a viewer follows, with public and followers-only posts, blocks, mutes, and deletes. Ranking, ads, media storage, and notifications are out of scope. Most authors have modest follower counts, and a few have very large ones. Specific numbers are for you to measure, not for this lesson to assert.

Invariants:

1. **The posts table is the truth** about content, visibility, and deletion.
2. **A timeline entry never authorizes.** Every page re-checks the post's current state and the viewer's access from an authoritative source. If that check cannot run, the entry is left out.
3. **Delivery is duplicate-safe.** Processing a post event twice leaves one entry per follower.
4. **Paging never repeats an entry** because new posts arrived. The list is a bounded-consistency view, not a snapshot: an entry that lands late can be missed until the viewer refreshes.

Fanout delay is something you measure and put in an SLO. It is not an invariant, because nothing here enforces it.

| Access | Pattern | Cost driver |
|---|---|---|
| Publish | one write, then asynchronous fanout | follower count |
| Read a page | merge candidates, check current state, hydrate | pages read, accounts pulled |
| Delete or block | one write to a source table | none on the fanout path |

## Minimal topology

The post service writes the post and an outbox event in one transaction; see [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/), because writing the database and the queue separately can leave them disagreeing.[^ddia-sync] Fanout workers consume the event, page through the author's followers, and insert `(follower_id, post_id)` into a timeline store, keeping a bounded number of recent entries per user. The feed service reads a viewer's entries, adds pulled posts, hydrates, filters, and returns a page.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-connected-feed-pointers-and-recheck.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-connected-feed-pointers-and-recheck.svg" width="960" height="540" loading="lazy" alt="Two paths into a feed page. A post event fans out to timeline pointers for ordinary authors; very large authors are read on demand from the posts table. The feed service merges both, then reads each candidate's current state, checks deletion, visibility, follow and block, and leaves out anything it cannot check, before returning a page with a cursor." />
  </a>
  <figcaption>Figure 1. Pointers arrive by push for ordinary authors, and by pull for very large ones. Both pass through the same read-time recheck.</figcaption>
</figure>

## Push for most, pull for a few

Fanout on write makes reads cheap and writes proportional to the follower count. DDIA's timeline case study shows the arithmetic: a post by an author with many followers becomes that many timeline writes. It notes that dropping some of those writes for ordinary heavy users may be acceptable, but not for a celebrity's posts, and that celebrity posts are therefore kept out of the precomputed timelines and merged in when a timeline is read.[^ddia-timeline] Xu's chapter reaches the same hybrid, with the celebrity "hotkey" problem as the reason.[^xu1-feed]

The rule is a per-author mode: *push* when the follower count is under a configured threshold, otherwise *pull*. Choose the threshold from measured fanout cost, and expect to change it. The two directions of a change are not symmetric:

- **Push to pull** is safe. Entries already pushed remain, and the read path removes duplicates by `post_id`.
- **Pull to push** can lose history. While the author was pulled, their old posts were never written into timelines. If the read path simply stops pulling that author, those posts vanish from every feed. Keep pulling until a backfill of the author's recent posts into each follower's timeline has finished, or until the timeline's retention window has passed since the switch, and only then drop the pull.
- **A new follow** raises the same question for the followee's existing posts. Choose a history policy: show only posts from now on, or merge the followee's last few posts at read time. State which one you chose.

A pulled read is a small query: for each pull-author the viewer follows, fetch recent posts from `posts` by `(author_id, created desc)`. This adds work per viewer proportional to how many pull-authors they follow, which is the cost you accepted in exchange for avoiding millions of writes.

## A hot key is not solved by shards

Pull moves the heat; it does not remove it. Millions of viewers now read the same author's recent posts. Sharding by author places that author on one shard, so the shard still takes all of those reads. Spreading one key's load requires copies. A cached list of the author's latest post IDs, held on many cache nodes, can be slightly stale and that is fine, because it only proposes candidates. The authoritative check below still runs for every candidate. See [Partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/).

The check itself can become the hot key, since a celebrity's new post is read from the same metadata row by everyone. Then you have to choose, and write the choice into invariant 2:

| Metadata source | A deleted post can still appear for |
|---|---|
| Primary database, read by key | only requests already in flight at the commit |
| Replica | the replica's lag, plus in-flight requests; you must measure and alert on the lag |
| Cache with versioned fills and explicit invalidation | until the invalidation lands, plus in-flight requests |
| Cache with a TTL only | not bounded by the TTL, see below |

A TTL alone is not a bound. A reader that loaded the post before the delete can fill the cache after the invalidation, which starts a fresh TTL for a stale "visible" entry. In a small model of this race, a delete at second 10 left a stale entry readable until second 110 with a 60 second TTL, and a fill that is refused unless its version is newer than the stored one prevented it.[^own] So fills carry the post's `version`, and a delete leaves a newer-version marker rather than just removing the entry.

## Authoritative state and the read-time recheck

Authoritative: `posts(id, author_id, created, visibility, deleted_at, version)`, `follows(follower_id, followee_id)`, `blocks`, `mutes`. Derived and discardable: timeline entries `(user_id, post_id)` with a unique key, candidate caches, and body caches.

For each page the feed service:

1. Reads candidate IDs from the viewer's timeline entries, from pull-authors' recent posts, and from the viewer's own recent posts, merged by `(created, post_id)`. These may come from caches.
2. Reads the **current** metadata for those candidates from the chosen authoritative source: `deleted_at`, `visibility`, `author_id`, `version`. It must not take these from a hydration cache.
3. Drops a post if it is deleted, if its visibility no longer admits this viewer, if the viewer no longer follows the author, or if there is a block or mute between them.
4. Fetches bodies from a cache keyed by `(post_id, version)`, using the version from step 2. A cached body of another version is a miss.
5. If any of the authoritative reads fails or times out, it **fails closed**: those candidates are not shown. The page may be short.
6. If fewer entries than a page remain, it reads further, with a bound on the number of rounds.

Filtering at write time, which Xu's fanout service does for settings like mute,[^xu1-feed] saves work, but it is an optimization. An unfollow or a post deleted a second after fanout would otherwise stay visible until the entry is cleaned up. Cleanup jobs remove stale entries later; correctness does not wait for them.

A person's own new post must appear to them immediately, even before fanout. Merge the viewer's own recent posts in step 1, through the same ordering and the same checks. This is the read-your-writes guarantee, which DDIA notes must also hold across a user's devices.[^ddia-ryw]

## Pages and cursors

Use keyset pagination, not offsets. The cursor is the `(created, post_id)` key of the last candidate the service **scanned**, whether it was shown or filtered out. The next page asks for candidates strictly older than that key. Candidates fetched beyond the page size are not kept: they are older than the cursor and will be fetched again.

Two details prevent the common failures:

- **Progress.** If every candidate in a round was filtered out, the cursor still moves to the last one scanned, and the response says there is more. With a cursor taken from the last item *shown*, an all-filtered page returns the same cursor forever. In the model, a page of two deleted posts looped on the same cursor until the cursor followed the scanned key.
- **No duplicates from head inserts.** A new post gets a key above the cursor, so it cannot shift older entries onto the next page. With offsets it does, and in the model one entry appeared on both pages.

The promise is deliberately limited, and it is not a snapshot of the list. A fanout entry whose key is below the cursor, such as a backdated post or one that arrives late, shows up on a later page if it is stored by then. An entry whose key is above the cursor is missed until the viewer refreshes from the top. Content and permissions are always read at current state, so a post deleted between pages vanishes, and a page can come back shorter than asked. Post identifiers that sort by time, as in [Distributed identifiers](/system/learn/distributed-identifiers/), make the tie-break stable. A `created` value assigned before the transaction commits can sort below entries that are already visible, and that is the same late-entry case.

## Duplicate-safe delivery

Fanout is at-least-once: a worker may crash after writing half the followers and the event is redelivered. Messaging systems typically give at-least-once delivery, and the practical answer is idempotent processing, as Vitillo puts it.[^vit-msg] Here the unique key on `(user_id, post_id)` does that. The worker inserts with "ignore if exists," so a second run completes the missing half and changes nothing else. See [Fanout and delivery state](/system/learn/fanout-and-delivery-state/) and [Idempotent consumers](/system/learn/idempotent-consumers/).

## Worked trace, with a failure

Alice has 800 followers (push). Priya has a very large following (pull). Bob and Carol follow both.

| Step | What happens | Result |
|---|---|---|
| 1 | Alice posts `p100`; post and outbox event commit together | truth exists |
| 2 | A worker writes entries for 400 followers, then crashes | half fanned out |
| 3 | Carol (in the written half) loads her feed | `p100` passes the current-state check, merged with Priya's posts |
| 4 | The event is redelivered; the worker inserts all 800, 400 ignored as duplicates | everyone has one entry |
| 5 | Bob loads page 1 and gets cursor `(t=90, p90)` | sees `p100` |
| 6 | Alice deletes `p100` (`deleted_at` set, version bumped) | timelines still hold the pointer |
| 7 | A slow reader that loaded `p100` before the delete fills the body cache with version 1 | refused: the stored marker is version 2 |
| 8 | Carol refreshes | `p100` is filtered by the current-state check |
| 9 | Bob blocks Alice, then requests page 2 | Alice's remaining posts are dropped |
| 10 | The metadata read times out for one batch of candidates on Bob's page 3 | those candidates are left out, the cursor still advances past them, and the page is short |

Step 2 delayed some followers, and step 4 repaired it. Steps 6 and 9 changed what is visible without touching a single timeline entry, and step 7 shows why cache fills carry versions. Step 10 is the fail-closed rule: a short page is the cost of not guessing.

## Alternatives and tradeoffs

The simplest credible design has no timelines: read the feed with one query that joins `follows` and `posts`, ordered by `(created, id)` with keyset pagination and an index on `(author_id, created)`. Deletes and blocks apply immediately, nothing can lag, and there is no fanout to repair. It is a sound starting point until the number of accounts per viewer or the read rate makes that query the bottleneck; measure it first.

<details class="knowledge-check">
<summary>Knowledge check: the feed hydrates posts from a cache with a 60 second TTL and invalidates the entry on delete. Why can a deleted post still be shown more than 60 seconds after the delete, and what closes the gap?</summary>

A reader that loaded the post just before the delete can write it into the cache just after the invalidation. That write starts a new 60 second TTL on a stale entry. The fix is to read the post's current `deleted_at`, visibility, and `version` from the authoritative source first, key body caches by the verified current version, and refuse cache fills whose version is older than what is stored. Where even that read is too hot, state the bound, such as replica lag plus in-flight requests, instead of calling the TTL a bound.

</details>

**Takeaway:** keep the post as truth and the timeline as a pointer list, push to ordinary audiences and pull from very large authors, check current state before showing anything, and page with a keyset cursor that advances past what it scanned.

## References

[^ddia-timeline]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 2, "Case Study: Social Network Home Timelines," printed pp. 34–36 (PDF pp. 58–60; PDF = printed + 24). Read for fan-out arithmetic, materialized timelines, and the celebrity exception: store those posts separately and merge on read.
[^xu1-feed]: Alex Xu, *System Design Interview: An Insider's Guide*, 2nd ed., ch. 11, "Design A News Feed System," user-supplied PDF pp. 166–177 (no printed folios are visible, so only PDF pages are cited). Read for push, pull, and hybrid fanout and the hotkey problem (PDF p. 172), fanout filtering by settings such as mute (PDF p. 173), and hydration from caches (PDF p. 175).
[^ddia-ryw]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., ch. 6, "Reading your own writes" and "Monotonic reads," printed pp. 210–212 (PDF pp. 234–236), including the cross-device case.
[^ddia-sync]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., ch. 12, "Keeping Systems in Sync," the dual-write race, printed pp. 501–502 (PDF pp. 525–526).
[^vit-msg]: Roberto Vitillo, *Understanding Distributed Systems*, v1.0.4 (Feb 2021, not a 2nd edition), ch. 12, section 12.4 on messaging, printed pp. 118–124 (PDF pp. 120–126; the passage on simulating exactly-once with idempotent processing is at printed p. 123).
[^own]: The cache-fill race, keyset-versus-offset paging, all-filtered-page, and pull-to-push cases are this lesson author's own small in-memory models, they illustrate the reasoning and are not measurements or source claims.
