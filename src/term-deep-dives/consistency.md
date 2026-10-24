---
title: "Consistency"
description: "Judge the same histories by linearizability, serializability, strict serializability, and session guarantees, and separate replica visibility from the invariants a database enforces."
readingTime: "8 min"
---

"Strongly consistent" and "eventually consistent" are labels, not guarantees. To say what a system promises, name the **operations** it covers (one object, or multi-object transactions), the **order** it must respect (real time, per client, causal, or none), and what outcomes are then **allowed**. A consistency model is, in effect, the set of histories it permits.[^deep-consistency-jepsen]

## Histories, not adjectives

A history is a list of operations with a start, an end, and results. If a client never learns whether an operation finished, that operation is treated as concurrent with everything after it, which is why crashed requests are hard to judge. Different models rule out different histories.

| Guarantee | Covers | Order that must hold | Stale read after a completed write |
|---|---|---|---|
| Linearizability | One object at a time | Real time | Not allowed |
| Serializability | Multi-object transactions | None across transactions | Allowed |
| Strict serializability | Transactions | Real time | Not allowed |
| Read your writes | One client's session | The client's own writes | Other clients may still be stale |
| Monotonic reads | One client's session | Reads never go backward | Stale is allowed, going back is not |

Serializability says a result must equal *some* serial order of the transactions. It does not say that order matches real time or even each client's own order. Strict serializability adds real-time order, which makes the database behave like one linearizable object.[^deep-consistency-serializable] [^deep-consistency-strict] Linearizability itself is a recency guarantee: once an operation completes, later operations must see its effect or the effect of a later or concurrent write that supersedes it, and reads cannot go back to an older state.[^deep-consistency-lin] [^deep-consistency-ddia]

## Judging five histories

[consistency.py](/examples/terms/consistency.py) is a small brute-force checker for hand-written histories. It tries every serial order, with or without a real-time rule, and applies two per-client session checks. It does not test a real database.

```python
def find_order(history, real_time, initial=None):
    """Return a serial order in which every read sees the latest write, or None."""
    for order in itertools.permutations(range(len(history))):
        position = {t: i for i, t in enumerate(order)}
        if real_time and any(
            history[a]["end"] < history[b]["start"] and position[a] > position[b]
            for a in range(len(history))
            for b in range(len(history))
        ):
            continue
```

```text
history                                      strict  serial  RYW    mono
healthy: write, then read it                 True    True    True    True
other client reads old value after write     False   True    True    True
client reads own write as old                False   True    False   True
one client's reads go backward               False   True    True    False
write skew on two on-call flags              False   False   True    True
```

<figure class="lesson-figure">
  <a href="/images/terms/consistency.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/consistency.svg" width="960" height="440" loading="lazy" alt="Client A writes x=1 between times 1 and 2, and client B reads x=0 between times 3 and 4. A table says linearizability and strict serializability reject this, serializability accepts it, read-your-writes is violated only if B is A, and monotonic reads is not involved." /></a>
  <figcaption>The second row of the output. The same facts get four different verdicts, depending on which guarantee you ask about.</figcaption>
</figure>

Row 2 is the common surprise. The write finished before the read began, and the read returned the old value. The history is not linearizable or strictly serializable, but it is serializable: the serial order "read, then write" explains it, because plain serializability ignores real time. In practice this is what you see when a read goes to a lagging replica.

Row 3 is the same facts with one client. That client wrote and then read the old value, so read-your-writes fails, and serializability still accepts it, because it does not require a per-client order.[^deep-consistency-serializable] Row 4 shows a different session failure, reads moving backward.[^deep-consistency-sessions] Both are weaker than linearizability, yet users notice them first.

## A different problem: invariants

Row 5 is not about replicas. Two doctors each check that someone else is on call, then each go off call. Both transactions read the same starting state, and neither sees the other's write. No serial order produces those reads, so the history is not serializable and the invariant "someone is always on call" breaks. This is the isolation anomaly known as write skew.[^deep-consistency-ddia-skew] It concerns the "C" of ACID, which is application-defined invariants, not what readers see across copies.[^deep-consistency-ddia-acid] A linearizable store can still allow it if transactions run at weaker isolation, and a constraint does not make replicas agree on order.

So when you hear "the database is consistent," ask four questions: which operations, which readers, which order rule, and which failures. The related lessons are [consistency models](/system/learn/consistency-models/) for the model map and [isolation and anomalies](/system/learn/isolation-and-anomalies/) for the transaction side. For how quorum reads fit in, see [quorum](/notebook/quorum/).

<details class="knowledge-check">
<summary>A service advertises "strong consistency". Ana posts a comment, reloads, and does not see it. Ben reloads after Ana's post has completed and also does not see it. Which guarantees are broken?</summary>

Ana's reload breaks read-your-writes, a session guarantee. Ben's breaks the real-time recency rule of linearizability, or strict serializability for transactions, because the write completed before his read began. A merely serializable system could allow Ben's result. Neither observation says anything about application invariants, which depend on isolation and constraints.

</details>

## Takeaway

Say which guarantee you mean. Linearizability and strict serializability require real-time order; serializability does not; session guarantees constrain one client's view; and invariants are a separate question of isolation and constraints. A word like "strong" does not settle any of them.

## References

[^deep-consistency-jepsen]: Jepsen, ["Consistency Models"](https://jepsen.io/consistency/models). Supports histories of operations with invocation and completion, a consistency model as a set of allowed histories, and a crashed or indeterminate operation as concurrent with later ones.
[^deep-consistency-lin]: Jepsen, ["Linearizable"](https://jepsen.io/consistency/models/linearizable). Supports single-object, real-time order, with each operation taking effect between its invocation and completion.
[^deep-consistency-serializable]: Jepsen, ["Serializable"](https://jepsen.io/consistency/models/serializable). Supports that serializability imposes no real-time or even per-process constraints, so a read after a completed write need not observe it.
[^deep-consistency-strict]: Jepsen, ["Strict Serializable"](https://jepsen.io/consistency/models/strict-serializable). Supports strict serializability as serializability plus linearizability's real-time constraints, a linearizable object whose state is the whole database.
[^deep-consistency-sessions]: Jepsen, ["Read Your Writes"](https://jepsen.io/consistency/models/read-your-writes) and ["Monotonic Reads"](https://jepsen.io/consistency/models/monotonic-reads). Supports the per-process definitions used by the checker.
[^deep-consistency-ddia]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (2026), ch. 10, "Linearizability," printed pp. 402–408 (PDF pp. 426–432). Supports the recency guarantee, that reads cannot revert, and the contrast with serializability and strict serializability and the weaker session guarantees.
[^deep-consistency-ddia-skew]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed., ch. 8, printed pp. 303–308 (PDF pp. 327–332). Supports write skew under snapshot isolation. The on-call example is a standard illustration, and the program's checker is this page's own.
[^deep-consistency-ddia-acid]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed., ch. 8 "ACID," printed pp. 280–281 (PDF pp. 304–305). Supports "consistency" in ACID as application-defined invariants.
