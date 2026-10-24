---
title: "Time, Clocks, and the Ordering of Events"
subtitle: "Lamport's 1978 paper defines order by what could have influenced what, then shows what a counter can and cannot tell you about it."
description: "A guided reading of Lamport's 1978 paper: the happened-before relation, logical clocks, the one-directional clock condition, total ordering by tie-break, the mutual-exclusion algorithm, and the anomaly that physical clocks address."
readingTime: "12 min"
---

If two machines disagree about the time, which event came first? Lamport's answer is that for many purposes the question is wrongly posed. What matters is whether one event could have influenced the other. This reading follows how the paper builds from that idea to a clock you can implement, and where it is careful about what the clock does not prove.

## The source and what was read

Leslie Lamport, "Time, Clocks, and the Ordering of Events in a Distributed System," *Communications of the ACM* 21(7), July 1978, pp. 558–565. The [author's PDF](https://lamport.azurewebsites.net/pubs/time-clocks.pdf) has eight PDF pages; this reading cites the PDF page with the printed page in parentheses. I read the paper through the conclusion, including the mutual-exclusion algorithm, the anomaly section and the physical-clock section. I did not independently check the appendix proof of the physical-clock theorem; the paper's statement of the bound is reported as the paper's claim.[^source]

Footnotes mark what the paper says. Paragraphs headed "Our analysis" are interpretation, and the paper does not make those claims.

## The problem and its setting

The paper addresses processes that communicate only by messages with unpredictable delay. It does not rely on comparing wall-clock readings; it defines "before" from what can be observed in the system, namely the order within a process and the sending and receiving of messages. Its running examples are a mutual-exclusion service and, later, a network of computers in different cities.[^relation]

## Suggested reading order

1. **Introduction and "The Partial Ordering"** (PDF pp. 1–2, printed 558–559). The definition of *happened before* is short and everything else depends on it.
2. **"Logical Clocks"** (PDF pp. 2–3, printed 559–560). Read the Clock Condition, then the two implementation rules, IR1 and IR2.
3. **"Ordering the Events Totally"** and the mutual-exclusion algorithm (PDF pp. 3–5, printed 560–562). Read the five rules slowly; the proof sketch after them is short.
4. **"Anomalous Behavior"** (PDF p. 5, printed 562). This explains why a correct logical clock is still not enough for some user-visible requirements.
5. **"Physical Clocks"** (PDF pp. 5–7, printed 562–564). Skim on a first pass; it is the part most about bounds and least about the central idea. Skip the appendix.

## The mechanism

The paper defines *a happened before b* (written a → b) as the smallest relation satisfying three rules: events in one process are ordered by their sequence; sending a message happens before its receipt; and the relation is transitive. Two distinct events with no path in either direction are *concurrent*.[^relation]

A logical clock assigns each event a number C(a). The paper's **Clock Condition** is a single direction: if a → b, then C(a) < C(b). The paper says the converse cannot be expected, because it would force every pair of concurrent events to occur at the same time. Its own example has two causally ordered events that are both concurrent with a third event, which the converse would make impossible.[^clock] Two rules achieve the condition: IR1, each process increments its clock between any two events; and IR2, a message carries the sender's clock value, and the receiver sets its clock greater than both its present value and that timestamp.[^ir]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/paper-lamport-clocks.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/paper-lamport-clocks.svg" width="960" height="540" loading="lazy" alt="Three process lines P, Q and R with clock values. P has p1 at 1 and p2 at 2, Q has q1 at 1 and q2 at 3, R has r1 at 1 and r2 at 2. A message arrow goes from p2 to q2. Dashed lines mark p2 as concurrent with both q1 and r2. A box lists the total order p1, q1, r1, p2, r2, q2 and a note says that a smaller clock value does not prove causality." />
  </a>
  <figcaption>An original trace in the paper's rules. The message makes p2 happen before q2, and the clocks agree. The dashed pairs have no causal path, yet the numbers still order them.</figcaption>
</figure>

The figure is our own trace, not one of the paper's figures. It applies IR1 and IR2, with the receive at Q assigned max(1, 2) + 1 = 3. Every causal pair is in the right direction: p1 → p2 → q2, so 1 < 2 < 3.

### From a clock to a total order

The paper completes the partial order into a total one: order events by clock value, and if two events have the same value, break the tie with an arbitrary fixed ordering of the processes. The result extends happened-before, but the paper stresses that it is not unique, and that different valid clocks yield different total orders.[^total]

**Our analysis.** Treat that total order as a shared sorting convention, not a record of causality. Sorting also does not give agreement on its own: a process that has sorted the events it knows about cannot tell whether an event with a lower timestamp is still on its way. The mutual-exclusion algorithm below supplies that missing completeness with an extra rule. In Figure 1, q1 is ordered before p2 only because its number is smaller; no message path connects them. And p2 and r2 both have value 2, so a convention that put R before P would swap them without breaking the Clock Condition. Reading "q1 comes before p2 in the total order" as "q1 caused or preceded p2" mixes up the two relations.

Hence two questions that look alike have different answers. From C(a) = 4 and C(b) = 6 on different processes you may conclude that b did *not* happen before a, since that would need C(b) < C(a). You may not conclude that a happened before b.

## A worked use: mutual exclusion without a coordinator

The paper's resource-granting problem requires one holder at a time, requests granted "in the order in which they are made," and every request eventually granted if holders release. Condition II is judged by happened-before, so it is about causally ordered requests. The paper notes that it says nothing about which of two concurrently issued requests goes first, and a wall-clock order that nothing in the system could observe is not what it demands.[^mutex]

The five rules in outline: a process requests by sending a timestamped message to every other process and queuing its own; a receiver queues the request and sends back a timestamped acknowledgment; release removes the request locally and tells everyone; and a process may take the resource when its request is first in its own queue under the total order **and** it has received a later-timestamped message from every other process. The paper assumes messages between any pair arrive in the order sent, that all messages eventually arrive, and that each process can message every other directly.[^mutex]

The "later message from everyone" test is what supplies completeness. The paper's argument is that, with in-order delivery, receiving a later-timestamped message from every other process means any request ordered before this one has already arrived, so the head of the local queue is final. Timestamp sorting alone would not give that. Rule 5's two conditions together, not the sort, are what let each process decide locally without a central coordinator.[^release]

### Failure case 1: the central scheduler

The paper shows why a server that grants requests in arrival order fails. P1 sends a request to the scheduler, then sends a message to P2. P2, having received it, sends its own request. The second request can still reach the scheduler first. Arrival order is not causal order, so the "granted in the order made" condition fails.[^scheduler]

### Failure case 2: the phone call

In the paper's "Anomalous Behavior" section, a person submits request A on one computer and then phones a friend to submit request B on another. B may get the smaller timestamp, because the system never saw the phone call. The paper's two remedies are to carry the information into the system, for example by passing A's timestamp along with the call, or to use physical clocks synchronized well enough to satisfy a stronger condition.[^anomaly]

## Limits and assumptions

- **All participants must speak.** The paper says the algorithm requires the active participation of all processes, so one failed process can halt the others. It also notes that failure only has meaning with physical time: without it, a failed process is indistinguishable from a paused one.[^failure]
- **Reliable, ordered channels.** The mutual-exclusion algorithm assumes them; the paper says they could be replaced with message numbers and acknowledgments.[^mutex]
- **Physical clocks need bounds.** The paper's physical-clock section states conditions on drift rate and on how far apart clocks may be, and a theorem relating the achievable bound to the network's diameter and message delays. Its conclusion about avoiding anomalies depends on those assumptions, not on perfect clocks.[^physical]
- **Not a fault-tolerant protocol.** **Our analysis:** the paper's state-machine description, where every process applies the same commands in timestamp order, is an early form of the replicated-log idea. Surviving failures requires [consensus](/system/learn/consensus-and-quorums/), covered in the [Paxos Made Simple](/system/reading/paxos-made-simple/) reading, and the log idea is developed in [Replication and the log](/system/learn/replication-and-the-log/).

## How this connects to the core course

The course's [Clocks and causality](/system/learn/clocks-and-causality/) lesson covers the same ideas with practical examples. [Case study: Amazon Dynamo](/system/learn/case-amazon-dynamo/) uses vector clocks, which keep one counter per node so that both "older than" and "concurrent" can be decided from the stored values. [Leases and fencing tokens](/system/learn/leases-and-fencing-tokens/) is where the gap between a physical timeout and causal order matters in practice.

<details class="knowledge-check">
<summary>Knowledge check: a smaller number</summary>

Process A stamps an event a with C(a) = 5. Process B stamps an event b with C(b) = 9. Suppose you also know that no chain of messages, direct or through any other process, connects a to b or b to a. (1) Can you say a happened before b? (2) Can you say b happened before a? (3) Two other events c and d both have clock value 7 on different processes; the total order puts c first. Does that say c affected d?

**Answer:** (1) No. A smaller value is allowed for concurrent events, and by assumption nothing connects them. If you only knew that A and B never messaged each other, an indirect path through a third process could still exist, so you could not call them concurrent. (2) No: b → a would require C(b) < C(a), and 9 is not less than 5. (3) No. The tie was broken by the fixed process order, which is arbitrary.
</details>

**Takeaway:** Happened-before is the real ordering; a logical clock is a number scheme that never contradicts it, and a total order built from it is a shared sorting convention. Using it to agree also needs a completeness rule, such as the paper's later-message-from-everyone test, and detecting concurrency needs causal information such as vector clocks or explicit dependencies.

## References

[^source]: Lamport, ["Time, Clocks, and the Ordering of Events in a Distributed System,"](https://lamport.azurewebsites.net/pubs/time-clocks.pdf) CACM 21(7), July 1978, pp. 558–565. Author's PDF, 8 PDF pages, retrieved 2026-10-23 UTC. Read through the Conclusion; the Appendix proof (PDF pp. 7–8) was not independently verified. This reading is a separate summary; it does not reproduce the paper's text or figures.
[^relation]: Same paper, Introduction and "The Partial Ordering," PDF pp. 1–2 (printed 558–559): messages with unpredictable delay, events of a process as a sequence, the three-rule definition of "happened before," and concurrency as the absence of a path in either direction.
[^clock]: Same paper, "Logical Clocks," PDF p. 3 (printed 560): the Clock Condition and the statement that its converse cannot be expected because concurrent events would then need equal times.
[^ir]: Same paper, "Logical Clocks," PDF p. 3 (printed 560): rule IR1 (increment between events) and IR2 (message carries the sender's timestamp; the receiver sets its clock above its current value and above the timestamp).
[^total]: Same paper, "Ordering the Events Totally," PDF pp. 3–4 (printed 560–561): ordering by clock value with an arbitrary total order of the processes as the tie-break, extension of the partial order, and non-uniqueness.
[^mutex]: Same paper, PDF pp. 4–5 (printed 561–562): the three conditions, the five-rule algorithm, the assumptions of in-order, eventually delivered messages and direct communication among all processes, and the argument for the conditions. The caveat about in-order delivery and acknowledgments is the paper's; the summary wording is ours.
[^release]: Same paper, PDF pp. 4–5 (printed 561–562): rule 5's two conditions, and the argument that condition (ii) with in-order message receipt guarantees the process has learned of all requests that preceded its own, and that condition II follows because the total order extends happened-before. The note that condition II is silent on concurrent requests is on PDF p. 4. Our reading of that as a causal, not wall-clock, requirement follows from the paper defining "before" by →.
[^scheduler]: Same paper, PDF p. 4 (printed 561): why a central scheduler granting in arrival order does not satisfy the "in the order made" condition.
[^anomaly]: Same paper, "Anomalous Behavior," PDF p. 5 (printed 562): the two-computer, telephone example, and the two remedies (explicit timestamp passing, or physical clocks satisfying the Strong Clock Condition).
[^failure]: Same paper, PDF p. 5 (printed 562): the algorithm needs active participation of all processes, so a single failure can halt it, and failure is meaningful only with physical time.
[^physical]: Same paper, "Physical Clocks," PDF pp. 5–7 (printed 562–564): drift and skew conditions, the algorithm to bound skew, and a bound in terms of the network's diameter. Our summary does not restate the theorem's exact formula, and the proof was not checked.
