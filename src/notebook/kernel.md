---
title: "Kernel"
description: "The privileged core of an operating system that manages hardware, memory, and scheduling."
---

The kernel is the part of the operating system that runs in privileged mode and controls the machine: it schedules processes onto CPUs, manages memory, drives devices, and enforces isolation between programs.[^ostep] Ordinary programs run in user mode, where they cannot execute privileged instructions or touch hardware directly; to use kernel services they make a [system call](/notebook/system-call/), which transfers control into the kernel and back.[^ostep] The kernel is not the whole operating system, which also includes shells, libraries, and tools, and it is not a process or a thread you can see in a list: it is code and data that run on behalf of processes, interrupts, or kernel threads. The common pitfall is thinking user programs run "inside" the kernel; they run in user mode, and the kernel runs only when called, interrupted, or scheduling. A slow request may be waiting in the kernel, such as blocked on I/O, not computing in your code. See [Processes](/os/#processes).

[^ostep]: R. Arpaci-Dusseau and A. Arpaci-Dusseau, Operating Systems: Three Easy Pieces (version 0.91, 2014), ch. 6, "Mechanism: Limited Direct Execution" (PDF p. 71 onward): user mode and kernel mode, traps, and system calls.
