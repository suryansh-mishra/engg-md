---
title: "Futex"
description: "A Linux kernel mechanism for waiting on a user-space word, used to build locks; not itself a mutex."
---

A futex, "fast userspace mutex", is a Linux kernel facility that lets threads wait on and wake a 32-bit word in memory. The word and its value live in user space; a thread uses an atomic operation there and enters the kernel only to sleep or wake others, when it must.[^futex2] In common library mutex implementations built on it, an uncontended lock or unlock is a user-space atomic operation with no system call, and the [system call](/notebook/system-call/) is paid on contention.[^futex7] A futex is not a mutex, a semaphore, or a condition variable: it is a building block from which libraries construct those, with the lock's rules defined in user space. It is also Linux-specific, with other systems offering different primitives, so portable code uses [pthreads](https://man7.org/linux/man-pages/man7/pthreads.7.html) rather than raw futex calls. The common pitfall is calling `futex` directly: correct use needs careful atomic updates and handling of spurious wakeups and races between checking and sleeping. Most programmers should use the library's [mutex](/notebook/mutex/). See [Concurrency](/os/#concurrency).

[^futex2]: Linux man-pages, [futex(2)](https://man7.org/linux/man-pages/man2/futex.2.html): the futex word, atomic compare-and-block, and kernel involvement only on contention; the call is Linux-specific.
[^futex7]: Linux man-pages, [futex(7)](https://man7.org/linux/man-pages/man7/futex.7.html): futexes as a building block for higher-level locking, mostly used through libraries.
