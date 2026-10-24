"""TTL and eviction: three different ways an entry stops being served, measured with a fake clock.

A cache entry can be (1) logically expired, so it must not be served; (2) physically still resident,
because nothing has deleted it yet; or (3) evicted early for space. The clocks here are plain numbers
moved by the program, so nothing depends on timing luck. This is a model, not Redis.
Run: python3 ttl-and-eviction.py   (stdlib only, exits nonzero if an expectation fails)
"""
import sys
from collections import OrderedDict


class Clocks:
    """A monotonic clock only moves forward; a wall clock can also be stepped by an operator or NTP."""

    def __init__(self):
        self.monotonic, self.wall = 0.0, 1_000_000.0

    def advance(self, seconds):
        self.monotonic += seconds
        self.wall += seconds

    def step_wall(self, seconds):
        self.wall += seconds


class TtlCache:
    def __init__(self, clocks, capacity, use="monotonic"):
        self.clocks, self.capacity, self.use = clocks, capacity, use
        self.items = OrderedDict()  # key -> (value, expires_at)
        self.expired_deleted = self.evicted = 0

    def now(self):
        return getattr(self.clocks, self.use)

    def put(self, key, value, ttl):
        self.items[key] = (value, self.now() + ttl)
        self.items.move_to_end(key)
        while len(self.items) > self.capacity:
            self.items.popitem(last=False)  # evict the least recently used, fresh or not
            self.evicted += 1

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


def main():
    # 1. Logical expiry is not physical deletion.
    clocks = Clocks()
    cache = TtlCache(clocks, capacity=10)
    for key in "abc":
        cache.put(key, key.upper(), ttl=10)
    clocks.advance(11)
    print("after 11 s: resident =", len(cache.items), "| get('a') =", cache.get("a"), "| resident =", len(cache.items))
    assert len(cache.items) == 3 - 1  # get('a') deleted a; b and c still occupy memory unseen
    cache.sweep(limit=1)
    assert len(cache.items) == 1
    cache.sweep(limit=10)
    assert len(cache.items) == 0 and cache.expired_deleted == 3

    # 2. Eviction removes entries that are still fresh.
    clocks = Clocks()
    cache = TtlCache(clocks, capacity=2)
    cache.put("hold:seat-12", "alice", ttl=300)  # a seat hold kept only in the cache
    cache.put("x", 1, ttl=300)
    cache.put("y", 2, ttl=300)
    print("seat hold after eviction (age 0 s of 300 s):", cache.get("hold:seat-12"), "| evicted =", cache.evicted)
    assert cache.get("hold:seat-12") is None and cache.evicted == 1 and cache.expired_deleted == 0

    # 3. Wall clock steps change when a TTL ends; a monotonic clock does not.
    for step, label in ((-3600, "wall clock stepped back 1 h"), (3600, "wall clock stepped forward 1 h")):
        clocks = Clocks()
        mono = TtlCache(clocks, capacity=10, use="monotonic")
        wall = TtlCache(clocks, capacity=10, use="wall")
        mono.put("k", "v", ttl=60)
        wall.put("k", "v", ttl=60)
        clocks.step_wall(step)
        clocks.advance(30)  # only 30 s of real time pass: the entry is still within its 60 s
        print(f"{label}: at 30 s monotonic serves {mono.get('k')!r}, wall serves {wall.get('k')!r}")
        clocks.advance(40)  # 70 s in total: past the TTL
        print(f"{label}: at 70 s monotonic serves {mono.get('k')!r}, wall serves {wall.get('k')!r}")
        assert mono.get("k") is None  # expired on time in both cases
        if step < 0:
            assert wall.get("k") == "v"  # keeps serving for about another hour past its TTL
        else:
            assert wall.expired_deleted == 1 and wall.get("k") is None  # dropped early, at 30 s


if __name__ == "__main__":
    try:
        main()
    except AssertionError:
        print("FAILED: a TTL expectation did not hold", file=sys.stderr)
        raise
    print("ok")
