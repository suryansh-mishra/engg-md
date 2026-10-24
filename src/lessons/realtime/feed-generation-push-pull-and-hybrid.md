---
title: "Feed generation: push, pull, and hybrid"
subtitle: "Decide where to do the work of building a feed, then make the copies retryable, deduplicated, and checked when read."
description: "Compare fanout on write, fanout on read, and a hybrid feed, and design the durable origin, fanout cursor, deduplication, ranking, pagination, and read-time access checks."
readingTime: "8 min"
---

A feed is a per-user, ordered view of recent posts from accounts the user follows. Building it is a choice of where to spend work: when a post is written, when the feed is read, or a mix of the two.

## The cost that forces the choice

The source's illustrative case: 10 million users online, each polling every 5 seconds, is 2 million timeline queries per second. If each query merges recent posts from 200 followed accounts, that is 400 million lookups per second. Pushing instead means each of 5,800 posts per second reaches about 200 followers, so just over 1 million timeline writes per second (5,800 × 200 = 1.16 million).[^ddia-timeline] These are the book's assumptions, not measurements of any system. They show that fanout on write moves cost from every read to every write.

## Push, pull, and hybrid

| | Fanout on write (push) | Fanout on read (pull) | Hybrid |
| --- | --- | --- | --- |
| Work happens | When a post is published | When the feed is opened | Push for most authors, pull for hot ones |
| Read cost | Low: precomputed | Higher: merge on demand | Low plus a small merge |
| Wasted work | Feeds of inactive users | None | Reduced |
| Hot account | Millions of writes per post | No write cost | Skipped at write time |
| Main failure mode | Partial fanout, duplicates | Slow, costly reads | Both, plus a drifting cutoff |

The source describes the push drawbacks as the "hotkey problem" for users with many friends and wasted computation for users who rarely log in. Its hybrid pushes for most users and lets followers pull from celebrities or users with many followers, but it gives no follower-count cutoff.[^xu-fanout] There is no universal cutoff. Pick one from your own fanout cost, queue lag, and read-merge cost, and expect to revisit it. A heavy follower's timeline writes can be sampled, but a celebrity's post cannot be dropped; it is stored separately and merged on read.[^ddia-timeline]

## Making fanout safe

**Keep a durable origin.** Write the post to its own durable store first. Feed lists are derived copies you can rebuild, and the lesson on [Raw events and derived views](/system/learn/raw-events-and-derived-views/) explains that split. Enqueueing the fanout in the same commit as the post avoids a post that was stored but never fanned out; see [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/).

**Fan out in pages with a cursor.** The author's follower list may be huge, so a job reads followers in key order, a page at a time, records the last follower processed, and resumes from it after a crash. Advance that cursor only after every destination write it covers is durable. If the cursor moves past follower 40,000 while that follower's write failed, a restart resumes after it and the post is never delivered there. See [Social graphs and edge storage](/system/learn/social-graphs-and-edge-storage/). The source's workers read friend IDs, apply settings such as muting, queue the work, and store `<post_id, user_id>` entries in a feed cache with a configurable size limit.[^xu-fanout] Storing IDs rather than full objects keeps the cache small.

**Deduplicate.** Queue retries and a restarted job produce duplicates, so make "insert post P into user U's feed" idempotent, for example with a unique key on `(user_id, post_id)`. Deduplication makes repeated pages harmless; it does not excuse advancing the cursor past a failed write. See [Idempotent consumers](/system/learn/idempotent-consumers/), [Fanout and delivery state](/system/learn/fanout-and-delivery-state/), and [Queue lag and backpressure](/system/learn/queue-lag-and-backpressure/).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/realtime/hybrid-feed-write-and-read-paths.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/realtime/hybrid-feed-write-and-read-paths.svg" width="960" height="540" loading="lazy" alt="Write path: a post is stored durably, a fanout queue with cursor, retries, and dedup feeds workers that write post IDs to follower feeds; hot authors skip per-follower writes. Read path: a pushed feed list and pulled hot-author posts are merged, deduplicated, and ranked, then access-checked and hydrated, then returned as a page with a cursor." />
  </a>
  <figcaption>Pushed IDs and pulled posts meet at read time, where merging, access checks, and pagination happen.</figcaption>
</figure>

## Reading the feed

On read, the source's feed service fetches post IDs from the feed cache, then hydrates them with user and post objects from other caches before returning the result.[^xu-read] A hybrid adds the recent posts of hot authors the user follows, then:

1. **Merge and dedupe** by post ID, because an author may have crossed the hot threshold after some posts were already pushed. The opposite transition needs more care. When a hot author drops back to normal, the posts written while hot were never pushed, so stopping the pull path loses them from feeds. Keep pulling that author for a feed window (or backfill their old posts into followers' feeds) before the pull stops, using a transition epoch or an overlap period.
2. **Rank**, for example by time or by a scoring function.
3. **Check access** now. A mute, block, or visibility change made after fanout must still apply, so a filter at fanout time is not enough.
4. **Paginate** with a cursor built from a stable sort key such as `(time, post_id)`, not an offset, because new posts arrive between page requests. If ranking can change, keep the IDs already shown, or pages may repeat items. Remembering shown IDs prevents duplicates but not misses: a post that re-ranks above the page boundary after you passed it can be skipped. Avoiding misses needs a stable as-of ranking, a cursor or snapshot taken at the first page; otherwise paging a dynamic ranking is best effort. See [Resources and pagination](/system/learn/resources-and-pagination/).

**Checked example.** A user's feed list holds posts p9, p7, p5, and the user follows one hot author whose recent posts are h8 and h6. Merging by time gives p9, h8, p7, h6, p5. If p7 was deleted after fanout, the hydration step drops it and the page has four items, so request a few extra IDs per page. If h6 had also been pushed before the author became hot, the merge sees it twice and keeps one.

<details class="knowledge-check">
<summary>Knowledge check: a fanout worker crashes after writing a post into 40,000 of an author's 100,000 followers' feeds. What makes restarting safe?</summary>

A saved cursor lets the job resume near the 40,000th follower instead of starting over, provided it was advanced only after the writes it covers were durable; a cursor that ran ahead of a failed write would skip that follower. The unique `(user_id, post_id)` insert makes any repeated writes harmless. The post itself is in the durable origin store, so nothing depends on the lost worker's memory.

</details>

**Takeaway:** push moves cost to writes, pull moves it to reads, and a hybrid needs a durable origin, a resumable deduplicated fanout, and read-time merging, access checks, and cursor pagination.

## References

[^ddia-timeline]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 2, "Case Study: Social Network Home Timelines," printed pp. 34-36 (PDF pp. 58-60). Polling and lookup arithmetic, fanout on write at 5,800 posts per second and 200 followers, queueing deliveries, sampling a heavy follower's writes, and storing celebrity posts separately and merging on read. The figures are the book's illustrations.
[^xu-fanout]: Alex Xu, System Design Interview: An Insider's Guide, Volume 1, 2nd ed., ch. 11 "Design a News Feed System," fanout service, PDF pp. 172-173 (printed page numbers were not recoverable from the PDF used). Pros and cons of push and pull, the hotkey problem, the hybrid approach, and the fanout workflow with a message queue and feed cache.
[^xu-read]: Alex Xu, System Design Interview: An Insider's Guide, Volume 1, 2nd ed., ch. 11, news feed retrieval and cache architecture, PDF p. 175. Feed IDs fetched from the cache, then hydrated from user and post caches.
