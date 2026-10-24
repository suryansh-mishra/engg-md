---
title: "Sagas and compensation"
subtitle: "A saga replaces one atomic commit with a series of local commits and a planned way to undo them."
description: "Learn how a saga coordinates a multi-service business operation with local transactions and compensating actions, what it gives up compared with two-phase commit, and why compensation is not rollback."
readingTime: "7 min"
---

A **saga** splits one business operation into local transactions, one per service, each committing on its own. For every step that may need undoing there is a **compensating transaction**. If a later step fails, the saga runs the compensations for the steps that already committed, so the operation ends fully done or semantically undone. It avoids the cross-service locks of [two-phase commit](/system/learn/distributed-transactions-and-two-phase-commit/) and, in exchange, gives up isolation.[^gms][^vitillo-flow]

## The mechanism

Take an order that needs three steps in three services. Each step is a normal local transaction.

1. **T1** reserves stock in the inventory service.
2. **T2** places a hold on the customer's card in the payment service.
3. **T3** creates a shipment in the shipping service.

If all three succeed, the order is confirmed. If T3 fails, nothing can roll back T1 and T2, because they already committed. The saga instead runs **C2** (release the hold) and then **C1** (release the stock), in reverse order. The original definition promises exactly two outcomes: the full sequence T1…Tn, or T1…Tj followed by Cj…C1 for some j short of n.[^gms]

<figure class="lesson-figure" tabindex="0" aria-label="Diagram of an order saga whose third step fails and triggers two compensations">
  <a href="/images/lessons/coordination/saga-compensation-path.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/coordination/saga-compensation-path.svg" width="960" height="540" loading="lazy" alt="Flow diagram. Three forward steps, T1 reserve stock, T2 hold payment and T3 create shipment, each a local transaction. T3 fails. An arrow leads down to compensations in reverse order, C2 release payment hold and then C1 release stock, ending in order cancelled. A dashed box notes that other transactions can see the reservation and hold until the compensations finish. A box at the bottom says the orchestrator saves its state as the saga advances and may resend C2 after a crash, so every step must be safe to repeat." />
  </a>
  <figcaption>Figure 1. After T3 fails, committed steps are not rolled back. New transactions undo their business effect in reverse order.</figcaption>
</figure>

## Compensation is not rollback

A compensation undoes the effect "from a semantic point of view" and does not restore the earlier database state. Other transactions may have run in between, so C1 cannot simply write back the old stock count; it must subtract the reservation from whatever the count is now.[^gms]

Some steps have no clean compensation. A refund is a new transaction the customer can see, not an erased charge, and an email or a delivered parcel cannot be recalled. Two design consequences follow. The last step of a saga needs no compensation of its own,[^gms] so put the hardest-to-undo action there. Where that is impossible, use a reversible intermediate state, such as a hold instead of a charge. Compensations can fail or time out as well, so a saga needs a plan for a compensation that keeps failing, such as retrying and alerting a person.

## Surviving crashes

The orchestrator is a coordinator that can fail at any point, so it persists the saga as a state machine, checkpointing as it moves from state to state. After a restart, or when another process takes over, it resumes from the last checkpoint.[^vitillo-flow]

There is still a gap. If the orchestrator crashes after sending a request but before saving its state, it resends the request on recovery. A timed-out request is also retried. A participant can therefore receive the same message twice and must de-duplicate, making each step and compensation idempotent.[^vitillo-flow] A timed-out call may also have succeeded, as in [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/), and [Errors and retry contracts](/system/learn/errors-and-retry-contracts/) covers idempotency keys.

## What you give up

| | Two-phase commit | Saga |
|---|---|---|
| Outcome | All commit or all abort | All steps done, or semantically undone |
| Intermediate state | Each participant keeps its locks until the decision | Committed steps are visible to other transactions |
| Blocking | Participants can wait in doubt holding locks | No cross-service lock waits, unless you add semantic locks |
| Undo | Participants discard prepared work | New compensating transactions, which may be imperfect |

A saga is atomic only in the sense that it runs to completion or to compensation. Others can see T1 and T2 before C2 and C1 run, and the paper notes that no effort is made to notify or abort transactions that saw them.[^gms] Isolation can be partly rebuilt with **semantic locks**: data the saga changes carries a dirty flag until the saga finishes. A transaction that meets a dirty record fails and rolls back, or waits, and waiting can introduce deadlocks that need a mitigation strategy.[^vitillo-iso] You do not need to build the orchestration engine yourself; managed workflow services such as AWS Step Functions and Azure Durable Functions exist for this.[^vitillo-iso]

<details class="knowledge-check">
<summary>In the order saga, T3 fails. Has the system returned to exactly the state before T1 ran?</summary>

No. It has run C2 and C1 to undo the business effect of T1 and T2. Both had committed, other transactions may have seen the stock reservation or the hold, and other data may have changed meanwhile. Compensation restores the business meaning, not a bit-identical earlier state.

</details>

**Takeaway:** A saga trades isolation and clean rollback for the absence of cross-service locks: local commits, reverse-order compensations, a durable orchestrator, and idempotent steps.

## References

[^gms]: Hector Garcia-Molina and Kenneth Salem, "Sagas," ACM SIGMOD 1987 (read from the author-hosted PDF, Introduction, pp. 2 and 4 of the file). Definition of a saga and of compensating transactions as semantic undo; the two permitted execution sequences; other transactions may see partial results and are not notified; no compensation needed for the final transaction.
[^vitillo-flow]: Roberto Vitillo, Understanding Distributed Systems, version 1.0.4 (2021), ch. 11, section 11.4.2 "Sagas," printed pp. 95-97 (PDF pp. 97-99). The flight and hotel example; the orchestrator persisting a state machine and resuming from its last checkpoint; resend after a crash before checkpointing; retry on timeout; participants de-duplicate.
[^vitillo-iso]: Vitillo, Understanding Distributed Systems, version 1.0.4 (2021), ch. 11, section 11.4.3 "Isolation," printed pp. 97-98 (PDF pp. 99-100). Isolation sacrificed to avoid blocking; semantic locks with a dirty flag; blocking can deadlock; AWS Step Functions and Azure Durable Functions.
