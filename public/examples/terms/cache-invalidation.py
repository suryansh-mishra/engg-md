"""Cache invalidation: try every interleaving of one reader fill and one writer invalidation.

A reader (miss, read the database, fill the cache) races a writer (commit, invalidate). The model keeps
each side's own step order and enumerates all 10 ways to interleave them. The cache and database are
dictionaries; each cache operation is atomic by construction. Against a real cache the guarded fill
would have to be one atomic server-side operation, which this program does not run or claim.
This is a bounded model with no tombstone expiry in the 10-run count; it is not a distributed guarantee.
Run: python3 cache-invalidation.py   (stdlib only, exits nonzero if an expectation fails)
"""
import itertools
import sys


class Cache:
    """key -> (version, value); value None marks a tombstone that remembers a version."""

    def __init__(self):
        self.entries = {}

    def live(self, key):
        entry = self.entries.get(key)
        return entry if entry and entry[1] is not None else None

    def put(self, key, version, value):
        self.entries[key] = (version, value)

    def delete(self, key):
        self.entries.pop(key, None)  # forgets which version was current

    def tombstone(self, key, version):
        current = self.entries.get(key)
        if current is None or current[0] < version:
            self.entries[key] = (version, None)

    def fill_not_older(self, key, version, value):
        current = self.entries.get(key)
        if current is None or version >= current[0]:
            self.entries[key] = (version, value)
            return True
        return False

    def expire_tombstones(self):
        self.entries = {k: e for k, e in self.entries.items() if e[1] is not None}


def interleavings(first, second):
    total = len(first) + len(second)
    for slots in itertools.combinations(range(total), len(first)):
        a, b = iter(first), iter(second)
        yield [next(a) if i in slots else next(b) for i in range(total)]


def scenario(fill, invalidate_after_commit, invalidate):
    """Return how many of the 10 interleavings leave a live cache entry older than the database."""

    def r_miss(w):
        assert w["cache"].live("k") is None

    def r_read(w):
        w["seen"] = (w["db"]["version"], w["db"]["value"])

    def r_fill(w):
        fill(w["cache"], "k", *w["seen"])

    def w_commit(w):
        w["db"].update(version=2, value="B")

    def w_invalidate(w):
        invalidate(w["cache"], "k", w["db"]["version"])

    writer = [w_commit, w_invalidate] if invalidate_after_commit else [w_invalidate, w_commit]
    stale = 0
    for order in interleavings([r_miss, r_read, r_fill], writer):
        world = {"db": {"version": 1, "value": "A"}, "cache": Cache(), "seen": None}
        for step in order:
            step(world)
        entry = world["cache"].live("k")
        stale += bool(entry and entry[0] < world["db"]["version"])
    return stale


def unconditional(cache, key, version, value):
    cache.put(key, version, value)


def main():
    results = {
        "delete after commit": scenario(unconditional, True, lambda c, k, v: c.delete(k)),
        "delete before commit": scenario(unconditional, False, lambda c, k, v: c.delete(k)),
        "version guard, delete forgets": scenario(Cache.fill_not_older, True, lambda c, k, v: c.delete(k)),
        "version guard + tombstone": scenario(Cache.fill_not_older, True, Cache.tombstone),
    }
    for name, stale in results.items():
        print(f"{name:32s} stale in {stale} of 10 interleavings")
    assert results == {
        "delete after commit": 1,
        "delete before commit": 6,
        "version guard, delete forgets": 1,
        "version guard + tombstone": 0,
    }

    # A finite tombstone lifetime is not a safety proof: a fill applied after expiry is accepted.
    cache = Cache()
    cache.tombstone("k", 2)
    cache.expire_tombstones()
    late = cache.fill_not_older("k", 1, "A")
    print("fill of version 1 after the tombstone expired accepted:", late)
    assert late

    # Versions must come from one monotonic source. A per-row counter that restarts after delete and
    # recreate looks older than the tombstone, so the guard refuses to cache the new row.
    cache = Cache()
    cache.tombstone("k", 3)
    accepted = cache.fill_not_older("k", 1, "recreated row")
    print("fill of recreated row at reset version 1 accepted:", accepted)
    assert not accepted


if __name__ == "__main__":
    try:
        main()
    except AssertionError:
        print("FAILED: an invalidation expectation did not hold", file=sys.stderr)
        raise
    print("ok")
