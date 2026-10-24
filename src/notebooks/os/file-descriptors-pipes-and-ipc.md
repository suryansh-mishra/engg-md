---
title: "File descriptors, pipes, and IPC"
subtitle: "A descriptor is a small integer handle. Offsets, flags, and end-of-file behavior live in kernel objects that processes can share."
description: "Separate descriptors from open file descriptions, then use that model to reason about inherited offsets, close-on-exec leaks, pipe capacity, end-of-file, partial writes, and SIGPIPE."
readingTime: "10 min"
---

Most Unix-style IPC works because the kernel gives processes the same small vocabulary: integers that name open things. A **file descriptor** is an index into a per-process table. It is not the file, the offset, or the pipe. Most descriptor bugs come from forgetting that gap between the integer and the kernel objects behind it.

## Three layers, not one

When a process opens a path, three separate things exist:

| Layer | Owned by | Holds |
| --- | --- | --- |
| File descriptor | One process | An index, and descriptor flags such as close-on-exec |
| Open file description | Kernel, shared by reference | The file offset and the file status flags (append, nonblocking) |
| File, pipe, socket, device | Kernel | The data or endpoint itself |

POSIX and Linux both use the term *open file description* for the middle layer. Each `open()` call creates a new one, while `dup()` and `fork()` create new descriptors that refer to the *same* description, so the copies share the offset and status flags.[^open2] The book introduces the per-process offset through `read()`, `write()`, and `lseek()`, and stresses that `lseek()` only changes a number in kernel memory, not any disk position.[^ostep-fd]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/fd-table-description-pipe.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/fd-table-description-pipe.svg" width="960" height="540" loading="lazy" alt="Diagram. A parent's fd 3 and a forked child's fd 3 point to one open file description A with a shared offset. The parent's fd 5, from a second open, points to a different description B with its own offset. Both descriptions refer to the same file, log.txt. Below, a pipe is drawn as a write-end descriptor, a limited-capacity byte buffer, and a read-end descriptor." />
  </a>
  <figcaption>Figure 1. Descriptors are per-process handles. Offsets belong to the shared open file description.</figcaption>
</figure>

Three consequences follow:

- A child that reads from an inherited descriptor advances the parent's offset too. Two cooperating processes that each need their own position should `open()` the file separately.
- Closing a descriptor drops one reference. The underlying description or pipe end lives on while any process still holds a copy.
- A descriptor can outlive a path. `unlink()` of a name does not break an already-open descriptor, because the description references the file, not the name.[^open2]

## Inheritance and leaks

On `fork()` the child gets copies of the parent's descriptors. On `execve()` they are kept unless marked close-on-exec, so an unrelated program started by a server can silently inherit a database socket or a log file.[^fork-exec] Open files with `O_CLOEXEC` rather than setting the flag afterward: in a multithreaded process another thread can fork and exec between the two steps. The Linux `open(2)` page describes this race as the reason the flag exists.[^open2] The lifecycle lesson, [Process lifecycle: fork, exec, and wait](/os/#processes), covers what exec keeps and destroys.

## Pipes: byte streams with state

A pipe is a unidirectional kernel buffer with a read end and a write end, created by `pipe()` as two descriptors. The book shows the shell pipeline `|` as the connection of one process's output to another's input through such a buffer.[^ostep-pipe] The Linux `pipe(7)` page fixes the semantics that matter in production:[^pipe7]

- A pipe is a **byte stream**. Two 4-byte writes may arrive as one 8-byte read; there are no message boundaries.
- Reading an empty pipe blocks, or fails with `EAGAIN` if the descriptor is nonblocking and a writer still exists.
- Capacity is limited, and a writer blocks (or gets `EAGAIN`) when it is full. Linux's default is 16 pages (65,536 bytes) on typical configurations, but the man page tells applications not to rely on a particular capacity.
- `read()` returns 0 (end-of-file) only when **all** descriptors for the write end are closed. All of them, across every process, including the copy a forked child kept.
- Writing after all read ends are closed raises `SIGPIPE`, or fails with `EPIPE` if the signal is ignored.
- Writes of at most `PIPE_BUF` bytes (4096 on Linux, minimum 512 in POSIX) are not interleaved with other writers' data. Larger writes may be.

The [example](/examples/os/pipe_semantics.c) demonstrates these in a single run, and ran three times with identical output. It compiled warning-free with Apple clang 21 (`-Wall -Wextra -Wpedantic`) and ran on macOS; the behaviors it checks are the portable POSIX ones:

```text
two writes of 4 bytes, one read returned 8 bytes
data present:            read -> 3
writer still open:       read -> -1 (EAGAIN, no data yet)
all write ends closed:   read -> 0 (end-of-file)
child counted 300000 bytes, checksum matches
```

The last line pushes 300,000 bytes through a pipe to a forked child. That is more than the typical 64 KiB Linux capacity mentioned above, so the writer *can* be held back by backpressure whenever the child falls behind. The run does not measure that: the reader drains concurrently, and capacity varies by system, so the program does not show whether the writer ever actually blocked. What it does show is correctness: the checksum proves nothing was lost or duplicated across however many partial transfers occurred. The `write_all()` helper at the heart of it is the pattern to remember:

```c
static int write_all(int fd, const unsigned char *buf, size_t len)
{
    while (len > 0) {
        ssize_t n = write(fd, buf, len);
        if (n < 0) {
            if (errno == EINTR) {
                continue;
            }
            return -1;
        }
        if (n == 0) {
            errno = EIO; /* no progress for a nonzero request: fail instead of spinning */
            return -1;
        }
        buf += (size_t)n;   /* a short write is normal: continue with the rest */
        len -= (size_t)n;
    }
    return 0;
}
```

`write()` and `read()` return the number of bytes transferred, which can be less than requested, so every loop must account for the remainder.[^rw] The same applies to sockets and to files after a signal or when space runs out. A return of 0 for a nonzero request is not normal progress, so the loop reports a failure rather than retrying forever.

## Failure trace: the pipeline that never ends

1. A parent creates a pipe, forks a child that runs a filter reading from the read end, and writes input to the write end.
2. The parent finishes writing but never closes its write end, or the *child* still holds an inherited copy of it.
3. The child's `read()` waits for more data. Because a write end is still open somewhere, it never sees end-of-file.
4. The parent waits for the child to exit. Neither moves, and no CPU is used.

The check is to list each process's descriptors (for example under `/proc/<pid>/fd` on Linux, or `lsof`) and look for an unexpected copy of the write end. The fix is to close unused ends immediately after `fork()` in each process, which `pipe(7)` specifically recommends so that end-of-file and `SIGPIPE`/`EPIPE` are delivered when appropriate.[^pipe7]

Pipes carry a stream between related processes. Unix domain sockets, named pipes (FIFOs), shared memory, and message queues offer other trade-offs in naming, message framing, and access control. They are outside this lesson. Whatever the mechanism, the same questions apply: who owns each end, what happens at capacity, and what signals the end of the conversation.

<details class="knowledge-check">
<summary>A parent and its forked child both read from one inherited file descriptor, and each sees only part of the file. Why, and how would each get the whole file?</summary>

The two descriptors share one open file description and thus one offset, so each read advances the position for both. To read independently, each process should open the path itself, which creates its own description and offset. Alternatively, use positional reads such as `pread()`, which take an explicit offset and leave the shared one alone.

</details>

**Takeaway:** a descriptor is a handle, and sharing happens in the open file description or pipe behind it. Write loops handle short counts, EOF requires every write end closed, pipes are byte streams with finite capacity, and mark descriptors close-on-exec unless a child really needs them.

## References

[^open2]: Linux man-pages 6.19, [open(2)](https://man7.org/linux/man-pages/man2/open.2.html), "Open file descriptions" and `O_CLOEXEC`. Linux-specific wording; the open file description concept is also defined by POSIX.
[^ostep-fd]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 39 "Interlude: Files and Directories," footers read as version 0.91, chapter-local pp. 4-7 (PDF pp. 462-465): descriptors 0-2, `read`/`write`/`close`, and the aside that `lseek()` does not perform a disk seek. Chapter 39 begins at PDF p. 459.
[^fork-exec]: Linux man-pages 6.19, [fork(2)](https://man7.org/linux/man-pages/man2/fork.2.html) and [execve(2)](https://man7.org/linux/man-pages/man2/execve.2.html): the child inherits duplicates of the parent's descriptors that refer to the same open file descriptions; descriptors survive `execve` unless close-on-exec is set.
[^ostep-pipe]: OSTEP ch. 5 "Interlude: Process API," v0.91, chapter-local p. 7 (PDF p. 64): `pipe()` connects one process's output to another's input through a kernel queue. Chapter 5 begins at PDF p. 58.
[^pipe7]: Linux man-pages 6.19, [pipe(7)](https://man7.org/linux/man-pages/man7/pipe.7.html): I/O semantics, byte stream, end-of-file and `SIGPIPE`/`EPIPE`, pipe capacity (varies by implementation and kernel version), and `PIPE_BUF` atomicity.
[^rw]: Linux man-pages 6.19, [read(2)](https://man7.org/linux/man-pages/man2/read.2.html) and [write(2)](https://man7.org/linux/man-pages/man2/write.2.html): both may transfer fewer bytes than requested; `write` may also be interrupted by a signal handler after a partial transfer.
