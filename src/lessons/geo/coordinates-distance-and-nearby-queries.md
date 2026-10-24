---
title: "Coordinates, distance, and nearby queries"
subtitle: "A nearby query is only as right as its coordinate order, its units, and its distance model, and a straight line is not a route."
description: "Longitude and latitude order across GeoJSON, PostGIS, Redis, and H3; degrees versus meters; sphere versus spheroid; why straight-line distance is a filter and not an ETA; and the filter-then-exact-distance pipeline for nearby queries."
readingTime: "7 min"
---

"Find drivers within 2 km" sounds like one question. It is four: which coordinate is which, what unit the distance is in, what shape of Earth the calculation assumes, and whether straight-line distance is what the user cares about. Most nearby-query bugs are one of these four, and several fail silently.

## Longitude first, except when it isn't

A position is two numbers, and both orders are in common use. GeoJSON positions are longitude, latitude, in WGS 84 decimal degrees.[^rfc] PostGIS `ST_Point(x, y)` takes X as longitude and Y as latitude for geodetic data.[^point] Redis `GEOADD` also takes longitude before latitude.[^redis] H3's `latLngToCell(lat, lng, res)` takes latitude first.[^h3]

| API | Argument order |
|---|---|
| GeoJSON position | longitude, latitude |
| PostGIS `ST_Point` | X = longitude, Y = latitude |
| Redis `GEOADD` | longitude, latitude |
| H3 `latLngToCell` | latitude, longitude |

A swap rarely errors, because most pairs are valid in both orders. Paris is about (2.3522 E, 48.8566 N). Swapped, it becomes longitude 48.8566, latitude 2.3522, which is a legal point roughly 6,793 km from Paris on a sphere of radius 6,371.0088 km (the lesson's own haversine calculation). Nothing rejects it. A range check catches only latitudes outside ±90, so the practical defense is a test that round-trips a known city through every boundary.

## Degrees are not meters

PostGIS `ST_DWithin` on `geometry` measures in the units of the SRID, and both inputs must share one SRID. On `geography` it measures in meters, using the spheroid by default, with `use_spheroid = false` selecting a sphere.[^dwithin] With SRID 4326 geometry, a radius of 4000 means 4000 degrees, larger than the whole longitude and latitude range, so every point matches.

A degree of latitude is about 111.2 km everywhere. A degree of longitude shrinks with the cosine of latitude, so 1 km east–west is about 0.0090° at the equator, 0.0127° at 45°, 0.0180° at 60°, and 0.0518° at 80° (own arithmetic, spherical Earth). The same degree radius is a circle at the equator and a thin ellipse near the poles.

The PostGIS `ST_Distance` page shows how much the model matters. For one point and one line, results range from 123.476 m to 167.44 m, and SRID 4326 geometry returns 0.0015057, a number of degrees.[^dist]

<figure class="lesson-figure" tabindex="0"><a href="/images/lessons/geo/same-pair-six-answers.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/lessons/geo/same-pair-six-answers.svg" width="960" height="540" loading="lazy" alt="Horizontal bars of ST_Distance for one point and line: geography spheroid 123.802 m, sphere 123.476 m, SRID 26986 123.798 m, SRID 2163 126.664 m, SRID 3857 167.44 m, SRID 3857 times cosine of latitude 123.742 m, and SRID 4326 returning 0.0015057 degrees with no bar." /></a><figcaption>One pair, several answers. The SRID 3857 result is about 35% too long at this latitude, which is why web-mercator meters are a poor measurement unit.</figcaption></figure>

## Sphere, spheroid, and approximation

`geography` stores longitude and latitude and measures in meters, at higher CPU cost and with fewer functions than `geometry`.[^geog] The spheroid and sphere answers above differ by 0.326 m in 123.8 m, about 0.26%. Redis computes with a sphere and documents a worst-case error up to 0.5%.[^redis] Whether that matters depends on the product: it is irrelevant for "restaurants nearby", and it is not for a legal boundary.

## A straight line is not a route

Distance along the Earth's surface is a lower bound on road distance, because a road is a path on the same surface. It is useful as a cheap filter: if the straight line already exceeds the limit, the road cannot satisfy it. It does not predict arrival time. A river, a one-way system, a closed bridge, or traffic can make a driver 800 m away slower than one 2 km away. Ranking by ETA needs a routing service, and it applies only to candidates that a cheaper filter has already kept.

## The nearby-query pipeline

```sql
SELECT id, ST_Distance(loc, q.p) AS meters
FROM drivers, (SELECT ST_Point(-72.1235, 42.3521, 4326)::geography AS p) q
WHERE ST_DWithin(loc, q.p, 2000)
ORDER BY meters
LIMIT 10;
```

Here `loc` is a `geography` column with a spatial index. `ST_DWithin` is the index-aware step, while a bare `ST_Distance(...) < 2000` is not.[^dwithin] The stages are: index narrows to candidates, exact distance filters them, then sort and limit. Candidates are plausible hits and the exact check decides. Indexes and bounding boxes are the subject of the next lesson, [Spatial indexes and bounding boxes](/system/learn/spatial-indexes-and-bounding-boxes/).

<details class="knowledge-check">
<summary>Knowledge check: a query uses <code>ST_DWithin(geom, point, 5000)</code> on an SRID 4326 <code>geometry</code> column, intending 5 km. What happens, and what are two fixes?</summary>

The 5000 is in degrees, so every point matches and the filter does nothing. Fixes: cast to `geography` so the radius is in meters, or transform to a projected SRID suited to the area and use meters there. Either way, check the result against a pair of points with a known separation.

</details>

**Takeaway:** Fix the coordinate order and the unit at the boundary of every API, choose sphere or spheroid for the accuracy the product needs, and treat straight-line distance as a filter. It is not a route or an arrival time.

## References

[^rfc]: Butler et al., ["RFC 7946: The GeoJSON Format"](https://www.rfc-editor.org/rfc/rfc7946), IETF, 2016. §3.1.1 (p. 7) position order longitude, latitude; §4 (p. 12) WGS 84, decimal degrees.
[^point]: PostGIS, ["ST_Point"](https://postgis.net/docs/ST_Point.html), reference. For geodetic coordinates X is longitude and Y is latitude; the optional SRID argument and `::geography` cast in the snippet are from its examples (3.2.0 or later).
[^redis]: Redis, ["GEOADD"](https://redis.io/docs/latest/commands/geoadd/), command reference. Longitude before latitude; sphere model with worst-case error up to 0.5%.
[^h3]: H3, ["Indexing functions"](https://h3geo.org/docs/api/indexing), API reference. `latLngToCell(lat, lng, res)` takes latitude first.
[^dwithin]: PostGIS, ["ST_DWithin"](https://postgis.net/docs/ST_DWithin.html), reference. Geometry distance is in SRID units with matching SRIDs; geography distance is in meters on the spheroid by default, sphere with `use_spheroid = false`; the function uses an index-usable bounding-box comparison. PostGIS, ["Performance tips and spatial queries"](https://postgis.net/docs/using_postgis_query.html), §5.2: `ST_Distance` is not index-aware, so use `ST_DWithin`.
[^dist]: PostGIS, ["ST_Distance"](https://postgis.net/docs/ST_Distance.html), reference. Results for the documented point and line near (−72.1235, 42.3521): SRID 4326 geometry 0.0015057 degrees, SRID 3857 167.44, SRID 3857 scaled by cos(latitude) 123.742, SRID 26986 123.798, SRID 2163 126.664, geography spheroid 123.802, sphere 123.476. The 0.326 m and 0.26% differences and the 4000-degree reading are the lesson's own arithmetic.
[^geog]: PostGIS, ["Data management"](https://postgis.net/docs/using_postgis_dbmanagement.html), §4.3 Geography Type (including §4.3.3 and the §4.3.4 FAQ). Longitude/latitude on a sphere or spheroid with meters for measurement; higher CPU cost and fewer functions than geometry. The haversine distance, the degrees-per-km figures, and the lower-bound and ETA reasoning are the lesson's own and are not from these pages.
