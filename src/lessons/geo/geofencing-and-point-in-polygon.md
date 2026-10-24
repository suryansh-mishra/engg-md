---
title: "Geofencing and point in polygon"
subtitle: "A geofence check is a cheap prefilter, an exact polygon test with an explicit boundary policy, and a state machine that turns noisy samples into enter and exit events."
description: "How to test whether a point is inside a polygon with holes, why boundary points, invalid polygons, and cell covers need explicit policies, how the date line and long edges behave, and how hysteresis, batching, and lost state affect enter and exit events."
readingTime: "10 min"
---

A geofence is a polygon with a purpose: notify when a driver arrives at a pickup zone, or flag a delivery outside its area. Xu and Lam describe geofencing as a perimeter around an area of interest, either a radius around a point or predefined boundaries such as school zones.[^xu7] Three separate problems hide inside that sentence: is this point inside the shape, which shapes can your index afford to test, and when does a noisy stream of points count as an event?

## Prefilter, then test exactly

For many fences and many points, test the cheap thing first. A bounding box or a cell cover (from [Geohash, H3, and S2](/system/learn/geohash-h3-and-s2/)) selects fences that might contain the point, and an exact polygon test decides. The exact test can only remove false candidates. It can never restore a fence the prefilter dropped, so the prefilter must be a superset of the fence.

S2 coverings are built to cover the region, and the covering page shows that fewer cells mean more extra area.[^s2d] H3 `polygonToCells` is different: it decides containment by cell centers, so it returns a partition-friendly set, not a cover.[^h3e] A thin or small fence can contain no cell center at all. Checked with H3 4.5.0 at resolution 9, a strip 10 m wide and 100 m long centered on the shared edge of two adjacent cells (centers 357 m apart) returned an empty set, and so did `gridDisk(…, 1)` on that empty set. A point inside the strip lies in one of those two cells, so a cell-key lookup finds no fence, and running the exact test afterward does not help, because it never runs. Adding one ring of neighbors to a center-based fill is not a guarantee either, since the missing amount depends on fence shape and cell size.

Use a prefilter whose contract is overlap: an S2 covering, an R-tree or GiST bounding-box index on the fence geometry, or H3's experimental `polygonToCellsExperimental` with the overlapping containment mode, which returned both cells for the same strip.[^h3e] Then test the point exactly. H3's own guidance is to use cells in addition to a precise point-in-polygon check, not as the only test.[^h3b]

## Ray casting with holes

To test a point, draw a ray from it and count edge crossings across every ring, outer ring and holes alike. An odd count means inside, and an even count means outside.

```python
def inside(pt, rings):                       # outer ring first, then holes
    x, y = pt
    crossings = 0
    for ring in rings:
        for (x1, y1), (x2, y2) in zip(ring, ring[1:] + ring[:1]):
            if (y1 > y) != (y2 > y):         # half-open: a vertex on the ray counts as below
                if x1 + (y - y1) * (x2 - x1) / (y2 - y1) > x:
                    crossings += 1
    return crossings % 2 == 1
```

<figure class="lesson-figure" tabindex="0"><a href="/images/lessons/geo/ray-casting-with-hole.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/lessons/geo/ray-casting-with-hole.svg" width="960" height="540" loading="lazy" alt="A square polygon with a square hole and three rays cast to the right. Point A crosses three edges and is inside, point B inside the hole crosses two edges and is outside, and point C outside the square crosses none." /></a><figcaption>Outer square (0,0)–(10,10) with hole (4,4)–(6,6). Checked by running the code above.</figcaption></figure>

Running the code gives 3 crossings for A (2, 5.5), 2 for B (5, 4.5) in the hole, and 0 for C (12, 5). The half-open rule makes vertices consistent. Points exactly on an edge are not decided by the math, and this code treats the square's left and bottom edges as inside and its right and top edges as outside, which keeps adjacent tiles from both claiming a shared edge. That is a policy, not an accident to leave undefined.

## Boundary policy and invalid shapes

PostGIS names the policy. `ST_Contains` needs an interior intersection, so a point that lies only on the boundary is not contained. `ST_Covers` is more inclusive, is generally preferred, and works for geography point-in-polygon.[^contains] Decide which you mean: "arrived" usually wants `Covers`, "strictly inside the no-fly zone" may want `Contains`.

Validity matters too. PostGIS warns that invalid geometry gives unexpected results from these predicates, and `ST_IsValid` reports OGC validity.[^valid] A polygon's holes must lie inside its shell and rings must not cross.[^pgval] Choose to reject, report, or repair invalid fences at write time. Do not discover them when a driver is wrongly flagged.

**Geometry on a sphere.** A longitude/latitude polygon that crosses the date line is awkward in raw longitude/latitude ranges. The GeoJSON RFC says implementations SHOULD cut such geometries at the antimeridian, a recommendation, and other geometry libraries can handle crossings themselves.[^rfc2] If you store or index raw planar ranges yourself, cut it in two. PostGIS geography has no special case for the date line or poles because its coordinates are spherical, its edges are great-circle arcs, arcs longer than 180° are not modelled, and very large polygons should be subdivided.[^faq2] A long edge drawn straight in longitude/latitude differs from the great-circle edge between the same endpoints. For city-scale fences the difference is small, but for a continent-sized one it is not.

## From points to events

A fence check gives a state, and an event is a change of state. GPS samples jitter around the true position, so a driver parked near an edge can flip every few seconds. **Hysteresis** uses different thresholds for entering and exiting, optionally with a dwell count. The sequence below is invented to show the effect: signed distance to the edge in meters, positive inside, one sample every 5 s.

<figure class="lesson-figure" tabindex="0"><a href="/images/lessons/geo/hysteresis-timeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/lessons/geo/hysteresis-timeline.svg" width="960" height="540" loading="lazy" alt="A line chart of 14 signed distances around an edge. A naive zero threshold reports six events: in, out, in, out, in at samples 3 to 7 and out at 12. A hysteresis rule with plus and minus 10 meter thresholds reports in at sample 8 and out at sample 14." /></a><figcaption>Six naive events become two, but "in" arrives 25 s later than the first positive sample.</figcaption></figure>

Hysteresis reduces flapping. It does not make GPS exact, delays honest events, and can miss a brief real crossing that never passes the threshold. Choose thresholds from measured location accuracy for the device and area.

State and delivery add failure modes:

- **Batching delays and reorders events.** Xu and Lam's Google Maps design records locations every second and sends a batch every 15 s, lowering traffic but delaying recent samples.[^xu8] Device clocks can be wrong and retried batches can arrive after newer ones, so a client timestamp alone is not a safe order. Give each device a persistent sequence number, and a generation that increments when the app restarts or resets. Apply a sample only if it is newer than the stored state, and apply an explicit late-sample policy (drop, or fold in without emitting events). An old batch must never reverse a newer state.
- **Previous state is a cache.** In the book's nearby-friends design, current location is a Redis entry with a TTL that can be replaced by an empty instance and refilled by new updates.[^xu9] A fence's in/out state stored the same way has an "unknown" start after loss. Decide whether the first sample re-announces membership, stays silent, or is reconciled from a durable log.
- **A stable event ID does not make delivery exactly once.** If the state update commits and the process dies before the notification is sent, the transition is recorded but never announced. If it sends first and dies before the commit, the retry announces it twice. Write the new state and an event record (outbox row with a stable ID such as device, fence, and sequence number) in one transaction, and let a separate sender publish it. The consumer then deduplicates by that ID, as in [Idempotent consumers](/system/learn/idempotent-consumers/). The result is at-least-once delivery that is safe to repeat.

<details class="knowledge-check">
<summary>Knowledge check: a point at exactly (10, 5) is on the right edge of the square above. What does the ray-casting code say, and is that always what you want?</summary>

It returns outside, because the crossing at x = 10 is not strictly to the right of the point. The math does not decide this case. The code's half-open convention does, so a point on the left or bottom edge is inside. If "on the boundary counts" is the product rule, use a predicate with that meaning, such as `ST_Covers`, or add an explicit on-segment check.

</details>

**Takeaway:** A geofence needs a prefilter that provably overlaps the fence, an exact test, and a stated rule for edges and invalid shapes. Enter and exit events also need hysteresis, per-device ordering, an atomic state-plus-event write, and de-duplication, and even then they are only as accurate as the GPS samples.

## References

[^xu7]: Xu, A. and Lam, S., *System Design Interview – An Insider's Guide (Volume 2)*, ByteByteGo imprint / © Byte Code LLC, 2022, Ch. 1 "Proximity Service", printed pp. 21–22 (PDF pp. 29–30). Geofence definition, S2 for geofencing, and Region Cover with min level, max level, and max cells. Only these pages were read.
[^s2d]: S2 Geometry, ["S2 Covering Examples"](https://s2geometry.io/devguide/examples/coverings). Coverings of caps and regions with a chosen number of cells; one cell leaves much extra space.
[^h3e]: H3, ["Region functions"](https://h3geo.org/docs/api/regions). `polygonToCells` containment is decided by cell centroids; `polygonToCellsExperimental` supports center, fully contained, overlapping, and bounding-box-overlap modes. The thin-strip result (empty center-based set, empty `gridDisk` of it, two cells in overlapping mode) is the lesson's own run with the H3 Python bindings 4.5.0 on an invented 10 m × 100 m strip.
[^h3b]: H3, ["Indexing"](https://h3geo.org/docs/highlights/indexing). Use H3 as an optimization alongside a precise point-in-polygon check.
[^contains]: PostGIS, ["ST_Contains"](https://postgis.net/docs/ST_Contains.html) and ["ST_Covers"](https://postgis.net/docs/ST_Covers.html). Contains needs an interior intersection, so a boundary-only point is not contained; Covers is more inclusive, is preferred, and supports geography.
[^valid]: PostGIS, ["ST_IsValid"](https://postgis.net/docs/ST_IsValid.html), and the validity warning on `ST_Contains`. Invalid geometry gives unexpected results.
[^pgval]: PostGIS, ["Data management"](https://postgis.net/docs/using_postgis_dbmanagement.html), §4.4.2 polygon validity: holes inside the shell, rings that do not cross.
[^rfc2]: Butler et al., ["RFC 7946: The GeoJSON Format"](https://www.rfc-editor.org/rfc/rfc7946), §3.1.9 (pp. 10–11), antimeridian cutting (a SHOULD).
[^faq2]: PostGIS, ["Data management"](https://postgis.net/docs/using_postgis_dbmanagement.html), §4.3.4.2 and §4.3.4.3 (date line and poles, great-circle arcs, arcs over 180° not modelled) and §4.3.4.4 (subdivide large polygons). The planar-versus-great-circle remark is the lesson's own reasoning.
[^xu8]: Xu, A. and Lam, S., *System Design Interview – An Insider's Guide (Volume 2)*, Ch. 3 "Google Maps", printed p. 70 (PDF p. 78). Locations recorded every second, sent as a batch every 15 s, lowering traffic.
[^xu9]: Same book, Ch. 2 "Nearby Friends", printed p. 45 (PDF p. 53). Location cache keyed by user ID, Redis TTL, replaceable with an empty instance and refilled by new updates. The ray-casting code, crossings, boundary behavior, and the hysteresis sequence are the lesson's own runs on invented data; the ±10 m thresholds are illustrative.
