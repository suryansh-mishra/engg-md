---
title: "Workflow state and orchestration"
subtitle: "A multi-step process survives crashes by storing its state, and it undoes work with new actions, not rollback."
description: "Keep a long-running process in durable workflow state, move it forward with idempotent step commands, and handle failure with compensating actions that can themselves fail and cannot unsend external effects."
readingTime: "8 min"
---

An order workflow reserves stock, charges the card, creates a shipment, and emails a confirmation. The process crashes right after the charge. On restart, where is the order?

## State is what survives the crash

A **workflow** is a sequence of steps across services that must finish, or be unwound, even if processes die midway. A single database transaction cannot cover calls to separate services, so the progress itself must be stored.

The simplest version is a state machine in a table:

```sql
BEGIN;
WITH moved AS (
  UPDATE workflows SET state = 'charging', version = version + 1
  WHERE id = 'wf-31' AND state = 'stock_reserved' AND version = 0
  RETURNING id
)
INSERT INTO outbox (workflow_id, command, idem_key)
SELECT id, 'charge_card', 'wf-31:charge' FROM moved;
COMMIT;
```

The `WHERE state = ... AND version = ...` makes the transition conditional, and the outbox insert reads from the update's `RETURNING` rows, so a duplicate or stale event moves nothing and queues no command. Comments could not do this, because every statement in a script runs. On PostgreSQL 17 the first call queued one command, a repeat queued none, and two concurrent calls queued exactly one (at the default read committed level, the second waited for the first and then matched no row). The new state and the next command commit together, as in [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/). After a crash, a worker loads the row and re-sends the command for the current state.

Because a command can be sent twice (the sender may crash after sending and before it records progress), each participant must tolerate duplicates. The book states it directly: participants have to de-duplicate the messages they receive, making them idempotent.[^vit] Use a key derived from the workflow and step (`wf-31:charge`) that the payment provider honors. See [Idempotent consumers](/system/learn/idempotent-consumers/).

An unknown outcome is a state too. If the charge call timed out, the workflow is `charging`, not `failed`. Ask the provider by the same key, or resend with it. [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) covers why.

## Orchestrators, engines, and durable execution

A workflow engine typically has an **orchestrator**, which decides which task runs when, and an **executor**, which runs the task.[^ddia] You can write the table above yourself or use an engine.

**Durable execution** frameworks log each call and state change to durable storage like a write-ahead log. After a failure they re-run the code but return the logged result for calls whose results were durably recorded, instead of repeating them.[^ddia] A call that finished remotely but crashed before its result was logged is not skipped. It runs again, so it needs an idempotent API or a reconciliation check. The book states conditions: external calls need unique IDs for idempotence, workflow code must be deterministic, and changing code for workflows in flight is brittle.[^ddia2] The engine does not make an email or a card charge happen once by itself.

## Compensation is a new action

A **saga** splits a distributed operation into local transactions, each with a compensating transaction that undoes its changes. This lesson uses the orchestrated form the book describes, where a coordinator runs the steps.[^vit] Services can instead react to one another's events with no central coordinator (choreography), which is a different design with the same compensation limits. A compensation does not travel back in time. It is another business action, so it can fail, be slow, or be impossible.

| Step | Compensation | What it does not undo |
|---|---|---|
| Reserve stock | Release the reservation | Another buyer seeing "out of stock" meanwhile |
| Charge card | Refund | The charge and the refund can both appear on the statement |
| Create shipment | Cancel the label | A parcel already handed to the carrier |
| Send confirmation | Send a correction | The first email |

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/async-work/workflow-states.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/async-work/workflow-states.svg" width="960" height="540" loading="lazy" alt="A state machine with a forward path from received to completed, a compensation path from card charged through refunding and releasing stock to cancelled, and a needs-attention state if a compensation step fails." />
  </a>
  <figcaption>Every state is stored. A failed compensation ends in a state a person must resolve.</figcaption>
</figure>

Design with this in mind:

- **Put the hardest-to-reverse step last,** so most failures need little unwinding. This is design advice, not a rule from the sources.
- **Retry compensations with idempotency keys,** and give them an end state: `needs_attention` if they keep failing, like a dead letter.
- **Expect no isolation.** Other transactions can see the intermediate states. One mitigation is a semantic lock: a dirty flag on touched data, cleared when the saga finishes. Making others wait on it can cause deadlocks.[^vit]

<details class="knowledge-check">
<summary>Knowledge check: shipping fails permanently after the card was charged and the confirmation email was sent. The workflow runs a refund. What has the refund undone, and what remains?</summary>

The refund reverses the payment's business effect. It does not delete the charge from the statement and it does not unsend the email. Stock still needs its own release step, which can also fail. Send a correction if the customer needs one, and move any failed compensation to `needs_attention`.

</details>

**Takeaway:** keep workflow progress in durable state, advance it with conditional transitions and idempotent commands, and treat unknown outcomes as states. Compensation is a new action that can fail, cannot unsend external effects, and leaves a window without isolation.

## References

[^vit]: Vitillo, Understanding Distributed Systems, version 1.0.4 (February 2021), ch. 11, "Transactions," printed pp. 95-98 (PDF pp. 97-100). A saga is a distributed transaction made of local transactions with compensating transactions, coordinated by an orchestrator; the coordinator persists its progress as a state machine, and a crash between sending a message and checkpointing makes it resend, so participants must de-duplicate; sagas give up isolation, and semantic locks (a dirty flag) can cause deadlocks. Choreography as an alternative to orchestration is background knowledge, not from these pages. The SQL transition and its tests are this lesson's own, run on PostgreSQL 17.10.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 5, "Durable Execution and Workflows," printed pp. 187-188 (PDF pp. 211-212). A workflow engine has an orchestrator that schedules tasks and an executor that runs them; durable execution logs RPCs and state changes to durable storage, and on re-execution returns the logged result for calls whose results were recorded instead of repeating them (the book says calls that already succeeded are skipped). The lesson's point about a call that completed remotely but was never logged is an inference from that design, not a quoted sentence.
[^ddia2]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 5, printed p. 189 (PDF p. 213). Durable execution requires external services to accept unique IDs so calls can be idempotent, requires deterministic workflow code (nondeterministic code must be replaced or wrapped), and makes changing code for workflows already in flight brittle; deploying a new version separately is safer.
