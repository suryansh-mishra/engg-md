---
title: "Design a product catalog"
subtitle: "Browse and search can run from copies that lag; the price and the stock you commit to must come from the authoritative database at the moment of the order."
description: "A bounded product catalog design: one authoritative store, derived search and cache copies with stated staleness, and an order boundary that re-checks price version and takes stock with a conditional update."
readingTime: "10 min"
---

A catalog is read far more than it is written, so it is tempting to serve everything from a search index or a cache. That is correct for browsing and wrong for ordering. The design question is where the line sits, and what happens to a customer who crosses it holding a stale page.

## Scope, invariants, and access patterns

Assume a retailer with a modest catalog. The numbers below are illustrative: tens of thousands of products, each with a few variants (SKUs), and page views outnumbering orders by two or more orders of magnitude.

Access patterns:

- **Product page** by product ID or slug.
- **Listing and search** by category, attribute, or text.
- **Merchandiser edit** of descriptions, prices, and availability.
- **Order** that buys some quantity of one or more SKUs.

Invariants:

1. A committed order line records the validated price version, price, and positive quantity of an active SKU, and the order's total is computed on the server from them.
2. Stock for a SKU never goes below zero, and a failed line leaves no partial order or partial stock change.
3. Search results and cached pages may be stale for a stated time. They are never the source for invariants 1 and 2.
4. If the derived copies are lost, they can be rebuilt from the authoritative store.

See [Requirements and invariants](/system/learn/requirements-and-invariants/) for writing these first. Invariant 3 is the key one: it makes staleness a design parameter instead of an accident.

## Minimal topology

Keep two kinds of components. The **system of record** holds each fact once and is correct when other copies disagree. **Derived data** is computed from it and can be recreated: caches, indexes, and denormalized views are the standard examples.[^ddia-record] Here:

- A relational database is the system of record: `products`, `skus(sku, status)`, `sku_prices(sku, price_minor, currency, version)`, `inventory(sku, on_hand)`, and `orders` with `order_lines`.
- A search index and a page cache are derived. A change in the database is published to them through an outbox or change stream, in order per product; see [Transactional outbox and CDC](/system/learn/transactional-outbox-and-cdc/) and [Search index synchronization](/system/learn/search-index-synchronization/).
- The order service talks only to the database.

Use integer minor units for money, as in `price_minor = 1500` for 15.00 in a two-decimal currency, and store the currency beside it. See [Keys, constraints, and invariants](/system/learn/keys-constraints-and-invariants/) for putting rules like `CHECK (on_hand >= 0)` where the database enforces them.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-core-product-catalog-order-boundary.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-core-product-catalog-order-boundary.svg" width="960" height="540" loading="lazy" alt="An authoritative database with price version 8 sends change events to derived copies that still show version 7. A shopper sees version 7 and sends a checkout back to the authoritative database. A box lists the order transaction: validate quantities and active SKUs, lock each price row and compare versions, take stock with conditional updates that each must change one row or roll back the whole order, and store price, quantity and a server-computed total on the order." />
  </a>
  <figcaption>Figure 1. Derived copies can lag behind the authoritative database. The order transaction locks and re-reads price and takes stock from the authority, so the lag shows up as a rejected order, not a wrong charge.</figcaption>
</figure>

## Keeping derived copies honest

Each derived document carries the version of the source row it came from. When an update arrives, the indexer applies it only if its version is newer than what the document holds, so a replayed or reordered event cannot move a document backward. Pick a freshness bound for each copy and monitor it: for example, "search reflects an edit within one minute, and the page cache has a 60-second time to live." Those figures are targets for the design, not claims about any particular product. A merchandiser who just edited a price should see the authoritative value on the edit screen, not the derived copy; see [Replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/) for the same read-your-writes problem.

If the index is corrupt or too far behind, rebuild it from the database and then resume the change stream; see [Replay and rebuild](/system/learn/replay-and-rebuild/). That is possible only because the index is not an authority.

## The order boundary

A page can say "in stock" and "15.00", but the order is where those words become commitments. The request carries an `intent_key` the client generated for this checkout, and a list of lines: SKU, quantity, and the price version the customer saw. The server does the following in one database transaction.

**0. Validate before touching data.** Quantities must be positive integers; reject zero, negative, and fractional values, and enforce it with `CHECK (quantity > 0)` on the order line. Merge duplicate SKUs into one line, then sort lines by SKU so every order locks rows in the same sequence; inconsistent lock order is how two multi-SKU orders deadlock.[^pg-lock] A SKU that does not exist or is not `active` (for example `discontinued`) rejects the whole order. Nothing here is a check the search index performed; the database rows decide eligibility.

**1. Claim the intent.**

```sql
INSERT INTO orders (intent_key, fingerprint, status)
VALUES (:key, :fp, 'pending_payment')
ON CONFLICT (intent_key) DO NOTHING
RETURNING order_id;
```

If nothing comes back, this checkout already ran. Read the stored order: the same fingerprint (a hash of the normalized lines) returns the stored result, and a different one is rejected. The order row and the stock updates below commit in the same transaction, so a lost reply followed by a retry finds either the finished order or nothing; it cannot find an order whose stock was not taken, or stock taken without an order.

**2. Lock and check price, one line at a time, in SKU order.**

```sql
SELECT p.price_minor, p.currency, p.version, s.status
  FROM skus s JOIN sku_prices p USING (sku)
 WHERE s.sku = :sku
   FOR SHARE OF s, p;
```

A transaction is not a lock on the price. In Read Committed mode a plain `SELECT` can read version 7 and a merchandiser's update to version 8 can commit before the order does, with nothing to stop it. `FOR SHARE` holds a row lock until the transaction ends, and a concurrent `UPDATE` of that row waits for it.[^pg-lock] The price is therefore the same current version from the moment the lock is acquired until the order commits; that acquisition is the point where the price check is serialized, and an edit that arrives later is ordered after the order. That is a statement about the order's own commit, not about what the customer sees afterward.

If the version differs from the one the customer saw, or the SKU is not active, **roll back the whole transaction** and answer `409` with the current prices, or `422` for an ineligible SKU. Silently charging the new price surprises the customer, and silently honoring the old price turns a cache into a pricing authority. A business may deliberately choose to honor a quoted price for a stated window. If so, record that quote as a database fact with its own expiry, not as whatever the cache happened to hold.

**3. Take stock with a conditional update.**

```sql
UPDATE inventory
   SET on_hand = on_hand - :q
 WHERE sku = :sku AND on_hand >= :q;
```

The line proceeds only if exactly one row changed. If any line changes zero rows, roll back the whole transaction, including the earlier lines' decrements; a partial order is not an order. This is one statement doing the check and the write, not a read followed by a write. In PostgreSQL's default Read Committed mode, an updater that finds the row already changed by a concurrent transaction waits, then re-evaluates the `WHERE` clause against the new version of the row, so two orders for the last unit cannot both succeed.[^pg-rc] Add `CHECK (on_hand >= 0)` as a backstop. A check constraint that looks only at its own row is supported; one that reads other rows is not, so cross-row rules need other tools.[^pg-check] The hotel-reservation design in *System Design Interview – Volume 2* uses the same ideas: a database constraint on remaining inventory, and the database as the final authority behind any cache.[^xu2-hotel]

**4. Snapshot the lines and the total.** Store `price_minor`, `currency`, `quantity`, and the price version on each line, and compute `total_minor` on the server from those locked values, per currency; refuse a mixed-currency order or split it. Commit. The catalog's current price changes later; the order's does not.

The accepted order is `pending_payment`. The catalog has not charged anyone. The payment flow takes `total_minor` and the currency from the order row, never from the browser, and derives its operation key from the order, as in [Design a payment system](/system/learn/design-a-payment-system/). If payment fails or is abandoned, the stock needs a defined release path, such as a compensating update on a payment failure or a timeout; see [Sagas and compensation](/system/learn/sagas-and-compensation/).

Stock is a case where a single up-to-date value matters. Some businesses tolerate occasional overselling and apologize afterward, a legitimate policy when the cost is lower than the cost of coordination, but it is a policy to choose on purpose.[^ddia-stock]

## Worked trace, including failures

1. A merchandiser lowers a SKU from 20.00 to 15.00. The transaction updates `sku_prices` to version 8 and writes an outbox row. It commits.
2. The change stream is slow for a moment. The page cache still holds version 7 with 20.00, and search shows 20.00.
3. A shopper views the cached page, adds two units, and checks out with `intent_key = c-91` and `price_version = 7`.
4. The order transaction claims `c-91`, locks the price row, reads version 8, rolls back, and returns `409` with 15.00. Nothing was claimed or decremented. The client shows the new price. The shopper confirms and resubmits with version 8, the same intent.
5. The price matches. The conditional stock update changes one row and the order commits with `price_minor = 1500` per unit and `total_minor = 3000`. The reply is lost; the client retries with `c-91`, the insert conflicts, the fingerprint matches, and the stored order is returned. Stock was taken once.

Failure variants:

- **Indexer is down.** Search shows old prices and may list a discontinued product. Opening the product page or placing the order reads the database, and the status check rejects the discontinued SKU. Alert on the lag, then rebuild.
- **Last unit.** Two shoppers order it together. One conditional update changes a row; the other changes zero rows, rolls back, and gets "out of stock," with no overselling.
- **Second line fails.** An order for SKU A and SKU B decrements A, finds B out of stock, and rolls back both; A's stock is unchanged.
- **Price went up.** The shopper saw 15.00 and the authority says 20.00. Reject and show 20.00, unless you have a recorded quote.

## Alternatives and tradeoffs

- **Put price and stock into the search document and filter on them.** Faster listings, but the document is now a place where staleness shows up as wrong filter results. Acceptable for "show only in-stock items" as a hint; never for the order check.
- **Query the database for every page view.** Always fresh, but it spends the database's capacity on reads that a cache could serve. See [Cache layers and cache keys](/system/learn/cache-layers-and-cache-keys/) and [Choose a data store](/system/learn/choose-a-data-store/) for when a separate store is warranted.
- **Reserve stock in the cart.** Fewer failed checkouts, but you now need expiry and release rules; that is the hold design in [Design a ticket booking system](/system/learn/design-a-ticket-booking-system/).

<details class="knowledge-check">
<summary>A cached page shows 20.00, the database says 15.00, and the shopper clicks "Buy." Which value is charged, and what carries the shopper's intent to the order service?</summary>

The database's value governs. The request carries the price version the shopper saw; the order transaction locks the price row, compares versions, and, on a mismatch, rolls back and rejects with the current price instead of charging either figure silently. The page cache is only ever a display copy.

</details>

**Takeaway:** keep one authoritative copy of price and stock, treat search and caches as rebuildable copies with a stated staleness, and make the order transaction lock and re-read price, take stock with conditional updates, and roll back the whole order if any line fails.

## References

[^ddia-record]: Martin Kleppmann and Chris Riccomini, *Designing Data-Intensive Applications*, 2nd ed. (O'Reilly, 2026), ch. 1, "Systems of Record and Derived Data," printed pp. 10–11 (PDF pp. 34–35; PDF = printed + 24). Defines the system of record as the authority and caches, indexes, and materialized views as derived data that can be recreated.
[^pg-rc]: PostgreSQL documentation, ["Transaction Isolation,"](https://www.postgresql.org/docs/current/transaction-iso.html) section 13.2.1, "Read Committed Isolation Level," retrieved 2026-10-23. A concurrent updater waits for the first transaction, then re-evaluates the `WHERE` clause against the updated row version.
[^pg-check]: PostgreSQL documentation, ["Constraints,"](https://www.postgresql.org/docs/current/ddl-constraints.html) section 5.5.1, "Check Constraints," retrieved 2026-10-23. The note states that `CHECK` constraints referencing table data other than the new or updated row are not supported, and suggests `UNIQUE`, `EXCLUDE`, or `FOREIGN KEY` for cross-row rules.
[^xu2-hotel]: Alex Xu and Sahn Lam, *System Design Interview – An Insider's Guide (Volume 2)*, ByteByteGo, 2022, ch. 7, "Hotel Reservation System," the `CHECK` constraint on inventory and the Redis cache backed by the database as source of truth, printed pp. 214–215 and 217–218 (PDF pp. 218–219 and 221–222 in the scanned file; offset 4 in this chapter, verified against the page numbers). It is an interview-style design, not evidence of a particular production system.
[^pg-lock]: PostgreSQL documentation, ["Explicit Locking,"](https://www.postgresql.org/docs/current/explicit-locking.html) section 13.3.2 (row-level locks: `FOR SHARE` blocks concurrent `UPDATE`, `DELETE`, and `FOR UPDATE` on the row until the transaction ends) and 13.3.4 (deadlocks; acquiring locks in a consistent order avoids them), retrieved 2026-10-23.
[^ddia-stock]: Kleppmann and Riccomini, *Designing Data-Intensive Applications*, 2nd ed., ch. 10, "Constraints and uniqueness guarantees," printed pp. 409–410 (PDF pp. 433–434). Notes that constraints such as stock levels and seat bookings need a single up-to-date value, and that loosely enforced constraints such as overbooking can be a business choice.
