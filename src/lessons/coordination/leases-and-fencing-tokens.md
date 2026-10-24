---
title: "Leases and fencing tokens"
subtitle: "A lease lets the system move on from a failed holder; a fencing token lets the resource refuse the holder that did not stop."
description: "Learn why an expiring lease cannot stop a paused lock holder, how a monotonic fencing token checked by the protected resource rejects stale writes, and where fencing does not reach."
readingTime: "7 min"
---

A **lease** is a lock with an expiry: a holder gets exclusive rights for a time, and if it crashes, the lock frees itself. The trap is that expiry changes what the lock service believes. It does not stop a holder that is paused and unaware.

## Why the holder can be wrong

A holder typically checks "is my lease still valid?" and then acts. Between the check and the action it can be suspended for longer than the lease: by a garbage-collection pause, a virtual-machine suspension, swapping, or being stopped by a signal. It resumes believing it still holds the lease. If expiry is judged from clocks, there is a second weakness, because the expiry time set by one machine is compared with another machine's clock.[^pauses]

So when the lease expires, a second client can be granted the lock while the first still runs. DDIA calls the first client a zombie, and it can corrupt data if its writes are accepted.[^fencing] The lease gives **liveness**: a crashed holder cannot block others forever. It does not give mutual-exclusion **safety**, because the old holder can still act after expiry.

## Fencing tokens

A **fencing token** is a number the lock service increases every time it grants the lock. The client sends the token with every write to the protected resource. The resource remembers the highest token it has accepted and rejects any request carrying a lower one.[^fencing] That is the whole guarantee, and it is narrower than "only the current holder writes". The resource cannot tell whether a lease is still valid, only which token is highest among those it has seen. After token 34 is granted but before the resource has accepted anything with 34, it will still accept a write with 33.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable sequence diagram of a fencing token rejecting a stale writer">
  <a href="/images/lessons/coordination/fencing-token-sequence.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/coordination/fencing-token-sequence.svg" width="960" height="540" loading="lazy" alt="Sequence diagram with Client 1, a lock service, Client 2, and a storage service. Client 1 gets token 33 and pauses. Its lease expires. Client 2 gets token 34 and writes with token 34, which storage accepts. Client 1 resumes and writes with token 33, which storage rejects because 33 is lower than 34." />
  </a>
  <figcaption>Figure 1. The storage service, not the lease, stops the stale writer.</figcaption>
</figure>

The same idea appears in real systems. ZooKeeper's transaction ID (zxid) and etcd's revision can serve as tokens.[^fencing] In etcd, a write transaction can carry conditions on a key's revision and lease ID, and the write fails if they do not hold. etcd's own documentation notes that its lock API is not mutual exclusion by itself and works as an optimization, with correctness coming from this version validation.[^etcd] The token needs two properties: it never repeats, and it increases with each grant, even across lock-service failover, so it needs a persistent, monotonic source.[^fencing] Shutting down a suspected zombie, for example by cutting its network, is not a substitute, because it can come too late and does not cover delayed requests already in flight.[^fencing] If clients write to only one store that supports conditional writes, a separate lock service is somewhat redundant; tokens earn their keep when they guard several services or replicas.[^fencing]

## When fencing does not work

Fencing is a property of the **resource**, not of the lock. It rejects writes whose token is lower than the highest token the resource has atomically accepted. That protects you only when all of these hold:

- The protected resource compares the token and refuses lower ones. A service that merely logs the token does nothing.
- The check and the write are one atomic step. If the resource checks the token and writes in two steps, a stale write can pass the check, wait while a newer write applies, and then overwrite it.
- The highest accepted token is stored durably and is shared by every replica and write path, including retries and background jobs.

It still does not validate that the lease is active, and it does not order or de-duplicate requests that carry the same token. A holder's own retries or reordered writes need separate handling. If the new holder reads state and then writes, a stale write with an older token can land between its read and its write, so use a conditional write on a version as well when the new holder's logic depends on what it read.

A database can do the compare and the write in one statement, given an existing row whose `fence` column is never null:

```sql
UPDATE documents
SET body = :body, fence = :token
WHERE id = :id AND fence <= :token;
```

The comparison and the update are one statement on one row, so they cannot interleave with another writer's. Zero rows changed is ambiguous: the row may not exist, or its fence may be higher than yours. Check which before calling the writer stale.

Fencing does not extend to resources that cannot check. If the leader calls an external payment provider, the provider has no idea about your token, so a stale holder's charge is not blocked. The provider would have to accept your token or a conditional-write parameter. An idempotency key, as in [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/), collapses duplicate copies of the same request, but it does not reject a different request from a stale holder. Treat external side effects as unfenced unless the other system gives you a way to check.

## Cautions about lock services

Redis's own distributed-lock documentation says mutual exclusion holds only while the client finishes within the lock's validity time and clocks do not drift or shift, that its TTL uses wall-clock time, and that you should implement fencing tokens, since a lock should not be assumed to be held just because the process is alive.[^redis] Fencing also assumes nodes are unreliable but honest: a client that lies about its token is outside this model.[^fencing]

| Part | What it provides |
|---|---|
| Lease | Liveness: a failed holder's lock expires |
| Fencing token | A number ordering lock grants |
| Check at the resource | Writes lower than the highest accepted token are refused |
| Atomic check-and-write | No race between the check and the write |
| Durable highest token | The refusal survives restarts and covers every write path |

<details class="knowledge-check">
<summary>Your lock service issues increasing tokens, and clients send them to an object store that stores them as metadata without comparing. A paused client wakes up and writes. What happens?</summary>

The stale write succeeds. A token only protects the resource if the resource compares it and rejects lower values, atomically with the write. Here the store would need a conditional write, or a layer in front of it, that enforces the check.

</details>

**Takeaway:** an expired lease does not stop its old holder. A token that increases with every grant lets the protected resource refuse writes lower than the highest it has accepted, if it checks atomically with each write. That is narrower than "only the current holder writes".

## References

[^pauses]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 9, lease-checking loop and process pauses, printed pp. 367-368 (PDF pp. 391-392). A check followed by an action can be interrupted by a long pause; causes include garbage collection, virtual machine suspension, and stopped processes; expiry judged across machines depends on clocks.
[^fencing]: Kleppmann and Riccomini, DDIA 2nd ed., ch. 9, "Fencing off zombies and delayed requests," printed pp. 372-377 (PDF pp. 396-401). Leases and zombie holders; fencing tokens that increase on each grant and are checked by the resource, with ZooKeeper zxid and etcd revision plus lease ID as examples; conditional writes; fencing assumes honest but unreliable nodes, not Byzantine ones. The durable, shared highest-token requirement, the window before the new token is first accepted, the read-then-write caveat, and the zero-row ambiguity are this lesson's own deductions from the mechanism, not quotations from the source.
[^etcd]: etcd, ["etcd versus other key-value stores"](https://etcd.io/docs/v3.5/learning/why/), "Notes on the usage of lock and lease," v3.5 documentation, read as fetched. The lease TTL is physical time measured by server and client clocks; the lease alone does not guarantee mutual exclusion; revision and lease ID conditions in Put or Txn; protected resources outside etcd must provide their own version validation. Product behavior may change between versions.
[^redis]: Redis, ["Distributed Locks with Redis"](https://redis.io/docs/latest/develop/clients/patterns/distributed-locks/), read as fetched. Mutual exclusion holds only while the holder finishes within the validity time minus a drift allowance; TTL expiry uses the wall clock; the page says to implement fencing tokens and not to assume a lock is retained as long as its holder process is alive.
