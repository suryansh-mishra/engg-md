---
title: "Thread"
description: "An independent flow of execution inside a process that shares the process's memory."
---

A thread is a unit of execution inside a process. All threads of a process share the same address space, open files, and process ID, so they can read and write the same variables. Each thread has its own program counter and registers, its own stack, and some per-thread state such as `errno` and its signal mask.[^pthreads] [^ostep] That sharing is the point and the hazard. Threads exchange data cheaply, but unsynchronized conflicting accesses, meaning two threads touching the same non-atomic memory with at least one writing, are a data race, which C treats as undefined behavior; concurrent reads, or properly synchronized or atomic accesses, are not.[^c11] A thread is not a separate [process](/notebook/process/), and it is not automatic parallelism: threads can run in parallel on several cores, but one that blocks, or contends for a lock, makes no progress. On Linux, `clone` lets a creator choose what is shared, and threads are implemented with it.[^clone] The common pitfall is sharing mutable state and hoping for the best; protect it with a [mutex](/notebook/mutex/), or avoid sharing. See [Concurrency](/os/#concurrency).

[^pthreads]: Linux man-pages, [pthreads(7)](https://man7.org/linux/man-pages/man7/pthreads.7.html): what threads share and what is per-thread.
[^ostep]: R. Arpaci-Dusseau and A. Arpaci-Dusseau, Operating Systems: Three Easy Pieces (version 0.91, 2014), ch. 26, "Concurrency: An Introduction" (PDF p. 284 onward): thread state and per-thread stacks.
[^clone]: Linux man-pages, [clone(2)](https://man7.org/linux/man-pages/man2/clone.2.html): flags such as `CLONE_VM` control what the new task shares.
[^c11]: ISO/IEC 9899:2011, draft [N1570](https://www.open-std.org/jtc1/sc22/wg14/www/docs/n1570.pdf), §5.1.2.4 ¶4 and ¶25: conflicting actions, and a data race as undefined behavior.
