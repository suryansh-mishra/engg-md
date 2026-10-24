---
title: "CAP and PACELC"
subtitle: "CAP is about what a replicated system does while the network is partitioned; PACELC adds the rest of the time."
description: "Learn what the CAP theorem actually states, why 'pick two' is the wrong summary, and how PACELC adds the everyday trade-off between latency and consistency."
readingTime: "6 min"
---

CAP is often summarized as "pick two of consistency, availability, and partition tolerance." That summary hides the conditions. The theorem makes a precise claim about one situation: a network partition.

## What the theorem says

The proof by Gilbert and Lynch fixes the terms. **Consistency** means atomic, or linearizable, behavior of a read/write object: each operation acts as if it happened at a single instant. **Availability** means every request received by a non-failing node must eventually get a response. **Partition tolerance** means the network may lose arbitrarily many messages between groups of nodes. The theorem: in the asynchronous network model, no implementation of a read/write object can guarantee both availability and atomic consistency in all executions, including those in which messages are lost.[^gl]

The proof idea is short. Split the nodes into two groups that cannot talk. Write a new value on one side, then read on the other. The reader's side must answer, to be available, but it cannot know about the write. If it answers, the read is stale; if it refuses, it is not available.[^gl]

## It is a choice during a partition, not a permanent label

A partition is a fault that happens to you, not a property you may decline. The real choice arises only while the partition exists: stay consistent, or stay available. When the network is healthy, CAP imposes no restriction.[^abadi] Designers who conclude that a database must give up consistency in normal operation "because of CAP" have misread the theorem.[^abadi]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of the partition choice and the no-partition choice">
  <a href="/images/lessons/coordination/partition-and-latency-choices.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/coordination/partition-and-latency-choices.svg" width="960" height="540" loading="lazy" alt="Two panels. Left, with a partition between West and East regions, a write in West can be rejected or delayed to keep consistency, or accepted so replicas diverge, keeping availability. Right, with no partition, a write can wait for the far region, giving consistency with higher latency, or reply after the local write, giving low latency with possibly stale reads in East." />
  </a>
  <figcaption>Figure 1. The partition choice (left) and the choice that exists even when nothing is broken (right).</figcaption>
</figure>

Take a seat 14A replicated in a West and an East region. If the link between them fails and a West client tries to sell the seat, the system can reject or delay the sale, which keeps one story of who owns the seat, or accept it in both regions, which keeps answering but may sell the seat twice and must reconcile later.

Notice how narrow CAP's availability is. A system that keeps serving only the majority side during a partition is still not "available" in CAP's formal sense, because nodes on the minority side do not respond.[^gl] That does not make the system bad. It means the formal term is strict, and real systems often sit somewhere CAP's two labels do not describe, being neither a clean "CP" nor "AP."[^ddia]

## PACELC: the other trade-off

Abadi proposed PACELC to add what CAP leaves out. If there is a partition (P), how does the system trade availability (A) against consistency (C)? Else (E), when the system runs normally, how does it trade latency (L) against consistency (C)?[^abadi]

The "else" part applies to any system that replicates data. To be highly available it must keep copies, and then each write either waits for the copies, which costs latency, or returns early and leaves other copies briefly behind.[^abadi] Over a wide-area network the cost is real. Attiya and Welch showed that the response time of linearizable operations is at least proportional to the uncertainty in network delay, and many systems drop linearizability for performance, not for fault tolerance.[^ddia]

Abadi's labels read as two pairs, such as "PA/EL" or "PC/EC." They describe a system's default design as he analyzed it in 2012, and many systems since added settings that move them. A "PC" label also does not mean fully consistent. It means the system does not reduce consistency beyond its baseline when a partition happens; it reduces availability instead.[^abadi]

## Using the two questions

For a design review, ask both. During a partition, which operations must refuse, and which may proceed and be reconciled? With no partition, what latency does the consistency you promise cost, and who pays it? Name the specific operation: refusing a withdrawal is acceptable where refusing a read of a product page may not be.

<details class="knowledge-check">
<summary>A team says, "CAP says we can only have two, so we gave up consistency for our product catalog, which has no partitions today." What is wrong with the reasoning?</summary>

CAP restricts a system only while a partition exists. With no partition, consistency versus latency is the relevant trade-off (PACELC's "else" part). The team may still choose weaker consistency for the catalog, but it should justify it by latency and use, and decide separately what the catalog does when a partition does occur.

</details>

**Takeaway:** CAP states a narrow result about linearizability and availability during partitions, not a permanent pick-two. PACELC adds the latency and consistency trade-off that exists all the time.

## References

[^gl]: Seth Gilbert and Nancy Lynch, ["Brewer's Conjecture and the Feasibility of Consistent, Available, Partition-Tolerant Web Services"](https://www.comp.nus.edu.sg/~gilbert/pubs/BrewersConjecture-SigAct.pdf), sections 1, 2.1 to 2.3, and Theorem 1 with its proof idea. Atomic consistency; availability as a response from every non-failing node; partition as arbitrary message loss between components; the impossibility in the asynchronous network model.
[^abadi]: Daniel J. Abadi, "Consistency Tradeoffs in Modern Distributed Database System Design," IEEE Computer 45(2), February 2012, read as printed pp. 37-42. CAP limits a system only when a partition occurs; reduced consistency in normal operation is not due to CAP; the PACELC formulation; replication creates a latency versus consistency trade-off; "PC" does not mean fully consistent; classifications describe default designs as of the article.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 10, "The Cost of Linearizability," printed pp. 414-417 (PDF pp. 438-441). CAP as consistency or availability when partitioned; the formal result covers only linearizability and partitions; many systems are neither CP nor AP; PACELC; the Attiya and Welch result on response time; linearizability is often dropped for performance.
