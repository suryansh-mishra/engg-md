---
title: "Leader election and failure detection"
subtitle: "Failure detection is an informed guess, and an elected leader may not yet know it has been replaced."
description: "Learn how heartbeats, timeouts, phi-accrual, and indirect probes detect suspected failures, how Raft elects a leader with terms and majority votes, and why a stale leader can still exist briefly."
readingTime: "7 min"
---

Many systems let one node coordinate a piece of work, such as ordering writes. **Leader election** chooses that node, and **failure detection** decides when to choose again. Neither can be perfectly certain.

## Detecting failure is a guess

A **heartbeat** is a message a process sends periodically to say it is alive. A **ping** is a request that expects a reply. If none arrives within a timeout, the sender marks the peer as dead and keeps pinging so the peer can be marked alive again if it returns.[^vitillo] The mark is a suspicion, not a fact. A slow node, a dropped message, and a crashed node look identical from outside, and no timeout setting makes a perfect failure detector.[^vitillo]

The timeout sets the trade-off: shorter timeouts detect real crashes sooner but suspect more healthy nodes, and longer timeouts do the reverse.[^vitillo] Two refinements reduce the cost:

- **Phi-accrual detectors** replace the binary up/down verdict with a suspicion level, φ, computed from a sliding window of recent heartbeat arrival times. A node is marked down when φ reaches a threshold, so the detector adapts to changing network conditions.[^petrov]
- **Outsourced heartbeats**, as in SWIM, let a process that gets no reply ask a few random peers to probe the target and report back. This counts reachability from several viewpoints without every node talking to every other.[^petrov]

## Electing a leader with Raft

Raft divides time into **terms**, numbered with a counter that only goes up. Each server is a follower, candidate, or leader. A leader sends heartbeats carrying its term. A follower that hears none within a randomized **election timeout** increments its term, becomes a candidate, votes for itself, and asks the others for votes. A candidate wins if a majority votes for it. Each server votes for at most one candidate per term, so a term has at most one winner.[^raft][^vitillo-le]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of Raft role changes and a paused leader being replaced">
  <a href="/images/lessons/coordination/raft-election-states.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/coordination/raft-election-states.svg" width="960" height="540" loading="lazy" alt="Left: a state diagram. A follower becomes a candidate on election timeout. A candidate becomes leader with votes from a majority, or returns to follower on seeing a current leader or higher term. A leader returns to follower on seeing a higher term. Right: server S1 leads in term 3 and pauses. S2 becomes candidate in term 4, gets a vote from S3, and leads. S1 resumes, still believes it leads, sends a term 3 message, and is rejected with term 4." />
  </a>
  <figcaption>Figure 1. Role changes in Raft elections, and a stale leader that has not yet seen the new term.</figcaption>
</figure>

If two candidates split the vote, neither has a majority and their timeouts fire again in a new term. Randomizing the timeout, for example between 150 and 300 ms in the Raft paper's example, makes a repeat less likely.[^raft] A candidate also cannot win with an out-of-date log: voters refuse candidates whose log is less up to date, as described in the previous lesson.

Raft's availability depends on timing. Its paper requires broadcast time to be much smaller than the election timeout, which in turn is much smaller than the time between failures. Safety does not depend on timing: if the timeouts are badly chosen, elections may repeat, but terms still keep at most one leader per term.[^raft]

## A leader can be stale

In the figure, S1 is paused, perhaps by a garbage-collection pause, and S2 and S3 elect S2 in term 4. When S1 resumes it still believes it leads in term 3. The first term-4 message it sees makes it step down, and followers already reject its term-3 requests.[^raft] During the gap, though, S1's local belief is wrong. Leader identity can change without the old leader knowing, so election must be combined with failure detection, and algorithms often allow briefly overlapping leaders, resolving the conflict afterward.[^petrov-leader]

This matters most outside the algorithm. Raft's rejection stops S1 from changing the replicated log. If S1 also writes to a shared file store or calls an external service, terms do not stop that action. The next lesson covers how a resource can detect it.

## Election through an external store

Few teams implement election from scratch. A common alternative is a linearizable key-value store such as etcd or ZooKeeper. Each candidate tries to create a key with an atomic compare-and-set and a time-to-live. The first to succeed leads until it stops renewing the key.[^vitillo-le] This delegates the election to a consensus system, but the same stale-leader gap remains: the holder may not notice that its key expired.

<details class="knowledge-check">
<summary>The heartbeat timeout is cut from 5 s to 500 ms to detect failures faster. What risk rises, and does Raft's safety break?</summary>

False suspicions rise: slow or briefly paused leaders trigger needless elections and the cluster may spend more time electing than working. Raft's safety does not break, because terms and one vote per term still prevent two leaders in the same term. Availability suffers.

</details>

**Takeaway:** failure detection yields suspicion, not truth. Raft's terms and majority votes keep one leader per term, but a replaced leader may briefly act.

## References

[^vitillo]: Roberto Vitillo, Understanding Distributed Systems, version 1.0.4 (2021), ch. 7, PDF pp. 59-60 (the printed folio of PDF p. 59 is inferred and was not visibly read). A silent peer cannot be diagnosed; timeout trade-off; a perfect failure detector cannot be built; pings and heartbeats.
[^petrov]: Alex Petrov, Database Internals (O'Reilly, 2019), ch. 9 "Failure Detection," printed pp. 195-200 (PDF pp. 215-220), read for pp. 198-199. Outsourced heartbeats in SWIM; the phi-accrual detector with a sliding window and a suspicion threshold; the detection trade-off between completeness and accuracy.
[^raft]: Diego Ongaro and John Ousterhout, ["In Search of an Understandable Consensus Algorithm (Extended Version)"](https://raft.github.io/raft.pdf), sections 5.1, 5.2, and 5.6. Terms and role changes; one vote per term; randomized election timeouts with a 150 to 300 ms example; stale leaders step down on a higher term; the timing requirement broadcastTime much less than electionTimeout much less than MTBF, with safety independent of timing.
[^vitillo-le]: Vitillo, Understanding Distributed Systems, ch. 9 "Leader election," printed pp. 66-68 (PDF pp. 68-70). Raft election terms, followers' heartbeat timeouts, candidacy, majority votes, at most one vote per term, split votes with randomized timeouts; election via linearizable stores such as etcd or ZooKeeper with compare-and-swap and a TTL, followed by a warning that this alone does not guarantee a single leader.
[^petrov-leader]: Petrov, Database Internals, ch. 10 "Leader Election," printed pp. 205-206 and 213 (PDF pp. 225-226 and 233). Leader identity may change without processes knowing; combine election with failure detection; many algorithms allow multiple leaders and resolve conflicts, for example Multi-Paxos with a second quorum and Raft with term updates.
