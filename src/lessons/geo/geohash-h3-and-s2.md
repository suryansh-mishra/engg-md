---
title: "Geohash, H3, and S2"
subtitle: "Cell schemes turn a place into a key so ordinary indexes can find candidates, but each one has boundaries, uneven cells, and its own meaning of 'nearby'."
description: "How geohash, H3, and S2 map points to cells, what their prefixes, hops, and IDs do and do not tell you about distance, and how to cover a radius with cells without missing points at boundaries."
readingTime: "10 min"
---

A cell scheme divides the Earth into named cells. A point gets the name of its cell, and a query reads the cells near the point. This turns a 2-D problem into key lookups, but a cell is a coarse container. Points in one cell can be far apart relative to the radius, and points in neighboring cells can be a few meters apart. The result is always candidates, followed by an exact check as in [Spatial indexes and bounding boxes](/system/learn/spatial-indexes-and-bounding-boxes/).

## Geohash

A geohash interleaves bits: longitude and latitude intervals are halved in turn, and each 5 bits become one base-32 character. Xu and Lam's examples encode a Google headquarters location as `9q9hvu`.[^xu3] A small encoder written for this lesson (longitude bit first) reproduces `9q9hvu` from approximate coordinates (37.4220, −122.0841), which supports the bit order but not the book's exact input.

Length 6 is 30 bits, 15 for longitude and 15 for latitude. That gives cells 0.010986° wide and 0.005493° high: 1.222 km × 0.611 km at the equator by the lesson's spherical arithmetic, and 1.2 km × 609.4 m in the book's table.[^xu4] The width shrinks with the cosine of latitude, about 418 m at 70°N. The book recommends lengths 4 to 6 for its proximity search.

**A shared prefix is not a radius.** Two points with a long shared prefix lie in the same cell, so they are close, but the reverse fails. The book's example is La Roche-Chalais (`u000`) and Pomerol (`ezzz`), 30 km apart with no shared prefix, which also means `LIKE '9q8zn%'` misses neighbors.[^xu5] A tiny example computed here has the same shape: (45°, −0.0001°) is `gbpbpb` and (45°, 0.0001°) is `u00000`, only 15.7 m apart, with nothing in common. The standard repair is to search the cell plus its 8 neighbors. Redis describes the same idea as checking 1+8 areas, and its `GEOSEARCH` cost grows with the elements inside a grid-aligned bounding box, so the result is again filtered by exact distance.[^redis2]

<figure class="lesson-figure" tabindex="0"><a href="/images/lessons/geo/neighbor-block-radius.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/lessons/geo/neighbor-block-radius.svg" width="960" height="540" loading="lazy" alt="Two 3 by 3 blocks of cells. In the left block a circle of radius 0.9 cell sizes stays inside the block. In the right block a circle of radius 1.3 cell sizes extends beyond the top and right edges." /></a><figcaption>On a flat grid of equal rectangles, a cell and its 8 neighbors cover any circle centered in the middle cell when the radius is at most the smaller cell dimension.</figcaption></figure>

That rule, `r ≤ min(width, height)`, is the lesson's own geometry and holds only for constant-size planar rectangles: a circle centered anywhere in the middle cell then stays inside the 3×3 block. It roughly matches the book's radius-to-length table (0.5 km → 6, 1 km → 5, 2 km → 5, 5 km → 4). For 20 km → 4, the table's own cell height is 19.5 km, slightly under the radius, so a 3×3 block can miss points.

On a sphere the rule is not a promise. Cell width in meters shrinks toward the poles, so it varies even across one cell, longitude wraps at the date line, and cells near a pole are distorted. An average physical width therefore proves nothing. For a no-false-negative search, compute a conservative bounding box for the circle in angles (±r/R latitude, the `asin` longitude half-width, every longitude if a pole is inside, split at the date line), enumerate every geohash cell that intersects it, and filter by exact distance. Choose the length so that this enumeration is a handful of cells. Use 3×3 only as a fast heuristic with a margin, or where you have checked the latitude range.

## H3

H3 cells are hexagons, plus exactly 12 pentagons at every resolution. The cell count at resolution r is 2 + 120·7^r, so resolution 0 has 110 hexagons and 12 pentagons, and resolution 9 has 4,842,432,842 cells.[^h3a] Cell area is not constant: at resolution 9 the average hexagon is 0.105333 km², the minimum 0.063780 and the maximum 0.127091, a ratio of 1.99.[^h3a]

Each parent has about seven children (a pentagon has five hexagons plus one pentagon). H3 states that the hierarchy is logically exact, while geographic containment between parent and child is only approximate, and it suggests using H3 to speed up a precise point-in-polygon check, not to replace one.[^h3b] Hence "the child's cell is inside the parent's polygon" is not a safe geometry test, but "this key's parent is that key" is an exact relationship between keys.

**Hops are not meters.** `gridDisk(k)` returns cells at most k hops away, in no guaranteed order, and may contain zeros when it crosses a pentagon. `gridDistance` counts hops and can fail across resolutions, over large distances, or with pentagon distortion.[^h3c] As an ideal flat illustration, take a perfect hexagonal lattice with edge length `e` (a lesson derivation, not an H3 guarantee). A point inside the center cell is at least 1.0e, 2.65e, 4.0e, and 5.57e from cells 2, 3, 4, and 5 hops away, so on that lattice `gridDisk(k)` covers radius `r` when `r` is below the gap for hop k+1. With the 0.2008 km average edge at resolution 9, that gives k = 4 for 1 km (61 cells; the hop-5 gap is 1.118 km). This shows the scale of a k, and it is not a coverage guarantee. Real cells range about 2× in area, edges distort, and pentagons break the lattice, so a margin chosen from averages does not prove that no point is missed. For a guaranteed candidate set, cover a polygon that circumscribes the circle using a cover with an overlap contract, such as the experimental overlapping mode of `polygonToCellsExperimental`, or S2 coverings, then check exact distance.[^h3e2] Note also that `latLngToCell(lat, lng, res)` takes latitude first.[^h3d]

## S2

S2 projects the sphere onto six cube faces and splits each into quadrilateral cells with geodesic edges. Each cell has 4 children, down to level 30, about 1 cm across.[^s2a] A 64-bit cell ID stores the face, then 2 bits per level along a Hilbert curve, then a trailing 1 bit, so the level can be read from the lowest set bit. From that layout, all descendants of a cell have IDs in one contiguous range (the lesson's inference, not a quoted statement), which turns a covering into a few range scans.

Cells are not equal area: at level 10 the minimum is 48.78 km², the average 81.07 km², and the maximum 102.03 km².[^s2b] Locality runs one way: nearby IDs mean nearby cells, but the docs say the converse cannot be achieved, so two nearby points can have distant IDs.[^s2a] The book's "close on the curve means close in space" is the direction that holds.[^xu6]

Coverings trade cell count for extra area. Covering a 5 km cap with one cell leaves a lot of extra space. For a 500 km cap on a face edge, S2 reports an area ratio of about 10 as the worst case with at least 4 cells, and a very large ratio when limited to fewer.[^s2c] The book names min level, max level, and max cells as the knobs.[^xu6]

| | Geohash | H3 | S2 |
|---|---|---|---|
| Cell | Rectangle in lon/lat | Hexagon, 12 pentagons | Cube-face quadrilateral |
| Children | 32 per character | About 7, approximate containment | 4 per level |
| Sizes | Width shrinks with latitude | Area varies about 2× at res. 9 | About 2× at level 10 |
| Nearby | Prefix is not distance; use neighbors | Hops, not meters; handle pentagons | Hilbert IDs, one-way locality |

<details class="knowledge-check">
<summary>Knowledge check: two drivers are 15 m apart. Does querying by one driver's length-6 geohash prefix always find the other?</summary>

No. Near a cell boundary the two can lie in different cells, and near longitude 0 or the equator they can share no prefix at all, as in `gbpbpb` and `u00000`. Cover the circle's conservative angular bounding box with every intersecting cell (the 3×3 neighbor shortcut only on a flat grid with `r` at most the smaller cell dimension), and filter by exact distance.

</details>

**Takeaway:** Cell IDs find candidates fast, but they do not measure distance. Geohash prefixes, H3 hops, and S2 IDs each fail in a different way at boundaries, so cover generously and let an exact check decide.

## References

[^xu3]: Xu, A. and Lam, S., *System Design Interview – An Insider's Guide (Volume 2)*, ByteByteGo imprint / © Byte Code LLC, 2022, Ch. 1 "Proximity Service", printed p. 12 (PDF p. 20). Base-32 geohash examples including `9q9hvu`. The encoder check and its input coordinates are the lesson's own.
[^xu4]: Same book, Ch. 1, printed p. 13 (PDF p. 21). Table 1.4 (length 6: 1.2 km × 609.4 m) and Table 1.5 (radius to length). The 3×3 rule, the 30-bit split, and 1.222 km × 0.611 km are the lesson's own spherical arithmetic.
[^xu5]: Same book, Ch. 1, printed pp. 14–15 (PDF pp. 22–23). Shared prefix, "the reverse is not true", La Roche-Chalais and Pomerol, the failing `LIKE` query, neighbors in constant time, and widening by dropping a digit. The `gbpbpb`/`u00000` pair and its 15.7 m separation are the lesson's own calculation.
[^redis2]: Redis, ["GEOADD"](https://redis.io/docs/latest/commands/geoadd/) and ["GEOSEARCH"](https://redis.io/docs/latest/commands/geosearch/), command references. 52-bit geohash in a sorted set, ±85.05112878° latitude limit, the 1+8 areas check, and O(N+log(M)) with N the elements in the grid-aligned bounding box.
[^h3a]: H3, ["Table of cell statistics across resolutions"](https://h3geo.org/docs/core-library/restable). 12 pentagons per resolution (the extracted table repeated this as "1212"), cell count 2 + 120·7^r, resolution 9 average, minimum, and maximum hexagon area, and pentagon children.
[^h3b]: H3, ["Indexing"](https://h3geo.org/docs/highlights/indexing). Aperture 7, logically exact but geographically approximate hierarchy, and use as an optimization alongside a precise point-in-polygon check.
[^h3c]: H3, ["Traversal functions"](https://h3geo.org/docs/api/traversal). `gridDisk` ordering and pentagon zeros; `gridDistance` hop counts and failure cases. The ideal-lattice gaps (1.0e, 2.65e, 4.0e, 5.57e), the k = 4 result, and the 61-cell count are the lesson's own derivation and arithmetic, not an H3 statement.
[^h3e2]: H3, ["Region functions"](https://h3geo.org/docs/api/regions). `polygonToCellsExperimental` modes: center, fully contained, overlapping, and bounding-box overlap. The function is labelled experimental, so test it against your H3 version.
[^h3d]: H3, ["Indexing functions"](https://h3geo.org/docs/api/indexing). `latLngToCell(lat, lng, res)`.
[^s2a]: S2 Geometry, ["S2 Cell Hierarchy"](https://s2geometry.io/devguide/s2cell_hierarchy). Six faces, quadrilateral cells, 4 children, levels 0 to 30, 64-bit IDs on six Hilbert curves with a trailing 1 bit, and the note that the converse of locality is not achievable.
[^s2b]: S2 Geometry, ["S2 Cell Statistics"](https://s2geometry.io/resources/s2cell_statistics). Level 10: 48.78 / 81.07 / 102.03 km² (min / average / max).
[^s2c]: S2 Geometry, ["S2 Covering Examples"](https://s2geometry.io/devguide/examples/coverings). One-cell cap leaves extra space; the 500 km cap with at least 4 cells has a worst-case ratio of about 10.
[^xu6]: Same book, Ch. 1, printed pp. 20–22 (PDF pp. 28–30). S2 uses a Hilbert curve, supports geofencing, and its Region Cover takes min level, max level, and max cells. Only these pages were read.
