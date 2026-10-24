---
title: "Tags, annotations, and live commentary"
subtitle: "Attach data to a target through an anchor that can survive edits, and order a live stream by server-assigned position instead of by arrival at each viewer."
description: "Model tags as unique edges, annotations with a content version and stable anchors, and live commentary with per-stream ordering, lag, and corrections."
readingTime: "7 min"
---

Tags, annotations, and live commentary all attach new information to something else: a post, a span of text, or a moment in an event. The hard questions are what the attachment points at, and whether it still points there after the target changes.

## Tags are edges

A tag on a post is a many-to-many relationship, so store it as a row `(post_id, tag_id)` with a unique key, the same idempotent pattern as [Reactions and live counters](/system/learn/reactions-and-live-counters/). Normalize the tag text into a canonical form for lookup, such as case-folded and trimmed, and keep the original spelling for display. Searching by tag needs an index on `tag_id`, which costs a write on every tag change; see [Indexes and write cost](/system/learn/indexes-and-write-cost/). Tag counts are derived, so use the same exact-or-approximate decision as for reaction counts. Tags that reveal a private post or person must obey the same visibility rules as the post.

## Annotation coordinates

An annotation anchors a comment to a region: characters in a text, a block in a document, or a time range in a video. The W3C Web Annotation Data Model separates the target from how to find the region in it, using selectors, and it names the risk plainly.

- A **text position selector** gives start and end character offsets. It copies no text, but it is "very brittle" to edits, and the specification recommends adding a State to identify the right representation.[^wam]
- A **text quote selector** stores the exact text plus some text before (prefix) and after (suffix) to tell repeated passages apart. If several matches remain, the selection is treated as matching all of them.[^wam]
- A **State**, such as a time state, records which version or point in time of the resource was annotated.[^wam]

So the useful record is `(content_version, selectors…)`. Offsets are exact only against the stored version. Against a newer version, re-find the region by quote and then decide.

**Checked example.** In version 1, `the cat sat on the mat`, "cat" occupies offsets 4 to 7. Version 2 inserts `Yesterday, ` (11 characters) at the start. Offsets 4 to 7 in version 2 select `erd`, with no error raised. Searching for the quote "cat" with prefix "the " and suffix " sat" finds one match at offsets 15 to 18, so the anchor moves. If zero or several matches were found, mark the annotation orphaned or ambiguous and show the original version.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/realtime/annotation-anchor-reanchoring.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/realtime/annotation-anchor-reanchoring.svg" width="960" height="540" loading="lazy" alt="An annotation on version 1 of the text 'the cat sat on the mat' stores offsets 4 to 7. After 'Yesterday, ' is inserted in version 2, the stored offsets select 'erd', drawn dashed, while a quote selector finds 'cat' at 15 to 18, drawn solid. A rule box says to use offsets only on the same version, search by quote on newer versions, move the anchor on one match, and otherwise mark it orphaned or ambiguous." />
  </a>
  <figcaption>The same edit breaks an offset silently and leaves a quote selector findable.</figcaption>
</figure>

| Anchor | Survives unrelated edits | Failure mode |
| --- | --- | --- |
| Offsets with content version | Only on the same version | Wrong text after any earlier insertion |
| Quote with prefix and suffix | Yes, if the text is unchanged | Quoted text edited, or repeated text |
| Stable element anchor | Yes, even under concurrent edits | Target deleted, so the anchor is orphaned |
| Media time range | Yes, for the same media | A re-cut changes meaning |

In a collaborative editor, positions can instead attach to an element. Yjs relative positions are fixed to an element of the shared document, not to an integer index, because an integer range is invalidated as soon as a remote change edits the document. They resolve to null if the target cannot be referenced or was deleted, so even this anchor must be allowed to fail.[^yjs-rel] The next lesson, on collaboration and conflict resolution, covers the editing side.

## Live commentary

Live commentary is an append-only stream of entries about an ongoing event. Three properties matter.

**Order.** Give each entry a server-assigned position within its stream, as in [Unread state and read cursors](/system/learn/unread-state-and-read-cursors/). The source's chat design requires message IDs that are unique and sortable, and notes a per-channel sequence is sufficient.[^xu-ids] Log order is defined within a partition, so one commentary stream should live in one ordered log.[^ddia-order] Keep the event time, such as the match minute, as a separate field, because entries can be written out of event order.

**Lag.** Viewers see entries after the transport, any buffering, and any reconnect gap, so two viewers see the same entry at different moments. Do not promise a shared "now". Servers extend the write path to clients with SSE or WebSockets, and reconnecting clients resume by offset.[^ddia-push] Resume from the last handled position, as in [Polling, SSE, and WebSockets](/system/learn/polling-sse-and-websockets/). A jump from 41 to 44 does not always mean 42 and 43 were lost. Sequence allocation that rolled back, deleted entries, or entries filtered out for this viewer can leave intentional gaps. So the server should publish contiguous positions, using tombstones for deleted entries, or the resume and fetch response should mark the gap explicitly ("42 to 43: none for you"). Then a client can fetch what exists, and it never waits forever for an ID that does not exist or that it is not authorized to see.

**Corrections.** Do not edit history in place on viewers' screens. Append a correction entry that references the earlier entry's ID, and render it as replacing the original. Viewers who reconnect then converge to the same view.

<details class="knowledge-check">
<summary>Knowledge check: a comment is anchored at offsets 120 to 135 of document version 7. The document is now version 9. Why not just highlight offsets 120 to 135?</summary>

Edits in versions 8 and 9 may have shifted the text, so those offsets can select different words with no error. Use the stored version to know what the offsets meant, then re-find the region by its quote and context in version 9. If there is not exactly one match, mark the annotation orphaned or ambiguous.

</details>

**Takeaway:** an annotation anchor needs the content version it was made against and a way to re-find its target, and live commentary needs a server-assigned order with explicit handling for gaps, lag, and corrections.

## References

[^wam]: R. Sanderson, P. Ciccarese, and B. Young, eds., [Web Annotation Data Model](https://www.w3.org/TR/2017/REC-annotation-model-20170223/), W3C Recommendation, 23 Feb 2017, sections 4.2.4 "Text Quote Selector," 4.2.5 "Text Position Selector," and 4.3.1 "Time State." Quote selectors use exact text with prefix and suffix, and multiple matches mean all are matched; the position selector is "very brittle" to changes and a State is recommended; a Time State records when the source is to be interpreted.
[^yjs-rel]: Yjs documentation, ["Y.RelativePosition"](https://docs.yjs.dev/api/relative-positions), read 23 Oct 2026. Index positions are invalidated by remote changes; a relative position is fixed to an element; converting it back can return null if the target cannot be referenced or is deleted.
[^xu-ids]: Alex Xu, System Design Interview: An Insider's Guide, Volume 1, 2nd ed., ch. 12 "Design a Chat System," message ID generation, PDF p. 189 (printed page numbers were not recoverable from the PDF used). IDs must be unique and sortable; a sequence local to a channel is sufficient.
[^ddia-order]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, log-based messaging, printed pp. 497-498 (PDF pp. 521-522). Order within a partition; consumers track offsets.
[^ddia-push]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 13, "Pushing state changes to clients," printed pp. 558-559 (PDF pp. 582-583). Server-sent events and WebSockets extend the write path to the client, and reconnecting clients resume by offset.
