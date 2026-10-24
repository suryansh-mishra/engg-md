"""Caching strategies: crash a write path after each step and see what the store and cache hold.

This is a simulation of the step order of each strategy, using two dictionaries. It does not run
Redis or a database, and it does not model concurrent writers (see cache-invalidation.py for that).
Run: python3 caching-strategies.py   (stdlib only, exits nonzero if an expectation fails)
"""
import sys


def store_put(s):
    s["store"]["k"] = "v2"


def cache_put(s):
    s["cache"]["k"] = "v2"


def cache_delete(s):
    s["cache"].pop("k", None)


def ack(s):
    s["acked"] = True


def flush(s):
    s["store"]["k"] = s["cache"]["k"]


PATHS = {
    "write-through, store first": [("store write", store_put), ("cache write", cache_put), ("ack", ack)],
    "write-through, cache first": [("cache write", cache_put), ("store write", store_put), ("ack", ack)],
    "update store, delete key": [("store write", store_put), ("cache delete", cache_delete), ("ack", ack)],
    "write-around": [("store write", store_put), ("ack", ack)],
    "write-back": [("cache write", cache_put), ("ack", ack), ("flush", flush)],
}


def crash_run(steps, crash_before, cache_lost=False):
    """Start with k=v1 in both places; stop before step `crash_before` (len(steps) means no crash)."""
    state = {"store": {"k": "v1"}, "cache": {"k": "v1"}, "acked": False}
    for i, (_, apply) in enumerate(steps):
        if i == crash_before:
            break
        apply(state)
    if cache_lost:
        state["cache"].clear()  # the cache process or its memory is gone
    return state


def verdict(state):
    store, cache = state["store"].get("k"), state["cache"].get("k")
    if state["acked"] and store != "v2":
        return "acked, only in cache" if cache == "v2" else "ACKED WRITE LOST"
    if cache is not None and cache != store:
        return "cache ahead of store" if cache == "v2" else "cache stale"
    return "consistent"


def main():
    for name, steps in PATHS.items():
        print(name)
        for crash_before in range(len(steps) + 1):
            where = f"crash before {steps[crash_before][0]}" if crash_before < len(steps) else "no crash"
            state = crash_run(steps, crash_before)
            print(f"  {where:22s} store={state['store']['k']} cache={state['cache'].get('k')} acked={state['acked']!s:5} -> {verdict(state)}")

    through = PATHS["write-through, store first"]
    assert verdict(crash_run(through, 1)) == "cache stale"  # store committed, cache never updated
    cache_first = PATHS["write-through, cache first"]
    assert verdict(crash_run(cache_first, 1)) == "cache ahead of store"  # readers see a value the store lacks
    around = PATHS["write-around"]
    assert verdict(crash_run(around, 2)) == "cache stale"  # no crash at all, yet a cached old entry survives
    back = PATHS["write-back"]
    lost = crash_run(back, 2, cache_lost=True)  # acked, then the cache is lost before the flush
    print("write-back, ack then cache lost:", verdict(lost))
    assert verdict(lost) == "ACKED WRITE LOST"
    pending = crash_run(back, 2)  # same ack, cache survives, flush has not run yet
    assert verdict(pending) == "acked, only in cache"
    for name, steps in PATHS.items():  # with no crash, every path except write-around ends consistent
        expected = "cache stale" if name == "write-around" else "consistent"
        assert verdict(crash_run(steps, len(steps))) == expected, name


if __name__ == "__main__":
    try:
        main()
    except AssertionError:
        print("FAILED: a strategy did not behave as expected", file=sys.stderr)
        raise
    print("ok")
