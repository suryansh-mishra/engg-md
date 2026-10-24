---
title: "Spanner: uncertainty and external consistency"
subtitle: "A guided reading of the 2012 OSDI paper: replicated groups, two-phase commit across them, and a clock API that admits how wrong it might be."
description: "A reading guide to the 2012 Spanner paper: Paxos groups and cross-group two-phase commit, the TrueTime interval, the Start and Commit Wait rules, why external consistency does not need identical clocks, and what the paper measured."
readingTime: "15 min"
---

Most database papers ask you to trust the clocks or ignore them. Spanner's does neither: it makes the uncertainty of time an explicit value, then spends latency to make that uncertainty harmless. This guide follows that one idea from the API down to a commit.

## The source and what was read

James C. Corbett and 25 co-authors, ["Spanner: Google's Globally-Distributed Database,"](https://www.usenix.org/conference/osdi12/technical-sessions/presentation/corbett) 10th USENIX Symposium on Operating Systems Design and Implementation (OSDI '12). I read the 14-page conference PDF, from the [direct USENIX PDF](https://www.usenix.org/system/files/conference/osdi12/osdi12-final-16.pdf) (the file I downloaded is byte-identical to it), on 2026-10-23 UTC, except Appendix A, which I did not read. The entry above is the bibliographic presentation page. The printed page number is the PDF page plus 250, so PDF p. 7 is printed p. 257; I cite PDF pages. This is the 2012 conference paper, not the later journal version, and not a description of today's Cloud Spanner.[^source]

Footnotes record what the paper says. Paragraphs marked **Our analysis** are mine.

## The problem it addresses

Spanner is described as a scalable, multi-version, globally distributed and synchronously replicated database that shards data across many sets of Paxos state machines in datacenters around the world. Its stated feature is externally consistent distributed transactions: if one transaction commits before another starts, the first has the smaller commit timestamp. The paper calls this "external consistency (or equivalently, linearizability)."[^intro]

**Our analysis.** Read the guarantee at transaction granularity: it orders whole transactions against real time, which the field usually calls strict serializability. That is stronger than per-key linearizability, which says nothing about a multi-key transaction's atomic placement in the order. Two difficulties are layered here and the paper solves them separately. Replicating each shard needs consensus. Making a transaction that touches several shards atomic needs a commit protocol. Then, on top, ordering commits against real time needs a trustworthy notion of time. Keep those three apart as you read.

## Suggested reading order

1. **§1** (PDF pp. 1–2): the claim, and the sentence that the guarantee "depend[s] on the bounds that the implementation provides."
2. **§2.1** (PDF pp. 2–3): the stack: tablets, a Paxos group per tablet, a lock table and transaction manager at the leader.
3. **§3** (PDF pp. 5–6): TrueTime, the one API worth memorizing.
4. **§4.1.1–§4.1.2** (PDF pp. 6–7): leader leases, then the two timestamp rules and the proof.
5. **§4.2.1** (PDF p. 8): how a read-write transaction actually commits.
6. **§5.1–§5.3** (PDF pp. 9–11): the measurements, in particular Table 4 and the TrueTime discussion.
7. Later, if you want them: §4.1.3–§4.1.4 and §4.2.2 on reads at a timestamp, §5.4 on F1, and the directory and data model in §2.2–§2.3.

## The mechanism

**Groups and layers.** A spanserver holds many tablets, and each tablet has a Paxos state machine on top of it. The replicas of one tablet together are a Paxos group, with a long-lived leader holding a time-based lease that defaults to 10 seconds. Writes go through the leader's Paxos; reads can be served from a sufficiently up-to-date replica. At the leader, a lock table implements two-phase locking, and a transaction manager supports transactions that span groups.[^stack]

**Single-group versus multi-group commit.** If a transaction involves one group, which the paper says is the case for most transactions, it can bypass the transaction manager because the lock table and Paxos together provide transactionality. If it involves several, the groups' leaders run two-phase commit, with one group chosen as coordinator. The state of each transaction manager is stored in its Paxos group, and so is replicated.[^twopc]

**Our analysis.** This is why "Paxos" and "two-phase commit" are not alternatives here. Paxos makes each participant a reliable replicated state machine, so a participant's prepare record survives a leader failure. Two-phase commit decides, across participants, whether the transaction commits or aborts. The [Paxos reading](/system/reading/paxos-made-simple/) covers the first; the course's [distributed transactions lesson](/system/learn/distributed-transactions-and-two-phase-commit/) covers the second.

**TrueTime.** The API exposes three calls: `TT.now()` returns an interval `[earliest, latest]` guaranteed to contain the absolute time at which it was invoked; `TT.after(t)` is true if t has definitely passed; `TT.before(t)` if t has definitely not arrived. The two predicates wrap `TT.now()`. The paper's time references are GPS receivers and atomic clocks, which fail differently. A daemon on each machine polls several masters, discards outliers with a variant of Marzullo's algorithm, and advertises an uncertainty ε that grows between polls. In the paper's production environment ε is typically a sawtooth from about 1 to 7 ms, with a 30-second poll interval and an assumed worst-case local drift of 200 µs/s.[^tt]

**The two rules.** For a read-write transaction, the coordinator leader assigns a commit timestamp s that is no less than `TT.now().latest`, computed after the commit request arrives (Start). It then ensures that clients cannot see any data committed by the transaction until `TT.after(s)` is true (Commit Wait). The paper's proof goes: commit wait gives s1 less than the absolute commit time of T1; if T2 starts after T1's commit, that is earlier than T2's commit request arrival; and Start makes s2 at least `TT.now().latest` at that arrival, which is at least the arrival's absolute time. So s1 < s2.[^rules]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/paper-spanner-commit-wait.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/paper-spanner-commit-wait.svg" width="960" height="540" loading="lazy" alt="A timeline. When the commit request of transaction T1 arrives, the coordinator reads an uncertainty interval and picks s1 at its latest end. A dashed bar shows a commit wait of about twice the error bound, ending when the clock interface says s1 has definitely passed, at which point the commit becomes visible. Transaction T2 starts later, reads a later interval, and picks s2 above s1. Side boxes state the two rules and the assumption that the true time lies inside every returned interval. The commit-wait end is labeled just after the strict TT.after condition holds." />
  </a>
  <figcaption>An original sketch of the Start and Commit Wait rules. Interval widths are not to scale; the paper reports ε of roughly 1 to 7 ms.</figcaption>
</figure>

**Where the wait happens.** In the paper's description of read-write transactions, the client buffers writes and drives two-phase commit. Non-coordinator leaders take write locks, choose a prepare timestamp and log a prepare record through Paxos. The coordinator picks a commit timestamp at least as large as all prepare timestamps and greater than `TT.now().latest` at the time it received the commit message, logs the commit record through Paxos, and waits until `TT.after(s)` before any coordinator replica applies it. The expected wait is at least 2ε, typically overlapped with Paxos communication, and then the commit timestamp goes to the client and the participants.[^rw]

**Our analysis (what the wait does and does not mean).** Commit wait is done by the coordinator before it lets its replicas apply the commit and tells the client. It makes the commit eligible for acknowledgment and visibility at timestamp s; it does not mean every participant and replica has applied the outcome at that exact instant. The paper says participants apply "at the same timestamp," which is a timestamp statement, not a wall-clock one.

**Reads at a timestamp.** A replica can serve a read at *t* only if *t* ≤ its safe time, which the paper defines as the minimum of a Paxos safe time (the timestamp of the highest-applied Paxos write) and a transaction-manager safe time. If any transaction is prepared but not yet committed, the transaction-manager safe time is held below its lower-bound prepare timestamp, because the replica does not yet know whether that transaction commits. The paper also says that a read at *t* may block until safe time advances.[^safe] So a replica being caught up by its Paxos log is not by itself admission to serve a timestamped read: prepared transactions on the relevant keys, which keep their write locks until the outcome is applied, also matter.

## A worked trace and a failure case

**Trace with invented numbers.** Say ε is 4 ms, and read times are given as true time in ms. T1's commit request reaches its coordinator at true time 1000. `TT.now()` returns [996, 1004], so s1 = 1004 (Start requires s no less than `.latest`). Commit wait needs `TT.after(1004)`, which is true only when the interval's earliest end is strictly above 1004. That earliest end is the true time minus 4, so at true time 1008 it equals 1004 and does not pass. T1 becomes eligible just after 1008, a wait of a little over 8 ms, about 2ε. A client sees that and starts T2 at 1010, and T2's request reaches its coordinator at 1012, where `TT.now()` returns [1008, 1016], so s2 ≥ 1016, above s1 = 1004.

**Our analysis (why this generalizes).** What holds for any honest interval after T1 is eligible is its *latest* end. The true time is inside the interval and is later than the moment `TT.after(s1)` first held, so the true time is above s1 and `latest` is at least that. The interval's *earliest* end need not be above s1 if uncertainty has widened; in the example ε could be 20 ms and the earliest end could be below 1004. The Start rule uses only `.latest`, which is why the ordering still holds.

**Failure case (our analysis).** Suppose T2's coordinator has a clock 20 ms behind but still advertises ε = 4 ms. At true time 1012 it reads 992 and returns [988, 996], which does not contain 1012. Start then permits s2 = 996, below s1 = 1004, even though T2 started after T1 was visible. This trace assumes T2's group is independent of T1's, so no prepare timestamp or previous-timestamp (monotonicity) constraint from T1's groups forces s2 upward; in the paper's rules s must also be at least all prepare timestamps and above earlier timestamps the leader assigned, and a shared group could mask the fault. So not every 20 ms clock fault produces this trace. The cause is not that clocks differ, since they always do. It is that the interval no longer contains the true time, which the paper's argument assumes.

The paper's guarantee is conditional on its bounded clock contract. It discusses this directly: its own question is whether ε is truly a bound on clock uncertainty, and it names local clock drift above 200 µs/s as the most serious problem. Its evidence is a machine statistic that bad CPUs were six times more likely than bad clocks, from which it concludes that TrueTime is as trustworthy as other software Spanner depends on.[^bound] Whether a deployment can detect a violated bound is outside what the protocol's argument relies on.

## What the numbers say, and what they don't

- In a one-replica experiment with clients and servers less than 1 ms apart, the paper says commit wait is about 5 ms and Paxos latency about 9 ms.[^bench]
- For two-phase commit across 3 zones with 25 spanservers each, mean latency was 17.0 ms with one participant, 42.7 ms at 50 and 150.5 ms at 200, with 99th-percentile 320.3 ms at 200. The paper concludes that scaling to 50 participants is reasonable and that latencies start to rise noticeably at 100.[^bench]
- When all of a zone's servers, including leaders, were killed without warning, throughput recovered about 10 seconds later, which the paper ties to the 10-second leases.[^avail]

**Our analysis.** These come from the authors' 2012 test setups, with machines near each other and without wide-area latency in the micro-benchmarks. Use them to see what the costs are made of, not to predict any system today.

## Limits and cautions

- **Not "synchronized clocks."** The guarantee depends on a valid error bound, not on machines agreeing. Larger ε costs longer waits; the paper says Spanner "slows down to wait out that uncertainty."[^intro]
- **External consistency is about real-time order between transactions.** It does not make a single-clock timestamp meaningful across arbitrary systems, and it relies on writes going through the described timestamp rules. The guarantee rests on the bounded clock contract; the paper's argument assumes the bound and does not itself rely on detecting a violation.
- **Hardware and operations matter.** The time masters, GPS and atomic references, and the daemons are part of the system. The paper reports that ε can spike during master unavailability or network congestion.[^tt]
- **Version.** This is the 2012 OSDI paper. Appendix A, which describes how the lease disjointness invariant is enforced, was not read for this guide.

## How this connects to the core course

[Consistency models](/system/learn/consistency-models/) places linearizability and strong guarantees among their weaker neighbors, and [Clocks and causality](/system/learn/clocks-and-causality/) explains why physical clocks cannot order events on their own; the [Lamport reading](/system/reading/lamport-time-clocks/) is the logical-clock alternative. The groups and quorums are in [Consensus and quorums](/system/learn/consensus-and-quorums/), the cross-group protocol in [Distributed transactions and two-phase commit](/system/learn/distributed-transactions-and-two-phase-commit/), leader leases in [Leases and fencing tokens](/system/learn/leases-and-fencing-tokens/), and the trade-off framing in [CAP and PACELC](/system/learn/cap-and-pacelc/).

<details class="knowledge-check">
<summary>Knowledge check: do the clocks have to match?</summary>

A colleague says Spanner gets external consistency because all its machines have identical, synchronized clocks. Is that right? What would have to fail for external consistency to break?

**Answer:** No. Machine clocks differ; what TrueTime provides is an interval that is guaranteed to contain the true time, and the protocol chooses commit timestamps at the interval's latest end and waits until that timestamp has definitely passed (`TT.after` is strict) before exposing the commit. External consistency breaks if the guarantee fails, for example if a machine's real drift exceeds the assumed bound so that its interval no longer contains the true time, and the fault is not masked by another timestamp constraint. The cost of a wider uncertainty is a longer commit wait, not incorrectness.
</details>

**Takeaway:** Spanner layers Paxos replication, two-phase commit across groups, and an explicit clock-uncertainty interval; commit wait turns a bounded uncertainty into a real-time ordering of transactions (strict serializability), and the guarantee is exactly as good as the bound it assumes.

## References

[^source]: Corbett et al., ["Spanner: Google's Globally-Distributed Database,"](https://www.usenix.org/conference/osdi12/technical-sessions/presentation/corbett) OSDI '12 (running header on every page of the PDF). Read from the [direct PDF](https://www.usenix.org/system/files/conference/osdi12/osdi12-final-16.pdf). The printed page numbers run from 251 to 264, equal to the PDF page plus 250. I read the paper through §8 and did not read Appendix A.
[^intro]: Spanner paper, Abstract and §1, PDF pp. 1–2: the description of the system, the external-consistency invariant stated as "if a transaction T1 commits before another transaction T2 starts, then T1's commit timestamp is smaller than T2's," the "(or equivalently, linearizability)" wording, the statement that guarantees "depend on the bounds that the implementation provides," uncertainty "generally less than 10ms," and "Spanner slows down to wait out that uncertainty." The "strict serializability" gloss is ours; the paper's wording is linearizability.
[^stack]: Spanner paper, §2.1, PDF pp. 2–3: tablets, a Paxos state machine per tablet, long-lived leaders with leases defaulting to 10 seconds, reads from sufficiently up-to-date replicas, the lock table for two-phase locking, and the transaction manager. Directories as the unit of placement and movement are in §2.2, PDF p. 3.
[^twopc]: Spanner paper, §2.1, PDF p. 3: single-group transactions bypass the transaction manager; multi-group transactions use two-phase commit among group leaders with one group as coordinator; each transaction manager's state is stored in its Paxos group and so is replicated.
[^tt]: Spanner paper, §3 and Table 1, PDF pp. 5–6: the TrueTime interface, its GPS and atomic-clock references, the daemons and Marzullo-variant filtering, the 30-second poll interval, the 200 µs/s applied drift rate, ε as a sawtooth of about 1 to 7 ms, and the possibility of ε spikes during failures.
[^rules]: Spanner paper, §4.1.2, PDF pp. 6–7: the external-consistency invariant, the Start and Commit Wait rules, and the five-line proof. My summary of the chain is in prose and omits the paper's notation. Section 4.1.2 words the Start rule as "no less than" `TT.now().latest`; §4.2.1 says "greater than."
[^rw]: Spanner paper, §4.2.1, PDF p. 8: client-buffered writes, wound-wait for reads, client-driven two-phase commit, prepare records through Paxos, the coordinator's choice of s (at least all prepare timestamps, greater than `TT.now().latest` at commit-message receipt, greater than earlier timestamps the leader assigned), the wait until `TT.after(s)` before any coordinator replica applies the commit record, the expected wait of at least 2ε overlapped with Paxos communication, and all participants applying "at the same timestamp." That this is not a same-instant claim is our reading.
[^safe]: Spanner paper, §4.1.3, PDF p. 7 (printed 257): safe time as min(Paxos safe time, transaction-manager safe time), the transaction-manager safe time being limited by prepared-but-uncommitted transactions' prepare timestamps, and §4.1.4, PDF p. 7, on reads that may block until safe time advances; §4.2.1, PDF p. 8, on releasing locks after applying. The sentence tying these to "log-caught-up is not enough" is our summary.
[^bound]: Spanner paper, §5.3, PDF pp. 10–11: the question of whether ε is a bound, the 200 µs/s drift concern, the statistic that bad CPUs are six times more likely than bad clocks, and the authors' conclusion. The invented clock-fault numbers and the independent-group assumption in the failure case are mine and are not from the paper.
[^bench]: Spanner paper, §5.1, PDF pp. 9–10: the micro-benchmark setup (clients and zones within 1 ms network distance), the commit-wait and Paxos latency sentence, and Table 4 (two-phase commit across 3 zones with 25 spanservers each; means and 99th percentiles as given), with the conclusion about 50 and 100 participants.
[^avail]: Spanner paper, §5.2 and Figure 5, PDF p. 10: killing a zone containing all leaders with no warning, and throughput recovering about 10 seconds later, consistent with 10-second leader leases.
