"""A toy model of retry amplification against a server with fixed capacity.

This is a deterministic arithmetic model, not a measurement of any real system.
Each tick a client sends new requests plus retries of last tick's failures. The server
serves up to CAPACITY requests per tick and rejects the rest, new requests first.
A rejected request is retried until it has made MAX_ATTEMPTS attempts. With a budget,
retries per tick are capped at BUDGET_RATIO of the new requests.
Run: python3 domain-retry-budget.py
"""

CAPACITY = 100
NEW_PER_TICK = 110
MAX_ATTEMPTS = 10
BUDGET_RATIO = 0.1
TICKS = 12


def simulate(use_budget):
    waiting = []  # attempt counts of requests that failed last tick and may retry
    rows = []
    for tick in range(1, TICKS + 1):
        retries = [a for a in waiting if a < MAX_ATTEMPTS]
        if use_budget:
            retries = retries[: int(NEW_PER_TICK * BUDGET_RATIO)]
        offered = [1] * NEW_PER_TICK + [a + 1 for a in retries]
        rejected = offered[CAPACITY:]
        rows.append((tick, len(offered), len(rejected)))
        waiting = rejected
    return rows


for label, budget in (("unbudgeted retries", False), (f"retries capped at {BUDGET_RATIO:.0%} of new", True)):
    print(label)
    print("  tick  offered  rejected")
    for tick, offered, rejected in simulate(budget):
        print(f"  {tick:>4}  {offered:>7}  {rejected:>8}")
    print()
