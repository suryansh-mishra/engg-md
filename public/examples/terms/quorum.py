"""Quorum: what R + W > N does and does not guarantee.

Everything here is a deterministic simulation over a fixed set of replicas, each holding one
(version, value) pair. It is not Dynamo, Cassandra, or any real product.
Run: python3 quorum.py   (stdlib only, exits nonzero if an expectation fails)
"""
import itertools
import sys


def subsets(replicas, size):
    return [set(c) for c in itertools.combinations(replicas, size)]


def every_read_meets_every_write(n, r, w):
    replicas = range(n)
    return all(rs & ws for rs in subsets(replicas, r) for ws in subsets(replicas, w))


def read(replicas, read_set):
    """Return the highest-versioned (version, value) among the replicas that answered."""
    return max(replicas[name] for name in read_set)


def write_back(replicas, targets, winner):
    """Install the winning (version, value) on each target unless the replica already holds a newer one."""
    for name in targets:
        replicas[name] = max(replicas[name], winner)


def read_arbitrary(replicas, read_set):
    """Wrong on purpose: return whichever replica sorts first, ignoring versions."""
    return replicas[sorted(read_set)[0]]


def main():
    # 1. Intersection depends on the sets, not on a majority: R=1, W=N meets; R=1, W=2 of 3 does not.
    for n in range(1, 6):
        for r in range(1, n + 1):
            for w in range(1, n + 1):
                assert every_read_meets_every_write(n, r, w) == (r + w > n), (n, r, w)
    assert every_read_meets_every_write(5, 1, 5) and not every_read_meets_every_write(3, 1, 2)
    print("checked N<=5: every read set meets every write set exactly when R + W > N")

    # 2. Overlap is not ordering: both read sets below include a replica that has v2, but only a
    # reader that compares versions returns it.
    replicas = {"A": (1, "old"), "B": (2, "new"), "C": (2, "new")}
    assert read(replicas, {"A", "B"}) == (2, "new")
    assert read_arbitrary(replicas, {"A", "B"}) == (1, "old")
    print("overlap needs versions: by version", read(replicas, {"A", "B"}),
          "first answer", read_arbitrary(replicas, {"A", "B"}))

    # 3. A partial write: v2 reached only A before the writer crashed. N=3, W=2, R=2 is still R + W > N.
    replicas = {"A": (2, "new"), "B": (1, "old"), "C": (1, "old")}
    first = read(replicas, {"A", "B"})
    second = read(replicas, {"B", "C"})
    assert first == (2, "new") and second == (1, "old")
    print("partial write: read {A,B} ->", first, "then read {B,C} ->", second)

    # Writing the winner back to a W-sized set before replying removes the regression here. A
    # read-sized set would not do in general: N=5, R=2, W=4 has R + W > N but two disjoint read sets.
    assert not every_read_meets_every_write(5, 2, 2) and every_read_meets_every_write(5, 2, 4)
    write_back(replicas, {"A", "B"}, first)
    assert read(replicas, {"B", "C"}) == (2, "new")
    print("N=5, R=2, W=4: reads can be disjoint:", not every_read_meets_every_write(5, 2, 2))
    print("after write-back to {A,B}: read {B,C} ->", read(replicas, {"B", "C"}))

    # N=5, R=2, W=4: v2 reached only A. Repair on a read-sized set can still regress; a W-sized,
    # version-guarded write-back leaves every later read set with a copy of v2 or newer.
    read_sets = subsets("ABCDE", 2)
    start = {"A": (2, "new"), "B": (1, "old"), "C": (1, "old"), "D": (1, "old"), "E": (3, "newer")}
    small = dict(start)
    write_back(small, {"A", "B"}, read(small, {"A", "B"}))
    assert read(small, {"C", "D"}) == (1, "old")
    big = dict(start)
    write_back(big, {"A", "B", "C", "D"}, (2, "new"))
    assert all(read(big, rs) >= (2, "new") for rs in read_sets)
    assert big["E"] == (3, "newer")
    write_back(big, {"E"}, (2, "new"))
    assert big["E"] == (3, "newer")
    print("N=5 R=2: R-sized repair, read {C,D} ->", read(small, {"C", "D"}),
          "| W=4 write-back, every read set >= v2:", all(read(big, rs) >= (2, "new") for rs in read_sets))

    # 4. Sloppy quorum: W=2 acked on {A, D}, where D is a stand-in; the later read of {B, C} misses it.
    replicas = {"A": (1, "old"), "B": (1, "old"), "C": (1, "old"), "D": (0, "")}
    acked = {"A", "D"}
    replicas["A"], replicas["D"] = (2, "new"), (2, "new")
    members = {"A", "B", "C"}
    assert len(acked) + 2 > len(members)
    assert not (acked & members & {"B", "C"})
    assert read(replicas, {"B", "C"}) == (1, "old")
    print("sloppy quorum: write acked on", sorted(acked), "read {B,C} ->", read(replicas, {"B", "C"}))

    # Hinted handoff later delivers to the real owners; until then the numeric R + W > N claim is false.
    replicas["B"] = replicas["D"]
    assert read(replicas, {"B", "C"}) == (2, "new")
    print("after handoff to B: read {B,C} ->", read(replicas, {"B", "C"}))
    print("ok")


if __name__ == "__main__":
    try:
        main()
    except AssertionError:
        print("FAILED: an expectation about quorums did not hold", file=sys.stderr)
        raise
