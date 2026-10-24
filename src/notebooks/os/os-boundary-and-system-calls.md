---
title: "The OS boundary and system calls"
subtitle: "User code cannot touch devices, other processes, or page tables directly. It asks the kernel, and the hardware makes that request a controlled jump."
description: "Follow one read() across user mode, the trap into the kernel, the trap table, and the return, then see where errno, blocking, and library wrappers fit in."
readingTime: "8 min"
---

A **system call** is the only sanctioned way for ordinary code to ask the kernel to do something privileged: read a file, create a process, map memory, send a packet. It looks like a function call in C, but it crosses a hardware-enforced boundary. Most production surprises with the OS, such as a call that blocks, fails with an odd code, or returns less than you asked for, are properties of that crossing.

## Why there is a boundary

Processors run code in at least two privilege levels. In **user mode** an application cannot issue I/O instructions or reprogram the machine; in **kernel mode** the operating system can. If any process could write the disk directly, no file-permission check would mean anything.[^lde-modes] The kernel therefore exposes a fixed menu of operations, and the hardware provides a special **trap** instruction that raises the privilege level and jumps into the kernel in the same step. A matching **return-from-trap** drops back to user mode.[^lde-modes]

The caller does not choose where the trap lands. At boot, the kernel registers handler addresses in a **trap table**, using a privileged instruction that user code cannot execute. If a program could name an arbitrary kernel address, it could jump past a permission check.[^lde-trap] Faults travel the same road: an illegal instruction or a bad memory access also traps into the kernel. What happens next depends on the cause. A page fault on memory that is legitimately mapped but not yet present, such as a first touch of an allocated page or a write to a copy-on-write page, is resolved by the kernel and the instruction simply restarts. An access that no mapping permits typically becomes a signal such as `SIGSEGV`, whose default action terminates the process unless the program handles it. A divide by zero or illegal instruction is handled similarly.[^lde-trap]

Entering the kernel is a **mode switch**: the same thread, on the same CPU, moves to kernel mode and back. It is not by itself a **context switch**. A context switch happens only if the kernel then decides to run a different task, for example because the call blocked or the scheduler preempted on the way out. A system call that returns immediately costs a mode switch and some cache and speculation side effects, but it does not change which thread owns the CPU.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/system-call-boundary.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/system-call-boundary.svg" width="960" height="540" loading="lazy" alt="Two horizontal bands, user mode above and kernel mode below. In user mode, the application calls read, which reaches a C library wrapper that puts the call number and arguments in registers and executes a trap instruction. An arrow goes down to a hardware trap box in kernel mode that saves user state, enters kernel mode, and jumps through a trap table installed at boot. The kernel handler validates and does the work. Return from trap restores state, and an arrow goes up to the wrapper return box, which returns a count or minus one with errno set." />
  </a>
  <figcaption>Figure 1. One read(): the wrapper, the trap, the kernel handler, and the return path.</figcaption>
</figure>

## What the library does

The `read()` you call is usually a thin library function. It places the system-call number and arguments where the kernel's calling convention expects them and executes the trap instruction.[^lde-wrapper] On Linux architectures that return errors in the result register, the kernel reports failure as a negative error number; the C library negates it, stores it in `errno`, and returns `-1` to you. Some architectures signal failure with a separate error flag instead, and the wrapper hides that difference.[^syscalls] That is the origin of the familiar convention: **a failed system call returns -1 and sets `errno`**.

Two consequences matter in real code:

- `errno` is only meaningful immediately after a failing call. Logging, allocation, or another library call in between can overwrite it. Copy it into a local first.
- Some calls never enter the kernel. On Linux, the kernel maps a small shared object, the **vDSO**, into every process so that frequent, read-only operations (the time of day is the classic one) can run in user space without a trap.[^vdso] "Every library call that sounds like a service enters the kernel" is false; so is the reverse, and even a call that does enter the kernel is only a mode switch unless the scheduler picks another task.

The kernel can also run without being asked. Hardware timer interrupts return control to the kernel even when a process never makes a system call, which lets the scheduler preempt a loop that spins forever.[^lde-timer] A system call is one of several ways into the kernel, not the only one.

| Entry into the kernel | Who initiates it | Typical result |
| --- | --- | --- |
| System call (trap) | The running program, deliberately | Work done on its behalf; may block it |
| Fault or exception | The running instruction (page fault, bad address, divide by zero) | Often resolved and restarted (demand paging, copy-on-write); an invalid access becomes a signal that may terminate the process |
| Timer or device interrupt | Hardware | Scheduler runs; another task may be chosen |

## Two error conventions in one program

Mixing conventions is a common source of wrong diagnostics. POSIX thread functions do not use `errno`: they return zero on success and an error number on failure.[^posix-mutex] The complete example below [prints both side by side](/examples/os/error_conventions.c). It compiled and ran on macOS with Apple clang; its output was:

```text
open: returned -1, errno=2 (No such file or directory)
pthread_mutex_unlock on an unlocked mutex: returned 1 (Operation not permitted), errno=0
```

The second line shows an error-checking mutex reporting `EPERM` through the return value while `errno` stays 0. Calling `perror()` after a failed `pthread_mutex_lock()` would print whatever stale value `errno` held.

```c
int rc = pthread_mutex_unlock(&mutex);
if (rc != 0) {
    fprintf(stderr, "unlock: %s\n", strerror(rc)); /* use rc, not errno */
}
```

## Failure trace: the clobbered errno

A service reads from a nonblocking socket and wants to retry on `EAGAIN`:

1. `read()` returns `-1` and the wrapper sets `errno = EAGAIN`.
2. The code calls a logging function before checking. The logger allocates memory or writes to a descriptor, and one of those calls succeeds or fails in a way that changes `errno`.
3. The branch `if (errno == EAGAIN)` now tests the logger's leftover value, so a harmless would-block looks like a real failure and the connection is dropped.

The fix is mechanical: `int saved = errno;` on the line after the failing call, then test `saved`.

<details class="knowledge-check">
<summary>A thread calls pthread_mutex_lock(), the call fails, and the log line prints "Success" from perror(). What went wrong?</summary>

`pthread_mutex_lock()` returns the error number directly and does not set `errno`, so `perror()` reported an earlier, unrelated value (here zero). Use the return value: `strerror(rc)` with `rc` from the call.

</details>

**Takeaway:** a system call is a hardware-assisted jump to code the kernel chose at boot. The library wrapper hides the trap and turns the kernel's error code into `-1` plus `errno`. Read `errno` immediately, remember that pthreads return error numbers instead, and do not assume that every library call crosses the boundary or that the kernel only runs when asked.

## References

[^lde-modes]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 6 "Mechanism: Limited Direct Execution," footers read as version 0.91, chapter-local pp. 2-4 (PDF pp. 70-72). User and kernel modes; system calls; trap and return-from-trap. Explanation here is original.
[^lde-trap]: OSTEP ch. 6 (v0.91), chapter-local pp. 4-7 (PDF pp. 72-75). Trap table set at boot by a privileged instruction; caller cannot specify the jump target; the book describes the kernel terminating misbehaving processes. The resolved-page-fault case is not from this page; see the memory lessons. Linux man-pages 6.19, [signal(7)](https://man7.org/linux/man-pages/man7/signal.7.html): `SIGSEGV` (invalid memory reference) has a default action that terminates the process with a core dump, and hardware exceptions generate signals such as `SIGSEGV`, `SIGILL`, and `SIGFPE`.
[^lde-wrapper]: OSTEP ch. 6 (v0.91), chapter-local p. 4 (PDF p. 72), "Why system calls look like procedure calls": the library places arguments and number in agreed locations and executes the trap.
[^lde-timer]: OSTEP ch. 6 (v0.91), chapter-local pp. 7-8 (PDF pp. 75-76). Timer interrupt used to regain control from a non-cooperating process.
[^syscalls]: Linux man-pages 6.19, [syscalls(2)](https://man7.org/linux/man-pages/man2/syscalls.2.html), "System calls and library wrapper functions," read from the man7.org rendering. The page notes that some architectures use a separate error flag; elsewhere the kernel returns a negative error number and the wrapper negates it, sets `errno`, and returns -1. This is Linux/glibc behavior; other platforms differ in detail.
[^vdso]: Linux man-pages 6.19, [vdso(7)](https://man7.org/linux/man-pages/man7/vdso.7.html). The kernel maps the vDSO into user processes so frequently used calls can avoid the cost of entering the kernel. Linux-specific.
[^posix-mutex]: POSIX Programmer's Manual, [pthread_mutex_lock(3P)](https://man7.org/linux/man-pages/man3/pthread_mutex_lock.3p.html) (IEEE Std 1003.1-2017 text as rendered by man7.org), "RETURN VALUE" and "ERRORS": on failure an error number is returned; an error-checking mutex reports `EPERM` when a thread unlocks a mutex it does not own.
