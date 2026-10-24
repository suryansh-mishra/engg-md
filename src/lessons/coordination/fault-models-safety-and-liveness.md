---
title: "Fault models, safety, and liveness"
subtitle: "Say what can fail, then say what must never happen and what must eventually happen."
description: "Learn how to state a distributed system's failure assumptions, why a silent peer cannot be diagnosed, and how safety and liveness separate 'never wrong' from 'eventually answers'."
readingTime: "6 min"
---

A distributed algorithm is correct only relative to a **model**: a stated list of what can go wrong and what is assumed about time. A claim such as "this system never elects two leaders" means nothing until you say under which failures.

## The silent peer

When a client sends a request and no response comes back, it cannot tell whether the server is slow, has crashed, or whether a message was lost or delayed by the network.[^vitillo] A timeout turns that doubt into a guess. If it is too short, a live server is declared dead; if it is too long, the caller waits on a node that is gone. No timeout removes both mistakes, and acting on a wrong guess can duplicate work or cascade into more failures.[^timeouts] The earlier lesson on [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) covers the single-client view. Here the point is that every algorithm in this section has to be designed around that doubt.

## What a model fixes

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of assumptions feeding an algorithm and its safety and liveness properties">
  <a href="/images/lessons/coordination/fault-model-and-properties.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/coordination/fault-model-and-properties.svg" width="960" height="540" loading="lazy" alt="Three assumption boxes, network, timing, and nodes, point to an algorithm, Raft leader election. The algorithm points to a safety property, at most one leader per term, and a liveness property, a leader is eventually elected. A note says the claims hold only inside the assumptions." />
  </a>
  <figcaption>Figure 1. Guarantees are claims about an algorithm under stated assumptions, not about the world.</figcaption>
</figure>

A system model has two parts. The **timing** assumption says how much you trust delays, pauses, and clocks. The **node-fault** assumption says how nodes fail.[^models]

| Aspect | Option | Meaning |
|---|---|---|
| Timing | Synchronous | Network delay, pauses, and clock error all have known bounds. |
| Timing | Partially synchronous | Usually within bounds, but sometimes exceeds them without warning. |
| Timing | Asynchronous | No timing assumptions; no clocks or timeouts to rely on. |
| Node faults | Crash-stop | A node fails by halting and never returns. |
| Node faults | Crash-recovery | A node may restart; stable storage survives, memory does not. |
| Node faults | Degraded ("limping") | A node still works, but very slowly. |
| Node faults | Byzantine | A node may behave arbitrarily or maliciously. |

Real networks and machines are not synchronous, because a garbage-collection pause or a congested link can break any bound. A partially synchronous model with crash-recovery faults is generally the most useful description of them.[^models] The model also bounds what you can claim: if a node can lose its stable storage after a restart, quorum-based algorithms can break, because the node may forget a vote it already cast.[^models] Byzantine faults are outside the models used in this section.

## Safety and liveness

A **safety** property says nothing bad happens. If it is violated, you can point to a specific moment where it failed, and the damage cannot be undone. A **liveness** property says something good eventually happens. It is never violated at a single moment, because the good event may simply not have happened yet.[^models]

Raft's leader election shows both. Safety: at most one leader is elected in any term. Liveness: a leader is eventually elected. The Raft paper requires safety under all non-Byzantine conditions, including lost, delayed, duplicated, and reordered messages, without depending on timing. It guarantees availability only while a majority of servers can operate and communicate, and its elections make progress only if message and failure timing stays within certain bounds.[^raft]

This split is a design tool. Spend your effort making safety unconditional. Allow liveness to depend on the environment, so that when the network misbehaves the system may stop answering but does not answer wrongly. A system that halts during a partition has lost liveness for a while. A system that accepts two conflicting writes has lost safety for good.

## An example: reserving a seat

Suppose a seat service replicates its state on three nodes. Its safety property is "no seat is sold to two customers." Its liveness property is "a request is eventually answered." If two nodes crash, a majority-based design stops answering and waits. That is a liveness loss it accepted deliberately. If the same design let the surviving node sell seats alone, it would trade safety for liveness. Stating both properties, and the failures you assume, is what lets you tell those two outcomes apart.

<details class="knowledge-check">
<summary>An algorithm guarantees agreement while a majority of nodes are up, but a node restarts with an empty disk. Which assumption broke, and which kind of property is at risk?</summary>

The crash-recovery assumption that stable storage survives a restart broke. The node may forget promises it made earlier, so a quorum-based safety property, such as agreeing on one value, can be violated, not merely delayed.

</details>

**Takeaway:** write down the timing and node-fault model first. Then separate safety, which must always hold, from liveness, which may depend on the environment.

## References

[^vitillo]: Roberto Vitillo, Understanding Distributed Systems, version 1.0.4 (2021), ch. 7 "Failure detection," opening, PDF p. 59 (the printed folio was not visibly read; it is inferred from the contents). A client that gets no response cannot tell whether the server is slow, crashed, or a message was delayed or dropped.
[^timeouts]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 9, "Fault Detection" and "Timeouts and Unbounded Delays," printed pp. 351-353 (PDF pp. 375-377). Timeouts trade false positives against false negatives; declaring a live node dead can duplicate work and cascade; a bound such as 2d + r exists only if delays are guaranteed.
[^models]: Kleppmann and Riccomini, DDIA 2nd ed., ch. 9, "System Model and Reality" and "Defining the correctness of an algorithm," printed pp. 380-384 (PDF pp. 404-408). Synchronous, partially synchronous, and asynchronous timing models; crash-stop, crash-recovery, degraded, and Byzantine node faults; the partially synchronous model with crash-recovery faults is generally the most useful; safety versus liveness; stable-storage loss breaks quorum algorithms.
[^raft]: Diego Ongaro and John Ousterhout, ["In Search of an Understandable Consensus Algorithm (Extended Version)"](https://raft.github.io/raft.pdf), sections 2, 5.2, and 5.6. Safety under non-Byzantine conditions without dependence on timing; availability while any majority is operational and can communicate; election progress depends on timing requirements; at most one leader per term.
