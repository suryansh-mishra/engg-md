"""Cache deep dive: the miss ratio sets the load on the source, and a hit is only as fresh as its last fill.

This is a simulation: an in-process LRU copy in front of a counting dictionary, driven by a fixed
pseudo-random workload. It is not a Redis, CDN, or database cache.
Run: python3 cache.py   (stdlib only, exits nonzero if an invariant fails)
"""
import sys
from collections import OrderedDict

HIT_MS, MISS_MS = 1.0, 20.0  # illustrative costs, not measurements


class Source:
    """The authority. It counts how many reads reach it."""

    def __init__(self, data):
        self.data = dict(data)
        self.reads = 0

    def read(self, key):
        self.reads += 1
        return self.data[key]


class LruCache:
    """A rebuildable copy: it may lose any entry and never decides what is true."""

    def __init__(self, capacity):
        self.capacity, self.items = capacity, OrderedDict()
        self.hits = self.misses = 0

    def get(self, key, source):
        if key in self.items:
            self.items.move_to_end(key)
            self.hits += 1
            return self.items[key]
        self.misses += 1
        value = source.read(key)
        self.items[key] = value
        if len(self.items) > self.capacity:
            self.items.popitem(last=False)
        return value


def workload(n=2000, hot=8, universe=200):
    """80% of requests go to `hot` keys; the rest scan the long tail. Fully deterministic."""
    state, keys = 12345, []
    for _ in range(n):
        state = (state * 1103515245 + 12345) % 2**31
        pick = state % 100
        keys.append(pick % hot if pick < 80 else hot + (state >> 8) % (universe - hot))
    return keys


def run(capacity, keys):
    source = Source({k: f"v1-{k}" for k in range(200)})
    cache = LruCache(capacity)
    for key in keys:
        assert cache.get(key, source) == source.data[key]  # nothing changed, so every answer is right
    assert source.reads == cache.misses  # only misses reach the source
    ratio = cache.hits / len(keys)
    mean_ms = HIT_MS + (1 - ratio) * MISS_MS
    return ratio, source.reads, mean_ms


def main():
    keys = workload()
    print("capacity  hit ratio  source reads  mean ms")
    results = {}
    for capacity in (4, 16, 64):
        ratio, reads, mean_ms = run(capacity, keys)
        results[capacity] = (ratio, reads)
        print(f"{capacity:8d}  {ratio:9.3f}  {reads:12d}  {mean_ms:7.2f}")
    assert results[4][0] <= results[16][0] <= results[64][0]  # LRU never loses hits when it grows
    assert results[16][0] > 0.75  # the hot set fits, so most reads are hits

    # Source load follows the miss ratio: 90% -> 99% hits is a tenfold drop in source reads.
    per_1000 = {h: round(1000 * (1 - h / 100)) for h in (90, 99)}
    print("source reads per 1000 requests at 90% and 99% hits:", per_1000)
    assert per_1000[90] == 10 * per_1000[99]

    # The cache is not the authority: an empty cache must still give correct answers.
    source = Source({7: "v1-7"})
    cache = LruCache(4)
    assert cache.get(7, source) == "v1-7"
    source.data[7] = "v2-7"  # the source changes; nothing tells the cache
    stale = cache.get(7, source)
    cache.items.clear()  # lose every entry, as a restart would
    fresh = cache.get(7, source)
    print(f"hit after source change: {stale!r}; after losing the cache: {fresh!r}; source reads: {source.reads}")
    assert stale == "v1-7" and fresh == "v2-7" and source.reads == 2


if __name__ == "__main__":
    try:
        main()
    except AssertionError:
        print("FAILED: a cache invariant did not hold", file=sys.stderr)
        raise
    print("ok")
