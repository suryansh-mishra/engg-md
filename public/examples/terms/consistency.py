"""Consistency: the same histories judged by different guarantees.

A history lists transactions with start/end times, a client, and reads/writes on named keys (all keys
start at 0). `find_order` brute-forces every serial order of at most 6 transactions, optionally
requiring real-time order (strict serializability; for single-operation transactions on one key,
linearizability). The session checks assume one writer per key whose values only increase.
This is a tiny checker for hand-written histories, not a test tool for real databases.
Run: python3 consistency.py   (stdlib only, exits nonzero if an expectation fails)
"""
import itertools
import sys


def txn(client, start, end, *ops):
    return {"client": client, "start": start, "end": end, "ops": ops}


def find_order(history, real_time, initial=None):
    """Return a serial order in which every read sees the latest write, or None."""
    for order in itertools.permutations(range(len(history))):
        position = {t: i for i, t in enumerate(order)}
        if real_time and any(
            history[a]["end"] < history[b]["start"] and position[a] > position[b]
            for a in range(len(history))
            for b in range(len(history))
        ):
            continue
        state, ok = dict(initial or {}), True
        for t in order:
            for kind, key, value in history[t]["ops"]:
                if kind == "w":
                    state[key] = value
                elif state.get(key, 0) != value:
                    ok = False
        if ok:
            return order
    return None


def session_ok(history, own_writes):
    """Read-your-writes (own_writes=True) or monotonic reads (False), judged per client in start order."""
    for client in {t["client"] for t in history}:
        floor = {}  # the oldest value this client may still be shown for each key
        for t in sorted((t for t in history if t["client"] == client), key=lambda t: t["start"]):
            for kind, key, value in t["ops"]:
                if kind == "r" and value < floor.get(key, 0):
                    return False
                if (kind == "w") == own_writes:
                    floor[key] = max(floor.get(key, 0), value)
    return True


HISTORIES = {
    "healthy: write, then read it": [txn("A", 1, 2, ("w", "x", 1)), txn("B", 3, 4, ("r", "x", 1))],
    "other client reads old value after write": [txn("A", 1, 2, ("w", "x", 1)), txn("B", 3, 4, ("r", "x", 0))],
    "client reads own write as old": [txn("A", 1, 2, ("w", "x", 1)), txn("A", 3, 4, ("r", "x", 0))],
    "one client's reads go backward": [
        txn("W", 1, 2, ("w", "x", 1)),
        txn("C", 3, 4, ("r", "x", 1)),
        txn("C", 5, 6, ("r", "x", 0)),
    ],
    "write skew on two on-call flags": [
        txn("T1", 1, 5, ("r", "a", 1), ("r", "b", 1), ("w", "a", 0)),
        txn("T2", 2, 6, ("r", "a", 1), ("r", "b", 1), ("w", "b", 0)),
    ],
}
INITIAL = {"a": 1, "b": 1}  # both doctors on call; keys not listed start at 0

EXPECTED = {  # strict/linearizable, serializable, read-your-writes, monotonic reads
    "healthy: write, then read it": (True, True, True, True),
    "other client reads old value after write": (False, True, True, True),
    "client reads own write as old": (False, True, False, True),
    "one client's reads go backward": (False, True, True, False),
    "write skew on two on-call flags": (False, False, True, True),
}


def main():
    print(f"{'history':44s} strict  serial  RYW    mono")
    for name, history in HISTORIES.items():
        initial = INITIAL if name.startswith("write skew") else None
        verdict = (
            find_order(history, real_time=True, initial=initial) is not None,
            find_order(history, real_time=False, initial=initial) is not None,
            session_ok(history, own_writes=True),
            session_ok(history, own_writes=False),
        )
        print(f"{name:44s} " + "  ".join(f"{str(v):6s}" for v in verdict))
        assert verdict == EXPECTED[name], (name, verdict)


if __name__ == "__main__":
    try:
        main()
    except AssertionError:
        print("FAILED: a history was judged differently than expected", file=sys.stderr)
        raise
    print("ok")
