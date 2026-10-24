---
title: "Kernel"
description: "The privileged core of an operating system that manages hardware, memory, and scheduling."
readingTime: "6 min"
---

The kernel is easy to define and hard to see, because ordinary programs only meet it at its edges. Those edges are the useful part: every way into the kernel has a different cause, and each one tells you where a request's time went.

## The kernel as a referee you call

Think of the kernel as code that holds privileges your programs do not: it can program the memory-management hardware, talk to devices, and decide which thread runs next. Your code runs in user mode with those instructions disabled. Control crosses into the kernel in three ways.[^deep-kernel-ostep]

| Entry | Who causes it | Example | Whose time it is |
| --- | --- | --- | --- |
| System call | The program, on purpose | `read`, `write`, `mmap` | The calling thread's kernel time |
| Exception or fault | The program's instruction, by accident or by design | An invalid address, a page not yet mapped | The faulting thread |
| Interrupt | A device or timer, at any moment | Packet arrival, timer tick | Whatever was running, or the kernel itself |

The timer interrupt is how the kernel retakes the CPU from a program that never calls it, so under an ordinary time-sharing scheduler a loop with no system calls cannot hold the machine forever.[^deep-kernel-ostep] After servicing any entry, the kernel either returns to the same code, switches to another thread, or ends the process. The kernel is not a process you could find in a list; it is code and data that run in these situations, plus kernel threads that do background work.

<figure class="lesson-figure">
  <a href="/images/terms/kernel.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/kernel.svg" width="960" height="440" loading="lazy" alt="User-mode processes above a kernel-mode layer. A system call arrow and a fault arrow go down from user code into the kernel, and an interrupt arrow goes up from the hardware layer. The kernel layer holds the scheduler, memory management, files and drivers, and checks on user pointers." /></a>
  <figcaption>Control enters the kernel by a request, a fault, or an interrupt. Between entries, user code runs in user mode.</figcaption>
</figure>

## Experiment: the pointer the kernel will not trust

[kernel.c](/examples/terms/kernel.c) uses POSIX calls plus `MAP_ANON`. It was compiled with `-std=c11 -O2 -Wall -Wextra -Werror` and run three times on an Apple arm64 Mac; it has not been run on Linux. The first test passes `write` a pointer into a page mapped `PROT_NONE`:

```c
void *guard = mmap(NULL, page, PROT_NONE, MAP_PRIVATE | MAP_ANON, -1, 0);
errno = 0;
ssize_t bad  = write(fds[1], guard, 16);   /* the kernel must copy from this address */
ssize_t good = write(fds[1], "ok", 2);     /* the process is still alive */
```

```text
1. write() from a PROT_NONE page: returned -1, errno EFAULT; write() from a valid buffer: 2
2. where the time goes:
   compute in user mode   wall   316.5 ms   user   316.0 ms   sys     0.4 ms
   300000 small writes    wall   259.4 ms   user    32.8 ms   sys   226.5 ms
   wait 150 ms in poll()  wall   151.0 ms   user     0.0 ms   sys     0.0 ms
OK
```

Dereferencing that pointer in your own code would be a fault, and the usual outcome is a fatal signal. The kernel meets the same bad address while copying on your behalf, checks it, and reports `EFAULT`. On Linux, `write` documents that error for a buffer outside the accessible address space.[^deep-kernel-write] The caller survives and the next call works. A system call is a checked request, not a function call that borrows your privileges.

## Experiment: three kinds of waiting

Part 2 splits the time. The numbers are from the first of three runs. The compute row varied from 316 to 367 ms of wall time across the runs, while the write and wait rows stayed within 2 ms of each other. `getrusage` reports user time as time spent in user mode and system time as time spent in kernel mode.[^deep-kernel-rusage]

- **Computing** took about 316 ms of wall time and almost all of it was user time. The kernel was not involved except for the timer.
- **300,000 one-byte writes** moved most of the cost to system time: 227 ms of the 259 ms wall. Each call is cheap, but the entry and exit work is paid per call. Batching, as in [the system call note](/notebook/system-call/), reduces the number of entries.
- **Waiting in `poll`** took 151 ms of wall time and about zero CPU time of either kind. The thread was blocked inside the kernel and not scheduled, so nothing in the program was running, and a CPU profiler would show nothing.

The program checks that the wait used less than half its wall time as CPU. The thresholds are deliberately loose, since a loaded machine will change the other numbers.

## Two ways to misread this

The first is to treat a slow request as a busy one. If one request takes two seconds of wall time but its thread used only a few milliseconds of CPU, the missing time is waiting: for a disk, a lock, a socket, a CPU quota, or the scheduler. Compare wall time with CPU time for the same request or thread. A low aggregate CPU figure for the whole service does not prove this, because one hot core, a CPU quota (throttling), or coarse sampling can all hide a busy thread. [Diagnosing CPU, memory, and I/O](/os/diagnose-cpu-memory-and-io/) starts by separating the two.

The second is to treat a container as a small operating system. In ordinary Linux containers it is a process whose view is limited by namespaces and whose consumption is limited by cgroups, running on the one kernel of the host.[^deep-kernel-containers] Such a container has no kernel of its own to patch or crash independently, and a host-kernel panic takes down everything that shares that kernel, although not every kernel bug necessarily affects every container. Isolation is real, but it is enforced by that one kernel. (Virtual-machine-based sandboxes are a different design with their own guest kernel and are not covered here.)

## Related ideas

A [system call](/notebook/system-call/) is the deliberate entry; the rest of this note's table is what happens when you did not ask. [The OS boundary and system calls](/os/os-boundary-and-system-calls/) walks through the trap, the table of handlers the kernel installs at boot, and what happens on return.

<details class="knowledge-check">
<summary>A loop that never calls the kernel runs forever on one core. Why does the rest of the system still make progress?</summary>

A timer interrupt fires on a schedule and transfers control to the kernel whether or not the program asks. Under an ordinary time-sharing policy the kernel can then run its scheduler and give the CPU to another thread, so the loop never has to cooperate. This is why user code cannot keep the machine by never making a system call. The assumption matters: a real-time policy such as `SCHED_FIFO`, a higher priority, or CPU affinity choices can leave lower-priority work starved even though timer interrupts keep firing, because the scheduler is allowed to pick the same thread again. On an ordinary machine with other runnable threads, the looping thread gets a share, not all of the CPU.

</details>

## Takeaway

The kernel runs when a program calls it, a program faults, or hardware interrupts, and it does not trust what it is given. User time, system time, and waiting are different places a request can spend its life, so find out which one you are in before optimizing. A container on a shared host kernel shares that kernel's fate.

## References

[^deep-kernel-ostep]: R. Arpaci-Dusseau and A. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF, ch. 6 "Mechanism: Limited Direct Execution," as cited in the existing OS lessons (v0.91, chapter-local pp. 2–8, PDF pp. 70–76): user and kernel mode, traps and system calls, and the timer interrupt as the way to regain control. This note reuses those verified locations and did not re-read the book. The three-row table that groups the entry paths is this note's summary.
[^deep-kernel-write]: Linux man-pages, [write(2)](https://man7.org/linux/man-pages/man2/write.2.html), ERRORS, as retrieved: `EFAULT` when the buffer is outside the accessible address space. The behavior on macOS was observed by running the program, not taken from documentation.
[^deep-kernel-rusage]: Linux man-pages, [getrusage(2)](https://man7.org/linux/man-pages/man2/getrusage.2.html), as retrieved: `ru_utime` is time executing in user mode and `ru_stime` is time executing in kernel mode. POSIX specifies only these two fields.
[^deep-kernel-containers]: The existing lesson [Linux isolation: cgroups and namespaces](/os/linux-isolation-cgroups-and-namespaces/), which cites namespaces(7) and the cgroup v2 documentation: namespaces limit what a process sees, cgroups limit what it uses, both on the one shared kernel. The consequence that a host-kernel panic is shared by all containers on that host is this note's inference, scoped to ordinary Linux containers.
