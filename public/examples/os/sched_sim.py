"""Compare run-to-completion and time-sliced scheduling on one abstract CPU.

Times are abstract units, not milliseconds. The model has no I/O, one CPU, and an
optional fixed cost each time the CPU switches to a different job. It illustrates
the trade-off between response time and switching overhead; it is not a model of
any real kernel scheduler.

Run: python3 sched_sim.py
"""
from collections import deque
from dataclasses import dataclass

@dataclass
class Job:
    name: str
    arrival: float
    burst: float

JOBS = [
    Job("batch", 0, 100),
    Job("web-1", 1, 5),
    Job("web-2", 2, 5),
    Job("web-3", 3, 5),
]

def simulate(jobs, quantum, switch_cost):
    pending = sorted(jobs, key=lambda j: j.arrival)
    remaining = {j.name: j.burst for j in jobs}
    first_run = {}
    finish = {}
    ready = deque()
    clock = 0.0
    last = None
    overhead = 0.0
    i = 0

    def admit(now):
        nonlocal i
        while i < len(pending) and pending[i].arrival <= now:
            ready.append(pending[i])
            i += 1

    admit(clock)
    while len(finish) < len(jobs):
        if not ready:
            clock = pending[i].arrival
            admit(clock)
            continue
        job = ready.popleft()
        if last is not None and last != job.name:
            clock += switch_cost
            overhead += switch_cost
        first_run.setdefault(job.name, clock)
        run = min(quantum, remaining[job.name])
        clock += run
        remaining[job.name] -= run
        last = job.name
        admit(clock)
        if remaining[job.name] > 0:
            ready.append(job)
        else:
            finish[job.name] = clock
    return first_run, finish, clock, overhead

def report(label, quantum, switch_cost):
    first_run, finish, end, overhead = simulate(JOBS, quantum, switch_cost)
    turnaround = [finish[j.name] - j.arrival for j in JOBS]
    response = [first_run[j.name] - j.arrival for j in JOBS]
    web = [j for j in JOBS if j.name.startswith("web")]
    web_turn = [finish[j.name] - j.arrival for j in web]
    print(f"{label:<31} avg turnaround {sum(turnaround)/len(JOBS):6.1f}  "
          f"avg response {sum(response)/len(JOBS):5.1f}  "
          f"worst web turnaround {max(web_turn):6.1f}  "
          f"switch overhead {overhead:5.1f}  finished at {end:6.1f}")

if __name__ == "__main__":
    report("run to completion", float("inf"), 0.0)
    report("round robin, slice 10", 10, 0.0)
    report("round robin, slice 10, cost 1", 10, 1.0)
    report("round robin, slice 1, cost 1", 1, 1.0)
