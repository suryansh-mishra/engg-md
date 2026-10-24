---
title: "Process"
description: "A running program with its own address space and resources; not the same as a thread."
---

A process is a running instance of a program together with the state the operating system keeps for it: its own address space, registers, open files, and an identity such as a process ID.[^ostep] Two processes running the same program are separate processes with separate memory, so one cannot overwrite the other's variables by accident. A process is not a thread. A process may contain one or more [threads](/notebook/thread/), which share its address space. On Unix, `fork` creates a new process that begins as a copy of its parent's state, and `exec` replaces that process's program with another.[^fork] The common pitfall is thinking a process is "the program": a program is a file, a process is its execution, and one program can have many processes. Another is assuming a child shares memory with its parent after `fork`; it gets a copy, so they communicate through pipes, sockets, files, or explicitly shared memory. See [Processes](/os/#processes).

[^ostep]: R. Arpaci-Dusseau and A. Arpaci-Dusseau, Operating Systems: Three Easy Pieces (version 0.91, 2014), ch. 4, "The Abstraction: The Process" (PDF pp. 46-47): machine state of address space, registers, and open files.
[^fork]: The Open Group, [POSIX.1-2024, `fork()`](https://pubs.opengroup.org/onlinepubs/9799919799/functions/fork.html), and Linux man-pages, [fork(2)](https://man7.org/linux/man-pages/man2/fork.2.html): the child is a copy of the parent process.
