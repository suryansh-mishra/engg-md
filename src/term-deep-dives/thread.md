---
title: "Thread"
description: "An independent flow of execution inside a process that shares the process's memory."
readingTime: "7 min"
---

"Shares the process's memory" is true, but it hides a split that matters in practice. Some state is private to each thread, some is shared by the whole process, and a pointer can cross the line between them without the compiler noticing. The experiment below puts one concrete case in each category.

## Private, shared, and merely separate

A thread owns what it needs to be a separate flow of control: a program counter, registers, a stack, a signal mask, and its own `errno`, plus other per-thread state such as the real-time scheduling policy and priority. What it shares with the other threads of its process is the address space (the heap, globals, and static data), the open descriptor table, the process ID, and signal dispositions.[^deep-thread-pthreads] Standard C adds thread storage duration: an object declared `_Thread_local` exists once per thread.[^deep-thread-c11]

The stack is the subtle one. Each thread has its own, but all of them sit in the same address space. A local variable is private by default only because no other thread has its address. Once you hand the address to another thread, it can read or write the variable for as long as the frame is alive. Separately allocated is not protected.

| State | Scope | Where it lives |
| --- | --- | --- |
| Local variable | One thread, unless its address is passed on | That thread's stack |
| `_Thread_local` object | One thread | Per-thread storage |
| `errno` | One thread | Per-thread; setting it in one thread does not change another's[^deep-thread-errno] |
| Global, `static`, heap object | All threads | Shared address space |
| Descriptor table, process ID | All threads | The process |

<figure class="lesson-figure">
  <a href="/images/terms/thread.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/thread.svg" width="960" height="440" loading="lazy" alt="Two threads inside one process, each with its own registers, thread-local value, errno, and stack, on either side of a shared region holding globals, heap, descriptor table, and process ID. A dashed arrow runs from thread B to a variable on thread A's stack." /></a>
  <figcaption>Each thread has private state, and the region between them is shared. A pointer can still cross into another thread's stack while its frame is alive.</figcaption>
</figure>

## Experiment: three things threads can and cannot see

[thread.c](/examples/terms/thread.c) is C11 with POSIX threads. It builds its events from a mutex and a condition variable instead of sleeps, so the schedule is the same on every run. The first worker function shows the private/shared split; both threads write before either reads, enforced by a two-party barrier:

```c
static _Thread_local int tls_value;
...
int local = r->id;                 /* on this thread's own stack */
r->stack_addr = (uintptr_t)&local; /* integer snapshot while the frame is alive */
tls_value = 10 + r->id;
errno = 100 + r->id;               /* per-thread, so no clash */
...
barrier2_wait(&both_wrote);        /* both have written; now read back */
r->tls_after = tls_value;
r->errno_after = errno;
```

```text
1. stack addresses differ: yes; TLS values 10 and 11; errno values 100 and 101
   thread 1 read the shared global written by thread 0: 42
2. a variable on thread A's stack went from 7 to 8, edited by thread B
3. threads that kept the address of the loop variable saw: 3 3 3
   threads that got their own argument saw: 0 1 2
OK
```

Compiled with Apple clang 21 at `-O2 -Wall -Wextra -Werror` and run three times on an Apple arm64 Mac, it printed this each time; a ThreadSanitizer build reported no warnings. It was not run on Linux.

Line 1 is the private side: after both threads had written, each still read back its own thread-local value and its own `errno`, while the global written by thread 0 was visible to thread 1. If `errno` were one variable per process, one thread's failed call would corrupt another's error code. Line 2 is the shared side: thread A kept a variable on its stack and thread B changed it through a pointer. This is legal because A's frame was still alive, and A did not return until B said it was done.

## A real failure: the loop variable whose address you passed

Line 3 replays a bug that appears in real code. A `for` loop creates workers and passes `&i` as each worker's argument. The workers are not guaranteed to read `*arg` before the loop moves on, so when they do read it they see whatever `i` holds by then: all 3 here, instead of 0, 1, and 2. In real code `i` is a plain `int`, so the reads also race with the loop's writes, which C leaves undefined. The program makes the variable atomic, so it is well defined, and uses a gate so the loop always finishes first. In the original bug the timing is not under your control, so the values vary from run to run. Copying the value into a per-thread argument, as in the second row of line 3, removes the shared object altogether.

The mirror-image bug is returning, or passing, the address of a local after its function has returned. Once a frame's lifetime ends, a pointer to it is indeterminate and any use is undefined.[^deep-thread-lifetime] The program deliberately does not run that case: its experiments keep the owning frame alive until the other thread is finished. A thread's stack variable is safe to share only while that thread has not left the function that owns it, and the rule that guarantees this is the synchronization, here the gate, not the address.

## What this does not claim

Sharing memory does not make threads automatically faster. Two threads that fight over one lock can run slower than one. And reading thread-local data from another thread is not the point of thread-local data; the experiment reads it back from the owning thread only. Use `_Thread_local` for per-thread scratch values, and join the thread before reading its results, because `pthread_join` is one of the operations POSIX lists as synchronizing memory.[^deep-thread-sync]

## Related ideas

A [process](/notebook/process/) gives each of these threads the one address space they share; `fork` copies it, thread creation does not. [Processes, threads, and context switches](/os/processes-threads-and-context-switches/) covers what the kernel keeps per thread and why switching between threads of one process is cheaper than switching between processes. For the rules that decide whether two accesses to the same object are a bug, read [Data races and happens-before](/os/data-races-and-happens-before/). The standard tool for protecting shared state is the [mutex](/notebook/mutex/).

<details class="knowledge-check">
<summary>A worker thread declares `int result;` inside its function and returns `&result` through pthread_exit. The main thread joins and reads it. Why is this wrong, and what should the worker return instead?</summary>

`result` lives on the worker's stack, and the worker's frame ends when it returns or exits, so the joined pointer refers to an object whose lifetime is over. The address space is shared, so the memory is still mapped, which makes the bug look as if it works. Return a heap-allocated value that the joiner frees, or write into storage the joiner owns and passed in as the argument. `pthread_join` then gives the joiner a safe view of what the worker wrote.

</details>

## Takeaway

A thread is a separate flow of control in a shared address space. Registers, stack, thread-local data, and `errno` are private by default; everything reachable by a pointer is shared, including a pointer into another thread's stack. Pass values, not the addresses of variables that will change or go away, and use synchronization to say when sharing is safe.

## References

[^deep-thread-pthreads]: Linux man-pages, [pthreads(7)](https://man7.org/linux/man-pages/man7/pthreads.7.html), as cited by the existing thread lesson: per-thread thread ID, signal mask, `errno`, alternate signal stack, and real-time scheduling policy and priority; process-wide descriptors, signal dispositions, and process ID. OSTEP ch. 26 "Concurrency: An Introduction" (v0.91, PDF pp. 284–285) gives the per-thread stacks in one address space; this note reuses that verified citation from the OS lessons and did not re-read the book.
[^deep-thread-c11]: cppreference.com, [Storage-class specifiers (C)](https://en.cppreference.com/w/c/language/storage_duration), as retrieved: `_Thread_local` gives thread storage duration, one distinct object per thread. This summarizes ISO C11; the standard is normative.
[^deep-thread-errno]: Linux man-pages, [errno(3)](https://man7.org/linux/man-pages/man3/errno.3.html), as retrieved: `errno` is thread-local and setting it in one thread does not affect its value in any other thread.
[^deep-thread-lifetime]: cppreference.com, [Lifetime (C)](https://en.cppreference.com/w/c/language/lifetime), as retrieved: automatic objects live for their block, and a pointer to an object whose lifetime ended is indeterminate. The explanation of the loop-variable failure as a schedule is this note's own analysis.
[^deep-thread-sync]: The Open Group, [POSIX.1-2024, Base Definitions §4.15.2 "Memory Synchronization"](https://pubs.opengroup.org/onlinepubs/9799919799/basedefs/V1_chap04.html), as cited by the existing data-races lesson: thread creation, join, and mutex operations are among the functions that synchronize memory.
