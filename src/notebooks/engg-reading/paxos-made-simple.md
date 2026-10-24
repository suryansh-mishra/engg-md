---
title: "Paxos Made Simple"
subtitle: "How number-ordered promises keep a chosen value from changing, why acceptors must remember across crashes, and what progress needs."
description: "A guided reading of Lamport's Paxos Made Simple: how prepare and accept rounds preserve a chosen value, why the promise returns the highest accepted proposal, what acceptors must persist, and how safety differs from liveness."
readingTime: "13 min"
---

Paxos is usually remembered as hard, so this paper is worth reading for the opposite reason: it derives the algorithm from the properties we want, one small constraint at a time. Read it with a pencil, because each rule exists to block one specific failure.

## The source and what was read

Leslie Lamport, ["Paxos Made Simple"](https://lamport.azurewebsites.net/pubs/paxos-simple.pdf), PDF dated 1 November 2001. It is a short paper with a title page, an abstract page, a contents page and eleven PDF pages of text, including the references. I read all of it, retrieved 2026-10-23 UTC. The PDF numbers pages from its title page; the paper's own numbering starts at the Introduction, so printed page = PDF page − 3, and the citations below give the PDF page.[^source]

Footnotes record what the paper says. Paragraphs marked **Our analysis** are mine, including the names "ballot" and "round," which the paper does not use. It says "proposal number."

## The problem and the model

The paper asks for a way for a group to choose a single value. Its safety requirements are that only a proposed value may be chosen, only one value is chosen, and a process never learns that a value was chosen unless it was. It says plainly that it will not "specify precise liveness requirements."[^problem]

The model is asynchronous and non-Byzantine. Agents may be slow, may stop, and may restart. Messages can be delayed, duplicated, or lost, but are not corrupted. The paper adds that a solution is impossible unless an agent that failed and restarted can still remember some information.[^model]

## Suggested reading order

1. **§2.1** (PDF pp. 4–5): the problem and the model. Short; do not skim the restart sentence.
2. **§2.2** (PDF pp. 5–9): the derivation. Follow the sequence P1, P2, P2a, P2b, P2c, then the two phases.
3. **§2.4** (PDF p. 10): progress and the leader.
4. **§2.5** (PDF pp. 10–11): what must be written to stable storage and how proposal numbers stay unique.
5. **§3** (PDF pp. 11–13): one consensus instance per log slot, which is where Paxos becomes a replicated log.
6. **§2.3** (PDF pp. 9–10): learning a chosen value, which is worth reading last because it is mostly trade-offs.

## The mechanism

A value is chosen when a majority of acceptors have accepted a single proposal, which is a proposal number plus a value. Any two majorities share at least one acceptor, and that overlap is what lets a later proposer find out about an earlier choice.[^majority]

The derivation arrives at a rule for issuing proposal *n* with value *v*: some majority must exist in which either no acceptor has accepted anything below *n*, or *v* is the value of the highest-numbered proposal below *n* accepted by that majority. The paper's invariant is labeled P2c.[^p2c]

Since a proposer cannot predict future acceptances, it extracts a promise. The two phases are:

- **Phase 1.** The proposer picks a number *n* and sends a prepare request to a majority. An acceptor that receives a prepare with *n* greater than that of any prepare it has already answered promises never to accept a proposal numbered less than *n*, and returns the **highest-numbered proposal it has accepted**, if any. The paper's optimization has it ignore a prepare that is not higher than one already answered, and one for a proposal it has already accepted.
- **Phase 2.** If a majority answered, the proposer sends an accept request for *n* with the value from the highest-numbered proposal among the replies, or any value if there were none. An acceptor accepts unless it has already answered a prepare numbered above *n*.[^phases]

**Our analysis.** The inequalities differ on purpose: the prepare test is strict, while the accept test refuses only a number *below* a promise, so an acceptor can accept a proposal whose number equals its own promise. An implementation might answer an exact duplicate of a prepare it already answered, to cope with message duplication; that is an implementation variation, not the paper's rule. The paper's text is the strict version above.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/paper-paxos-rounds.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/paper-paxos-rounds.svg" width="960" height="540" loading="lazy" alt="A message sequence between proposer Q and acceptors A1, A2 and A3. A1 has accepted ballot 3 with value z and A2 has accepted ballot 4 with value a. Q sends prepare 5 to A1 and A2, the message to A3 is delayed, and both reply with promises and their accepted proposals. Q picks the value a from the highest ballot, 4, then sends accept 5 with a to A1 and A2, which form a majority, so a is chosen." />
  </a>
  <figcaption>An original trace of one proposer's two phases. The value Q must propose is decided by the highest accepted proposal number it hears about, not by which value looks larger.</figcaption>
</figure>

## Worked traces

**Normal case with an earlier accepted value.** In the figure, A1 accepted proposal 3 with value *z*, and A2 accepted proposal 4 with value *a*. Neither was accepted by a majority, so neither is chosen yet. A new proposer, Q, prepares number 5 with A1 and A2. Both promise and report what they hold. Q picks *a*, because 4 is the higher proposal number, and sends accept(5, *a*) to both. A majority accepts, and *a* is chosen.

**Our analysis: why the promise reports the highest accepted *proposal*.** Suppose a different history in which A1 and A2 both accepted (3, *x*), so *x* is already chosen. Any majority Q reaches, such as A2 and A3, contains an acceptor that accepted (3, *x*), so Q's replies include it, and Q must carry *x* forward. If an acceptor reported only a value, or the latest message it saw, Q could not tell which reported value came from the higher proposal; the proposal number is what orders them. The promise must report the highest *accepted* proposal, not the most recent message the acceptor received, which may be a prepare that was never accepted.

**Our analysis: why acceptors must remember across crashes.** Take the same chosen (3, *x*), accepted by A1 and A2. Suppose A2 restarts having lost its state. Q now prepares 5 with A2 and A3. Neither reports anything, so Q is free to propose *y* and gets (5, *y*) accepted by both. Two different values have been chosen. This is exactly why the paper says an acceptor must remember its highest accepted proposal and the number of the highest prepare it has answered, even across restarts, and records its intended response to stable storage before sending it.[^durable]

**Proposal numbers.** Proposers draw their numbers from disjoint sets, and each remembers the highest number it has tried in stable storage. A proposer can abandon a proposal at any time without hurting correctness, as long as it never reuses the number.[^numbers]

## Safety, progress, and the leader

Safety comes from the rules above and from no timing assumption. Progress is a separate matter. The paper gives a scenario in which two proposers keep outbidding each other: *p* completes phase 1 for *n1*, then *q* completes phase 1 for *n2* > *n1*, so *p*'s accept requests are ignored, and *p* retries with a higher number, ignoring *q*'s. The remedy is a distinguished proposer. The paper's claim is conditional: if that proposer can communicate with a majority of acceptors and keeps trying higher numbers, it will eventually succeed, and liveness follows "if enough of the system (proposer, acceptors, and communication network) is working properly." It also notes that, by the Fischer–Lynch–Paterson result, a reliable way to elect one must use randomness or real time such as timeouts. Safety holds whether or not the election works.[^progress]

**Our analysis.** A stable distinguished proposer is the usual progress strategy, not a sufficient condition by itself: a surviving majority of acceptors, eventual message delivery, and a failure detector stable enough that rivals stop competing all matter too. If any of them fails, the protocol may stall, but it does not choose two values. That sentence is the key to reading failure detectors and leases in real systems: timeouts are allowed to be wrong, because a wrong guess costs time, not correctness. See [Fault models, safety, and liveness](/system/learn/fault-models-safety-and-liveness/) and [Leader election and failure detection](/system/learn/leader-election-and-failure-detection/).

## From one decision to a log

§3 runs one consensus instance per command slot. The elected leader acts as the only proposer in all instances. In the paper's example the new leader knows commands 1–134, 138 and 139, runs phase 1 for instances 135–137 and all instances above 139, proposes no-ops for 136 and 137 to fill the gaps, and then proposes new client commands starting at 141. Because one proposal number covers all instances, it can send a single phase 1 message, and in normal operation the cost of a command is that of phase 2 alone. Changing the set of servers is done through the state machine itself.[^log]

**Our analysis (reconfiguration).** The paper sketches this: the server set is part of the state, and the set that runs instance *i* + α is fixed by the state after command *i*. Recording a new member list in the log is not by itself safe. The rule for when the new set becomes active, how old and new sets overlap, and how state moves is what carries safety, and the paper leaves that algorithm open. For the practical treatment see [Consensus and quorums](/system/learn/consensus-and-quorums/) and [Failover and split-brain](/system/learn/failover-and-split-brain/); this guide does not give an implementation.

## Limits and cautions

- **Paxos is not two-phase commit.** *Our analysis:* two-phase commit asks every participant to vote yes and can leave participants blocked if the coordinator fails; Paxos needs only a majority of acceptors and has no single coordinator whose crash alone blocks a decision, though a decision still needs a live majority, message delivery, and an eventually stable proposer. They solve different problems; see [Distributed transactions and two-phase commit](/system/learn/distributed-transactions-and-two-phase-commit/).
- **The paper is a derivation, not an implementation guide.** It says a proposer can abandon proposals and that an acceptor may ignore requests, but leaves open reconfiguration details, log compaction, disk batching, and snapshotting. A production system has to decide these.
- **Learning can be slow.** If messages are lost, a value could be chosen with no learner knowing. The paper says a learner who needs to know can have a proposer issue a proposal.[^learn]

## How this connects to the core course

[Consensus and quorums](/system/learn/consensus-and-quorums/) places this algorithm among practical systems, and [Replication and the log](/system/learn/replication-and-the-log/) is the §3 idea in an engineering setting. Lamport's earlier [Time, Clocks, and the Ordering of Events](/system/reading/lamport-time-clocks/) reading is where the state-machine approach the paper cites comes from.

<details class="knowledge-check">
<summary>Knowledge check: the promise</summary>

An acceptor accepted (5, "red") and later accepted (6, "blue"), and it has answered no prepare numbered above 6. It receives prepare(7), and it is one of a majority of acceptors that answer. The other replies report no accepted proposals. What does this acceptor reply, and what value must the proposer send in its accept request?

**Answer:** The acceptor promises not to accept proposals numbered below 7 and reports (6, "blue"), the highest-numbered proposal it has accepted, not the alphabetically larger "red". The proposer must then propose "blue" in its accept request for 7, because the paper requires the value of the highest-numbered proposal among the responses. Only if no reply reported an accepted proposal could it pick its own value.
</details>

**Takeaway:** Paxos stays safe because a promise stops older proposals from being accepted and reports the highest-numbered one already accepted, so every new proposal inherits what a majority may already have chosen; progress additionally needs a surviving majority, message delivery and a stable proposer, and their absence costs liveness, never safety.

## References

[^source]: Lamport, ["Paxos Made Simple,"](https://lamport.azurewebsites.net/pubs/paxos-simple.pdf) PDF dated 01 Nov 2001. Read in full, retrieved 2026-10-23 UTC. The PDF has a title page, abstract, contents and 11 PDF pages of text (PDF pp. 4–14), with printed page 1 on PDF page 4.
[^problem]: Same paper, §2.1, PDF p. 4 (printed 1): the three safety requirements and the statement that precise liveness requirements are not specified.
[^model]: Same paper, §2.1, PDF pp. 4–5 (printed 1–2): the asynchronous non-Byzantine model, message behavior, and the requirement to remember information after a restart.
[^majority]: Same paper, §2.2, PDF p. 5 (printed 2): any two majorities have at least one acceptor in common, and a value is chosen when a single proposal has been accepted by a majority (PDF p. 6).
[^p2c]: Same paper, §2.2, PDF pp. 5–7 (printed 2–4): P1, P2, P2a, P2b, and the invariant P2c.
[^phases]: Same paper, §2.2, PDF pp. 7–9 (printed 4–6): the prepare algorithm, P1a, and Phase 1 and Phase 2 as stated in the paper. Phase 1(b) says "greater than that of any prepare request to which it has already responded"; the ignore-lower and ignore-already-accepted optimization is on PDF p. 8. Answering exact duplicates is not in the paper.
[^durable]: Same paper, §2.2, PDF p. 8 (printed 5), and §2.5, PDF p. 11 (printed 8): an acceptor must remember its highest accepted proposal and highest prepare response across failures, and records its response in stable storage before sending. The lost-state trace is our counterexample, built on those rules.
[^numbers]: Same paper, §2.5, PDF p. 11 (printed 8): disjoint proposal-number sets and each proposer's stable-storage record; §2.2, PDF p. 8, abandoning proposals.
[^progress]: Same paper, §2.4, PDF p. 10 (printed 7): the two-proposer scenario, the distinguished proposer succeeding if it can communicate with a majority and uses a high enough number, "if enough of the system ... is working properly," the FLP remark, and "safety is ensured regardless of the success or failure of the election." The wider list of progress conditions is our summary.
[^log]: Same paper, §3, PDF pp. 11–14 (printed 8–11): one instance per command, instances 135–141 and the no-ops, phase 1 for all later instances in one message, cost as phase 2, and reconfiguration through the state machine (the i + α rule, PDF p. 14). The paper does not give the reconfiguration algorithm's safety argument.
[^learn]: Same paper, §2.3, PDF pp. 9–10 (printed 6–7): distinguished learners and learning through a new proposal when messages are lost.
