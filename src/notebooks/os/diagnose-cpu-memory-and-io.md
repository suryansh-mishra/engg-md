---
title: "Diagnose CPU, memory, and I/O pressure"
subtitle: "How to tell which resource a slow system is waiting on, what each common counter really measures, and where the numbers lie."
description: "Attribute latency to CPU, memory, or I/O contention using pressure-stall information, load average, getrusage counters, and cgroup statistics, and learn the caveats of each signal before you act on it."
readingTime: "10 min"
---

A slow service is a symptom. The cause is that something is waiting, and the useful question is what it is waiting for: a CPU, a page, or a device. Each earlier lesson in this course gives one mechanism. This one is about reading the counters that expose them, and about the ways those counters mislead.

## One question, three resources

For each resource, ask three things. Is it **busy**? Is work **queued** behind it? Are there **errors or kills**? Queueing is the important one, because a resource can be fully busy without hurting anyone, and a resource that is only half busy on average can still queue work in bursts, as the [tail latency lesson](/system/learn/tail-latency-and-saturation/) explains.

The counters that answer these questions come from different places, and each has a catch.

| Signal | Where it comes from | What it tells you | Catch |
| --- | --- | --- | --- |
| Load average | `/proc/loadavg`, `getloadavg` | Average number of tasks runnable (R) or waiting for disk I/O (D) over 1, 5, and 15 minutes on Linux[^loadavg] | Mixes CPU demand with uninterruptible waits, so it cannot say which. The meaning is not the same on every OS |
| `iowait` in `/proc/stat` | CPU time accounting | Idle CPU time that the kernel attributes to a task having I/O outstanding. It is not the sum of the times tasks waited for I/O[^stat] | The kernel's manual page says it is not reliable: the CPU itself does not wait, any other runnable task takes it and the idle time is not counted as `iowait`, attributing a waiting task to one CPU is hard on multicore machines, and the value can decrease[^stat] |
| Pressure stall information (PSI) | `/proc/pressure/{cpu,memory,io}` | Share of time tasks were stalled on that resource[^psi] | Linux only, needs a kernel with it enabled; system-level CPU `full` is undefined[^psi] |
| `getrusage` | Per process | CPU time, minor and major faults, block operations, context switches[^rusage] | Counts are per process and platform-specific; `ru_maxrss` is in KiB on Linux[^rusage] |
| cgroup counters | `cpu.stat`, `memory.events` | Throttling and limit events for one group[^cgv2] | Host totals can look healthy while one group is throttled |

PSI is the most direct signal of all of them. A `some` line reports the share of time at least some tasks were stalled on the resource, and a `full` line reports the share of time all non-idle tasks were stalled at once, which is the state where CPU cycles go to waste and the workload is thrashing.[^psi] The files report averages over 10, 60, and 300 seconds plus a cumulative stall time in microseconds, which can catch spikes the averages smooth out.[^psi] You can also register a trigger, such as 150 ms of stall in a 1 s window, and wait on it with `poll`, so you need not sample at all.[^psi]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/pressure-triage-flow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/pressure-triage-flow.svg" width="960" height="540" loading="lazy" alt="A symptom box leads to three columns for CPU, memory, and I/O. Each lists a signal, a way to confirm it, and a common confusion. A bottom band says to read host and per-cgroup views, compare with a baseline, form one hypothesis, change one thing, and measure again." />
  </a>
  <figcaption>Figure 1. Triage by resource: what to look for, how to confirm it, and the usual misreading.</figcaption>
</figure>

## What each resource looks like

**CPU.** Demand exceeds supply when runnable threads outnumber CPUs. Per process, high CPU time with few voluntary context switches and many involuntary ones points that way, because the scheduler keeps preempting work that wants to run.[^rusage] Under a cgroup quota the picture changes: the group can stall while the host idles, and the evidence is `nr_throttled` and `throttled_usec` in `cpu.stat`, as described in [the cgroup lesson](/os/#io-and-production).[^cgv2]

**Memory.** Allocated is not resident, and resident is not pressure, as the [memory lessons](/os/#memory) showed. The worrying signals are **major** faults, which waited on I/O, swap-in activity, sustained reclaim, and, for a cgroup, `high`, `max`, and `oom_kill` in `memory.events`.[^cgv2][^rusage] A burst of **minor** faults is not the same thing. It costs CPU time but no device wait.

**I/O.** Writes return early because they land in the page cache, so a fast `write` says little about the device, and a stall may only appear at `fsync`, writeback throttling, or a read that misses the cache.[^ostep-cache] Blocked tasks and per-device queue time are the evidence. A busy-looking percentage by itself does not distinguish a slow device from a healthy one with a deep queue.

## Run it

The [example](/examples/os/snapshot_pressure.py) runs four bounded phases in-process: a quarter-second CPU burn, first touch of 64 MiB, an 8 MiB write with `fsync`, and a 0.2 s sleep. It prints `getrusage` deltas for each and applies a rule-of-thumb label. On Linux it also reads load average and the three pressure files. Output from one run on macOS arm64 with Python 3.14:

```text
phase                 wall s   cpu s   minflt  majflt  inblk  outblk   vcsw  ivcsw
cpu burn               0.250   0.250        0       0      0       0      0      0
touch fresh memory     0.008   0.008     4098       0      0       0      0      0
write + fsync          0.003   0.002        7       0      0       0      8      0
sleep                  0.205   0.000        0       0      0       0      0      1
  cpu burn             -> CPU-bound: on-CPU nearly all the time
  touch fresh memory   -> memory: many minor faults, which cost CPU time but no I/O wait
  write + fsync        -> blocked voluntarily (I/O, lock, or sleep); counters do not say which
  sleep                -> mostly waiting, no resource counter explains it
platform is darwin: /proc/loadavg and /proc/pressure are Linux-only and were not read
```

What to take from it, with the caveats of one laptop run:

- The 64 MiB touch caused 4098 minor faults and no major ones. This host uses 16 KiB pages, so 64 MiB is 4096 pages. The cost showed up as CPU time, not as waiting.
- The write phase counted eight voluntary context switches and no block operations. Block counters are platform-specific, so zeros here do not mean the disk was idle. Plain `fsync` on macOS also does not flush the drive cache, as the [fsync lesson](/os/#io-and-production) noted.
- The sleep consumed almost no CPU and had no explanation in any counter. A task that sleeps, waits on a lock, or waits for the network looks the same in these counters, so they can only narrow the search.
- Involuntary context switch counts varied from 0 to dozens across runs, so treat them as noisy.

**Linux only, not executed here:** the `/proc/loadavg` and `/proc/pressure` section did not run on macOS. Only its parser was checked, against embedded sample text. Run it on a Linux host, ideally while generating load, to see the real figures.

## Failure trace

A service on an 8-CPU host shows a 1-minute load average near 20 and p99 latency spikes, while `top` shows the CPUs 15% busy.

1. Load of 20 on 8 CPUs suggests contention, but on Linux load includes tasks in uninterruptible sleep, so this may not be CPU demand.[^loadavg]
2. CPU pressure is near zero. I/O pressure `some` is high. Memory pressure is low.
3. Many tasks sit in `D` state in `/proc/<pid>/status`, waiting on a storage mount.[^status]
4. The conclusion is a stalled device or remote filesystem, not a lack of CPU. Adding CPUs would not have helped.

Reading only load average would have sent the investigation toward threads and CPU. The three PSI files separated the cases in seconds.

<details class="knowledge-check">
<summary>Knowledge check: a containerized service has p99 spikes, yet host CPU is 30% and host memory is mostly free. Which counters would you read first, and why?</summary>

Read the cgroup's own counters, not the host's. `cpu.stat` for `nr_throttled` and `throttled_usec` shows a CPU bandwidth cap stalling the group, and `memory.events` for `high`, `max`, and `oom_kill` shows a memory limit at work. Host totals hide per-group limits. Then check the group's pressure files if the kernel exposes them. Those counters make a group-level limit a likely cause quickly; if they are clean, application locks, the network or a dependency are the next candidates, and the evidence decides the order, not a fixed checklist.
</details>

**Takeaway:** Identify which resource tasks are stalled on before you tune anything. Prefer stall measures such as PSI and cgroup throttling counters over utilization and load average, remember that several common counters mix causes or are unreliable, and always read the limits of the group the workload actually runs in.

## References

[^loadavg]: Linux man-pages 6.19, [proc_loadavg(5)](https://man7.org/linux/man-pages/man5/proc_loadavg.5.html): the first three fields count jobs in the run queue (state R) or waiting for disk I/O (state D). See also [getloadavg(3)](https://man7.org/linux/man-pages/man3/getloadavg.3.html).
[^stat]: Linux man-pages 6.19, [proc_stat(5)](https://man7.org/linux/man-pages/man5/proc_stat.5.html): the `iowait` field and its stated reliability caveats. The page says the CPU does not wait and another task is scheduled when a CPU idles for outstanding task I/O. The "idle time attributed to pending I/O" definition is my summary of that accounting, not a quotation.
[^psi]: Linux kernel documentation, [PSI - Pressure Stall Information](https://docs.kernel.org/accounting/psi.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): `some` and `full`, the 10, 60, and 300 second averages, `total`, the CPU `full` note, and poll triggers.
[^rusage]: Linux man-pages 6.19, [getrusage(2)](https://man7.org/linux/man-pages/man2/getrusage.2.html): `ru_utime`, `ru_stime`, `ru_maxrss` (KiB), `ru_minflt`, `ru_majflt`, `ru_inblock`, `ru_oublock`, `ru_nvcsw`, `ru_nivcsw`.
[^cgv2]: Linux kernel documentation, [Control Group v2](https://docs.kernel.org/admin-guide/cgroup-v2.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): `cpu.stat` throttling fields and `memory.events`.
[^status]: Linux man-pages 6.19, [proc_pid_status(5)](https://man7.org/linux/man-pages/man5/proc_pid_status.5.html): the `State` field, including `D (disk sleep)`.
[^ostep-cache]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 40 "File System Implementation," footers read as version 0.91, chapter-local pp. 14-16 (PDF pp. 491-493), section 40.7 on caching and buffering. Chapter 40 begins at PDF p. 478.
