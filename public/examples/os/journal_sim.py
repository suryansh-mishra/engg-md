"""Crash-point simulator for a toy journaled filesystem.

This is a teaching model, not ext4 and not any real on-disk format. A file has
one block and an append adds a second. That update touches three structures: the
inode, the allocation bitmap, and the new data block. The model enumerates
every state a crash could leave on the "disk" and checks the recovered result.

Model of the device: writes are issued in epochs. A flush or barrier ends an
epoch. When power fails, every earlier epoch is fully persisted, and any subset
of the current epoch's writes may be persisted (a write cache can reorder).
Nothing here touches a real disk, and no real crash is triggered.

Scope: one transaction, one data block, and epochs that persist in order. "Old
state or new state" holds in this model only. The checksum mode still persists
the whole journal epoch (payload and commit) before the in-place epoch; the
checksum removes the barrier between payload and commit, not that later wait.
"""
import itertools
import zlib

OLD_DATA = "STALE"  # what a free block or unused journal slot held before


def initial_disk():
    return {
        "bitmap": frozenset({4}),
        "inode": (4,),
        "d4": "A",
        "d5": OLD_DATA,
        "jTxB": None,
        "jI": OLD_DATA,
        "jB": OLD_DATA,
        "jD": OLD_DATA,
        "jTxE": None,
    }


NEW = {"bitmap": frozenset({4, 5}), "inode": (4, 5), "d5": "B"}


def checksum(disk, keys):
    return zlib.crc32(repr([disk[k] for k in keys]).encode())


def journal_payload(disk, keys):
    return {k: disk[k] for k in keys}


def commit_record(keys):
    intended = initial_disk()
    intended.update({"jI": NEW["inode"], "jB": NEW["bitmap"], "jD": NEW["d5"]})
    return ("TxE", checksum(intended, keys))


def plan(mode):
    """Return the write epochs for each strategy."""
    in_place = {"inode": NEW["inode"], "bitmap": NEW["bitmap"], "d5": NEW["d5"]}
    meta_journal = {"jTxB": "TxB", "jI": NEW["inode"], "jB": NEW["bitmap"]}
    data_journal = dict(meta_journal, jD=NEW["d5"])
    if mode == "in-place, no journal":
        return [in_place]
    if mode == "data journal, barrier before commit":
        return [data_journal, {"jTxE": commit_record(["jI", "jB", "jD"])}, in_place]
    if mode == "data journal, no barrier, no checksum":
        return [dict(data_journal, jTxE=commit_record(["jI", "jB", "jD"])), in_place]
    if mode == "data journal, no barrier, checksum":
        return [dict(data_journal, jTxE=commit_record(["jI", "jB", "jD"])), in_place]
    if mode == "ordered metadata journal":
        return [dict(meta_journal, d5=NEW["d5"]), {"jTxE": commit_record(["jI", "jB"])},
                {"inode": NEW["inode"], "bitmap": NEW["bitmap"]}]
    if mode == "metadata journal, data unordered":
        return [meta_journal, {"jTxE": commit_record(["jI", "jB"])}, {"inode": NEW["inode"],
                "bitmap": NEW["bitmap"], "d5": NEW["d5"]}]
    raise ValueError(mode)


def crash_states(epochs):
    """Yield every disk image a crash could leave."""
    base = initial_disk()
    for epoch in epochs:
        keys = list(epoch)
        for size in range(len(keys) + 1):
            for subset in itertools.combinations(keys, size):
                state = dict(base)
                state.update({k: epoch[k] for k in subset})
                yield state
        base = dict(base)
        base.update(epoch)
    yield base


def recover(disk, mode):
    disk = dict(disk)
    if "journal" not in mode:
        return disk
    metadata_only = "metadata" in mode
    keys = ["jI", "jB"] if metadata_only else ["jI", "jB", "jD"]
    commit = disk["jTxE"]
    if disk["jTxB"] != "TxB" or commit is None:
        return disk
    # Only the checksum mode validates the transaction; the others rely on the
    # commit record being written after a barrier, or trust it outright.
    verify = mode.endswith(", checksum")
    if verify and commit[1] != checksum(disk, keys):
        return disk
    disk["inode"], disk["bitmap"] = disk["jI"], disk["jB"]
    if not metadata_only:
        disk["d5"] = disk["jD"]
    return disk


def classify(disk):
    inode, bitmap = disk["inode"], disk["bitmap"]
    if not isinstance(inode, tuple) or not isinstance(bitmap, frozenset):
        return "corrupt metadata replayed from stale journal slot"
    if set(inode) - bitmap:
        return "inconsistent: inode points at a free block"
    if bitmap - set(inode):
        return "inconsistent: leaked block"
    if 5 in inode and disk["d5"] != "B":
        return "consistent metadata, wrong data"
    return "new state" if 5 in inode else "old state"


def run(mode):
    counts = {}
    for state in crash_states(plan(mode)):
        outcome = classify(recover(state, mode))
        counts[outcome] = counts.get(outcome, 0) + 1
    return counts


def prefixes(start, operations):
    """States visible after a crash following each completed atomic operation."""
    states = [dict(start)]
    for operation in operations:
        states.append(operation(dict(states[-1])))
    return states


def app_invariant_demo():
    """Each journaled operation is atomic, yet a multi-operation update is not."""
    def debit_a(state):
        state["a"] -= 10
        return state

    def credit_b(state):
        state["b"] += 10
        return state

    def move_in_one_record(state):
        state["a"] -= 10
        state["b"] += 10
        return state

    start = {"a": 100, "b": 0}
    for label, operations in (("two separate operations", [debit_a, credit_b]),
                              ("one replaced record", [move_in_one_record])):
        states = prefixes(start, operations)
        broken = sum(1 for s in states if s["a"] + s["b"] != 100)
        print(f"{label}: {len(states)} crash points, {broken} with a + b != 100")


def main():
    modes = [
        "in-place, no journal",
        "data journal, barrier before commit",
        "data journal, no barrier, no checksum",
        "data journal, no barrier, checksum",
        "ordered metadata journal",
        "metadata journal, data unordered",
    ]
    for mode in modes:
        counts = run(mode)
        total = sum(counts.values())
        print(f"{mode}: {total} crash states")
        for outcome in sorted(counts):
            print(f"    {counts[outcome]:>3}  {outcome}")
    app_invariant_demo()


if __name__ == "__main__":
    main()
