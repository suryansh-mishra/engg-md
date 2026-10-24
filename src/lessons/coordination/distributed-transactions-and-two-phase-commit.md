---
title: "Distributed transactions and two-phase commit"
subtitle: "Atomic commit across databases needs a promise from each participant and a logged decision from a coordinator."
description: "Learn how two-phase commit makes several databases commit or abort together, why participants can be stuck in doubt holding locks, and why atomic commit is not the same problem as consensus."
readingTime: "8 min"
---

A transaction that changes data in two databases must commit in both or in neither. This is the **atomic commit** problem. Committing one database and then the other does not work: once the first has committed, it cannot be undone if the second then fails.[^ddia-2pc]

## Two-phase commit

**Two-phase commit (2PC)** adds a **coordinator** (a transaction manager) and calls the databases **participants**. The application does its reads and writes on each participant under one global transaction ID. To commit, the coordinator runs two phases.[^ddia-2pc]

1. **Prepare.** The coordinator asks every participant whether it can commit. A participant that says yes has durably recorded the transaction in a recoverable form, typically its write-ahead log, so that it can still commit after a crash. It need not have flushed every modified data page; PostgreSQL, for example, keeps short-lived prepared transactions only in shared memory and the WAL.[^pg2pc] It has also checked for conflicts. The yes is a promise to commit if told to, and the participant gives up the right to abort alone.
2. **Commit or abort.** If every participant said yes, the coordinator writes its decision to its own log, which is the **commit point**, and then sends commit to all. If any said no, or a prepare request failed or timed out, it sends abort. A lost decision message is retried until it gets through.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable sequence diagram of two-phase commit with the in-doubt window marked">
  <a href="/images/lessons/coordination/two-phase-commit-flow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/coordination/two-phase-commit-flow.svg" width="960" height="540" loading="lazy" alt="Sequence diagram. A coordinator sends prepare to participants A and B, which both reply yes as a promise. The coordinator writes its decision to its log, the commit point, then sends commit to both. Between voting yes and receiving commit, each participant is marked in doubt with locks held. A crash mark on the coordinator between the log write and the commit messages says both participants stay in doubt." />
  </a>
  <figcaption>Figure 1. Two promises make atomicity possible: each participant's yes vote and the coordinator's logged decision.</figcaption>
</figure>

These are the two points of no return. After a yes vote a participant can no longer abort alone, although the coordinator may still decide to abort. Once the coordinator's decision is logged it is irrevocable and must be enforced however many retries it takes. A participant that crashes after voting yes must, on recovering, carry out whichever outcome the coordinator decided, commit or abort. It cannot decide for itself.[^ddia-2pc]

## What goes wrong

Whether a failure is harmless depends on when it happens.

- **Before a participant votes yes**, it can abort alone. If a participant votes no, or a prepare request fails or times out, the coordinator decides abort. If the coordinator fails before sending prepare, a participant can safely abort.[^ddia-2pc]
- **After voting yes and before learning the outcome**, the participant is **in doubt**. It cannot abort alone, because the coordinator may have decided to commit. It cannot commit alone, because another participant may have voted no. It must wait, whether the coordinator crashed before logging a decision (a recovered coordinator with no commit record aborts) or after logging commit but before telling this participant. It cannot tell these cases apart.[^ddia-2pc]
- **After the decision is logged**, the coordinator keeps retrying until every participant has it. A participant that was down or unreachable gets the decision when it returns.[^ddia-2pc]

While in doubt, the participant keeps the row locks the transaction took, so other transactions that touch those rows can wait. If the coordinator takes 20 minutes to restart, that is 20 minutes of locks, and if its log is lost they stay until an administrator resolves them by hand.[^ddia-locks] Many XA implementations offer heuristic decisions, which let a participant commit or abort alone, but the book calls this "probably breaking atomicity" and reserves it for emergencies.[^ddia-locks] This is why 2PC is called a **blocking** protocol.

Three-phase commit is nonblocking only under its model: bounded network delay and bounded node response times. In most practical systems, with unbounded delay and process pauses, it cannot guarantee atomicity. The practical alternative is a fault-tolerant consensus protocol in place of the single-node coordinator.[^ddia-2pc] Atomic commit also needs every participant, so before the decision one unavailable participant forces an abort, which Petrov notes as an availability cost.[^petrov]

## It is not consensus

2PC and consensus are related, since each can be built from the other, but they are different problems.[^ddia-commit]

| | Atomic commit (2PC) | Consensus (Raft, Paxos) |
|---|---|---|
| Goal | Commit or abort one transaction at every participant | Agree on one proposed value or log entry |
| Decision rule | Commit only if every participant votes yes; any no forces abort | Any proposed value may be chosen |
| Participants hold | Different data, and each must finish its own part | Copies of the same state |
| Unreachable node | Before the decision, the coordinator can abort. After yes votes, the participant stays in doubt, and a logged commit must still be delivered | Progress continues while a majority is up |

The two combine well: the coordinator's decision can be stored through a consensus protocol instead of a single node's log, and Spanner runs 2PC across Paxos groups to improve availability.[^ddia-2pc][^petrov]

## Atomicity is not isolation

2PC makes the outcome all-or-nothing. It does not by itself coordinate concurrency or a global snapshot across participants. Each participant enforces isolation for its own data with its own locks or versioning, as in [Isolation and anomalies](/system/learn/isolation-and-anomalies/) and [Locks and deadlocks](/system/learn/locks-and-deadlocks/), and local settings alone do not prove the distributed transaction is globally serializable. Commit messages also arrive at different times, so a reader using separate local snapshots can see a change at one participant and not yet at another. Stronger guarantees need extra concurrency control.[^ddia-locks]

<details class="knowledge-check">
<summary>A participant voted yes and has heard nothing from the coordinator for five minutes. May it abort to release its locks?</summary>

No. The coordinator may have already decided to commit and told other participants, or another participant may have voted no. A unilateral abort could split the outcome. The participant must wait to learn the decision from the coordinator or a replicated record of it, and then obey it, whether commit or abort. An operator forcing a heuristic decision accepts the risk of breaking atomicity.

</details>

**Takeaway:** 2PC gives atomic commit through a yes-vote promise and a logged coordinator decision, but it can leave participants in doubt while holding locks. It is atomic commit, not consensus, and not global isolation. When blocking is unacceptable, one alternative is a [saga](/system/learn/sagas-and-compensation/).

## References

[^ddia-2pc]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 8, "Distributed Transactions" including "Two-Phase Commit," "A system of promises," "Coordinator failure," and "Three-phase commit," printed pp. 323-329 (PDF pp. 347-353). The atomic commit problem; prepare and commit phases; the commit point in the coordinator's log; the two points of no return; a recovering participant obeys the coordinator's outcome; in-doubt participants; coordinator recovery from its log, where a transaction with no commit record is aborted; 3PC assumes bounded delay and bounded response times; replacing the coordinator with a consensus protocol. DDIA says a yes vote requires writing all transaction data to disk; the log-versus-data-pages nuance comes from the PostgreSQL documentation cited below, not DDIA.
[^ddia-locks]: Kleppmann and Riccomini, DDIA 2nd ed., ch. 8, "Holding locks while in doubt," "Recovering from coordinator failure," heuristic decisions, and "Problems with XA transactions," printed pp. 331-332 (PDF pp. 355-356). Locks are held while in doubt; orphaned in-doubt transactions; heuristic decisions "probably breaking atomicity"; limits of XA.
[^petrov]: Alex Petrov, Database Internals (O'Reilly, 2019), ch. 13 "Distributed Transactions," "Two-Phase Commit," "Cohort Failures in 2PC," and "Coordinator Failures in 2PC," printed pp. 261-262 (PDF pp. 281-282). All cohorts must vote yes; a cohort cannot go back on a yes; a failed cohort before votes aborts the transaction and affects availability; 2PC over Paxos groups in Spanner.
[^ddia-commit]: Kleppmann and Riccomini, DDIA 2nd ed., ch. 10, "Atomic commitment as consensus," printed pp. 432-433 (PDF pp. 456-457). Atomic commitment must abort if any participant voted to abort, whereas consensus may decide any proposed value; the two problems are equivalent in the sense that each can be solved from the other. The statement that 2PC does not coordinate global snapshots is this lesson's own deduction.
[^pg2pc]: PostgreSQL Global Development Group, PostgreSQL documentation, "67.4. Two-Phase Transactions" (current version, fetched 2026-10-24), https://www.postgresql.org/docs/current/two-phase.html. After PREPARE TRANSACTION the only next commands are COMMIT PREPARED or ROLLBACK PREPARED; short-lived prepared transactions are stored only in shared memory and WAL, and those that span checkpoints are recorded in the pg_twophase directory. This is one implementation's mechanism; the general claim is that a recoverable prepared record, not every data page, is what the yes vote needs.
