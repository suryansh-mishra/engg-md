---
title: "Design a collaborative editor"
subtitle: "Pick one merge model, state the delivery it needs, give every operation a unique ID, and remember that two replicas agreeing is not the same as the text being right."
description: "A bounded collaborative text editor design using one sequence CRDT: unique operation IDs, causal delivery, offline edits, duplicates and reordering, authorization and revocation at the server, a durable operation log with snapshots, cursor anchors that are not indexes, and tombstone garbage collection that needs a frontier protocol instead of a timer."
readingTime: "15 min"
---

Two people type into the same paragraph. One is on a train with no signal. When the train reaches a station, both edits have to appear, in the same order for everyone, with nothing doubled. The hard parts are not the typing. They are what an operation refers to, what the network may do to it, and when it is safe to forget a deleted character.

## Scope and invariants

Assume a plain-text document with a handful of editors at once, laptops and phones that go offline for minutes or hours, and a server we run. The numbers are illustrative. Hard invariants:

- **Convergence.** Replicas that have applied the same set of operations show the same text.
- **No lost or doubled edits.** An accepted operation takes effect once, however many times it is delivered. A reused operation ID with different content is an error, not a duplicate.
- **Authorization.** Only a user who holds edit permission at the operation's place in the document's commit order can add it. Revocations and edits are ordered by the same authority.
- **Durability.** An operation the server acknowledged survives a server crash.
- **No dangling references.** The server never acknowledges an operation as applied while an element it refers to is unknown, and it never discards an element an unsent or in-flight operation may still refer to.

Not promised: that the merged text means what either author intended. That is a separate question, covered below.

## Choose one model

There are two families for this problem. In operational transformation (OT), an operation names an index, and a function rewrites it against concurrent operations. In a CRDT (conflict-free replicated data type), every element gets a unique ID and operations are designed to commute. DDIA describes both, including the CRDT idea of giving each character a unique ID and inserting "after" an ID rather than at an index.[^ddia-crdt]

This lesson uses an **operation-based RGA sequence CRDT** (a replicated growable array), simplified to plain text. The ordering rule below is the one Kleppmann and colleagues describe for RGA.[^rga] It is a teaching version, not Yjs, Automerge, or any other library, which use their own algorithms and encodings. All IDs below belong to this one text sequence. Other data types in the same document, such as a map of settings, would need their own IDs and rules.

Two numbers per operation do two different jobs, and they must not be confused:

- **Operation ID `(replica, seq)`.** Each replica numbers the operations it emits 1, 2, 3 with no gaps. This is used to deduplicate, to detect missing operations, and to name an element. An inserted character's ID is its insert operation's ID.
- **Order stamp `(lc, replica)`.** Each insert carries a Lamport clock value `lc`: one more than the largest `lc` the replica had seen or made when it created the insert. Stamps are compared by `lc`, then by replica ID. This is used only to order characters.

The operations:

- `insert(id, stamp, parent)` adds a character anchored to the existing character `parent` (or to the document start).
- `delete(id, target)` does not remove `target`. It marks it as a **tombstone**: hidden from the text but still in the structure.

**Ordering rule.** Each character's parent is the character it was inserted after. This forms a tree. The text is a depth-first, pre-order walk of the tree, and the children of a node are visited in **descending** order of stamp.[^rga] A later insert at the same spot has a larger `lc`, so it comes first, right after the parent. That is what keeps a user's new character where they put it.

Take `a = (A,1)` with `lc 1`, and `b = (A,2)` with `lc 2` anchored to `a`, so the text is "ab". Replica B, which has seen both, inserts X after `a` as `(B,1)` with `lc 3`. Concurrently, replica C, which has also seen both, inserts Y after `a` as `(C,1)` with `lc 3`.

| Node | Parent | Stamp |
| --- | --- | --- |
| `a` | start | (1, A) |
| `b` | `a` | (2, A) |
| X = `(B,1)` | `a` | (3, B) |
| Y = `(C,1)` | `a` | (3, C) |

The children of `a`, in descending stamp order, are Y (3,C), X (3,B), then `b` (2,A). Every replica, whatever order the operations arrive in, walks the tree the same way and shows "aYXb". The order of X and Y is arbitrary but identical everywhere. If B alone had inserted X, the text would be "aXb". An ascending rule would walk `b` first and show "abXY" in the concurrent case, and "abX" if B alone inserted: the character B placed right after `a` would jump behind `b`. Swapping the tuple fields does not repair this in general, because the order has to respect what the inserter had already seen, which is what the Lamport clock records.

The tombstone is not a quirk. An insert names its parent by ID, and the position of a whole subtree hangs from it. If a concurrent delete erased the parent, a replica that had not yet seen the delete could never place the insert. Shapiro and colleagues state this reason for tombstones in sequence CRDTs.[^shapiro]

## Minimal topology

```
 Replica A ─┐                                    ┌─ op log (ordered, unique IDs)
 Replica B ─┼── WebSocket ── Collaboration server ┤
 Replica C ─┘     (ops, acks, presence)           └─ snapshots (sequence + frontier)
```

Replicas edit locally first and send operations. The server **authorizes, deduplicates, appends to a durable log, acknowledges, and fans out**. This is one design choice: a central server is not required by a CRDT, but it gives one place to check permissions and to decide what is durable. Connection handling and presence are in [Connections, presence, and reconnects](/system/learn/connections-presence-and-reconnects/) and the general conflict problem is in [Collaboration and conflict resolution](/system/learn/collaboration-and-conflict-resolution/).

## Assumptions this CRDT needs

Operation-based CRDTs like this one need **causal delivery**: an operation must not be applied before the operations it depends on. An insert depends on its `parent` element and on the same replica's previous operation, and a delete depends on its target. Shapiro and colleagues define causal delivery as an assumption of the operation-based model.[^shapiro]

The network will not give you that. It can duplicate and reorder. So the server and each replica check on receipt:

1. **Deduplicate with a fingerprint.** The log stores a hash of each operation's canonical content. If `(replica, seq)` has been applied and the hash matches, it is a duplicate: acknowledge it and change nothing. If the ID matches and the content differs, **reject** it as an `id_conflict`. That means two writers share an ID or a client is buggy or hostile, and acknowledging it as harmless would hide a divergence.
2. **Check dependencies.** Apply `(R, n)` only if `(R, n-1)` is applied and the referenced `parent` or `target` is known. The server commits an operation only when its dependencies are already in the log, so the log order is a causal order and fan-out in log order is causal for everyone.
3. **Buffer with a bound.** An operation whose dependencies are missing may wait in a small buffer, for example a few hundred operations per document and a short deadline. It is **not** acknowledged as accepted while it waits, and the client is told which operation is missing. If the buffer or deadline runs out, the server rejects it with `missing_dependency`. An unknown anchor that never resolves must not sit "accepted" forever. A replica that overflows its own buffer reloads a snapshot.

Some libraries make their update format safe to apply in any order and more than once. The Yjs documentation says its updates are commutative, associative, and idempotent.[^yjs] If you build your own, as here, you must provide that yourself with the checks above. Do not assume delivery is clean because it usually is.

## Identity: the replica ID is part of correctness

`(replica, seq)` is unique only if no two writers share a replica ID and no writer reuses a `seq`. That sets three rules:

- **One replica ID per editing session of one device or tab, stored with the pending operations.** Two tabs that share an ID will both emit `(R, 7)` with different content. The server sees the same ID with a different fingerprint and rejects the second, so it cannot silently drop one tab's edit as a "duplicate".
- **Restoring a device from a backup is dangerous.** It may reuse sequence numbers already issued. Treat a restore as a new replica.
- **Reconnect with the same ID.** A client that lost its connection resends its unacknowledged operations with their original IDs. The server ignores any it already has. If the client invented a new ID on each reconnect, a resend would be a new operation and the text would double.

## Server state: a log and snapshots

The authoritative state is an ordered **operation log**. Each row has `(doc, log_pos, replica, seq, lc, kind, body, fingerprint)` with a unique constraint on `(doc, replica, seq)`. A resend with the same fingerprint finds the existing row and the server answers "already have it". A resend with a different fingerprint is rejected. An acknowledgment is sent after the row is committed.

A **snapshot** holds the materialized tree including tombstones and parent links, a **frontier**, and the `log_pos` it covers. The frontier is, for each replica, the highest **contiguous** `seq` applied. Because the server commits operations only in per-replica order, the log has no holes, and the frontier is never the largest `seq` seen with gaps below it. The snapshot is built by replaying the log through exactly `log_pos`, so the state, frontier and position describe the same moment. A snapshot labeled with a position earlier than its state would only repeat operations the dedup absorbs; one labeled later than its state would skip operations for good. To recover, load the latest snapshot and replay the log after its `log_pos`. This is the usual write-ahead log pattern from [WAL and crash recovery](/system/learn/wal-and-crash-recovery/) and rebuilding state from a log, as in [Replay and rebuild](/system/learn/replay-and-rebuild/). A snapshot is a cache of the log, not a second source of truth.

Reconnect uses two positions. The replica says "I have the log through `log_pos 4`, and my last operation was `(B, 1)`". The server sends the operations after 4, and tells the replica the highest `seq` it has committed for that replica, so the replica resends only what is missing.

## Authorization and revocation

The document row holds the access list and an `acl_gen` counter, and it holds the per-document `log_pos` counter. Appending an operation and changing permissions are both transactions on that row, and they take the row lock **first**: `SELECT ... FROM docs WHERE doc = :d FOR UPDATE`. An append then reads the access list under that lock, checks that the author may edit, takes the next `log_pos`, inserts the operation, and commits, still holding the lock. A revocation takes the same lock first, updates the access list, bumps `acl_gen`, and writes a `revoke` entry that takes its own `log_pos`. Every operation then falls either before or after the revocation in one commit order, and an append cannot check a permission that a concurrent revocation is about to remove. Checking permission when the message arrives on the network and appending after the revocation committed would break that, and so would a check made before the lock is taken. Allocating positions from a bare database sequence is not enough either, because numbers can be handed out in one order and committed in another (the same hazard appears in [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/)).

The rule is "valid at its place in the commit order", not "valid when the user typed", because the server cannot trust a client's clock. An old offline operation from a user revoked before it arrived is rejected. That is a product choice, and the alternative is to quarantine such operations for an owner to review. See [Authentication and authorization](/system/learn/authentication-and-authorization/).

Two limits to state plainly. A revoked user keeps whatever they already received; revocation stops new reads and writes, not memory. And the fan-out connection must be re-checked or closed when `acl_gen` changes, or a revoked reader keeps receiving operations until they disconnect.

## Convergence is not correctness

Take "teh". Alice fixes it by deleting the three characters and typing "the". Bob, who sees the same typo, does the same. Both edits are valid operations and both replicas converge, yet the merged text can be "thethe". Nothing violated convergence, and the text is wrong.

A CRDT guarantees that replicas end up equal. It does not understand your document. Unique IDs and a deterministic order give every replica the same answer, but the answer need not match what a user meant at their cursor. In the model above, concurrent inserts at one spot are ordered by `(lc, replica)`, which is arbitrary but agreed. Kleppmann and colleagues show that RGA keeps sequentially typed runs together but can interleave text from concurrent insertions that were not typed sequentially.[^rga] DDIA makes the same point about automatic merge in general: constraints such as "at most five items" cannot be kept by merging alone.[^ddia-crdt] If your document has rules beyond text order, such as a unique title or a limit, merging alone does not keep them. For example, two replicas that each add one item to a list of four both obey the limit of five locally, and the merge has six. So either enforce the rule somewhere that sees a single history, such as an operation the server may reject, or accept that users will resolve the conflict. The server can show who changed what, and users can undo.

## Cursors are anchors, not indexes

"Cursor at index 1" breaks the moment a remote insert lands before it. A remote change should move the cursor right; an index does not know that. So store the cursor as **an element ID and a side** (before or after that character). The element's position in the text may change; its identity does not. The Yjs docs describe the same idea as relative positions, which attach to an element and are not affected by remote changes, in contrast to indexes.[^yjs]

If the anchor element is later deleted, the tombstone still exists as long as it is retained, so the anchor still resolves, to the nearest visible neighbor. That is one more reason you cannot purge tombstones casually, and why a purge remaps stored cursors first.

Cursor and selection positions are **presence**. They are short-lived and are not part of the document. Send them on the realtime channel, give them an expiry, and keep them out of the operation log. Yjs's awareness is a separate structure with a clock per client and marks a peer offline after 30 seconds without updates.[^yjs]

## Tombstone garbage collection needs causal stability

Tombstones accumulate. A document that is edited for years has far more tombstones than text. Purging them is useful. Doing it on a timer ("older than 30 days") is not safe.

A tempting rule is "purge when every registered replica's frontier covers the delete". That is **not safe**. A frontier says what a replica has *received*. It says nothing about what the replica has *created* and not yet sent. Replica B can create X after `a` while offline, then reconnect, receive the delete of `a`, and acknowledge it, so its frontier covers the delete. If X is still in B's outbox, or in flight, the server purges `a` and then X arrives anchored on an element nobody can find. The worked trace below shows this.

A tombstone can be removed only when **no operation anywhere can still refer to it**, including operations in outboxes and in flight. Shapiro and colleagues call this **stability**: all concurrent updates have been delivered everywhere. It needs a known set of replicas and, in the general case, a commitment protocol among replicas, which is costly.[^shapiro] There are two sound options for this design.

**Option 1: keep the structure, free the payload.** Keep the tombstone's ID, parent link, and stamp, and drop only the character data. Late operations still find their anchor, and the cost is a small fixed record per deleted character.

**Option 2: a purge barrier with an epoch, serialized on the document row.** The doc row also holds the **registered replica set** and a `gc_epoch`. Every step below is a transaction that takes the doc row lock first, like an append, so a purge can never interleave with "check for children, then append a child".

1. **Open the barrier.** The server commits a `barrier(id, gc_epoch + 1, candidates)` entry at its own `log_pos`, where `candidates` are tombstones deleted at or before some earlier position. Snapshots carry the open barrier's metadata. Until a replica's own acknowledgment (step 2) is recorded, the server accepts that replica's operations as usual, including ones anchored on a candidate, and each one gives the candidate a child. Once the acknowledgment `ack(barrier, n)` is recorded, the server enforces the ceiling `n` for that replica: a candidate-anchored operation with `seq > n` is rejected.
2. **Replicas drain, then acknowledge.** An operation that already has a `(replica, seq)` is **immutable**: its body, parent and fingerprint never change, because it may already be in flight, buffered, or committed with a lost acknowledgment, and rewriting it would give the server and the client two different bodies for one ID. So a replica that reads the barrier (a) stops creating new operations anchored on a candidate and keeps those edits as local intents with no ID yet, (b) resends its original pending operations unchanged until the server confirms the contiguous prefix through its highest emitted `seq` `n`, and only then (c) replies `ack(barrier, n)`. After that it turns the held intents into new operations with the next `seq` numbers, anchored on the nearest visible neighbor, and moves stored cursors the same way. No `seq` is skipped. An original anchored on a candidate is still accepted and gives the candidate a child, which keeps the tombstone. Operations arrive on one ordered channel per replica, and after the acknowledgment the server rejects a candidate-anchored operation with `seq > n` using `rebase_required`. Before it, originals up to `n` are accepted unchanged, which is what lets the drain finish.
3. **Purge.** When every registered replica has explicitly acknowledged, and every operation up to each reported `n` is committed (the drain is complete), the server commits a `purge(id, gc_epoch + 1, ids)` entry at its own `log_pos`. It purges a candidate only if it still has no children, so a tombstone with a subtree stays until its whole subtree is purged. A candidate that gained a child between steps 1 and 3 is dropped from the list. Clients apply the `purge` entry like any other log entry, so every replica drops the same nodes at the same `log_pos`, remaps stored cursors that anchored on them, and moves to the new epoch. A snapshot taken at or after that position is already purged.
4. **Late and new replicas.** An operation carrying an older epoch that refers to a purged element is rejected with `rebase_required`. It is never accepted and left dangling. Joining and unregistering are also transactions on the doc row. A replica that joins while a barrier is open loads a snapshot that includes the barrier. Being registered at the current epoch does not count as an acknowledgment: it follows step 2 like any other replica (with nothing to drain it replies at once), and the purge waits for that reply.
5. A replica that has been offline longer than a limit is **unregistered** and can no longer send operations. On return it must reload a snapshot, and its pending edits are either rebased by a replay policy or shown to the user for re-entry. This is a product decision you must make and state. Without it, one abandoned laptop blocks garbage collection forever, or a timer purges something it still needs.

The barrier is this design's own protocol, and it assumes one ordered channel per replica and a server that is the only writer of the log. Option 1 is the default, and a reasonable one until storage cost shows up in measurement.

## Worked trace

Document "ab" with `a = (A,1)` at `lc 1` and `b = (A,2)` at `lc 2`. Log position 4 is current, `acl_gen` is 12, `gc_epoch` is 0.

1. Replica B goes offline. It inserts "X" after `a` as `(B,1)` with `lc 3`. Its tree is `a` with children X (3,B) then `b` (2,A), so it shows "aXb".
2. Replica A deletes `a` as `(A,3)`. The server commits it at position 5 under `acl_gen` 12. `a` is now a tombstone.
3. B reconnects with the same replica ID and says "log through 4, last op `(B,1)`". The server answers that it has no operation from B. B sends `(B,1)` and a flaky network sends it twice. The server checks the parent `(A,1)` is in the log, commits the first at position 6, and sees the same fingerprint on the second, so it answers "already have it". A second send with different content under `(B,1)` would be rejected as `id_conflict`.
4. The server sends B position 5 and sends A position 6. Both replicas hold `[a deleted]` with children X and `b`, so the visible text is "Xb". The tombstone is why `(B,1)`'s parent `a` still resolved.

**The unsafe purge.** Change step 3: B reconnects, downloads position 5, applies it and acknowledges the frontier `A:3`. Then the connection drops, and `(B,1)` is still in B's outbox. A server using "every frontier covers the delete" purges `a` now. When B resends `(B,1)` with parent `(A,1)`, the server has no such element. It cannot place X, and acknowledging it would be a lie. With the barrier instead, B keeps any new candidate-anchored edits as local intents, sends its original `(B,1)` unchanged, and acknowledges only after the server confirms it at position 6, reporting `n = 1`. The server then finds `a` still has a child, so it keeps the node. An old-epoch operation that did arrive after a purge would get `rebase_required`.

**Server crash after step 3's commit but before the ack.** B times out and resends `(B,1)`. The constraint finds the row, the fingerprint matches, and the server acks. Nothing doubles. **Crash before the commit.** The row does not exist, so the resend inserts it. Either way B cannot tell the difference, which is why the unique ID and the fingerprint matter.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-platform-collab-crdt-ops.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-platform-collab-crdt-ops.svg" width="960" height="540" loading="lazy" alt="Sequence between replica A, the server operation log, and replica B. B inserts X offline, A deletes the parent element, and B receives the delete and acknowledges it while its insert is still unsent. A purge rule based only on received frontiers drops the parent, so the late insert has an unknown anchor and is rejected. The safe rule waits for B to drain its outbox and keeps the node. Boxes below state the ordering rule, the purge barrier, and the durable state." />
  </a>
  <figcaption>Figure 1. Why a frontier of received operations is not enough to purge a tombstone. B's unsent insert still refers to the deleted element.</figcaption>
</figure>

## Alternatives and tradeoffs

- **Central-server OT.** Index-based operations are transformed against concurrent ones, and the server orders them. DDIA notes this is how Google Docs works.[^ddia-crdt] A client does not need the server for every keystroke: it can apply local edits at once, queue them while offline, and transform them against the server's history when it reconnects. The costs are elsewhere: the server must keep history back to the oldest revision any client may still be based on, and the transform functions are hard to get right. OT avoids this tombstone representation and the replica-set purge, but it has its own retention problem: the server must keep transform history, and a client that is further behind than that history needs a stale-client policy (reload and rebase, or show its edits to the user). Sun and colleagues argue OT remains the choice in most deployed co-editors and that claims of CRDT superiority are overstated; that is one group's critical review, not a settled result.[^sun]
- **A CRDT library** such as Yjs or Automerge gives you tested merge code, compact encodings, and garbage collection options. You still own authorization, durability, snapshots, and the semantic merge limits above. Check what each library's garbage collection assumes.
- **Last-writer-wins on the whole document** is simple, and it loses one person's edits. It fits settings, not prose.
- **Locking** (one editor at a time) is correct and simple, but it rules out simultaneous editing. It can still suit check-out and review workflows, so it is a different product, not "no collaboration".

<details class="knowledge-check">
<summary>Three registered replicas have each acknowledged a frontier that covers the delete of <code>a</code>, so the server purges <code>a</code>. Then replica B uploads an insert anchored on <code>a</code>. How can that happen, and what makes the purge safe?</summary>

A frontier covers what a replica has received, not what it has created. B made the insert offline, received and acknowledged the delete, and the insert was still in its outbox or in flight. The purge is safe only when no operation anywhere can still refer to the tombstone. Either keep the node and free only its payload, or run a barrier under the document row lock: each replica holds new candidate-anchored edits as intents, drains its original operations unchanged until the server confirms them, and only then reports its highest `seq`. The server waits for every registered replica, including any that joined during the barrier, then commits one `purge` entry for nodes nobody hangs from, which every replica applies at the same `log_pos`, and bumps `gc_epoch`. Older-epoch operations that refer to purged elements get `rebase_required`.

</details>

**Takeaway:** choose one merge model and state what it needs. Here that is an RGA order (Lamport stamps, descending siblings), causal delivery checked per replica with a bounded buffer, and operation IDs that are unique and fingerprinted. Authorization and revocation share one commit order, snapshots cover a contiguous frontier at a matching `log_pos`, and convergence only means replicas agree. Purge tombstones only after causal stability, including unsent operations, or keep the structure and free the payload.

## References

[^ddia-crdt]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 6, sync engines and local-first software, conflict handling, and automatic conflict resolution, printed pp. 220-228 (PDF pp. 244-252; PDF = printed + 24). Used for: CRDTs give each character a unique ID and insert after an ID, OT transforms index-based operations (printed pp. 226-228), Google Docs as an OT example (printed p. 228), and that automatic merge cannot preserve constraints such as a five-item cap (printed p. 227).
[^shapiro]: Marc Shapiro, Nuno Preguiça, Carlos Baquero, Marek Zawirski, ["A comprehensive study of Convergent and Commutative Replicated Data Types,"](https://inria.hal.science/inria-00555588v1) INRIA Research Report RR-7506 (2011), retrieved 2026-10-23. Used for: operation-based types assuming causal delivery (section 2), tombstones in sequence types so concurrent insertions can proceed (section 3.4), and garbage collection through stability, which needs a known replica set and knowledge of what others have delivered, and in general a commitment protocol (sections 4.1 and 4.2, HAL PDF pp. 41-42). The toy design here is my own simplification of RGA, not an algorithm from that report; the GC barrier protocol is likewise my own design.
[^rga]: Martin Kleppmann, Victor B. F. Gomes, Dominic P. Mulligan, Alastair R. Beresford, ["Interleaving anomalies in collaborative text editors,"](https://martin.kleppmann.com/papers/interleaving-papoc19.pdf) PaPoC 2019, section 3 and Figure 5, retrieved 2026-10-23. RGA assigns each operation a unique logical timestamp (Lamport timestamps in later presentations), each insertion is anchored to the character that was its immediate predecessor, the anchors form a tree, the document is a depth-first pre-order traversal with sibling nodes visited in descending timestamp order, and RGA can interleave concurrent insertions that were not typed sequentially. The Roh et al. original paper was not read.
[^yjs]: Yjs documentation, ["Document Updates,"](https://docs.yjs.dev/api/document-updates), ["Relative Positions,"](https://docs.yjs.dev/api/relative-positions), and ["About Awareness,"](https://docs.yjs.dev/api/about-awareness), retrieved 2026-10-23. Updates are commutative, associative, and idempotent and can be applied in any order and more than once; relative positions attach to an element and are unaffected by remote changes, unlike indexes; awareness is a separate structure from the document, uses an increasing clock per client, and marks a peer offline after 30 seconds without updates.
[^sun]: Chengzheng Sun et al., ["Real Differences between OT and CRDT in Correctness and Complexity for Consistency Maintenance in Co-Editors,"](https://arxiv.org/abs/1905.01302) arXiv:1905.01302, abstract only, retrieved 2026-10-23. The abstract states that OT remains the choice for most deployed co-editors and disputes broad CRDT superiority claims. I did not read the body, so only that abstract-level claim is used.
