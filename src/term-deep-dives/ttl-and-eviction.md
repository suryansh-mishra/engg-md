---
title: "TTL and eviction"
description: "Separate three events that get merged in conversation, logical expiry, physical deletion, and eviction, and see how the choice of clock changes when a TTL really ends."
readingTime: "7 min"
---

"The entry is gone" can describe three different events, and a fourth question hides behind the first: *which clock decided*. Most TTL surprises come from merging these.

## Three events for one entry

- **Expiry** is a rule about serving. After its TTL, a copy may no longer be used without refreshing.
- **Deletion** is when memory is actually reclaimed. A store can expire lazily when a key is next accessed, and also actively by sampling. Redis does both, so an expired key that nobody reads can occupy memory for a while.[^deep-ttl-and-eviction-expire]
- **Eviction** is removal for space. It picks a victim by policy, such as least recently used, and a victim can still be fresh. With `maxmemory` set, Redis evicts under pressure, and `volatile-*` policies consider only keys that have a TTL.[^deep-ttl-and-eviction-evict]

| Event | Trigger | Can remove a fresh entry? | Redis counter |
|---|---|---|---|
| Expiry plus deletion | Time | No | `expired_keys` |
| Eviction | Memory pressure | Yes | `evicted_keys` |

These two counters are what tell you which event is shaping your hit ratio.

## Replaying the three events

[ttl-and-eviction.py](/examples/terms/ttl-and-eviction.py) uses a fake clock, so nothing depends on timing luck. It is a model of one cache, not Redis. The excerpt shows the two removal paths for expired data.

```python
    def get(self, key):
        entry = self.items.get(key)
        if entry is None:
            return None
        if self.now() >= entry[1]:  # logically expired: never serve it, and delete it now
            del self.items[key]
            self.expired_deleted += 1
            return None
        self.items.move_to_end(key)
        return entry[0]

    def sweep(self, limit):
        """Active expiry: look at up to `limit` entries and delete the expired ones."""
        for key in list(self.items)[:limit]:
            if self.now() >= self.items[key][1]:
                del self.items[key]
                self.expired_deleted += 1
```

```text
after 11 s: resident = 3 | get('a') = None | resident = 2
seat hold after eviction (age 0 s of 300 s): None | evicted = 1
wall clock stepped back 1 h: at 70 s monotonic serves None, wall serves 'v'
wall clock stepped forward 1 h: at 30 s monotonic serves 'v', wall serves None
```

Eleven seconds after three entries with a 10 s TTL were stored, all three still sit in memory. Reading `a` returns nothing, because `get` checks expiry before serving, and deletes it. `b` and `c` are expired and still resident until a sweep reaches them. Expired data was never served, yet memory held it.

The second line is the case people do not expect. With capacity 2, storing two more keys evicts the seat hold at age 0 of a 300 s TTL. This model's LRU eviction never consults the TTL, and `expired_deleted` stays at 0.

<figure class="lesson-figure">
  <a href="/images/terms/ttl-and-eviction.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/ttl-and-eviction.svg" width="960" height="440" loading="lazy" alt="Four lanes on one time axis: an entry is fresh for 10 seconds then expired and never served; it stays resident until a later access or sweep; it can be evicted at 4 seconds while still fresh; and its TTL ends at 10 seconds on a monotonic clock but much later if expiry is a wall-clock time and the wall clock steps back." /></a>
  <figcaption>One entry, four questions. Only the first lane is about whether the data may be used.</figcaption>
</figure>

## Which clock

The last two output lines move the wall clock by an hour while only 30 s of real time pass. An expiry stored as a wall-clock time slides with the clock: stepped back, the entry keeps being served well past its TTL; stepped forward, it vanishes early. A monotonic clock cannot go backwards and is not affected by system clock updates, so a TTL measured on it ends on schedule.[^deep-ttl-and-eviction-python] The cost is that only differences are meaningful and only within one process or machine, so an expiry sent between machines needs an absolute time or a duration counted from receipt. A duration counted from receipt creates a new local deadline, later than the origin's by the network delay, and it does not preserve the origin's original expiry. Preserving that deadline needs stated clock-uncertainty and delay assumptions, or authoritative revalidation with the origin.

Redis documents that expiry is stored as absolute Unix timestamps and that the computer's clock must be stable for expiry to work well. Moving an RDB file between machines with different clocks can make keys expire at load.[^deep-ttl-and-eviction-expire] That is a clock-dependency to plan for, not a defect.

## The misconception: expiry is not ownership

The seat-hold line is the lesson. A TTL says how long you trust a copy. It does not say how long someone owns a reservation, a lock, or a session. Eviction can end it early, and expiry can end it while the person is still paying. If a hold must last five minutes, put the hold and its `expires_at` in the store, check the deadline there, and let the cache hold only a copy. A lock that a stalled holder still believes it has needs fencing as well: see [leases and fencing tokens](/system/learn/leases-and-fencing-tokens/).

The opposite also holds. A TTL does not prove data is old: the source may be unchanged long after expiry, and may have changed long before it. HTTP says the same about freshness lifetimes, which are the origin's estimate.[^deep-ttl-and-eviction-rfc9111] Pick the TTL from how fast the data changes and how much staleness is acceptable, not from habit.

See also the lesson on [TTL and eviction](/system/learn/ttl-and-eviction/) for sizing and policy choices, and [cache invalidation](/notebook/cache-invalidation/) for ending a copy before its TTL.

<details class="knowledge-check">
<summary>A cache with 1-hour TTLs shows a falling hit ratio, a rapidly rising `evicted_keys` and a flat, low `expired_keys`. Would raising the TTL to 6 hours help?</summary>

No. Entries are leaving by eviction, not expiry, so a longer TTL does not keep them longer. The cache lacks memory for its working set, or it is storing too much or too large. Add memory, shrink or stop caching low-value items, or change the eviction policy. A longer TTL can also raise staleness without helping the hit ratio.

</details>

## Takeaway

Expiry decides whether a copy may be served, deletion reclaims memory later, and eviction removes fresh copies for space. Use a monotonic clock for local timers, treat wall-clock expiry as dependent on the clock, and never use a cache entry as the only record that someone holds a reservation.

## References

[^deep-ttl-and-eviction-expire]: Redis documentation, ["EXPIRE"](https://redis.io/docs/latest/commands/expire/), sections "How Redis expires keys" (passive expiry on access and active periodic sampling) and "Expires and persistence" (absolute Unix timestamps; the computer time must be stable; a desynchronized RDB file move can expire keys at load). Read 2026-10-24 from the "latest" page; product behavior may change.
[^deep-ttl-and-eviction-evict]: Redis documentation, ["Key eviction"](https://redis.io/docs/latest/develop/reference/eviction/). Supports `maxmemory`, the eviction policies, the `volatile-*` policies applying only to keys with an expiry, and the `INFO` fields `evicted_keys` and `expired_keys`. This is the "latest" page and may change.
[^deep-ttl-and-eviction-python]: Python documentation, ["time — Time access and conversions"](https://docs.python.org/3/library/time.html), `time.monotonic()`: a clock that cannot go backwards, not affected by system clock updates, with an undefined reference point so only differences are valid. Python's own clock-info description marks the wall clock as adjustable.
[^deep-ttl-and-eviction-rfc9111]: R. Fielding et al., [RFC 9111, "HTTP Caching"](https://www.rfc-editor.org/rfc/rfc9111.html), §4.2 "Freshness": an explicit expiration time is when the origin intends that a stored response can no longer be used without validation, and a heuristic expiration time is assigned by a cache.
