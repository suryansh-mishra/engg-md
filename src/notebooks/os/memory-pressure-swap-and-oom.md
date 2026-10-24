---
title: "Memory pressure, swap, and OOM"
subtitle: "Running out of memory is a sequence, not an event. Reclaim, stalls, and finally a kill each leave different evidence."
description: "Understand how the kernel reclaims memory, what swap does and does not buy you, how cgroup limits change the story, and how to read pressure stall information before an out-of-memory kill."
readingTime: "9 min"
---

A service rarely goes from healthy to killed in one step. Long before the out-of-memory (OOM) killer runs, the kernel is reclaiming pages, tasks are waiting on that reclaim, and latency is already climbing. Reading the earlier steps is how you find the problem while it is still a slowdown.

## The escalation

The book's model of replacement is the right frame. The OS does not wait until memory is entirely full. It keeps a small amount free, and when free pages fall below a low watermark a background thread evicts pages until a high watermark is reached; it can also batch writes to swap.[^ostep-wm] Modern Linux follows the same shape with much more machinery, and the tunables are version-dependent.[^vm]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/memory-pressure-ladder.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/memory-pressure-ladder.svg" width="960" height="540" loading="lazy" alt="Four steps from top to bottom, each paired with what you can observe. Host free memory above its low watermark: little stall, unless a cgroup limit bites. Background reclaim: swap counters rise and the page cache shrinks. Direct reclaim or cgroup memory.high: the allocating task waits, memory pressure stall time rises, and major faults may rise. Reclaim cannot keep up or memory.max is hit: the OOM killer chooses a victim, visible in the kernel log and the cgroup oom_kill counter. A note says that without swap, dirty anonymous pages cannot be evicted, so the last step can come sooner." />
  </a>
  <figcaption>Figure 1. Memory pressure escalates. Early steps cost latency, the last one costs a process.</figcaption>
</figure>

What can be reclaimed depends on the page's type, which the previous lessons separated. Clean file-backed pages are cheap: drop them and read them again later. Dirty file pages must be written back first. **Anonymous** pages (heap, stacks) have no file behind them, so live dirty contents can only be evicted if there is swap to hold them.[^ostep-swap] Without swap, that part of the anonymous working set is effectively pinned, and reclaim has to take everything else it can, notably the page cache, which is often what your I/O performance depended on. The exceptions are anonymous pages the kernel can discard without writing: never-written zero pages, and pages an application marked with `MADV_FREE`, which the kernel may free under pressure.[^madvise]

## Swap is a trade, not a failure

Swap space is the backing store for evicted anonymous pages. In the book's classic model it is a region of disk, and touching a swapped-out page causes a **major fault** that blocks on disk I/O, as described in [TLBs, page faults, and working sets](/os/#memory).[^ostep-swap] Current Linux is broader. Swap can be a compressed RAM device such as zram, or have a compressed in-memory cache in front of it (zswap), and a recently swapped-out page may still sit in the swap cache. Touching such a page still faults, but it need not wait on a storage device, so do not assume every swap-in is a disk access: look at the fault type and the swap backend.[^zram] A little swap lets the kernel push out pages that have not been touched in a long time and keep more useful cache in RAM. A lot of swap activity means the working set no longer fits, and each fault now costs a decompression or a device access instead of a memory access.

`vm.swappiness` expresses the kernel's relative cost estimate of swap I/O versus filesystem paging, and lowering it does not disable swap: on current kernels the range is 0 to 200 and the value 100 treats them as equal cost.[^vm] The documentation itself says that the right value requires experiments and is workload-dependent. Do not copy a number from a blog post.

Thrashing is the failure mode of the working-set model: if the pages processes actively use exceed memory, the system spends its time paging. The book discusses early admission control and a kill-based response, and notes that Linux uses an OOM killer.[^ostep-thrash]

## Limits and the OOM killer

Allocation success is a policy decision. With the default heuristic overcommit mode, a large allocation can succeed even though the memory is not there yet, because physical pages are assigned on first touch.[^overcommit] That is why a `malloc` that returns non-null says nothing about whether the memory will be available when you write to it, and why the failure can show up later as a kill rather than as an allocation error.

When the kernel cannot reclaim enough, the OOM killer selects a victim. Each task has a badness score based on its estimated memory and swap use, adjusted by `oom_score_adj`, from -1000 (never select) to +1000.[^oom] The scale is relative to the allowed memory in context: a cgroup's limit, a cpuset, or the whole machine. This matters in containers: a process can be killed because its **cgroup** ran out, while the host has plenty of free memory.

In cgroup v2 there are two different limits with different consequences.[^cgroup]

| Control | Behaviour when exceeded | Invokes the OOM killer? |
| --- | --- | --- |
| `memory.high` | Tasks are throttled and pushed into heavy reclaim | No, and the limit can be breached under extreme conditions |
| `memory.max` | Reclaim is tried; if usage cannot be reduced, the OOM killer runs in that cgroup | Yes |
| `memory.low` / `memory.min` | Protect usage from reclaim (best effort for `low`) | Not applicable |

A pod or service with only `memory.max` goes from fine to killed with little warning in terms of configured thresholds, but not with none: reclaim inside the cgroup, rising `memory.pressure` and system PSI, and `memory.events` `max` counts can all appear before the kill. A `memory.high` below the max adds a configured throttling threshold, producing a phase an external monitor can act on; it is one early warning among several, not the only one. The `memory.events` file counts `high`, `max`, `oom`, and `oom_kill` events, making it the first place to look after an unexplained restart.[^cgroup]

## Reading pressure before the kill

Free memory and RSS are poor indicators, because a healthy cache looks like "used" memory. Pressure stall information (PSI) measures what matters: the share of time tasks were stalled waiting for a resource. `/proc/pressure/memory` has a `some` line (at least one task stalled) and a `full` line (all non-idle tasks stalled), with 10, 60, and 300 second averages and a cumulative total.[^psi]

The [example script](/examples/os/read_memory_pressure.py) reads the memory PSI file, selected `/proc/meminfo` fields, the overcommit mode, this process's `oom_score_adj`, and the current cgroup's `memory.max`, `memory.high`, and `memory.events`. It is Linux-only and was **not executed on Linux** here. On macOS it was run only to confirm it exits cleanly with a message that it has nothing to do. Availability varies: PSI can be disabled in a kernel build, and cgroup v1 hosts lack these v2 files.

## Failure trace: restarts with free host memory

1. A containerized service is restarted several times a day. The host dashboard shows 40% free memory, so nothing looks wrong.
2. Request latency spikes for seconds before each restart. Memory PSI `some` climbs while the container's `memory.current` sits near its `memory.max`.
3. `memory.events` shows `max` increasing, then `oom_kill`. The page cache and an in-process cache have been competing for the same limit.
4. Fix: size the limit for the worst-case working set plus cache, or bound the in-process cache. Using a `memory.high` below the max, plus an alert on PSI, converts the sudden kill into a visible slowdown.

<details class="knowledge-check">
<summary>A process uses 6 GB of a 16 GB machine, yet it was OOM-killed. Name two ways that can be true.</summary>

It may run in a cgroup whose `memory.max` is below 6 GB plus its page-cache charge, so the "allowed memory" was the cgroup limit and not the machine. Or it was the highest-scoring task after an `oom_score_adj` bias while the whole system was under pressure, with little swap to take anonymous pages. In both cases, checking `memory.events`, the kernel log, and PSI shows which one it was.

</details>

**Takeaway:** treat memory pressure as an escalation: watch stall time and swap activity, know which cgroup limit applies, and use `memory.high` or alerts so the OOM killer is the last step you hear about, not the first.

## References

[^ostep-wm]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 21 "Beyond Physical Memory: Mechanisms," footers read as version 0.90, chapter-local p. 7 (PDF p. 247), "When Replacements Really Occur," high and low watermarks and the background page daemon. Chapter 21 begins at PDF p. 241.
[^ostep-swap]: OSTEP ch. 21 (v0.90), chapter-local pp. 3-6 (PDF pp. 243-246), swap space, the present bit, and the page-fault control flow including blocking on disk I/O.
[^ostep-thrash]: OSTEP ch. 22 "Beyond Physical Memory: Policies" (v0.91), chapter-local p. 14 (PDF p. 263), thrashing and the OOM killer remark. Chapter 22 begins at PDF p. 250.
[^vm]: Linux kernel documentation, [Documentation for /proc/sys/vm](https://docs.kernel.org/admin-guide/sysctl/vm.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): `swappiness` semantics and range 0 to 200. Tunables and defaults vary by kernel version.
[^overcommit]: Linux kernel documentation, [Overcommit Accounting](https://docs.kernel.org/mm/overcommit-accounting.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): heuristic, always, and never modes.
[^madvise]: Linux man-pages 6.19, [madvise(2)](https://man7.org/linux/man-pages/man2/madvise.2.html), `MADV_FREE` (since Linux 4.5): the kernel may free the pages under memory pressure unless they are written again. Linux-specific.
[^zram]: Linux kernel documentation, [zram: Compressed RAM-based block devices](https://docs.kernel.org/admin-guide/blockdev/zram.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): pages written are compressed and stored in memory; usable as swap. The cgroup v2 document's `memory.stat` also lists `zswap`, `zswapped`, and `swapcached`. The book's chapter 21 describes only the disk-swap model.
[^oom]: Linux man-pages 6.19, [proc_pid_oom_score_adj(5)](https://man7.org/linux/man-pages/man5/proc_pid_oom_score_adj.5.html): badness score 0 to 1000 relative to allowed memory (cgroup limit, cpuset, mempolicy, or whole system), adjustment range -1000 to +1000.
[^cgroup]: Linux kernel documentation, [Control Group v2](https://docs.kernel.org/admin-guide/cgroup-v2.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): `memory.high`, `memory.max`, `memory.low`, `memory.min`, and `memory.events` fields.
[^psi]: Linux kernel documentation, [PSI - Pressure Stall Information](https://docs.kernel.org/accounting/psi.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): `/proc/pressure/{cpu,memory,io}`, `some` and `full` lines. Requires a kernel with PSI enabled.
