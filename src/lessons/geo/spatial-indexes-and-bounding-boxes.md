---
title: "Spatial indexes and bounding boxes"
subtitle: "A spatial index narrows the search with cheap boxes or cells. It returns candidates, and an exact test decides which ones are answers."
description: "Why a one-dimensional index fails for 2-D points, how R-tree, quadtree, grid, and cell-key indexes narrow a search, how to build a bounding box for a radius query without false negatives, and what breaks at the date line and poles."
readingTime: "8 min"
---

You cannot afford to compute the distance from a rider to every driver in the city. A spatial index answers a cheaper question first: which items could possibly be inside the query shape? Everything after that is a check on a short list, using the distance rules from [Coordinates, distance, and nearby queries](/system/learn/coordinates-distance-and-nearby-queries/). The index may include items that are not answers, but it must not leave out items that are.

## Why one dimension is not enough

A B-tree orders values along one line. An index on latitude finds a thin band around the whole planet, and an index on longitude finds a thin band from pole to pole. Each narrows one axis, and a query needs the intersection of both. PostGIS's answer is a GiST index that works like an R-tree: it stores a bounding box per geometry in a tree of nested boxes. Queries run in two steps, a primary filter on boxes using the index and a secondary filter that evaluates the real predicate.[^pgidx] `ST_DWithin` follows that pattern: it expands the query box, matches boxes with `&&`, then confirms with the actual distance. A bare `ST_Distance` in the `WHERE` clause is not index-aware.[^query]

| Structure | How it narrows | Cost to watch |
|---|---|---|
| R-tree (GiST) | Nested bounding boxes; sibling boxes may overlap | Overlap makes a query visit several branches |
| Quadtree | Split a region into four quadrants until a leaf is small enough | Rebuild or update as points move |
| Fixed grid | Equal cells, key = cell | Uneven density: one downtown cell, empty deserts |
| Cell keys (geohash, H3, S2) | Map a point to a 1-D key, then use an ordinary index | Boundaries and neighbors (next lesson) |

Xu and Lam's proximity-service chapter makes the density point for fixed grids: some cells hold downtown New York and others hold ocean.[^xu1] Their quadtree divides until a leaf holds at most 100 businesses, a number the book calls arbitrary. It is built in memory on each server at startup, and their estimate for 200 million businesses is about 1.71 GB, small enough for one server but not necessarily enough read capacity.[^xu2] Partitioning by cell also concentrates load in dense cells, as in [Partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/), and moving objects pay index maintenance on every update, as in [Indexes and write cost](/system/learn/indexes-and-write-cost/).

## A box for a radius, with no false negatives

For "within 10 km of a point", the box must contain the whole circle. Latitude is easy: ±r/R radians. Longitude is not, because meridians converge. The common shortcut `Δlon = r / (R cos φ)` is slightly too small at large radius or high latitude. The exact half-width of a circle on a sphere is `Δlon = asin(sin(r/R) / cos φ)`. This is the lesson's own spherical derivation, not a PostGIS formula, and it holds when the circle does not contain a pole.[^own]

At 60°N, r = 10 km gives ±0.08993° latitude and ±0.17986° longitude; shortcut and exact agree to six digits. At 70°N with r = 1000 km, the shortcut gives ±26.29° and the exact formula ±27.20°. In a random-point simulation of that circle (200,000 draws per box), the shortcut box missed 651 of 89,204 in-circle samples and the exact box missed 0 of 86,245.

<figure class="lesson-figure" tabindex="0"><a href="/images/lessons/geo/box-candidates-circle-check.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/lessons/geo/box-candidates-circle-check.svg" width="960" height="540" loading="lazy" alt="A square box with an inscribed circle. Points A, B, and C are inside the circle. Points D and E are inside the box but outside the circle. Point F is outside the box. A table gives distances of 0, 9, 9.5, 10.63, 10.26, and 11 km." /></a><figcaption>Six checked points at 60°N, center and radius 10 km. The box returns five candidates and the exact distance keeps three.</figcaption></figure>

A circle fills π/4, about 78.5%, of its bounding square, so roughly one in five box candidates in uniformly spread data is a false positive. That is acceptable, and it is why the exact check is not optional.

## Nearest-k needs a radius argument

"Nearest 5 drivers" has no radius. One method is to search a radius, count exact matches, and double until at least k are found. Every point within radius `r` is returned, so if the k-th exact distance is at most `r`, the top k are exact for that point set and that distance metric. If 500 m finds 2, 1 km finds 4, and 2 km finds 9, sort those 9 and take 5. Set a maximum radius. The proof assumes a fixed or snapshot set of points and one consistent metric (say, great-circle distance). With drivers moving while the query runs, the answer is best-effort for the moment each index was read, not an exact result as of one instant. The quadtree method in the book adds neighboring leaves until enough businesses are returned.[^xu2] That yields candidates. Exact ordering still needs the same argument.

## Where boxes break

<figure class="lesson-figure" tabindex="0"><a href="/images/lessons/geo/antimeridian-split.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/lessons/geo/antimeridian-split.svg" width="960" height="540" loading="lazy" alt="A longitude axis split at the antimeridian. A query at 179.9 degrees east with radius 20 km spans 179.7201 to 180.0799; stored as one range it passes 180, so it is split into 179.7201 to 180 and minus 180 to minus 179.9201." /></a><figcaption>One query, two longitude ranges.</figcaption></figure>

- **Date line.** At 179.9°E on the equator, a 20 km radius spans 179.7201° to 180.0799°. No stored longitude exceeds 180, so split it into [179.7201, 180] and [−180, −179.9201]. GeoJSON represents a box that crosses the antimeridian with west greater than east, and recommends cutting geometries there.[^rfc]
- **Poles.** If |latitude| + r/R reaches 90°, the circle contains the north pole (positive latitude) or the south pole (negative latitude), and every longitude matches. Test both signs. For example, at 89.9°S with r = 20 km, 89.9° + 0.1798° ≥ 90°, so the box takes every longitude, and the `asin` argument would be greater than 1, which is outside its domain. GeoJSON has its own section on bounding boxes at the poles.[^rfc]
- **Geography versus your own boxes.** PostGIS says geography calculations have no special notion of the date line or poles, because coordinates are spherical, so a shape crossing the date line is treated like any other.[^faq] A hand-built longitude/latitude range or planar geometry gets no such help.

<details class="knowledge-check">
<summary>Knowledge check: your radius query uses <code>lat ± r/111.2</code> and <code>lon ± r/111.2</code> (km) as the box at 60°N. What does it miss, and what is the fix?</summary>

The longitude half-width is too small: at 60°N a kilometer of east–west distance spans about 0.018° of longitude, twice the 0.009° the formula assumes. So the box excludes points that are inside the circle. Use the longitude half-width `asin(sin(r/R) / cos φ)` and handle the date line and poles, then confirm with exact distance.

</details>

**Takeaway:** A spatial index returns a superset: the box must never miss a true answer, and the exact distance removes the extras. Most bugs sit at the edges: longitude scaling, the date line, poles, and nearest-k without a radius.

## References

[^pgidx]: PostGIS, ["Data management"](https://postgis.net/docs/using_postgis_dbmanagement.html), §4.9 Spatial Indexes. B-tree is one-dimensional; GiST acts as an R-tree; indexes store bounding boxes; primary filter then secondary predicate.
[^query]: PostGIS, ["Performance tips and spatial queries"](https://postgis.net/docs/using_postgis_query.html), §5.2, and ["ST_DWithin"](https://postgis.net/docs/ST_DWithin.html). `ST_Distance` is not index-aware; `ST_DWithin` expands the box, uses `&&`, then confirms distance.
[^xu1]: Xu, A. and Lam, S., *System Design Interview – An Insider's Guide (Volume 2)*, ByteByteGo imprint / © Byte Code LLC, 2022, Ch. 1 "Proximity Service", printed p. 10 (PDF p. 18). Uneven business density under an evenly divided grid.
[^xu2]: Same book, Ch. 1, printed pp. 16–18 (PDF pp. 24–26). Quadtree split rule (100 businesses, called arbitrary), in-memory per-server build at startup, 832-byte leaf and 64-byte internal node, 1.71 GB for 200 million businesses, a few minutes to build, multiple servers for read load, and neighbor expansion for k results. The book's figures are an interview estimate. Only these pages were read.
[^rfc]: Butler et al., ["RFC 7946: The GeoJSON Format"](https://www.rfc-editor.org/rfc/rfc7946), §3.1.9 (pp. 10–11) antimeridian cutting; §5.2 (p. 14) west greater than east, e.g. [177, −20, −178, −16]; §5.3 (pp. 14–15) bounding boxes at the poles.
[^faq]: PostGIS, ["Data management"](https://postgis.net/docs/using_postgis_dbmanagement.html), §4.3.4.2 "What about the date-line and the poles?". 
[^own]: The longitude half-width derivation, the simulation, the six-point example, the π/4 ratio, and the radius-doubling argument are the lesson's own calculations (Python, spherical R = 6,371.0088 km, illustrative) and are not from the cited sources.
