---
title: "Linux isolation: cgroups and namespaces"
subtitle: "Why a container is not a small virtual machine: namespaces change what a process sees, cgroups change how much it may use, and neither does the other's job."
description: "Separate namespaces (visibility) from cgroup v2 controllers (weights, limits, and protections), read the actual limits a process runs under, and diagnose CPU throttling and memory-limit kills that the host's totals hide."
readingTime: "10 min"
---

"Containerized" is not one feature. On Linux it is a bundle of two unrelated kernel mechanisms plus filesystem and security configuration, all running on the one shared kernel. Namespaces decide what a process can see. Control groups, or cgroups, decide how much it may use. Mixing them up is the source of a steady stream of production incidents: a service that is "isolated" but starves its neighbours, or "limited" but still sees the whole host.

## Namespaces: a different view of the same kernel

A namespace wraps a global system resource in an abstraction, so processes inside it see their own instance of that resource.[^ns] The table lists the kinds that the manual page defines.[^ns]

| Namespace | What it separates |
| --- | --- |
| PID | Process IDs and which processes are visible |
| Mount | The set of mount points, hence the filesystem tree |
| Network | Devices, protocol stacks, ports |
| UTS | Hostname and NIS domain name |
| IPC | System V IPC and POSIX message queues |
| User | User and group ID mappings |
| Cgroup | The cgroup root directory that the process sees. It is a view: it does not hide the limits or load of ancestors outside it |
| Time | Boot and monotonic clock offsets |

A process's memberships are visible as symbolic links under `/proc/<pid>/ns/`. Two processes that share a namespace show the same identifier in that link.[^ns] A process leaves its namespaces through `clone` or `unshare` flags, or joins another's with `setns`. A detail worth knowing: after `unshare(CLONE_NEWPID)` the calling process is not moved into the new PID namespace. Only its children are, and the first child becomes PID 1 there.[^unshare]

None of this limits consumption. A process in a fresh PID, mount, and network namespace is still scheduled by the same kernel, uses the same CPUs, draws on the same pool of physical memory, and competes for the same disks. Namespaces are a view, not a quota.

## Cgroups: hierarchical budgets

A cgroup is a node in a tree. Processes belong to one cgroup, and controllers attached to that tree distribute resources among them. The kernel's cgroup v2 documentation describes four distribution models, and the controller files you will meet map onto them:[^cgv2]

| Model | Meaning | Example files |
| --- | --- | --- |
| Weight | Proportional share among active siblings; work-conserving | `cpu.weight`, `io.weight` |
| Limit | A ceiling; limits can be over-committed across siblings | `cpu.max`, `memory.max`, `io.max`, `pids.max` (counts tasks, including threads) |
| Protection | A floor honoured when others are reclaimed | `memory.min` (hard), `memory.low` (best effort) |
| Allocation | Exclusive amount; cannot be over-committed, so some settings are rejected | Realtime-policy CPU bandwidth |

The distinction between weight and limit is the one to internalise. `cpu.weight` has an effect only when CPUs are contended, because only active children take part in the split.[^cgv2] A group with a high weight on an idle host just runs. `cpu.max` is a bandwidth cap of the form `$MAX $PERIOD`, for example `50000 100000` for half a CPU, and it throttles the group even when the host is idle.[^cgv2] The ideas of proportional share and of capping it are close cousins of the share-based schedulers in the book's treatment of proportional-share scheduling, though Linux's actual scheduler and cgroup implementation have changed since then.[^ostep-share]

Memory has more steps than CPU, and they behave differently:[^cgv2]

- `memory.low` and `memory.min` protect a group's memory from reclaim, softly or hard.
- `memory.high` is a throttle. When usage passes it, the group's processes are slowed and forced into heavy reclaim. It never invokes the OOM killer, and the documentation notes the limit may be breached under extreme conditions.
- `memory.max` is the hard limit. If usage reaches it and reclaim cannot bring it down, the OOM killer runs **inside that cgroup**.

So a memory-limited service can be killed while the host has plenty of free memory. That is the [OOM and swap behaviour](/os/#memory) from earlier lessons applied at the cgroup boundary, with a separate set of counters in `memory.events`, including `oom_kill`.[^cgv2]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/isolation-vs-limits.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/isolation-vs-limits.svg" width="960" height="540" loading="lazy" alt="A process in the middle. On the left, namespaces for PID, mount, network, UTS, IPC, user, cgroup and time control the view. On the right, cgroup v2 controllers control usage: cpu weight and cpu max, memory protection, high and max, io weight and max, and pids max. Below, two cases: an isolated view with no limits can still consume host resources; limits with a shared view still see every process." />
  </a>
  <figcaption>Figure 1. Namespaces control what a process sees. Cgroups control how much it may use. A container runtime usually applies both.</figcaption>
</figure>

## Reading what you actually run under

The right way to know a container's limits is to read them from inside, not to trust the deployment manifest. But what you can read from inside is a **view**, and a cgroup namespace or a subtree mount hides the ancestors above it. Their limits still apply and cannot be inferred from here, so anything the process reads is a *visible bound*, not the effective limit.

The [example](/examples/os/inspect_isolation.py) lists the process's namespace identities, finds its cgroup from `/proc/self/cgroup` (the unified hierarchy appears as an entry with hierarchy ID `0`), and finds where cgroup v2 is mounted and what subtree the mount exposes from `/proc/self/mountinfo`, instead of assuming `/sys/fs/cgroup`. If no mount maps the process's path, it says so rather than guessing. Then it walks up only through the levels the mount exposes and reads `cpu.max`, `cpu.weight`, the memory files, `pids.max`, `memory.events`, and the throttling counters in `cpu.stat`.[^cgroups7][^cgv2] The output keeps four cases apart: the own cgroup's value, the tightest *visible* bound, `max` at every visible level (no visible limit, which is not proof of none above), and unknown because the file is absent or unreadable, with the reason. A missing file is never printed as `max`. For CPU it compares quota/period ratios across levels. That minimum is a long-run upper bound on CPU time, not an exact runtime or burst allowance, because levels can use different periods and `cpu.max.burst` exists. It is read-only, and it changes no limit.

**Not executed on Linux.** I ran it on macOS arm64, where there is no `/proc` or cgroup filesystem, so only the self-test ran. The self-test drives the Linux code path with fabricated files and mountinfo text: a full tree, a subtree mount, a cgroup-namespace root, a missing controller, an unmappable layout, an unreadable file (injected `PermissionError`), differing periods, and an escaped mount path. All assertions pass, but none of it was run against a real cgroup tree. Output from macOS:

```text
parser self-test on fabricated trees (full, subtree mount, cgroup namespace, missing controller, unmappable, unreadable): ok
platform is darwin: no namespaces or cgroups here, nothing else to read
```

Run it inside a Linux container or a systemd service to see real values. Expect cgroup v1 hosts to report no unified entry, and some environments to hide parts of the tree.

One output is worth predicting. The program prints `os.cpu_count()` and the scheduler affinity count next to the quota derived from `cpu.max`. A CPU bandwidth limit changes neither count, because it throttles run time rather than hiding CPUs. Software that sizes its thread pool from the CPU count on a host with many cores will therefore happily start far more runnable threads than its quota can run.

## Failure trace

A service is deployed with `cpu.max` of `100000 100000`, one CPU, on a 16-core host. It runs 16 worker threads.

1. Under load, the 16 threads together burn through the one-CPU budget in about a sixteenth of each 100 ms period, roughly 6 ms.
2. The kernel throttles the whole group until the next period starts. Requests in flight stall for most of each period.
3. Average CPU over a minute settles at about one core, around 6% of the 16-core host, even though the service is saturated its whole budget each period. The p99 latency shows stalls of tens of milliseconds.
4. `cpu.stat` shows `nr_throttled` and `throttled_usec` climbing, which is the evidence.[^cgv2]

Raising the limit, lowering the thread count to match the quota, or using `cpu.weight` instead of a hard cap resolves it, depending on whether you need a ceiling. See [tail latency and saturation](/system/learn/tail-latency-and-saturation/) for why throttling shows up in percentiles first.

<details class="knowledge-check">
<summary>Knowledge check: a container has its own PID namespace and memory.max set to 512 MiB, but the host has 64 GiB free. The container's main process is killed. What happened, and what would help?</summary>

The process reached its cgroup's `memory.max` and reclaim could not lower usage, so the OOM killer ran inside the cgroup. Free host memory is irrelevant to that limit. The PID namespace only changed what the process sees and had no say. Check `memory.events` for `oom_kill` and `max`. Remedies include raising the limit, reducing the process's footprint, and using `memory.high` for a throttle with external monitoring, accepting that it never kills by itself.
</details>

**Takeaway:** Namespaces give a process its own view of PIDs, mounts, networks and more. Cgroups give it weights, limits, and protections for CPU, memory, I/O and process count. A real workload needs both, and you should read the effective limits from inside the process.

## References

[^ns]: Linux man-pages 6.19, [namespaces(7)](https://man7.org/linux/man-pages/man7/namespaces.7.html): namespace types, their `CLONE_NEW*` flags, and the `/proc/<pid>/ns/` links.
[^unshare]: Linux man-pages 6.19, [unshare(2)](https://man7.org/linux/man-pages/man2/unshare.2.html): `CLONE_NEWPID` affects children, not the caller.
[^cgv2]: Linux kernel documentation, [Control Group v2](https://docs.kernel.org/admin-guide/cgroup-v2.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): the weight, limit, protection and allocation models, `cpu.weight`, `cpu.max`, `cpu.stat`, `memory.min`, `memory.low`, `memory.high`, `memory.max`, `memory.events`, `io.weight`, `io.max`, and `pids.max`.
[^cgroups7]: Linux man-pages 6.19, [cgroups(7)](https://man7.org/linux/man-pages/man7/cgroups.7.html): the `/proc/<pid>/cgroup` format, with hierarchy ID 0 for the version 2 hierarchy.
[^ostep-share]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 9 "Scheduling: Proportional Share," footers read as version 0.90, chapter-local p. 1 (PDF p. 107), proportional-share scheduling and shares. Chapter 9 begins at PDF p. 107.
