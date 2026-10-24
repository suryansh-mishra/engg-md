"""Stable, salted bucketing with a monotonic ramp. Standard library only.

Run: python3 bucketing_ramp.py
"""
import hashlib
import json

BUCKETS = 10_000


def bucket(flag_key: str, unit_id: str) -> int:
    # JSON encodes the pair as a list, so ("flag:a", "b") and ("flag", "a:b")
    # cannot collide the way a plain "flag:unit" string would.
    key = json.dumps([flag_key, unit_id], separators=(",", ":"), ensure_ascii=False)
    digest = hashlib.sha256(key.encode("utf-8")).digest()
    return int.from_bytes(digest[:8], "big") % BUCKETS


def enabled(flag_key: str, unit_id: str, percent: float) -> bool:
    if not 0 <= percent <= 100:
        raise ValueError(f"percent must be between 0 and 100, got {percent}")
    return bucket(flag_key, unit_id) < percent * BUCKETS / 100


def main() -> None:
    users = [f"user-{i}" for i in range(100_000)]

    # Monotonic ramp: everyone enabled at 5% is still enabled at 25%.
    previous: set[str] = set()
    for percent in (1, 5, 25, 50):
        current = {u for u in users if enabled("new-checkout", u, percent)}
        assert previous <= current, "ramp-up removed a user"
        print(f"{percent:>3}% target -> {len(current) / len(users):.2%} enabled")
        previous = current

    # Repeat evaluation is stable because the input is the same.
    assert enabled("new-checkout", "user-42", 25) == enabled("new-checkout", "user-42", 25)

    # Different flags look uncorrelated if the hash behaves like a random function;
    # this is an approximation, not a guarantee for every possible input set.
    a = {u for u in users if enabled("flag-a", u, 50)}
    b = {u for u in users if enabled("flag-b", u, 50)}
    print(f"flag-a and flag-b overlap: {len(a & b) / len(users):.2%} (independent: about 25%)")

    # An unambiguous encoding keeps different (flag, unit) pairs apart.
    assert bucket("flag:a", "b") != bucket("flag", "a:b")
    for bad in (-1, 100.5):
        try:
            enabled("new-checkout", "user-1", bad)
        except ValueError:
            pass
        else:
            raise AssertionError("out-of-range percent was accepted")

    # Bucketing on a per-request id is a different design: the same user flips.
    flips = sum(
        enabled("new-checkout", f"user-1:req-{n}", 50)
        != enabled("new-checkout", f"user-1:req-{n + 1}", 50)
        for n in range(1000)
    )
    print(f"per-request unit: same user changed arm {flips} times in 1000 requests")


if __name__ == "__main__":
    main()
