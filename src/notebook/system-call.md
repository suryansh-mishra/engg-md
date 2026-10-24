---
title: "System call"
description: "The controlled way a user program asks the kernel to do something privileged."
---

A system call is the interface through which a user-space program requests a service from the kernel, such as reading a file, creating a process, or opening a socket. On Linux it is an entry point into the [kernel](/notebook/kernel/): the program puts the call number and arguments in registers, executes a special instruction, and the CPU switches to privileged mode, runs the kernel code, and returns a result or an error.[^syscalls] [^ostep] Programs normally call a C library wrapper, such as `read` or `open` in glibc, rather than issue the instruction themselves, so a library function is not necessarily a system call; `malloc` might not enter the kernel at all, and `printf` buffers before it calls `write`.[^intro] The common pitfall is treating system calls as free: the mode switch and the work have a cost, and calls like `read` can block until data arrives, which is where a thread spends its time in a slow server. Batching and buffering reduce how many are needed. See [Processes](/os/#processes) and [I/O and production](/os/#io-and-production).

[^syscalls]: Linux man-pages, [syscalls(2)](https://man7.org/linux/man-pages/man2/syscalls.2.html): the system call interface and glibc wrappers.
[^intro]: Linux man-pages, [intro(2)](https://man7.org/linux/man-pages/man2/intro.2.html): system calls as entry points into the kernel.
[^ostep]: R. Arpaci-Dusseau and A. Arpaci-Dusseau, Operating Systems: Three Easy Pieces (version 0.91, 2014), ch. 6 (PDF p. 71 onward): trap instructions and the return from a system call.
