---
title: "Scheduling, fairness, and CPU affinity"
subtitle: "A scheduler turns a pile of runnable tasks into a sequence of CPU slices. Every policy trades waiting time, throughput, and fairness."
description: "Define turnaround and response time, see why run-to-completion causes convoys and why short slices cost switching, then place Linux's current scheduler, nice values, cgroup weights, and CPU affinity in that frame."
readingTime: "10 min"
---

A **scheduler** answers one question repeatedly: of the tasks that are ready to run, which gets a CPU next, and for how long? The kernel's mechanism for stopping one task and starting another is separate from this policy, and the policy is where trade-offs live.[^policy] Production symptoms usually appear as time spent in the *ready* state: a task that wants to run but is waiting for its turn.

## Metrics decide what "good" means

Two basic metrics pull in different directions. **Turnaround time** is completion time minus arrival time, so it favors finishing jobs. **Response time** is the time from arrival until the job first runs, so it favors interactivity.[^metrics] A policy that never preempts, like first-in-first-out, can make a short job wait behind a long one: the **convoy effect**.[^fifo] Time slicing in round-robin fashion improves response, but each switch has a cost, so the slice must be long enough to amortize it.[^rr]

The [simulation](/examples/os/sched_sim.py) uses one long batch job and three short web jobs on one abstract CPU. Times are abstract units, not milliseconds. Its output when run with Python 3.14 on macOS:

```text
run to completion               avg turnaround  106.0  avg response   77.2  worst web turnaround  112.0  switch overhead   0.0  finished at  115.0
round robin, slice 10           avg turnaround   42.2  avg response    9.8  worst web turnaround   22.0  switch overhead   0.0  finished at  115.0
round robin, slice 10, cost 1   avg turnaround   44.8  avg response   11.2  worst web turnaround   25.0  switch overhead   4.0  finished at  119.0
round robin, slice 1, cost 1    avg turnaround   61.2  avg response    2.5  worst web turnaround   38.0  switch overhead  21.0  finished at  136.0
```

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/scheduling-timelines.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/scheduling-timelines.svg" width="960" height="540" loading="lazy" alt="Two timelines of the same jobs. Under run to completion a 100-unit batch job runs first and three short web jobs run from time 100 to 115, so web-1 first runs 99 units after it arrives. Under round robin with slice 10 the web jobs run between times 10 and 25 and web-1 first runs 9 units after arrival. Text below summarizes simulated response time and switching overhead." />
  </a>
  <figcaption>Figure 1. Round robin shortens the web jobs' wait. Smaller slices raise switching overhead.</figcaption>
</figure>

The model also shows that responsiveness is not free: with a switch cost of 1, slice 1 reaches an average response of 2.5, but spends 21 units switching and finishes the work later. The numbers belong to this toy workload and say nothing about a real kernel's constants.

## How real schedulers get their information

A real scheduler does not know how long a job will run. The book's multi-level feedback queue (MLFQ) infers behavior from history: tasks that give up the CPU quickly, as interactive ones do, stay at high priority, and tasks that burn full slices drift down.[^mlfq] Naive versions can be gamed by a task that yields just before its slice ends, and they can starve low-priority work, so refinements add periodic boosts and better accounting of total time at a level.[^mlfq-gaming] That chapter is the older, general design. It is not a description of what Linux runs today.

On Linux, ordinary threads run under `SCHED_OTHER`, the default time-sharing policy, and real-time policies always take precedence over it.[^sched7] The `nice` value biases the share: in the current implementation each unit of difference scales the favoring by roughly a factor of 1.25, and a nice-19 task gets little CPU whenever other work competes.[^sched7] The fair-class scheduler was the Completely Fair Scheduler; the kernel began transitioning to EEVDF in Linux 6.6, which tracks a "lag" (CPU owed or overused) and chooses among eligible tasks by earliest virtual deadline, so tasks that request shorter slices can be favored for latency.[^eevdf] Version matters: do not assume the 2014 textbook's or an older man page's description of dynamic priority applies to the kernel you run.

In containers the scheduler is also given group-level knobs. In cgroup v2, `cpu.weight` distributes CPU in proportion among busy groups, while `cpu.max` sets a hard bandwidth cap per period.[^cgroup-cpu] A weight is a share under contention. A cap can throttle a group even when CPUs are idle. [Linux isolation: cgroups and namespaces](/os/#io-and-production) comes back to this distinction.

## Multiprocessors and affinity

With several CPUs, one global run queue is simple but its lock becomes a bottleneck as CPU counts grow, and tasks bounce between CPUs, discarding warm caches. Per-CPU queues scale better and keep **cache affinity**, but then need load balancing to avoid idle CPUs next to long queues.[^mp] Linux uses per-CPU runqueues with balancing; the exact balancing rules are version- and topology-dependent.

**CPU affinity** lets a program restrict the set of CPUs a thread may use. On Linux this is a per-thread mask set with `sched_setaffinity()`, and the thread is migrated if it is not already on an allowed CPU. The man page notes pinning can avoid cache-invalidation costs from migration, and also that cpuset cgroups can restrict the allowed set.[^affinity] A minimal Linux-only call, not compiled or run on the macOS host used for this lesson:

```c
cpu_set_t set;
CPU_ZERO(&set);
CPU_SET(2, &set);                       /* allow only CPU 2 */
if (sched_setaffinity(0, sizeof set, &set) != 0) {
    perror("sched_setaffinity");        /* syscall style: errno is set */
}
```

Affinity is a constraint, not a guarantee of speed. It stops the scheduler from using idle CPUs to absorb a burst.

## Failure trace: idle machine, slow worker

1. A latency-sensitive worker is pinned to CPU 2 to keep its caches warm.
2. A batch task is later allowed onto CPU 2 as well, for example by a default scheduling rule or another pin.
3. The scheduler cannot move the worker off CPU 2, and both are runnable. The worker spends time ready but not running. Whole-host CPU utilization looks modest because the other CPUs are idle.
4. Tail latency rises with no change in CPU use by the worker or its code.

<figure class="lesson-figure" tabindex="0" aria-label="A pinned worker waiting on a busy CPU while other CPUs are idle">
  <a href="/images/notebooks/os/pinned-cpu-ready-queue-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/pinned-cpu-ready-queue-trace.svg" width="960" height="540" loading="lazy" alt="Four CPU rows over the same time: CPUs 0, 1 and 3 are idle while CPU 2 alternates between a batch task and the pinned worker, which is ready but waiting whenever the batch task holds CPU 2." />
  </a>
  <figcaption>Figure 2. The same trace over time: three idle CPUs cannot help, because the worker may run only on CPU 2. Slice lengths are invented.</figcaption>
</figure>

Evidence for this is per-CPU utilization together with a measure of run-queue wait. On Linux, pressure stall information (PSI) reports the share of time tasks were stalled waiting for CPU.[^psi] Removing the pin, or isolating the batch task, fixes it.

<details class="knowledge-check">
<summary>Average turnaround is lowest under one policy, but interactive users complain about lag. Which metric are they feeling, and what knob trades it against throughput?</summary>

They are feeling response time: how long a ready task waits to first run or to run again. Shorter time slices, or a scheduler that favors tasks that yield often, improve it, at the price of more context switches and a possible increase in total completion time.

</details>

**Takeaway:** scheduling is a policy over ready tasks, judged by response, turnaround, and fairness at once. Short slices help interactivity but cost switching, nice values and cgroup weights are shares under contention, caps throttle even idle CPUs, and affinity trades load balancing for locality. Check which scheduler and cgroup settings your kernel actually uses before applying any textbook rule.

## References

[^policy]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 4 "The Abstraction: The Process," footers read as version 0.91, chapter-local p. 3 (PDF p. 48), "Separate policy and mechanism."
[^metrics]: OSTEP ch. 7 "Scheduling: Introduction," v0.91, chapter-local pp. 2-6 (PDF pp. 84-88). Workload assumptions, turnaround time, response time, and the first-in-first-out, SJF, STCF policies.
[^fifo]: OSTEP ch. 7 (v0.91), chapter-local pp. 2-4 (PDF pp. 84-86), FIFO and the convoy effect.
[^rr]: OSTEP ch. 7 (v0.91), chapter-local pp. 6-8 (PDF pp. 88-90), round robin and the amortization tip.
[^mlfq]: OSTEP ch. 8 "Scheduling: The Multi-Level Feedback Queue," v0.90, chapter-local pp. 1-3 (PDF pp. 95-97). Priorities derived from observed behavior, rules 1 and 2.
[^mlfq-gaming]: OSTEP ch. 8 (v0.90), chapter-local pp. 5-8 (PDF pp. 99-102): starvation, gaming the scheduler, priority boost, better accounting.
[^sched7]: Linux man-pages 6.19, [sched(7)](https://man7.org/linux/man-pages/man7/sched.7.html), "SCHED_OTHER" and "The nice value" (the factor-of-1.25 statement is the man page's description of the current implementation after Linux 2.6.23; the page itself says the effect varies across kernel versions).
[^eevdf]: Linux kernel documentation, [EEVDF Scheduler](https://docs.kernel.org/scheduler/sched-eevdf.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): transition from CFS to EEVDF began in 6.6; lag, eligibility, virtual deadlines, and per-task slice requests via `sched_setattr()`.
[^cgroup-cpu]: Linux kernel documentation, [Control Group v2](https://docs.kernel.org/admin-guide/cgroup-v2.html), CPU controller: `cpu.weight` (default 100, range 1-10000), `cpu.max` (`$MAX $PERIOD`, default `max 100000`), and the fair-class-only scope.
[^mp]: OSTEP ch. 10 "Multiprocessor Scheduling (Advanced)," v0.91, chapter-local pp. 4-9 (PDF pp. 120-125) on cache affinity, single-queue and multi-queue scheduling; the Linux note appears in section 10.6 (PDF p. 126). The statement about current Linux balancing is a generalization; verify against kernel documentation for the version in use.
[^affinity]: Linux man-pages 6.19, [sched_setaffinity(2)](https://man7.org/linux/man-pages/man2/sched_setaffinity.2.html): per-thread CPU mask, migration to an allowed CPU, avoided cache invalidation from migration, and the cpuset restriction. Linux-specific.
[^psi]: Linux kernel documentation, [PSI - Pressure Stall Information](https://docs.kernel.org/accounting/psi.html): `/proc/pressure/cpu` reports the share of time tasks were stalled, with `some` and `full` lines; `cpu` `full` is reported as zero at the system level for compatibility.
