---
title: "Idempotency"
description: "Build an idempotency key that really works: claim the key, fingerprint the request, and commit the effect and result together, then see where overlap, external effects, retention, and fresh keys still bite."
readingTime: "9 min"
---

Idempotency is easy to say and easy to implement wrongly. The property is about the *effect*, so a mechanism that only remembers keys does not give it. Three things have to be bound together: the **claim** on the key, a **fingerprint** of what the key was used for, and the **effect and result** that the first attempt produced.

## What the key must bind

A retry exists because the client does not know whether the first attempt happened. The request may have been lost, the server may have crashed halfway, or only the response may have been lost.[^deep-idempotency-ddia] The server's job is to make all three cases end in the same state as one clean execution. That means three duties:

- **Claim atomically.** Exactly one concurrent request wins the key. A "look it up, then insert" check has a gap that two requests can both pass.
- **Fingerprint the payload.** The key names one intent. The same key with a different payload is a client bug and must be rejected, not replayed.[^deep-idempotency-stripe]
- **Commit the effect and the stored result with the claim.** If the claim commits and the effect does not, the retry replays a result that never happened. If the effect commits and the claim does not, the retry repeats it.

## Replaying the failure cases

[idempotency.py](/examples/terms/idempotency.py) uses Python's built-in `sqlite3` with in-memory databases. It runs SQLite, not PostgreSQL: where SQLite tells an overlapping connection that the table is locked, PostgreSQL would make the second transaction wait. The "provider" is a stub. The core is one function; the excerpt omits the `BEGIN IMMEDIATE` and its error handling.

```python
    claimed = db.execute(
        "INSERT INTO idem(key, fingerprint, response) VALUES (?, ?, '') ON CONFLICT(key) DO NOTHING", (key, fp)
    ).rowcount
    if not claimed:
        stored_fp, response = db.execute("SELECT fingerprint, response FROM idem WHERE key = ?", (key,)).fetchone()
        db.execute("COMMIT")
        return (200, response) if stored_fp == fp else (422, "key reused with a different payload")
    db.execute("INSERT INTO ledger(amount) VALUES (?)", (payload["amount"],))
```

```text
separate key step, crash between: ledger rows = 2
atomic, crash before commit then retry: (201, 'charged 50') | rows = 1
atomic, second retry: (200, 'charged 50') | rows = 1
overlapping retry: (409, 'a request is in progress (SQLite lock; it does not say which key)')
same key, different payload: (422, 'key reused with a different payload')
unrelated BEGIN error propagated: cannot start a transaction within a transaction
provider honors keys=False: provider charges = 2, ledger rows = 1
provider honors keys=True : provider charges = 1, ledger rows = 1
after pruning and a fresh key for the same intent: ledger rows = 3
```

The first line is the failure the design avoids. The effect committed on its own and the key was recorded as a second step, so a crash between them let the retry find no key and apply the effect again. In the second, claim, effect, and result commit together, so a crash before the commit rolls all three back, the retry does the work once, and later retries replay the stored result.

<figure class="lesson-figure">
  <a href="/images/terms/idempotency.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/idempotency.svg" width="960" height="440" loading="lazy" alt="A client request enters one transaction that claims the key with a payload fingerprint, applies the effect, and stores the result. Repeat requests with the same key find an in-flight claim, a committed result to replay, a payload mismatch to reject, or a pruned key that looks new. An external provider sits outside the transaction." /></a>
  <figcaption>Everything inside the shaded box commits or rolls back as one. The provider and the retention window sit outside it.</figcaption>
</figure>

## Overlap, and what a retry sees

The overlap case is the one that is easiest to get wrong. A retry can arrive while the first request is still running, and the stored result does not exist yet. In SQLite the second connection's `BEGIN IMMEDIATE` fails with a busy or locked error. The program converts only those error codes into a 409 and re-raises anything else; the program checks this by calling the handler on a connection with a transaction already open. That lock covers the database, so the 409 does not prove that this particular key is in flight, and a real handler would look up the key, not infer it from a lock. In PostgreSQL, an `INSERT ... ON CONFLICT DO NOTHING` waits for the in-flight transaction and then skips the row if it committed; the documentation warns that in Read Committed this skip can follow the outcome of a transaction whose effects the insert's own snapshot cannot see.[^deep-idempotency-pg-insert] [^deep-idempotency-pg-iso] So the lookup of the stored result must be a **separate statement after the insert**, because in Read Committed each statement starts with a fresh snapshot and sees the now-committed row. Doing both in one statement can leave the lookup blind to it, and the PostgreSQL documentation notes that sub-statements of a `WITH` share one snapshot.[^deep-idempotency-pg-with] At stricter isolation levels, design and test the path separately, since a serialization failure to retry is another possible outcome.

## What the transaction cannot cover

- **External effects.** The two provider lines show a crash after calling a provider but before the local commit. The local transaction rolls back and the retry calls the provider again. Only a provider that honors the same key collapses them. The local table cannot make someone else's side effect atomic.
- **Retention.** A key protects only while its record exists. After pruning, the same key is a new request. Keep keys at least as long as clients may retry. Stripe documents that keys may be removed once they are at least 24 hours old, so a provider's key also has a retention horizon you must retry within.[^deep-idempotency-stripe] In a real handler, scope the key to the authenticated tenant and operation, so one caller's key can never collide with or replay another's.
- **Fresh keys and unknown outcomes.** If a client times out and invents a new key, the server cannot know it is the same intent. The last line, with 3 rows for one intended payment, shows this. Clients must reuse the key for a retry and look up the outcome of a request whose result is unknown.
- **No exactly-once product.** Delivery is at-least-once, and the effect becomes once through this key-and-result design. A queue or framework that claims otherwise covers only its own storage.[^deep-idempotency-ddia]

Related reading: [idempotent consumers](/system/learn/idempotent-consumers/), [errors and retry contracts](/system/learn/errors-and-retry-contracts/), and the worked case in [Stripe idempotency](/system/learn/case-stripe-idempotency/).

<details class="knowledge-check">
<summary>A handler first charges a card with an external provider, then inserts the idempotency key and the order in one local transaction. The process crashes after the charge. What happens on retry, and what are two fixes?</summary>

The local transaction never committed, so the retry finds no key and charges the card again unless the provider deduplicates. One fix is to send the same idempotency key to the provider, within its retention horizon, so its dedup absorbs the repeat. The other is to record a durable intent with a stable operation reference before calling the provider, and to resolve unknown outcomes through a provider contract that returns an authoritative result for that reference. A query that finds nothing is not enough by itself: it can race an original charge that is still in flight. Without such a contract, keep the outcome unknown for manual review and do not resend automatically. A local database transaction cannot cover the remote charge.

</details>

## Takeaway

An idempotency key works only if one atomic step claims it, ties it to a payload fingerprint, and commits it with the effect and result. Plan for the overlapping retry, give external effects their own key, keep keys as long as retries can arrive, and tell clients to reuse the key for a retry.

## References

[^deep-idempotency-ddia]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (2026), ch. 9, "Unreliable Networks" (printed pp. 348–349, PDF pp. 372–373) and ch. 12, "Idempotence" (printed pp. 527–528, PDF pp. 551–552). Supports that a request and its response can be lost independently, so a caller cannot tell what happened, and that exactly-once inside one framework does not cover external effects, which need idempotence or atomic commit.
[^deep-idempotency-stripe]: Stripe API reference, ["Idempotent requests"](https://docs.stripe.com/api/idempotent_requests). Supports saving the first result per key, comparing parameters and rejecting a mismatch, and removing keys at least 24 hours old. Product documentation for one provider, undated, and it may change.
[^deep-idempotency-pg-insert]: PostgreSQL documentation, [INSERT](https://www.postgresql.org/docs/current/sql-insert.html), "ON CONFLICT Clause." `ON CONFLICT DO NOTHING` avoids inserting a conflicting row. This page ran SQLite, not PostgreSQL, so the PostgreSQL waiting behavior is from the documentation and prior lesson testing, not from this program.
[^deep-idempotency-pg-iso]: PostgreSQL documentation, ["13.2. Transaction Isolation"](https://www.postgresql.org/docs/current/transaction-iso.html), Read Committed. A `SELECT` sees only data committed before the query began, two successive commands in one transaction can see different data, and an `INSERT` with `ON CONFLICT DO NOTHING` may not proceed because of another transaction whose effects are not visible to the INSERT snapshot (Read Committed only).
[^deep-idempotency-pg-with]: PostgreSQL documentation, [WITH Queries](https://www.postgresql.org/docs/17/queries-with.html), "Data-Modifying Statements in WITH." Sub-statements execute concurrently on the same snapshot and cannot see one another's table changes. Carried over from the course's idempotent-consumers lesson; not re-fetched for this page.
