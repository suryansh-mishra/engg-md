---
title: "Clocks and causality"
subtitle: "Machine clocks disagree, so order events by what could have influenced what, not by timestamps alone."
description: "Learn why wall-clock timestamps from different machines cannot reliably order events, how last-write-wins can silently lose data, and how Lamport timestamps and vector clocks track causal order."
readingTime: "7 min"
---

Two machines cannot read the same instant from one shared clock. If you use their timestamps to decide which write came last, you can discard the newer write and never notice.

## Two clocks on one machine

A **time-of-day clock** returns the date and time, usually synchronized by NTP. It can be stepped forward or backward when it is corrected, so it is wrong for measuring a duration. A **monotonic clock** only moves forward and suits measuring elapsed time on one machine, such as a timeout. Its values are meaningless to compare across machines.[^clocks]

Clocks also drift. A quartz clock runs a little fast or slow, and Google assumes drift of up to 200 ppm for its servers, which the book equates to a 17-second drift for a clock resynchronized once a day.[^clocks] Synchronizing over a network helps, but accuracy is limited by network delay. A reading is better treated as a range of possible times than a point.[^uncertainty]

## When timestamps lose data

Many databases resolve conflicting writes by **last write wins** (LWW): keep the write with the larger timestamp. Suppose node A's clock runs 5 ms ahead of true time and node B's is accurate.

1. At true time 100 ms, a client writes `cart = [book]` through A. A stamps it 105.
2. The client's next request reads that cart and, at true time 102 ms, writes `cart = [book, pen]` through B. B stamps it 102.
3. LWW compares 105 with 102 and keeps `[book]`. The later write, based on the first, is discarded with no error.

The second write came after the first in real life and in causality, yet its timestamp is smaller. Bounded-error clocks exist: Google's TrueTime and Amazon's ClockBound report a range [earliest, latest] instead of a single value. Most system clock calls do not expose their uncertainty.[^uncertainty]

## Causality instead of time

What matters for correctness is usually **causal order**. Event A **happened before** B if A could have influenced B: A and B are on the same node with A first, or A is a message send and B its receipt, or the relation follows through a chain of these. If neither happened before the other, they are **concurrent**: each happened without knowledge of the other.[^lamport][^hb]

**Lamport timestamps** give every event a number, with no physical clock. Each node keeps a counter. It adds 1 for a local event or a send, and when it receives a message it sets its counter to the larger of its own and the message's, plus 1.[^lamport]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of Lamport timestamps on three nodes">
  <a href="/images/lessons/coordination/lamport-timestamps.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/coordination/lamport-timestamps.svg" width="960" height="540" loading="lazy" alt="Three horizontal timelines for nodes A, B, and C with numbered events. A sends a message at event a2, timestamp 2, received at b2 on B with timestamp 3. B sends a message at b3, timestamp 4, received at c2 on C with timestamp 5. Event b1 on B has timestamp 1, less than a2's 2, but the two are concurrent. Notes explain that equal numbers are ordered by node ID." />
  </a>
  <figcaption>Figure 1. Counters follow message paths. A smaller number does not prove that one event caused another.</figcaption>
</figure>

The guarantee is one-way: if A happened before B, then A's timestamp is smaller than B's. The reverse fails, as b1 and a2 show. Ties are broken by node ID, giving a single total order that agrees with causality.[^lamport] That total order is not real-time order, so Lamport timestamps do not give linearizability.[^logical]

## Detecting concurrency

If you must know whether two updates were concurrent, a counter is not enough. A **vector clock** or **version vector** keeps one counter per node, so one update's vector either dominates another's, meaning it saw it, or neither does, meaning they were concurrent and need a conflict-resolution rule.[^logical] **Hybrid logical clocks** combine a physical time with a logical counter to stay close to wall-clock time while preserving causal order.[^logical]

| Need | Use |
|---|---|
| Measure a timeout or duration on one node | Monotonic clock |
| Show a time to a person | Time-of-day clock |
| Order events across nodes | Logical clocks, or a single leader that numbers writes |
| Detect concurrent updates | Vector clocks or version vectors |

<details class="knowledge-check">
<summary>Event X has Lamport timestamp 7 and event Y has 9. Can you conclude X happened before Y?</summary>

No. The timestamps allow X before Y but also allow the two events to be concurrent. Only the other direction holds: if X happened before Y, X's timestamp must be smaller. To tell concurrency apart, use vector clocks or a message path.

</details>

**Takeaway:** use monotonic clocks for durations, never trust cross-node wall-clock order for correctness, and use logical clocks for causal order.

## References

[^clocks]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 9, "Monotonic Versus Time-of-Day Clocks" and "Clock Synchronization and Accuracy," printed pp. 359-360 (PDF pp. 383-384). Time-of-day versus monotonic clocks; NTP can step the clock; Google assumes drift of up to 200 ppm, equivalent to a 17-second drift if resynchronized once a day.
[^uncertainty]: Kleppmann and Riccomini, DDIA 2nd ed., ch. 9, "Relying on Synchronized Clocks," "Timestamps for ordering events," and "Clock readings with a confidence interval," printed pp. 363-365 (PDF pp. 387-389). LWW and clock skew can silently drop writes; NTP accuracy is limited by network delay; a clock reading is a confidence interval; TrueTime and ClockBound report [earliest, latest]. The 5 ms skew example is this lesson's illustration.
[^lamport]: Leslie Lamport, ["Time, Clocks, and the Ordering of Events in a Distributed System,"](https://lamport.azurewebsites.net/pubs/time-clocks.pdf) Communications of the ACM 21(7), July 1978. The happened-before partial order, concurrent events, the Clock Condition (a before b implies C(a) < C(b), with no converse), and the clock rules that satisfy it.
[^hb]: Kleppmann and Riccomini, DDIA 2nd ed., ch. 6, "The happens-before relation and concurrency," printed pp. 238-239 (PDF pp. 262-263). Happens-before; operations are concurrent when neither knows of the other.
[^logical]: Kleppmann and Riccomini, DDIA 2nd ed., ch. 10, "Logical Clocks," including Lamport timestamps, hybrid logical clocks, and vector clocks, printed pp. 420-422 (PDF pp. 444-446). Lamport timestamps as (counter, node ID); the one-way implication; Lamport clocks are not linearizability; hybrid logical clocks; vector clocks detect concurrency.
