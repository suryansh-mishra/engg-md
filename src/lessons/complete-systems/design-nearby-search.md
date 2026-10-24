---
title: "Design nearby search"
subtitle: "A spatial index proposes candidates and an exact distance test decides, so the index must never be allowed to hide a place that is truly in range."
description: "A bounded nearby-search design: PostGIS geography with an indexed ST_DWithin as the baseline, an optional H3 cell index that needs a conservative overlap cover or a fallback, explicit units and location freshness, accuracy bounds that add, atomic moves that avoid an ABA race, and polygon zones with one boundary rule."
readingTime: "13 min"
---

"Find things within 800 meters" sounds like one query. It is really two: a fast guess at which points might qualify, and an exact test that decides. An index only makes the first step cheap. If the guess misses a point, nothing later can recover it.

## Scope and invariants

Assume a service that returns up to 50 places or couriers within a radius of at most 5 km of a query point, nearest first. Places move rarely. Couriers report positions every few seconds. A second, smaller question is whether a point lies inside a delivery zone, a polygon. Routing time, matching, and claiming a courier are not covered here; [Design ride matching](/system/learn/design-ride-matching/) builds on this one.

Invariants:

1. **Units are explicit.** Radius is in meters. Positions are stored as WGS 84 longitude and latitude, and every distance is computed in meters.
2. **The candidate set is a superset by construction.** The query reads every place within the radius, under the supported geometry and model, or it falls back to a query that does.
3. **The final distance is exact within the chosen model.** That means a computation on the WGS 84 spheroid from the *reported* coordinates, not the physical truth about where anything is.
4. **Locations carry a server-observed age and a session order.** A courier is returned only if the server received its last report recently, and a report from an older reporting session or an older sequence never overwrites a newer one. This order is separate from a place's movement `gen`.
5. **The index never disagrees with the authoritative row in a way that hides a place.** A move is atomic, or the index is versioned and reconciled.
6. **Boundaries have one rule,** and measured uncertainty is reported rather than hidden.

| Access | Pattern | Cost driver |
|---|---|---|
| Query | index candidates, exact filter, sort, cut to 50 | candidates per query |
| Place update | rare; change one row (and any cell entries) | atomicity |
| Courier update | frequent; replace the latest position | freshness, ordering |

## Units and the coordinate system

In PostGIS, the `geometry` type measures distance in the units of its spatial reference system, so a distance of 800 on degrees-based coordinates is 800 degrees, not meters. The `geography` type measures in meters and by default on the spheroid; `use_spheroid = false` measures on a sphere and is faster.[^postgis-dwithin] The coordinate-order and degrees-versus-meters traps are in [Coordinates, distance, and nearby queries](/system/learn/coordinates-distance-and-nearby-queries/). The rule here is simple: store longitude and latitude, convert to `geography` for distance, and let a test fail if a radius arrives in any other unit. A straight-line distance is also not the distance a vehicle travels, so this lesson treats it as a way to find nearby candidates, not as an arrival time.

## The baseline: one table, one index

An authoritative `places` table holds `id`, `location geography(Point, 4326)`, `accuracy_m`, `located_at`, `status`, and a GiST index on `location`. The query is `ST_DWithin(location, query_point, radius_m)`, sorted by `ST_Distance` and cut to 50. `ST_DWithin` includes an index-using bounding-box comparison followed by the exact distance test, so the database does both the candidate step and the exact step, in one transaction with the data.[^postgis-dwithin] There is no cover to size, no second table to keep consistent, and no way for a derived index to hide a place. See [Spatial indexes and bounding boxes](/system/learn/spatial-indexes-and-bounding-boxes/) for what the index does.

A latest-location table for couriers, perhaps in a cache, holds `(courier_id, location, accuracy_m, sampled_at, received_at, epoch, seq)` and is replaced on each report; history belongs in a separate store. Xu's nearby-friends design keeps a location cache with expiry and stores history separately for the same reason.[^xu2]

Everything below is about the cases where this baseline is not enough, and what a second index must prove to be allowed in front of it.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-connected-nearby-cover-and-exact-filter.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-connected-nearby-cover-and-exact-filter.svg" width="960" height="540" loading="lazy" alt="Left: a query point near the shared edge of two hexagonal cells, a circle of radius R around it, and a polygon that contains the circle. Cells overlapping the polygon are shaded and are read; a cell that does not overlap it is not read. A place inside the circle in the neighbor cell is kept, and places outside it are removed. Right: the pipeline of conservative cover, read candidates, re-read rows, exact distance filter, sort." />
  </a>
  <figcaption>Figure 1. The cover is built from cells that overlap a polygon containing the circle, so no needed cell is skipped. The exact filter removes candidates outside the circle but cannot add one the cover missed.</figcaption>
</figure>

## When a second index is allowed: the cover contract

Reach for an H3 cell index when you need cell-keyed access (a cache or shard keyed by cell) or when you have measured the spatial index as the bottleneck. Then the cell index is only allowed in front of PostGIS if it keeps invariant 2: it returns a **superset** of the places within the radius, for every query it accepts.

Two covers look right and are not:

- **Centroid fill.** `polygonToCells` decides containment by cell centers.[^h3-regions] A cover built that way can omit a cell that the circle overlaps but whose center is outside it.
- **The query cell plus `k` rings.** `gridDisk(k)` counts grid hops, not meters. There are exactly 12 pentagons at every resolution and cell areas vary with position,[^h3-indexing] and no hop count turns into a proven distance in general. In a test at resolution 9, radii of 300 to 1,500 m, and 18,000 random in-radius points, a fixed `k = 1` missed 43% of them, simply because the radius outgrew one ring.[^own] A bigger `k` fixes that case but not the proof: the minimum spacing between neighboring cell centers plus one step is a heuristic, and passing a test on real data shows the absence of failures you sampled, not coverage. Do not ship a formula for `k`.

What can carry a contract is a cover with overlap semantics. H3's experimental region function supports a mode in which a cell is included if it overlaps the shape at any point.[^h3-regions] The recipe: approximate the circle by a polygon that *contains* it, such as a regular polygon with enough sides whose edges stay outside the circle, and take every cell that overlaps that polygon. The contract is then stated for the supported case, which you must write down: the geometry (a circle of radius at most the maximum, away from the poles and the antimeridian), the model (how your binding treats polygon edges, which you should verify), and a bound on the cover size. A query outside the supported case, or one whose cover would be too large, **falls back to the PostGIS query**. The function is labeled experimental, so pin the H3 version and keep the regression test. In my sampled check with H3 4.5.0, a circumscribed 48-gon at resolution 9 missed none of the 18,000 sampled points and used at most 128 cells for the radii tested.[^own] That is a regression test, not a proof.

If a cell holds too many points in a dense city, use a finer resolution there. Geographic containment of children inside a parent is approximate in H3, so do not prune with a coarse parent and assume the children lie wholly inside it.[^h3-indexing] The geohash discussion in Xu's proximity chapter makes a related point: points can be close in space yet in different cells, so neighbors must be fetched.[^xu2] See [Geohash, H3, and S2](/system/learn/geohash-h3-and-s2/) for the grid trade-offs.

## The exact filter and freshness

Candidates are a superset. For each candidate, re-read the authoritative row and apply, in this order:

1. `status` is active and the position is fresh (below).
2. Distance from the query point, computed as geography in meters, is at most the radius. `ST_DWithin` includes an index-friendly bounding-box test and then the exact distance test.[^postgis-dwithin]
3. Sort by that distance and cut to 50.

"Exact" here means exact in the model: the WGS 84 spheroid computation on the coordinates the device reported. It says nothing about where the phone physically was.

**Freshness is what the server observed.** A courier last heard from 14 minutes ago is a stale record, not a nearby courier. Xu's maps design batches client location updates, recording every second but sending every 15 seconds, which saves traffic and delays freshness; a maximum age must allow for that delay.[^xu2] Store `sampled_at` from the device and `received_at` from the server, and base the freshness test on `received_at`: "the server learned this position within the last N seconds." That is a claim about the server's observation, not about when the position was physically measured. A device clock that is wrong can make an old sample arrive with a current `sampled_at`, and nothing on the server can detect that from the timestamp alone, so no physical-age guarantee follows from an untrusted clock. Use `sampled_at` only as a refinement, `age = now - min(sampled_at, received_at)`, so a clock set in the future cannot prolong the record's life. Reject, or store with an `age_uncertain` flag that excludes the courier from queries, any report whose `sampled_at` is further ahead of `received_at` than a small skew tolerance, or older than the maximum age when it arrives.

**Order across restarts.** A bare per-device `seq` fails in two ways. When the app restarts, `seq` begins again at 1, and a rule such as `WHERE seq < $new` then rejects every new report until the counter passes the old value. Accepting the reset instead lets a delayed message from the old session overwrite the current one. So the server owns a reporting-session epoch: when a device authenticates or starts reporting, the server increments `epoch` in `courier_sessions` and returns it, and the client never picks it. A report carries `(epoch, seq)` and is applied only if its `epoch` equals the courier's current server-held epoch and its `seq` is greater than the stored `seq` for that epoch; the first report of a new epoch replaces the stored row whatever the old `seq` was. Reports from an older epoch are rejected, and so is an epoch larger than the server issued. This `(epoch, seq)` order is about one courier's reports. It is unrelated to a place's movement `gen` in the next section.

## Moving a place: the ABA race

In the baseline, a move is one `UPDATE` of one row, and there is nothing else to get out of step. With a second index, a move touches two things, and the order of operations matters in two ways.

A tempting order is *insert the new index entry, update the authoritative row, delete the old entry*. Without serialization it fails when moves overlap. Place `W` is in cell `A`. Move 1 (A to B) inserts B, updates the row, and pauses before deleting A. Move 2 (B to A) inserts A (already there), updates the row, deletes B, and finishes. Move 1 now resumes and deletes A. The authoritative row says `A`; the index has no entry for `W` at all. I ran exactly this interleaving on PostgreSQL 16, and the index ended empty.[^own] No later filter can fix it, because the place is never a candidate.

There are two honest fixes, depending on where the index lives.

- **Same database.** Do both changes in one transaction that first locks the place row (`SELECT ... FOR UPDATE`), bumps a `gen` column, deletes the old entry, and inserts the new. The second move waits for the first. In the test, move 2 blocked until move 1 committed and the final state was consistent. A crash in the middle rolls back the whole transaction, with no extra row left over to filter.
- **Another system.** A cross-system update is not one transaction, and guarding only the delete is not enough. Take the interleaving: M1 moves `W` from A to B (`gen` 2) and delays its write of B; M2 moves B to C (`gen` 3) and delays its delete of B; M3 moves C to B (`gen` 4) and writes the current B entry. Now M1's late upsert overwrites B with its `gen` 2 content, and M2's delete of B "up to `gen` 3" removes the entry that is current. The fix is to make entry identity immutable. Allocate `gen` under the place row lock in the authoritative database, never reuse it, and key each entry by `(place_id, gen)` with the cell inside it. A move writes a new `(place, gen)` entry and deletes only entries of that place with a *lower* `gen`. A late write of `(W, 2)` then lands beside `(W, 4)` and cannot overwrite it, and M2's delete of `gen` below 3 cannot touch `(W, 4)`. Queries treat an entry as live only if its `gen` equals the place's current `gen` in the authoritative row, which the exact filter reads anyway, so a stranded old entry is dropped on read and cleaned up later. The alternative is an atomic monotonic upsert, stored only if the incoming `gen` is higher, paired with deletes that also name a `gen`; it needs the same never-reused `gen` and also needs a tombstone, or a late lower-`gen` upsert can reappear after its delete. Reconciliation rebuilds entries from `places` and removes extras, but it is a repair loop and not what makes these writes safe. Until the projection is applied, a query through it can miss a new location, or still return the old one that the exact filter then removes. If a user must find a place immediately after moving it, query PostGIS, or let reads of recently moved places go to the authoritative table.

## GPS uncertainty

A phone's reported position has an accuracy figure `a`. The simplest honest design defines the query on the *reported* coordinates, computes exact distances from them, and returns the accuracy beside each result so the client can say "about." Do not rank by false precision.

If you want a **guarantee** about true positions, the arithmetic is strict. Only with hard bounds `a_q` on the query's error and `a_p` on the place's error can you say that a place within `R` of the true positions is within `R + a_q + a_p` of the reported ones. The bounds add; taking the larger of the two is wrong. And the candidate cover must widen by the same amount, because widening only the final filter cannot recover places the cover never read. Many platforms report accuracy as a confidence estimate, not a guaranteed bound, so check what yours means before promising anything. H3's documentation notes the related point that GPS precision can justify a coarser resolution than the finest cell.[^h3-indexing]

## Polygons and the boundary rule

For delivery zones, PostGIS with a GiST index on the polygon column is the baseline: a bounding-box candidate search followed by an exact test. If you add H3 to find candidate zones, a centroid fill is not a safe cover: `polygonToCells` decides containment by cell centers,[^h3-regions] so a thin zone along a cell edge can contain no cell center at all. In an H3 4.5.0 test at resolution 9, a 10 m by 100 m strip centered on the midpoint of a cell edge produced no cells under center containment and two cells under overlap containment.[^own] Use an overlap cover, or the PostGIS index, and never expand an empty set by one ring, which stays empty.

The final answer comes from an exact test, and the boundary rule must be chosen. In PostGIS, `ST_Covers` is true when no point of B lies outside A, so a point on the polygon edge counts as covered; `ST_Contains` requires an interior point in common, and says a polygon does not contain a point lying wholly in its boundary.[^postgis-covers] Choose "edge counts as inside" and use `ST_Covers` everywhere, including tests. A GPS fix is a point with uncertainty, so where its uncertainty circle crosses the edge, return "borderline" instead of a confident yes. See [Geofencing and point in polygon](/system/learn/geofencing-and-point-in-polygon/).

## Worked trace, with a failure

Query point `Q`, radius 500 m, accuracy 30 m, falls in cell `A` close to its edge with cell `B`.

| Step | What happens | Result |
|---|---|---|
| 1 | Cover: a polygon containing the 500 m circle, cells overlapping it at resolution 9 | `A`, `B`, and others read |
| 2 | Place `X` is in `B`, 300 m from `Q`; place `Y` is in `B`, 700 m away | both candidates |
| 3 | Courier `Z` is 200 m away. Its report arrives now with `sampled_at` one hour in the future; skew tolerance is 5 s | implausible skew: rejected (or stored `age_uncertain` and excluded), so `Z` is not a candidate. Even if accepted, age would count from `received_at`, never from the future time |
| 4 | Courier `C` restarts: the server issues epoch 7. A delayed report from epoch 6 (`seq` 43) arrives after the first epoch-7 report (`seq` 1); then a delayed epoch-7 report with `seq` 0 arrives | epoch 6 rejected as an old session; epoch 7 `seq` 1 applied, although 1 < 43; `seq` 0 not applied |
| 5 | Exact filter in meters: `X` stays, `Y` and `Z` are removed | one result, 300 m |
| 6 | Moves of place `W` overlap: M1 (A to B) inserted B and updated the row, then paused; M2 (B to A) finished, deleting B; M1 resumes and deletes A | row says `A`, index has no `W` |
| 7 | Queries near `W` return nothing for it until a reconciliation compares `places` with the entries | `W` unreachable for that window |
| 8 | With the fix, both moves first lock `W`'s row, so M2 waits for M1 | final state consistent; a crash rolls back |
| 9 | A query arrives with radius 8 km, above the supported maximum | falls back to `ST_DWithin` |

A cover missing cell `B` would have lost `X` at step 2, and step 6 loses `W` with a correct cover. Both are false negatives the exact filter cannot repair, which is why the index and its updates, not the filter, are where you need the proof.

## Alternatives and tradeoffs

The baseline above, `geography` with a GiST index and `ST_DWithin`, is the design to start with and the fallback to keep. The credible alternative is the H3 cell index: it earns its keep for cell-keyed caches or shards, or for an update rate where you have measured the spatial index as the bottleneck. It costs a cover contract you must state and test, a second structure to keep consistent through moves, and a fallback path. Add it for a measured reason, not because cells are familiar.

<details class="knowledge-check">
<summary>Knowledge check: move 1 takes place W from cell A to B by inserting the B entry, updating the row, and then deleting the A entry. It pauses before the delete. Move 2 takes W from B back to A and finishes. Move 1 then deletes A. What is wrong, and what are two fixes?</summary>

The authoritative row says `A`, but the index has no entry for `W`: move 1's stale delete removed the current entry, so `W` is never a candidate and the exact filter cannot help. If the index is in the same database, do each move in one transaction that locks the place row first, so the moves serialize and a crash rolls back. If it is in another system, give each entry an immutable `(place, gen)` identity from a never-reused `gen` allocated under the row lock, delete only entries with a lower `gen`, treat an entry as live only when its `gen` matches the authoritative row, and reconcile from the authoritative table, accepting that the projection can miss a new location until it is applied.

</details>

**Takeaway:** make the authoritative spatial query the baseline, allow a cell index only with a cover that provably over-includes for the cases it accepts, serialize moves or version the entries, treat freshness and accuracy bounds as data, and pick one boundary rule for polygons.

## References

[^postgis-dwithin]: PostGIS, ["ST_DWithin,"](https://postgis.net/docs/ST_DWithin.html) PostGIS documentation, retrieved 2026-10-23. For geometry, distance is in spatial reference system units, and both inputs must share an SRID; for geography, distance is in meters and uses the spheroid by default, with `use_spheroid = false` to measure on a sphere; the function includes an index-using bounding-box comparison.
[^h3-indexing]: Uber, ["Indexing,"](https://h3geo.org/docs/highlights/indexing/) and ["Cell statistics,"](https://h3geo.org/docs/core-library/restable/) H3 documentation, retrieved 2026-10-23. Geographic parent and child containment is approximate while logical containment is exact, so use a precise check when exact boundaries matter; GPS precision can map to a coarser resolution; there are exactly 12 pentagons at every resolution and cell areas vary with position.
[^h3-regions]: H3, ["Region functions,"](https://h3geo.org/docs/api/regions/) `polygonToCells` and `polygonToCellsExperimental`, retrieved 2026-10-23. `polygonToCells` determines containment by cell centroids. `polygonToCellsExperimental` supports center, fully contained, overlapping, and bounding-box-overlapping modes; the page does not say how a polygon's edges are interpreted, so verify that for your binding.
[^postgis-covers]: PostGIS, ["ST_Covers"](https://postgis.net/docs/ST_Covers.html) and ["ST_Contains,"](https://postgis.net/docs/ST_Contains.html) PostGIS documentation, retrieved 2026-10-23. `ST_Covers` is true if no point of B lies outside A; `ST_Contains` also requires the interiors to share a point, so a polygon does not contain points lying fully in its boundary.
[^xu2]: Alex Xu and Sahn Lam, *System Design Interview – An Insider's Guide, Volume 2*, user-supplied scanned PDF, read via OCR. Volume 2 has no fixed offset between printed and PDF pages, so both are given where legible. Ch. 1, "Proximity Service": geohash boundary issues and fetching neighboring cells (PDF pp. 22–23, printed pp. 14–15). Ch. 2, "Nearby Friends": location cache with expiry and separate history (PDF p. 53, printed p. 45). Ch. 3, "Google Maps": client-side batching of location updates (PDF p. 78, printed p. 70).
[^own]: The H3 4.5.0 checks (resolution 9; a circumscribed 48-gon cover in overlap mode over 18,000 random points at radii 300 to 1,500 m, with zero misses and at most 128 cells; fixed `gridDisk(k = 1)` missing 7,805 of those 18,000; a 10 m by 100 m strip with 0 cells under center containment and 2 under overlap) and the two-session PostgreSQL 16.14 move interleaving are this lesson author's small experiments, not benchmarks or proofs. A small in-memory replay of the four-move entry interleaving (unguarded upsert leaves no current entry; immutable `(place, gen)` entries keep it) and of the epoch-and-sequence rule was run on 2026-10-24. Accuracy bounds, the freshness rule, the session epoch, and the generation guard are design guidance, not claims from a source.
