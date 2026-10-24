"""Backpressure: a bounded queue only helps if the producer reacts to "full".

A discrete-time simulation (no threads, no clock): 4 workers that each need 2 ticks per job give a
capacity of 2 jobs per tick, while 3 new jobs arrive every tick for 100 ticks. Five admission policies
are compared on the same load. This models queueing; it is not a benchmark of any broker or server.
Run: python3 backpressure.py   (stdlib only, exits nonzero if an expectation fails)
"""
import sys
from collections import deque

WORKERS, SERVICE, ARRIVALS, TICKS, DEADLINE = 4, 2, 3, 100, 8
CAPACITY = WORKERS / SERVICE  # 2.0 jobs per tick, below the 3.0 offered
LIMIT = 10


def admit(policy, depth, busy):
    if policy == "unbounded":
        return True
    if policy in ("bounded, retry at once", "bounded, producer sheds"):
        return depth < LIMIT
    # Deadline admission: accept only if the job can finish inside the deadline, counting the
    # batches of WORKERS jobs ahead of it and the workers that are already busy.
    batches = -(-(depth + busy + 1) // WORKERS)
    return batches * SERVICE <= DEADLINE


def simulate(policy, preload=0):
    queue, busy, pool = deque([0] * preload), [], deque()  # preload: jobs accepted before tick 0
    stats = {"accepted": preload, "lost": 0, "attempts": 0, "rejections": 0, "max_depth": 0, "latencies": []}
    tick = 0
    while tick < TICKS or queue or busy or pool:
        offered = [tick] * ARRIVALS if tick < TICKS else []
        attempts, pool = list(pool) + offered, deque()
        for arrived in attempts:
            stats["attempts"] += 1
            if admit(policy, len(queue), len(busy)):
                queue.append(arrived)
                stats["accepted"] += 1
            else:
                stats["rejections"] += 1
                if policy == "bounded, retry at once":
                    pool.append(arrived)  # the producer ignores the signal and sends again next tick
                else:
                    stats["lost"] += 1  # the producer is told no, and its own caller is told no
        while queue and len(busy) < WORKERS:
            busy.append([queue.popleft(), SERVICE])
        stats["max_depth"] = max(stats["max_depth"], len(queue))
        for slot in busy:
            slot[1] -= 1
        stats["latencies"] += [tick + 1 - slot[0] for slot in busy if slot[1] == 0]
        busy = [slot for slot in busy if slot[1] > 0]
        tick += 1
    stats["max_latency"] = max(stats["latencies"])
    stats["late"] = sum(latency > DEADLINE for latency in stats["latencies"])
    return stats


def main():
    runs = {
        "unbounded": simulate("unbounded"),
        "bounded, retry at once": simulate("bounded, retry at once"),
        "bounded, producer sheds": simulate("bounded, producer sheds"),
        "deadline admission": simulate("deadline admission"),
        "admission + 40 already accepted": simulate("deadline admission", preload=40),
    }
    print(f"capacity {CAPACITY:.0f} jobs/tick, offered {ARRIVALS}/tick for {TICKS} ticks, deadline {DEADLINE} ticks")
    print(f"{'policy':34s} {'done':>5} {'lost':>5} {'attempts':>8} {'max depth':>9} {'max latency':>11} {'late':>5}")
    for name, s in runs.items():
        print(f"{name:34s} {len(s['latencies']):5d} {s['lost']:5d} {s['attempts']:8d} {s['max_depth']:9d} {s['max_latency']:11d} {s['late']:5d}")

    unbounded, retry, sheds, admission, preloaded = runs.values()
    assert unbounded["max_depth"] > 90 and unbounded["late"] > 100  # backlog and delay grow without limit
    assert retry["max_depth"] <= LIMIT and retry["attempts"] > 5 * ARRIVALS * TICKS  # bounded queue, ignored signal
    assert retry["late"] > 100 and retry["lost"] == 0  # the waiting moved to the producers
    assert sheds["max_depth"] <= LIMIT and sheds["lost"] > 0
    assert sheds["max_latency"] <= LIMIT / CAPACITY + SERVICE  # latency is bounded by depth / capacity + service
    assert admission["late"] == 0 and admission["lost"] > 0  # everything accepted met its deadline
    assert preloaded["late"] > 0  # jobs accepted before the limit existed are not rescued by admission control


if __name__ == "__main__":
    try:
        main()
    except AssertionError:
        print("FAILED: a backpressure expectation did not hold", file=sys.stderr)
        raise
    print("ok")
