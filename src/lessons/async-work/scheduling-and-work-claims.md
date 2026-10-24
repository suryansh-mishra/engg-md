---
title: "Scheduling and work claims"
subtitle: "A claim says who should run a job now. A lease expires, so a claim alone cannot stop two runs."
description: "Claim jobs from a database table with FOR UPDATE SKIP LOCKED, add a lease and a claim token to survive worker failure, and see exactly when leases, locks, and fencing tokens fail to prevent duplicate runs."
readingTime: "8 min"
---

Four workers poll a `jobs` table for due work. Without a claim rule, two of them take the same job and charge the same customer twice.

## Claiming a row

A **claim** is a database update that records which worker owns a job. `SELECT ... FOR UPDATE SKIP LOCKED` lets many workers pick different rows without waiting on each other: rows another transaction has locked are skipped. PostgreSQL's documentation calls the result an inconsistent view of the data, usable to avoid lock contention among consumers of a queue-like table.[^pg] Claims do not follow strict FIFO order.

The row lock lasts until the claiming transaction ends.[^pglock] Holding one open for the whole job ties up a connection and locks (see [Locks and deadlocks](/system/learn/locks-and-deadlocks/)). Instead, commit the claim at once and record ownership in columns:

```sql
WITH next AS (
  SELECT id FROM jobs
  WHERE (state = 'queued' AND run_at <= now())
     OR (state = 'running' AND lease_until < now())
  ORDER BY run_at LIMIT 1
  FOR UPDATE SKIP LOCKED
)
UPDATE jobs j
SET state = 'running', worker = 'w1', attempts = j.attempts + 1,
    claim_token = j.claim_token + 1,
    lease_until = now() + interval '60 seconds'
FROM next WHERE j.id = next.id
RETURNING j.id, j.claim_token;

-- on completion; zero rows updated means the claim was lost
UPDATE jobs SET state = 'done'
WHERE id = $1 AND claim_token = $2 AND state = 'running';
-- strict cutoff variant: add  AND lease_until >= now()
```

The **lease** (`lease_until`) makes the job eligible for reclaim if the worker dies. The **claim token** increases on every claim, so a finish or renewal from an older claim updates zero rows. In this SQL, expiry means *eligible for reclaim*, not a cutoff: until another worker reclaims the job, the current token still completes or renews it, even after `lease_until`. On PostgreSQL 17, token-only completion after expiry updated one row, the strict variant zero, and after a reclaim the old token updated zero rows for both completion and renewal. For a strict cutoff, add the `lease_until` check to completion and renewal, and accept that finished work is then rejected and rerun. Comparing against the database's `now()` gives all workers one clock, but that clock can still jump, and it does not stop a paused worker. A healthy worker renews early and stops if a renewal updates zero rows.

## When this fails

- **A lease expiring does not stop the holder.** A worker can pause (garbage collection, a stalled VM, a network delay), wake up unaware its lease ended, and keep working while a second worker has reclaimed the job.[^ddia]
- **The token only guards writes that check it.** The `claim_token = $2` check rejects the old worker's completion on this row. It does not stop that worker from sending an email or writing another table. The resource must itself reject writes with an older token, as a fencing token does, or the effect must be idempotent.[^ddia]
- **Never reset the token while an old worker can act.** Deleting and recreating a job row, or restarting its counter, can make an old token match a new claim; in my test, token 1 completed a recreated job's new claim. Keep the token monotonic for the job's life.
- **Idempotence covers the same fixed intent.** A stable key makes a repeat of the same work harmless. It does not make stale work correct if the job's parameters have since changed; that needs a version or token check on the write.
- **`SKIP LOCKED` is not exactly-once.** It prevents two simultaneous claims. After a lease expires or a transaction aborts, a job runs again, and a held row lock vanishes with its connection even if the old worker has not noticed.
- **Lease length is a trade-off.** Too short, and slow healthy jobs are reclaimed. Too long, and a crashed worker's job waits.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/async-work/lease-fencing.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/async-work/lease-fencing.svg" width="960" height="540" loading="lazy" alt="A sequence: Worker 1 claims with token 1, pauses, the lease expires, Worker 2 reclaims with token 2, Worker 1 tries to finish with token 1 and the database rejects it, and Worker 2 finishes with token 2." />
  </a>
  <figcaption>The token rejects the stale commit on the jobs row. It cannot undo anything the old worker did outside that row.</figcaption>
</figure>

## Scheduling: creating the run once

A **schedule** such as "send invoices at 02:00" has two parts: deciding a run is due, and running it. If every scheduler instance starts a run, you get duplicates. Instead, let each instance insert the occurrence into `job_runs` with `ON CONFLICT DO NOTHING` under `PRIMARY KEY (schedule_id, scheduled_for)`, and let workers claim those rows. `scheduled_for` alone would collide across every schedule that runs at 02:00; in my test a duplicate `invoices` insert was skipped while `reports` at the same time was created. Only one instance's insert creates each run. Decide what happens after downtime: skip missed occurrences or run them all. A scheduler that crashes after starting a run may start it again, so the work should carry a stable run ID, such as `invoices:2026-11-01T02:00Z`, as its idempotency key, scoped by source or tenant if schedule IDs are not globally unique.[^vit]

A leader-elected scheduler is the other design. It has the same lease problem: an old leader that has lost leadership can still act, so it needs fencing or idempotent work too. [Leases and fencing tokens](/system/learn/leases-and-fencing-tokens/) covers the general mechanism.

<details class="knowledge-check">
<summary>Knowledge check: worker A claims a job with token 5 and stalls past its lease. Worker B reclaims it with token 6 and finishes. Then A wakes, sends the job's email, and tries to mark it done with token 5. What does the database do, and what does it not prevent?</summary>

The completion update matches no row, so A's finish is rejected. The token did not prevent A's email, because the email is outside the jobs row. Pass the job's ID as the provider's idempotency key or make the effect check the token.

</details>

**Takeaway:** claim jobs with `FOR UPDATE SKIP LOCKED`, commit the claim, and record a lease and an increasing claim token. Leases expire without stopping the old worker, and tokens protect only writes that check them, so make every external effect idempotent or token-checked.

## References

[^pg]: PostgreSQL documentation, [SELECT](https://www.postgresql.org/docs/current/sql-select.html), "The Locking Clause." With `SKIP LOCKED`, rows that cannot be locked immediately are skipped; the result is "an inconsistent view of the data," not suitable for general-purpose work, but usable to avoid lock contention with multiple consumers of a queue-like table.
[^pglock]: PostgreSQL documentation, [Explicit Locking](https://www.postgresql.org/docs/current/explicit-locking.html), "Row-Level Locks." Row-level locks are held until the transaction ends, or until a savepoint they were acquired under is rolled back.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 9, printed pp. 374-376 (PDF pp. 398-400). A lease that expires does not stop a paused or delayed holder from acting; fencing tokens increase with each grant and the storage service rejects writes carrying an older token, so the check is enforced at the resource; conditional writes are an alternative.
[^vit]: Vitillo, Understanding Distributed Systems, version 1.0.4 (February 2021), printed pp. 95-98 (PDF pp. 97-100). A coordinator that crashes after sending a request but before checkpointing resends it, so participants must de-duplicate. The `(schedule_id, scheduled_for)` key and run ID are this lesson's design choices; the lease, token, strict-cutoff, and reset behavior come from local PostgreSQL 17.10 tests of this lesson's SQL.
