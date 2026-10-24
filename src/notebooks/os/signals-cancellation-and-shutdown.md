---
title: "Signals, cancellation, and shutdown"
subtitle: "Signals are asynchronous notifications with coalescing and thread-targeting rules. Reliable shutdown turns them into ordinary control flow."
description: "Model signal generation, pending, blocking, and delivery; explain why handlers are so restricted; and build a bounded graceful shutdown around sigwait instead of work inside handlers."
readingTime: "10 min"
---

A **signal** is an asynchronous notification delivered to a process or a specific thread: a terminal interrupt, a child exiting, a broken pipe, a timer, a hardware fault, or a plain `kill()`. The book mentions signals briefly as part of the process API and points to deeper references; this lesson is about the behavior that makes shutdown code fragile in services.[^ostep-sig]

## What delivery actually means

For a signal sent to a process, the kernel marks it **pending**. It is delivered when the signal is not blocked: the process runs the default action, ignores it, or runs a handler. Several rules explain most surprises:[^signal7]

- **Standard signals coalesce rather than queue.** While a standard signal is blocked, the kernel records at most one pending instance. A later `sigwait()` (or unblocking) still receives that one notification, so a signal sent before the waiter arrives is not lost. But three sends become one delivery. Contrast a semaphore, which counts every post: a signal is a one-bit "at least one happened" flag per signal number, not a counter of events. (Real-time signals can queue with payloads, but are outside this lesson.)
- **Dispositions are per process**, but **masks are per thread**. A process-directed signal may be delivered to any thread that does not block it; if several do not, the kernel picks one arbitrarily. Hardware-fault signals such as `SIGSEGV` are directed to the faulting thread.
- `SIGKILL` and `SIGSTOP` cannot be caught, blocked, or ignored.
- Across `fork`, the child inherits dispositions and mask but has an empty pending set. Across `execve`, caught handlers reset to default, ignored signals stay ignored, and the mask and pending set survive.
- A blocked system call interrupted by a handler either restarts (with `SA_RESTART`, for the interfaces where that applies) or fails with `EINTR`. Code that does not loop on `EINTR` will see spurious failures. Linux also has cases where certain calls return `EINTR` after stop and continue without any handler, which POSIX does not sanction.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/signal-delivery-shutdown.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/signal-delivery-shutdown.svg" width="960" height="540" loading="lazy" alt="Top row: a generated signal sets a single pending flag, which is delivered once the signal is unblocked, to a handler, the default action, or a synchronous sigwait; repeats while blocked collapse into one. Bottom row: four boxes for a shutdown sequence, receiving SIGTERM in a waiting thread, stopping new work, draining in-flight work with a deadline, and closing and exiting. A dashed branch shows a supervisor sending an uncatchable SIGKILL when the deadline passes." />
  </a>
  <figcaption>Figure 1. Signal delivery coalesces. A clean shutdown is ordinary code with a deadline backstop.</figcaption>
</figure>

## Why handlers are so restricted

A handler can interrupt a thread at almost any instruction, including in the middle of `malloc`, `printf`, or code holding a lock. If the handler calls the same non-reentrant function, it sees inconsistent state. POSIX therefore lists a limited set of **async-signal-safe** functions, and Linux's `signal-safety(7)` explains the stdio example: a handler calling `printf` while the main code is updating the stdio buffer corrupts it. Functions that take locks internally are not on the list.[^safety] A handler that tries to take a mutex already held by the interrupted thread on the same thread deadlocks with itself.

The usual discipline is: **do almost nothing in the handler**. Set a flag, or write a byte to a pipe, and return. Everything else runs in normal code. A flag written by a handler and read by the same thread should be `volatile sig_atomic_t`. A flag read by *other* threads needs proper synchronization, such as `atomic_bool` or a lock, because `sig_atomic_t` only covers interruption by a handler in the same thread, not cross-thread visibility.

A handler that wakes an event loop through a "self-pipe" has three extra obligations. The write end must be **nonblocking**, because a blocking `write()` into a full pipe inside a handler can hang the thread that would have drained it. If `write()` fails with `EAGAIN`, the pipe is already full of wake-up bytes, so a wakeup is pending and the failure can be ignored. And the handler must save and restore `errno`, since the interrupted code may be between a failed call and its `errno` check:

```c
static int wake_fd; /* write end of a pipe, set O_NONBLOCK before the handler is installed */

static void on_signal(int sig)
{
    int saved_errno = errno;
    unsigned char b = (unsigned char)sig;
    ssize_t n = write(wake_fd, &b, 1); /* async-signal-safe */
    (void)n; /* EAGAIN means a wakeup is already pending; nothing else is safe to do here */
    errno = saved_errno;
}
```

This snippet is illustrative and was not compiled or run as a standalone program. A related pattern avoids handlers entirely by blocking the signal in all threads and receiving it synchronously, which is what the example below does and is simpler to get right.

## A graceful shutdown pattern

The [example](/examples/os/graceful_shutdown.c) blocks signals before creating threads (new threads inherit the mask), lets the main thread call `sigwait()`, then flips a flag and joins the workers:

```c
sigset_t term;
sigemptyset(&term);
sigaddset(&term, SIGTERM);
int rc = pthread_sigmask(SIG_BLOCK, &term, NULL);  /* before any thread starts */
/* ... create workers ... */
int sig;
rc = sigwait(&term, &sig);                         /* returns an error number */
atomic_store_explicit(&stop_requested, true, memory_order_release);
/* ... join every worker ... */
```

Note two API conventions: `pthread_sigmask()` and `sigwait()` return an error number rather than setting `errno`, unlike `sigprocmask()` and `kill()`, which return -1 and set `errno`.[^sigmask] Compiled with Apple clang 21 and run on macOS, and also under ThreadSanitizer with no report:

```text
sent SIGUSR1 3 times while blocked; consumed 1; still pending: no
received signal 15: draining
all 3 workers joined; completed work units: > 0 (exact count varies by run)
```

The first line is the coalescing rule on a real system: three sends, one consumption, nothing left. It also shows that the blocked signal *was* remembered: the later `sigwait()` consumed one pending notification, just not three. The program is bounded: the signal is self-sent after 100 ms and every thread is joined.

## Cancellation is cooperative

A shutdown request is only a request. Workers must check a flag between units of work, or wake from blocking waits when it changes, and some operations (a long `write`, a held lock) have no safe point to stop. A robust sequence is:

1. Receive the termination request in one place.
2. Stop accepting new work: close listeners, mark the queue closed, fail health checks.
3. Let in-flight work finish within a deadline you choose, and cancel or abandon what remains explicitly.
4. Flush and close resources in dependency order, then exit with a status that says whether it was clean.

External supervisors typically send a polite termination first and an uncatchable kill after a grace period. This part of the sequence is supervisor policy rather than an OS rule. Make the grace period longer than your normal drain time, and make drain time bounded by design. The bounded-queue lesson, [Condition variables and bounded queues](/os/#concurrency), builds the "closed" state that lets blocked workers wake and exit.

## Failure trace: restart that drops requests

1. A deploy sends `SIGTERM` to a service. The handler calls the logger, which takes a lock.
2. The signal lands in a thread holding the logger lock. The handler blocks on that same lock, and the process neither drains nor exits.
3. After the grace period the supervisor sends `SIGKILL`. In-flight requests are cut off mid-response.

The evidence is the gap between the termination time and the kill time in the supervisor's log, and a thread dump showing the handler waiting on a mutex. The fix is the pattern above: a handler that only sets a flag or does a nonblocking `write()` to a descriptor, or no handler and a `sigwait` thread.

<details class="knowledge-check">
<summary>A service receives three SIGHUP signals quickly and reloads its configuration only once. Is the signal system losing messages, and what changes if each reload request matters?</summary>

It is behaving as specified: standard signals coalesce while pending, so the count is not preserved, although one notification is retained. If each request carries meaning, use a mechanism with queueing and payloads, such as a control socket or pipe with explicit messages, and treat the signal at most as a wake-up hint.

</details>

**Takeaway:** signals are coalescing notifications (one pending bit per standard signal, not a count) with strict thread and handler rules. Block them early, receive them in one controlled place, set a flag, and run shutdown as ordinary code with a drain deadline. Handlers that must wake a loop write nonblockingly and preserve `errno`. Expect the supervisor's kill to arrive eventually.

## References

[^ostep-sig]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 5 "Interlude: Process API," footers read as version 0.91, chapter-local p. 8 (PDF p. 65), section 5.5 "Other Parts Of The API": `kill()` and the signals subsystem are introduced only briefly. The details in this lesson come from Linux and POSIX documentation, not the book.
[^signal7]: Linux man-pages 6.19, [signal(7)](https://man7.org/linux/man-pages/man7/signal.7.html): dispositions, process-directed versus thread-directed signals, non-queuing of standard signals, inheritance across `fork`/`execve`, and interruption of system calls. Linux-specific details are marked as such; the POSIX model is the common core.
[^safety]: Linux man-pages 6.19, [signal-safety(7)](https://man7.org/linux/man-pages/man7/signal-safety.7.html): async-signal-safe functions, the stdio example, and the two strategies (restrict the handler, or block signals around unsafe code).
[^sigmask]: Linux man-pages 6.19, [sigprocmask(2)](https://man7.org/linux/man-pages/man2/sigprocmask.2.html) (use in a multithreaded process is unspecified; use `pthread_sigmask(3)`) and [sigaction(2)](https://man7.org/linux/man-pages/man2/sigaction.2.html) for `SA_RESTART`. The error-number return of `pthread_sigmask` and `sigwait` follows the POSIX pthread convention (see pthread_sigmask(3) and sigwait(3)); the Linux pages for those two were not separately retrieved.
