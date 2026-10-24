---
title: "Collaboration and conflict resolution"
subtitle: "Merge concurrent edits so replicas agree, then decide separately what the merge cannot: intent, permissions, validity, and undo."
description: "Compare operational transformation and CRDTs for concurrent edits, state what convergence guarantees and requires, and list the decisions a merge algorithm leaves to your application."
readingTime: "8 min"
---

When two people edit the same document at once, each sees their own change first and the other's later. A collaboration system must combine the edits so that everyone ends with the same document. That is a convergence problem, and it is narrower than it sounds.

## Why indexes break

Take the text `ab`. Replica A inserts X at index 0 and has `Xab`. At the same time replica B inserts Y at index 2 and has `abY`. If each replica simply replays the other's operation, A inserts Y at index 2 of `Xab` and gets `XaYb`, while B inserts X at index 0 of `abY` and gets `XabY`. The replicas diverge, and A's Y landed before the b that B's Y followed. An operation that says "at index 2" means something different once an earlier insert has happened.

## Two merge families

- **Operational transformation (OT)** records the index of each operation and transforms it against concurrent operations already applied. A's X at index 0 shifts B's Y from index 2 to 3, giving `XabY` on both sides.[^ddia-ot] A simple design has a central server order operations in one linear history, with clients rebasing their pending changes, as the ProseMirror collaboration article from 2015 describes.[^pm]
- **CRDTs** are data types designed so concurrent updates merge. The sequence CRDT used here gives each element a unique, immutable ID and expresses an insert as "after the element with this ID", so no index transformation is needed. Concurrent inserts at the same position are ordered by ID.[^ddia-ot] Y's insert is "after b", which yields `XabY` in any delivery order. Stable element IDs are this example's mechanism, not a property of every CRDT: counters, for instance, merge per-replica components, and sets merge with other rules.[^shapiro]

Both are used in practice: the source names Google Docs as an OT example, and Yjs and Automerge as CRDTs and ShareDB as OT for JSON data.[^ddia-ot] That describes usage; it does not make the two equivalent, and this lesson does not rank them.

| | OT | CRDT |
| --- | --- | --- |
| Concurrent position | Transform the index against other operations | In a sequence CRDT, refer to a stable element ID |
| What replicas must exchange | Operations, usually ordered by a server | Updates or state, mergeable in any order |
| Named in the source | Google Docs, ShareDB | Yjs, Automerge |

## What convergence promises

The book's guarantee is strong eventual consistency: replicas that have processed the same set of writes have the same state, whatever order they arrived in.[^ddia-ot] The original CRDT paper separates two pieces. Strong convergence is the property that correct replicas that have delivered the same updates have equivalent state. Strong eventual consistency (SEC) adds eventual delivery and termination of method executions. Its theorem for operation-based CRDTs assumes causal delivery, termination of the update methods, and concurrent updates that commute.[^shapiro] Yjs states the same condition in practice: its updates are commutative, associative, and idempotent, so duplicates and reordering are harmless, and all clients sync up once they have received all document updates.[^yjs-updates]

The condition is "same updates delivered". A client that never receives an update stays different, so a log that dropped history needs a snapshot resync, as in [Polling, SSE, and WebSockets](/system/learn/polling-sse-and-websockets/). Yjs state vectors let peers exchange only what the other lacks.[^yjs-updates] During a partition replicas also differ, converging only after they exchange updates.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/realtime/concurrent-inserts-ot-and-crdt.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/realtime/concurrent-inserts-ot-and-crdt.svg" width="960" height="540" loading="lazy" alt="Two replicas start with 'ab'. A inserts X at index 0 and B inserts Y at index 2. Reusing the index gives 'XaYb' on A and 'XabY' on B. OT transforms Y's index from 2 to 3 and a sequence CRDT inserts Y after the ID of b, so both replicas get 'XabY'. A note says convergence needs every update delivered and does not decide business intent, permissions, validity, or undo." />
  </a>
  <figcaption>The same two edits diverge when the index is reused and converge under either family.</figcaption>
</figure>

## What a merge does not decide

**Business intent.** Convergence picks a deterministic outcome, not the one the users meant. If two people both type a title, both are kept in some order. A rule like "a list holds at most five items" cannot be kept by letting everyone add and merging afterwards: two replicas each adding a sixth item merge to six. The book notes that merge-time resolution can only drop some items. Other designs avoid the violation up front, such as coordinating admission through one authority, giving each replica an escrow of the rights to add (reserved slots), or rejecting the add. Some conflicts are subtle, such as overlapping bookings of one meeting room, which needs an application rule.[^ddia-ot]

**Permissions.** A replica merges whatever updates it receives. Check authorization before accepting or relaying an update, and check again after membership or role changes. Awareness data such as cursors is separate from document updates, and a peer silent for 30 seconds is marked offline, which makes it presence information and not an access signal.[^yjs-awareness] See [Connections, presence, and reconnects](/system/learn/connections-presence-and-reconnects/).

**Semantic correctness.** A merged text may be consistent yet broken, such as invalid JSON, a failing build, or a formula referring to a deleted cell. Validate at the application level, and treat invalid merged states as a design case.

**Undo.** There is no single obvious "undo" in a shared document. Yjs's `UndoManager` undoes selectively: it tracks specific origins and scopes, and groups edits made within a `captureTimeout` window, default 500 ms.[^yjs-undo] Undoing someone else's change, or everything, is a product decision.

**Storage growth.** `Y.mergeUpdates` merges update binaries without loading a document, but it does not garbage-collect deleted content. To shrink a long-lived document, load the updates into a `Y.Doc` with garbage collection supported and enabled, then encode that document's state as a new update.[^yjs-updates][^yjs-doc] Do not replace the document with a plain JSON snapshot: that discards the CRDT identities, so an old offline edit, which refers to those identities, can no longer be merged. Either keep the protocol metadata that later updates need, or declare a new epoch and force every client to resync from the compacted state and drop or re-base its older local edits. Setting `doc.gc = false` keeps old content restorable at the cost of size.[^yjs-doc]

For annotations and cursors that must stay attached through concurrent edits, see [Tags, annotations, and live commentary](/system/learn/tags-annotations-and-live-commentary/).

<details class="knowledge-check">
<summary>Knowledge check: a CRDT-based editor shows two users the same document, but a third user's offline edits are never delivered. Is convergence violated?</summary>

No. The guarantee is conditional: replicas that have delivered the same updates are equal. The third replica has simply not delivered or sent some updates. The system must deliver them (for example by exchanging state vectors and missing updates), not assume the model covers lost history.

</details>

**Takeaway:** OT and CRDTs both make concurrent edits converge, provided every update is delivered, but permissions, intent, validity, and undo stay application decisions.

## References

[^ddia-ot]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 6, "Multi-Leader Replication," automatic conflict resolution, CRDTs and OT, and types of conflict, printed pp. 226-228 (PDF pp. 250-252). Convergence and strong eventual consistency; limits such as a five-item list; OT index transformation; CRDT identifiers; usage examples; the room-booking conflict.
[^shapiro]: Marc Shapiro, Nuno Preguiça, Carlos Baquero, and Marek Zawirski, ["Conflict-free Replicated Data Types"](https://inria.hal.science/inria-00609399v1), INRIA Research Report RR-7687 (2011), Definition 2.2 (eventual consistency: eventual delivery, convergence, termination) and Definition 2.3 (strong convergence), printed pp. 5-6 (PDF pp. 8-9); Theorem 2.2, printed p. 8 (PDF p. 11); section 4.1, printed p. 11 (PDF p. 14), for counters. Printed page equals PDF page minus 3 in the copy read.
[^yjs-updates]: Yjs documentation, ["Document Updates"](https://docs.yjs.dev/api/document-updates), read 23 Oct 2026. Updates are commutative, associative, and idempotent; clients sync up when they have received all document updates; state vectors support diffs; `Y.mergeUpdates` merges updates but does not garbage-collect deleted content, so you must load the document into a `Y.Doc` to reduce its size.
[^yjs-doc]: Yjs documentation, ["Y.Doc"](https://docs.yjs.dev/api/y.doc), read 23 Oct 2026. `doc.gc` enables or disables garbage collection; disabling it lets you restore old content.
[^yjs-awareness]: Yjs documentation, ["Awareness"](https://docs.yjs.dev/api/about-awareness), read 23 Oct 2026. Awareness is separate from document updates, and a peer with no update for 30 seconds is marked offline.
[^yjs-undo]: Yjs documentation, ["Y.UndoManager"](https://docs.yjs.dev/api/undo-manager), read 23 Oct 2026. Undo and redo are scoped to tracked origins and shared types, and edits within `captureTimeout` (500 ms by default) are merged.
[^pm]: Marijn Haverbeke, ["Collaborative Editing in ProseMirror"](https://marijnhaverbeke.nl/blog/collaborative-editing.html), 28 Jul 2015, read 23 Oct 2026. A historical design description: operations transformed against concurrent ones, and a central server ordering changes in a versioned linear history.
