---
title: "System call"
description: "The controlled way a user program asks the kernel to do something privileged."
readingTime: "7 min"
---

A system call is a function-shaped request that crosses a privilege boundary, and each part of that sentence causes a common mistake. It looks like a function, so people assume every library function is one. It crosses a boundary, so people assume it always switches to another task. And its result travels through a convention, so error handling is easy to get subtly wrong.

## Library call, kernel entry, task switch

A system call has three separate steps that are often blurred together. The C library wrapper puts the call number and arguments where the kernel expects them. A trap instruction raises the privilege level and jumps to a kernel entry point. The kernel does the work and returns, or blocks the thread until the work can finish.[^deep-system-call-ostep] The first is ordinary user code; the second changes the CPU's mode; only in the third can the kernel decide to run something else.

That makes three different questions, and they have different answers.

| Call | Enters the kernel? | Task switch? |
| --- | --- | --- |
| `fputc` to a buffered stream | Typically only when the buffer fills or is flushed | Not caused by the call itself; the thread can be preempted at any instruction, and a flush can block |
| `write` | Always | Not required; a blocking write can sleep, and the scheduler can preempt at any time |
| `malloc` | Typically only when the allocator needs memory from the kernel | Possible even without a kernel request, for example on allocator lock contention or a page fault |

These answers assume the typical case: an uncontended allocator, a resident buffer, and an ordinary stream. Preemption can hit user code anywhere, so "no system call" never means "never descheduled".

A mode change is not a task switch. The kernel can finish a request, such as writing to `/dev/null`, and return to the same thread without scheduling anything else. A switch can follow when the call must wait, but also when the timer takes the CPU or something else becomes runnable. It is not required by the call. The notes on [the OS boundary and system calls](/os/os-boundary-and-system-calls/) cover the trap mechanism step by step.

<figure class="lesson-figure">
  <a href="/images/terms/system-call.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/system-call.svg" width="960" height="440" loading="lazy" alt="In user mode, 100 fputc calls fill a stdio buffer without entering the kernel, then a libc wrapper for write puts the call number and arguments in registers and traps. A trap arrow goes down to the kernel, which checks the request and does the work. A return arrow comes back with a count or minus one and errno. A dashed branch shows the scheduler running another task when the call must wait; a switch is not required and can also come from the timer." /></a>
  <figcaption>The wrapper, the trap, and the return are separate steps. A task switch is not required by a call; it can follow a wait, or the scheduler can take the CPU at any time.</figcaption>
</figure>

## Experiment: counting entries without a tracer

[system-call.c](/examples/terms/system-call.c) is C11 for POSIX systems. It cannot count system calls directly without a tracer, so it observes their effects: bytes appear in a pipe only after a `write` has reached the kernel. It was compiled with `-std=c11 -O2 -Wall -Wextra -Werror` (and at `-O0`) and run on an Apple arm64 Mac, three times at `-O2`. It has not been run on Linux. The first test fills a stdio buffer with 100 `fputc` calls and then compares them with 100 direct `write` calls:

```c
for (int i = 0; i < 100; i++) fputc('s', out);   /* library calls */
int before_flush = pending(fds[0]);              /* FIONREAD: bytes in the pipe */
fflush(out);                                     /* the one write(2) */
int after_flush = pending(fds[0]);
```

```text
1. bytes in the pipe: after 100 fputc 0; after fflush 100; after 100 write(1 byte) 200
2. 200000 bytes: 200000 write calls in 171.4 ms, or 49 calls in 0.04 ms when batched
3. write of 1048576 bytes to a nonblocking pipe returned 65536 (short); next write returned -1, errno EAGAIN; write(-1) errno EBADF
4. microseconds per call: 0.26 when one thread makes the calls, 0.91 when two threads take turns
OK
```

Line 1 shows library calls are not system calls: 100 `fputc` calls delivered nothing, and one flush delivered all 100 bytes. Line 2 is the cost of not doing that. Sending 200,000 bytes one at a time took 200,000 entries and about 170 ms on this Mac across the three runs (160 to 188 ms); the same bytes in 4 KiB writes took 49 entries and under 0.1 ms. Buffering reduces how often the boundary is crossed, which is the lever the definition's closing sentence refers to.

Line 4 compares equal work with a different number of other threads involved. One thread alone averaged 0.26 microseconds per call, 0.26 to 0.31 over three runs. When two threads took turns through a pair of pipes, each read had to wait for the other thread to write, and the cost rose to between 0.91 and 1.14 microseconds per call across those runs. Each call is the same kind of entry in both cases. The difference is consistent with blocking and waking another task, though this simple timing does not isolate that cost or say how many switches a given wakeup needed.

## Return values are a protocol

Line 3 is the failure case people meet in production. A single `write` of 1 MiB to a nonblocking pipe succeeded after transferring 65,536 bytes, which is a short count and not an error. The next call, with the pipe full, returned `-1` with `EAGAIN`. Linux's `write(2)` documents that a successful write may transfer fewer bytes than requested.[^deep-system-call-write] The 65,536 figure belongs to this system; Linux documents that pipe capacity is not something an application should rely on.[^deep-system-call-pipe] Treating "returned a positive number" as "wrote everything" silently drops data. The loop to write is short:

```c
while (done < len) {
    ssize_t n = write(fd, p + done, len - done);
    if (n < 0 && errno == EINTR) continue;   /* a signal arrived first; retry */
    if (n < 0) return -1;                    /* real error: errno says why */
    if (n == 0) { errno = EIO; return -1; }  /* no progress: do not spin forever */
    done += (size_t)n;
}
```

The program's `write_all` is this loop; it also checks that on the full nonblocking pipe it reports `EAGAIN` instead of looping.

The error side has a convention that depends on the layer. On Linux with glibc, the kernel reports failure as a negative error number on architectures without a separate error flag, and the wrapper negates it, stores it in `errno`, and returns `-1`.[^deep-system-call-syscalls] That is why `errno` means something only immediately after a call that returned `-1`, and why a raw system call made without the wrapper has a different convention. Do not read `errno` after a call that succeeded.

## Related ideas

The [kernel](/notebook/kernel/) is what the trap reaches. For how a blocking call interacts with threads, readiness, and event loops, see [blocking, nonblocking, and event loops](/os/blocking-nonblocking-and-event-loops/).

<details class="knowledge-check">
<summary>A program calls printf("progress\n") a few thousand times, redirected to a file, and then crashes with a fatal signal. Why might the file be missing the last lines?</summary>

`printf` writes into a user-space buffer, and stdio makes a `write` call only when the buffer fills or is flushed. At startup, stdout is fully buffered unless it can be determined to be an interactive device, so a redirected file is fully buffered.[^deep-system-call-stdio] A process killed by a fatal signal never runs the code that flushes, so the unflushed bytes are lost with it, while bytes that already reached the kernel by `write` are kept. Flush at the points that matter or use a line-buffered or unbuffered stream, and accept the extra entries.

</details>

## Takeaway

A system call is a request across a privilege boundary, and its cost is paid per entry, so batch where you can. A library function may or may not enter the kernel, entering the kernel is not the same as switching tasks, and a successful return can still be short. Check the count, and read `errno` only after a `-1`.

## References

[^deep-system-call-ostep]: R. Arpaci-Dusseau and A. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF, ch. 6 "Mechanism: Limited Direct Execution," as cited in the existing OS lessons (v0.91, chapter-local pp. 2–7, PDF pp. 70–75): trap, return-from-trap, and the library wrapper that places arguments and executes the trap. This note reuses those verified locations and did not re-read the book. Separating the entry from the task switch is this note's framing.
[^deep-system-call-write]: Linux man-pages, [write(2)](https://man7.org/linux/man-pages/man2/write.2.html), RETURN VALUE and ERRORS, as retrieved: a successful `write()` may transfer fewer than `count` bytes, and a nonblocking write that cannot proceed fails with `EAGAIN` or `EWOULDBLOCK`. The `FIONREAD` byte count on a pipe is used here as an observation tool; its documented page, [FIONREAD(2const)](https://man7.org/linux/man-pages/man2/FIONREAD.2const.html), describes terminal input buffers, and its behavior on pipes was observed on macOS and not verified on Linux.
[^deep-system-call-pipe]: Linux man-pages, [pipe(7)](https://man7.org/linux/man-pages/man7/pipe.7.html), "Pipe capacity," as retrieved: a pipe has limited capacity, and applications should not rely on a particular capacity.
[^deep-system-call-syscalls]: Linux man-pages, [syscalls(2)](https://man7.org/linux/man-pages/man2/syscalls.2.html), "System calls and library wrapper functions," as retrieved: on architectures without a separate error flag the kernel returns a negative error number, and the glibc wrapper negates it, copies it to `errno`, and returns -1. Other libraries and platforms differ in detail.
[^deep-system-call-stdio]: cppreference.com, [Standard C streams](https://en.cppreference.com/w/c/io/std_streams), as retrieved: at startup stdout is fully buffered if and only if it can be determined not to refer to an interactive device. This summarizes ISO C; the standard is normative.
