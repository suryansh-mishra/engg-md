---
title: "Design a URL shortener"
subtitle: "A short link is a row whose slug is claimed by a unique constraint, then served through a cache that can be stale for a stated time."
description: "A bounded URL shortener design: claiming a slug with a unique-constraint insert and retry, why encoding or hashing is not uniqueness, why an unguessable slug is not authorization, and what a redirect status, a cache, and a delete can and cannot promise."
readingTime: "11 min"
---

A URL shortener looks like a hash function and a table. The hard parts are smaller and more specific: who decides that two creates did not pick the same slug, what a cached redirect does after you delete the link, and what a slug is not.

## Scope and invariants

Assume, for this lesson, a service where signed-in users create links and anyone with a link can follow it. The numbers are illustrative, not measurements from a real service: a few hundred creates per second at peak, redirects roughly ten to a hundred times more frequent than creates, and 7-character slugs.[^xu1-url]

The invariants we want to protect:

1. A slug maps to at most one target at any moment.
2. A disabled link stops redirecting within a bound we can state: the entry lifetime `T`, plus the clock skew between servers and the time a request is already in flight.
3. A slug is never handed to a different owner after it has been used, so an old printed link cannot silently point somewhere new.
4. Creating a link never needs a guess about uniqueness. The database decides.

Two access patterns drive the design: `create(owner, target)` and `resolve(slug)`. Redirects dominate, so the redirect path should be a cache lookup with a database fallback. See [Requirements and invariants](/system/learn/requirements-and-invariants/) for how to write these down before choosing components.

## Minimal topology

Stateless web servers, one relational database that holds the `links` table, and a cache keyed by slug. The database is the authority. The cache is a derived copy that can be dropped and refilled; see [Cache-aside and write patterns](/system/learn/cache-aside-and-write-patterns/).

```sql
CREATE TABLE links (
  slug       text PRIMARY KEY,
  target_url text NOT NULL,
  owner_id   bigint NOT NULL,
  status     text NOT NULL DEFAULT 'active',  -- 'active' or 'disabled'
  created_at timestamptz NOT NULL DEFAULT now()
);
```

`PRIMARY KEY` creates a unique index on `slug`. That index is the only component that can say two inserts conflict, because it is the one place every insert has to pass through.[^pg-unique] Keep the column's comparison case-sensitive: base 62 uses both cases, and a case-insensitive collation would make `aB` and `Ab` the same slug.

## Claiming a slug

Generate a random 7-character base-62 slug and insert it, asking the database to report a conflict instead of raising an error:

```sql
INSERT INTO links (slug, target_url, owner_id)
VALUES ($1, $2, $3)
ON CONFLICT (slug) DO NOTHING
RETURNING slug;
```

If a row comes back, the slug is yours. If nothing comes back, someone else holds it: generate another slug and try again, with a small cap on attempts. PostgreSQL's documentation describes `ON CONFLICT DO NOTHING` as skipping the row when the conflicting arbiter index is violated, including by another transaction whose effects the statement cannot yet see.[^pg-insert]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-core-url-shortener-slug-claim.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-core-url-shortener-slug-claim.svg" width="960" height="540" loading="lazy" alt="Sequence between creator A, creator B, and a links table with a unique index. Both creators insert the same slug; the table admits one row and reports zero rows for the other; the second creator retries with a new slug and succeeds. A box describes the redirect with a no-store header and cache entries whose valid-until time is set from when the database was read." />
  </a>
  <figcaption>Figure 1. Two creates pick the same random slug. The unique index admits one; the other retries with a new slug. The box below states the redirect and disable boundary.</figcaption>
</figure>

The thing to notice is what the random generator does and does not do. With 62^7, about 3.5 trillion possible slugs, a random pick is unlikely to land on a used one. After a billion links, roughly 0.03% of first attempts would collide, so the retry path is cold but real. A generator can make a collision rare. It cannot make one impossible, and a check that reads first ("is this slug free?") and inserts second has a gap in which another creator can insert the same slug. The insert itself must be the check. The same argument applies to ordinary username claims: a uniqueness constraint is the simple, reliable fix, where a read-then-write check can fail under concurrent transactions.[^ddia-unique]

### Hash or ID encoding is not uniqueness

The reference design in *System Design Interview* offers two approaches: hash the long URL and keep the first 7 characters, resolving collisions by checking the database and appending a string; or convert a unique numeric ID to base 62.[^xu1-url] These get uniqueness from different places, and it is worth being precise about which.

- **Truncated hash.** Two different URLs can share a prefix, so the hash proves nothing. The collision check is the mechanism, and a database check without a unique constraint has the read-then-insert gap above. Hashing also makes the same long URL produce the same slug, which is a feature only if you want one link per URL.
- **Base-62 of an ID.** Encoding is just a change of representation: distinct integers give distinct strings. The uniqueness is inherited from whatever issued the integers, such as a database sequence. That removes the retry loop, but sequential IDs make slugs enumerable. See [Distributed identifiers](/system/learn/distributed-identifiers/) for what a unique ID source needs.

Whichever you choose, keep the unique constraint. It turns a bug in the generator into an error you can see instead of a link that silently points at the wrong place.

User-chosen custom aliases use the same insert but a different reply: a conflict is a `409` shown to the user, not a retry.

## Resolving, caching, and deleting

`resolve(slug)` checks the cache, reads the database on a miss, fills the cache, and answers with a redirect. The reference design describes the same cache-then-database read path.[^xu1-url]

The redirect status is a product decision with a technical consequence. RFC 9110 describes `301` and `308` as heuristically cacheable, while `302` and `307` say the redirect might change and the client should keep using the original URL.[^rfc9110] That is a hint, not a prohibition: a `302` that carries an explicit freshness lifetime such as `Cache-Control: max-age` can be stored by a cache, and the status code alone does not say otherwise.[^rfc9110] The book's design notes that a permanent redirect reduces server load while a temporary one keeps requests visiting the service, which is useful for analytics.[^xu1-url] Our choice: answer `302` and also send `Cache-Control: no-store`, which tells caches not to store the response or use it to satisfy other requests.[^rfc9110] Then disabling a link can take effect at the next request, at the cost of extra requests. A `301` that a browser stored would skip your server entirely, and you could not recall it. `no-store` is a directive that well-behaved caches follow; it cannot force a misbehaving client or proxy.

### Deleting

"Delete" has three layers, and each has its own clock:

1. **Database.** Set `status = 'disabled'` and keep the row. Keeping the row is how invariant 3 holds: the slug stays claimed, so it cannot be issued again.
2. **Cache.** Delete the cache key after the database commit, to make the common case fast. Deleting is not what carries the guarantee, because of a race: reader R reads the active row, stalls for hours, and only then writes it to the cache, after the disable and after the delete. If the entry is given a time to live of 60 seconds when it is *inserted*, that stale entry now lives for another 60 seconds from the late write, and the real bound is "60 seconds plus however long R stalled", which has no limit. The race is the one in [Freshness and invalidation](/system/learn/freshness-and-invalidation/).
3. **Clients.** Anything a browser or intermediary stored, including a `301`, outlives your control.

To get a bound you can state, make the entry's lifetime depend on when the database was read, not on when the cache was written:

1. Before reading the database, the reader notes its clock, `t0`.
2. It reads the row. If the link is active, it stores `{target, valid_until = t0 + T}` in the cache, for example `T = 60` seconds, and sets the cache's own expiry to the same instant for housekeeping.
3. Every redirect server checks `valid_until` against its own clock when it reads an entry. An entry past `valid_until` is treated as a miss, whatever the cache still holds.

R's stalled write now carries `valid_until = t0 + 60 s`, which is long past, so every reader ignores it and goes back to the database, which says `disabled`. In general, an entry written from a read that began before the disable commit at time `d` expires no later than `d + T`. A read that began after `d` sees `disabled`. This replaces a version check with an absolute deadline; a version-checked fill, described in the freshness lesson, is the alternative, and it needs a store that can compare or write conditionally. The bound assumes servers' clocks agree within a stated skew (add it to `T`) and excludes a request already past its own check when the disable commits, which is limited by your request timeout. If you cannot meet those assumptions, state the weaker promise: "stops within `T` plus the longest read-to-fill delay we allow, and plus skew".

So the honest guarantee is: after the disable commits, no new database read returns the link, cached entries stop being served within `T` plus skew, and `no-store` plus a temporary redirect means well-behaved clients ask again.

## A slug is not authorization

A random 7-character slug is hard to guess, but possession of the link is the only credential: links appear in chat logs, referrer headers, screenshots, and browser history. If the target is private, the shortener cannot protect it. Put authentication on the target, or issue an expiring signed token. Sequential-ID slugs are worse, because one valid link lets someone try its neighbours. Rate-limit failed lookups to slow enumeration; see [Design a rate limiter](/system/learn/design-a-rate-limiter/), and [Authentication and authorization](/system/learn/authentication-and-authorization/) for the access-control side.

## Worked trace, with a failure

1. Two users submit different targets at the same moment. Both web servers randomly pick `k3Fq9Zp` and run the insert.
2. The unique index admits one insert. The other gets zero rows back and picks `k3Fq9Zr`, then succeeds. Neither user sees an error.
3. User A's insert commits, but the response is lost. A's client retries and creates a second link with a different slug. Nothing is broken, because both slugs resolve to the same target, but you now have an orphan. If you need one link per create request, have the client send a request key and add a unique constraint on `(owner_id, request_key)`; see [Errors and retry contracts](/system/learn/errors-and-retry-contracts/).
4. Later the owner disables `k3Fq9Zp` at time `d`. The database update commits and the cache key is deleted. A server that read the active row at `t0 < d` and then stalled refills the cache, possibly hours later. Its entry says `valid_until = t0 + 60 s`, so any server that checks the entry after that time treats it as a miss. Redirects can work, from entries read before `d`, until at most `d + 60 s` plus skew. After that, the next read goes to the database, finds `disabled`, and answers `410` or `404`.

## Alternatives and tradeoffs

- **Counter plus encoding** removes retries and makes creates cheaper, at the cost of guessable slugs and a counter that becomes a scaling point.
- **Deduplicating by target** (the same long URL always returns the same short link) saves rows, but it means one owner's disable can affect another's link unless you scope it per owner.
- **Sharding by slug** spreads load for both reads and creates, and a unique constraint stays local to a shard because the slug is the shard key. See [Partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/). A viral slug is still a hot key, which the cache absorbs.

<details class="knowledge-check">
<summary>Your slug generator uses a 7-character truncated hash of the long URL, and a "does this slug exist?" query before each insert. Two creates collide. What goes wrong, and what is the fix?</summary>

Both creates can pass the existence check before either inserts, so both believe the slug is free. Without a unique constraint, both rows land and the slug resolves ambiguously; with one, the second insert fails. The fix is to make the insert itself the check: a primary key or unique index on the slug, `ON CONFLICT DO NOTHING` (or catching the violation), and a retry with a new slug.

</details>

**Takeaway:** a unique constraint, not an encoding, a hash, or a random generator, decides which create owns a slug. A cached redirect is stale for a time you can state only if its deadline comes from when the database was read, a browser-stored permanent redirect cannot be taken back, `302` alone does not forbid caching, and an unguessable slug is a convenience, not a permission check.

## References

[^xu1-url]: Alex Xu, *System Design Interview: An Insider's Guide*, 2nd ed., ch. 8, "Design A URL Shortener," user-supplied PDF pp. 119–131. This edition's PDF has no printed folios, so only PDF pages are cited. Used for: the 301 versus 302 tradeoff (PDF p. 122), the hash-with-collision-resolution and base-62-of-unique-ID approaches (PDF pp. 125–128), and the cache-then-database redirect flow (PDF p. 129). The book's request-rate and 7-character-length numbers are its own illustrative figures; the numbers in this lesson are also illustrative and are not data from any real service.
[^pg-insert]: PostgreSQL Global Development Group, ["INSERT,"](https://www.postgresql.org/docs/current/sql-insert.html) PostgreSQL documentation (current), `ON CONFLICT` clause, and ["Transaction Isolation,"](https://www.postgresql.org/docs/current/transaction-iso.html) section 13.2.1, retrieved 2026-10-23. `ON CONFLICT DO NOTHING` skips a row whose arbiter unique index is violated, including by a transaction whose effects are not yet visible to the statement's snapshot in Read Committed mode.
[^pg-unique]: PostgreSQL documentation, ["Constraints,"](https://www.postgresql.org/docs/current/ddl-constraints.html) sections 5.5.3 and 5.5.4, retrieved 2026-10-23. Adding a unique constraint or primary key automatically creates a unique B-tree index on the listed columns.
[^rfc9110]: R. Fielding, M. Nottingham, J. Reschke (eds.), ["RFC 9110: HTTP Semantics,"](https://www.rfc-editor.org/rfc/rfc9110) section 15.4, "Redirection 3xx," subsections 15.4.2 (301), 15.4.3 (302), 15.4.8 (307), and 15.4.9 (308), and ["RFC 9111: HTTP Caching,"](https://www.rfc-editor.org/rfc/rfc9111) sections 4.2.2 (heuristic freshness applies only to responses without explicit freshness whose status is heuristically cacheable) and 5.2.2.5 (`no-store`: a cache must not store the response or use it to satisfy other requests; not a reliable privacy mechanism), retrieved 2026-10-23. 301 and 308 are described as heuristically cacheable; 302 and 307 say the redirect might change and the client should keep using the original URI. The reading that a 302 with an explicit lifetime can be stored is this lesson's inference from RFC 9111's explicit-freshness rules.
[^ddia-unique]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 8, "Write Skew and Phantoms," the claiming-a-username example and constraint discussion, printed pp. 305–306 (PDF pp. 329–330; PDF = printed + 24). Supports using a uniqueness constraint rather than a read-then-write check under concurrency.
