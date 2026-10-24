---
title: "Processes, threads, and context switches"
subtitle: "A process is a protected resource container; a thread is a schedulable flow of control inside one. A context switch swaps the per-thread part."
description: "Separate what a process owns from what a thread owns, see what a context switch saves and what it must also change when the address space differs, and trace the fork-with-threads failure."
readingTime: "9 min"
---

A **process** is a running program together with the resources the kernel protects for it: an address space, open files, credentials. A **thread** is one flow of control, with its own program counter, registers, and stack, that runs inside a process. Many threads in one process see the same memory. That sharing is what makes threads useful for services and what makes them hard.

## What each one owns

The book's description of a process is its machine state: the memory it can address, its registers, and the files it has open.[^proc-state] A thread keeps its own program counter, registers, and stack, but it shares the address space with the other threads of its process, so it can read and write the same data.[^thread-intro]

That is the core, not the whole list. POSIX also makes several attributes per-thread: the thread ID, the signal mask, the `errno` variable, an alternate signal stack, and the real-time scheduling policy and priority.[^pthreads] Thread-local storage (`_Thread_local` in C11) gives each thread its own copy of a variable, and the kernel keeps per-thread scheduling state such as run state and, on Linux, CPU affinity. By contrast, signal dispositions, the descriptor table, the current directory, and `umask` are shared by the whole process.[^pthreads]

Where variables live follows from this. Automatic local variables normally sit in registers or on the thread's own stack. Globals, heap data, and `static` locals are shared unless declared thread-local.[^thread-stacks] The stacks themselves still sit in the one shared address space, so another thread that holds a pointer to your local variable can read or write it. "Own stack" means separately allocated and scheduled, not protected. Passing the address of a local to another thread is legal only while that frame is still alive.

Linux does not draw a hard line between the two in its system interface. Its `clone()` call lets the caller choose what the new task shares with its creator: the address space, the file-descriptor table, signal handlers, and more. Threads in one thread group report a single process ID, while each thread has its own thread ID.[^clone] That is a Linux implementation view; the portable POSIX picture is just "all threads of a process share one process ID."

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/process-thread-sharing.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/process-thread-sharing.svg" width="960" height="540" loading="lazy" alt="Process A contains shared code, heap, open files and page table, with two threads that each own registers, a program counter, a stack, thread-local storage, a signal mask and scheduling state. Process B is a separate box with its own address space. Below, a single-CPU timeline runs thread 1, then a switch to thread 2 that keeps the same page table, then a switch to process B that also changes the page table." />
  </a>
  <figcaption>Figure 1. Threads share their process's address space but keep per-thread state. A switch between processes has more to change.</figcaption>
</figure>

| Question | Threads of one process | Separate processes |
| --- | --- | --- |
| Memory | Shared by default | Private; shared only by explicit mapping or IPC |
| Descriptors | One table, shared | Copies of the parent's at `fork()`, then independent |
| A wild pointer write | Can corrupt any thread's data | Contained by the address space |
| A fatal fault such as an invalid access | Terminates the whole process by default | Terminates one process |
| Cheapest data exchange | Plain memory, with synchronization | Pipes, sockets, or shared mappings |

The crash row follows from shared fate: a fatal signal's default action applies to the process, so one thread's bad dereference takes the others with it.

## What a context switch does

The scheduler sometimes decides to run something other than the current task. The kernel then saves the outgoing task's registers (the book's example saves them in its process structure), restores the incoming one's, and switches kernel stacks, so that return-from-trap resumes the other task.[^switch] Between two threads of the same process this is all that is needed: no other address space has to be selected.[^thread-switch]

Between processes, the page table in use changes too, so cached address translations are either discarded or must be distinguished by an address-space tag, depending on the hardware and kernel. The scheduler's decision, kernel entry and exit, and cold caches after the switch add costs that never appear in the register copy itself. The book notes that system-call and switch latencies tracked processor speed upward, but that many OS operations are bound by memory bandwidth; its figures are dated (a 1996 Linux 1.3 measurement on a 200 MHz CPU).[^lmbench] Measure on the machine you care about; do not carry numbers over.

## Showing the sharing

[This short program](/examples/os/process_vs_thread.c) writes `42` to a global once from a forked child and once from a thread. It compiled and ran on macOS with Apple clang and printed:

```text
after child process wrote 42: parent sees 0
after thread wrote 42:        main sees   42
thread's getpid() == main's getpid(): yes
```

The thread version is not a data race even though two threads touch one variable: `pthread_join()` orders the thread's write before the main thread's read.

```c
rc = pthread_create(&thread, NULL, thread_main, NULL);
if (rc != 0) { /* rc is the error number, not errno */ }
rc = pthread_join(thread, NULL); /* after this, the thread's writes are visible */
```

The ordering comes from `join`, not from the passage of time. Why that distinction matters is the subject of [Data races and happens-before](/os/#concurrency).

## Failure trace: fork in a threaded program

1. A service has two threads. Thread B holds an application mutex while it updates a table.
2. Thread A calls `fork()` to launch a helper.
3. The child has exactly one thread, a copy of A. Linux documents that the whole address space is replicated, *including the state of mutexes*; thread B does not exist in the child.[^fork]
4. The child, still running the service's own code, locks that mutex. It is marked locked, and the only thread that would release it is gone. The child blocks forever.

Linux's guidance is that after `fork()` in a multithreaded program the child may safely call only async-signal-safe functions until it calls `execve()`.[^fork] Do the `exec` immediately, or use a spawn interface designed for it, rather than running arbitrary code in the child.

<details class="knowledge-check">
<summary>Two threads in one process, and two separate processes, each use an in-memory cache. When is synchronization required, and what does each design give up?</summary>

The two threads share one address space, so any cache access that can run concurrently with a write needs synchronization. Separate processes each hold a private copy, so there is no shared-memory race, but the caches can diverge, and a crash of one leaves the other's data intact. The threads share memory and fate; the processes isolate both and pay for any data exchange through IPC.

</details>

**Takeaway:** the process owns the protected resources; each thread owns its registers, stack, `errno`, signal mask, thread-local data, and scheduling state, and shares the rest, so threads share memory and fate. A thread's stack is private by convention only. A context switch saves and restores the per-thread state, and switching to another process also changes the address space. Avoid running application code in a forked child of a multithreaded program: only the calling thread survives, locked mutexes and all.

## References

[^proc-state]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 4 "The Abstraction: The Process," footers read as version 0.91, chapter-local pp. 2-3 (PDF pp. 47-48). Machine state of a process: address space, registers, and I/O information.
[^thread-intro]: OSTEP ch. 26 "Concurrency: An Introduction," v0.91, chapter-local pp. 1-2 (PDF pp. 284-285). A thread has its own PC and registers and shares the address space; thread control blocks; no page-table switch between threads.
[^thread-stacks]: OSTEP ch. 26 (v0.91), chapter-local p. 2 (PDF p. 285), Figure 26.1: one stack per thread in a shared address space. The remarks on `static` locals and thread-local variables are standard C behaviour, not from the book.
[^pthreads]: Linux man-pages 6.19, [pthreads(7)](https://man7.org/linux/man-pages/man7/pthreads.7.html), "Thread-specific attributes": per-thread thread ID, signal mask, `errno`, alternate signal stack, and real-time scheduling policy and priority; process-wide signal dispositions, descriptors, current directory, and `umask`. See also [errno(3)](https://man7.org/linux/man-pages/man3/errno.3.html): `errno` is thread-local.
[^clone]: Linux man-pages 6.19, [clone(2)](https://man7.org/linux/man-pages/man2/clone.2.html), description and `CLONE_THREAD`. Control over sharing the virtual address space, descriptor table and signal handlers; thread groups share a PID (the TGID) and have unique TIDs.
[^switch]: OSTEP ch. 6 "Mechanism: Limited Direct Execution," v0.91, chapter-local pp. 8-10 (PDF pp. 76-78). Saving and restoring registers and switching kernel stacks in the switch routine, with the xv6 code as an example. The paragraph is a summary, not the book's code.
[^thread-switch]: OSTEP ch. 26 (v0.91), chapter-local p. 1 (PDF p. 284): switching threads of a process does not require switching page tables.
[^lmbench]: OSTEP ch. 6 (v0.91), chapter-local p. 11 (PDF p. 79), "How long context switches take": 1996 lmbench figures for Linux 1.3.37 on a 200 MHz P6, and the observation about memory-bound OS operations. Historical figures. The page-table and cache-effects sentences are this lesson's own explanation of hardware-dependent behavior, not a quote of the book.
[^fork]: Linux man-pages 6.19, [fork(2)](https://man7.org/linux/man-pages/man2/fork.2.html), "Note the following further points": the child has a single thread; mutex and condition-variable state is replicated; only async-signal-safe functions are safe until `execve()` in a multithreaded program; descriptors share open file descriptions.
