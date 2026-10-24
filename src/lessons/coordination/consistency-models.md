---
title: "Consistency models"
subtitle: "A consistency model is a rule about which histories clients are allowed to observe."
description: "Learn how to describe a system by its operations and histories, what linearizability requires, how sequential, causal, and eventual consistency weaken it, and why serializability is a separate property."
readingTime: "7 min"
---

When data is copied to several places, clients can disagree about what the data is. A **consistency model** states which disagreements are allowed. Before comparing models, you need to say what the operations are and what a client can observe.

## Operations and histories

An **operation** is a request with an invocation (when the client sends it) and a completion (when the client gets the reply). A **history** is the record of these operations across all clients. A consistency model is a set of histories the system may produce.[^jepsen] An operation that times out and never reports a result may or may not have happened, so it must be treated as concurrent with everything after it. That is the unknown outcome from [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/), now stated as a rule about histories.[^jepsen]

Two operations are **concurrent** if neither completes before the other begins. A model must say what clients may see when operations overlap.

## Linearizability

**Linearizability** is the model closest to a single copy. The system behaves as if there were one copy of each object, and every operation takes effect atomically at some point between its invocation and its completion.[^lin] The real-time part gives the rule that matters in practice: if operation A completes before operation B begins, B must see A's effect or a later one. Once any client has read a new value, no later read may return the old one.[^ddia-lin]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable timeline of a history that violates linearizability">
  <a href="/images/lessons/coordination/non-linearizable-history.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/coordination/non-linearizable-history.svg" width="960" height="540" loading="lazy" alt="Timeline with three clients and one register that starts at 0. Client A's write of 1 runs for a long time. Client B reads 1 and finishes while the write is still running. Client C starts a read after B finished and gets 0. The note explains that reading 1 and then 0 with no write of 0 is not linearizable, while C reading 1 would be fine." />
  </a>
  <figcaption>Figure 1. Client C began after B finished, so seeing 0 after B saw 1 is not allowed.</figcaption>
</figure>

B may legitimately see 1 while the write is still running, because the write can take effect anywhere inside its interval. After B finishes, though, the write has already taken effect, so C cannot go back. Linearizability concerns one object at a time, and the scope of "object" varies between systems.[^lin]

## Weaker models

Linearizability constrains every client by real time, which costs coordination. Weaker models drop some of that.

| Model | What it guarantees | What it does not |
|---|---|---|
| Linearizable | One total order that respects real time. | Nothing about multi-object transactions. |
| Sequential | One total order that respects each client's own program order. | No real-time link between clients: a read may return a stale value. |
| Causal | An effect is never seen before its cause. | Concurrent operations may be seen in different orders by different clients. |
| Eventual | Replicas converge once writes stop. | Any order or recency before then. |

In a chat, causal consistency means nobody sees a reply before the message it answers, even though two unrelated messages may appear in different orders for different readers.[^causal] Sequential consistency fixes one order for everyone, but allows that order to lag behind real time.[^seq] Many applications need only **session guarantees**, such as read-your-writes (you see your own update), monotonic reads (you never see data go backward), and consistent prefix (you see writes in the order they were made).[^ddia-lin]

Strength has an availability cost. Jepsen's map says linearizable and sequential consistency cannot be totally available when the network partitions.[^jepsen] Causal consistency can be available if each client keeps talking to the same replica (**sticky available**).[^causal] The CAP lesson develops this.

## Serializability is a different axis

**Serializability** is about transactions touching several objects: the result must equal some serial order of those transactions. It is an isolation property and does not by itself promise that reads are recent. Linearizability is a recency guarantee about single objects. A system with both is called strictly serializable. See [Isolation and anomalies](/system/learn/isolation-and-anomalies/) for the isolation side.[^ddia-lin]

## Example: which model do you need?

An account balance that decides whether a withdrawal is allowed needs the latest value, so a linearizable check is the safe choice. A like counter on a post can lag without harm. A profile edit is fine with read-your-writes: you see your change at once, others a moment later. Pick the weakest model that still protects the invariant.

<details class="knowledge-check">
<summary>A client reads a value and sees 7. A second client then starts a read after the first finished and sees 5, an older value. Which models allow this?</summary>

Eventual and plain sequential consistency can allow it; linearizability cannot, because the second read began after the first completed. Monotonic reads would not help here: it is a per-client guarantee, and these two reads come from different clients.

</details>

**Takeaway:** a consistency model is a precise rule about operations and histories. Linearizability adds real-time order for one object; weaker models trade that for availability and speed.

## References

[^jepsen]: Jepsen, ["Consistency Models"](https://jepsen.io/consistency/models), read as fetched. Histories of operations with invocation and completion; a crashed or indeterminate operation is concurrent with all later operations; a consistency model is a set of histories; the implication map and the availability classes.
[^lin]: Jepsen, ["Linearizable"](https://jepsen.io/consistency/models/linearizable), read as fetched. Single-object, real-time order; each operation appears to take effect between invocation and completion; cannot be totally or sticky available; the scope of an "object" varies. Defined by Herlihy and Wing (1990).
[^ddia-lin]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 10, "Linearizability," printed pp. 402-408 (PDF pp. 426-432). Recency guarantee, Figures 10-1 to 10-4 including the rule that reads cannot revert; linearizability versus serializability and strict serializability; read-after-write, monotonic reads, and consistent prefix as weaker guarantees.
[^causal]: Jepsen, ["Causal Consistency"](https://jepsen.io/consistency/models/causal), read as fetched. Causally related operations are seen in order; concurrent operations may be seen in different orders; sticky available.
[^seq]: Jepsen, ["Sequential Consistency"](https://jepsen.io/consistency/models/sequential), read as fetched. A total order consistent with each process's program order, with no real-time constraint across processes.
