---
title: "Process"
description: "A running program with its own address space and resources; not the same as a thread."
readingTime: "7 min"
---

The definition says a process has its own address space and resources. Three questions make that precise: what exactly is separate after `fork`, what is still shared, and what survives `exec`. The answers explain most of the surprises people have with child processes.

## A process is an identity plus a set of resources

Think of a process as a record the kernel keeps: an ID, an address space (the mapping from virtual addresses to memory), a table of open descriptors, credentials, and one or more threads that execute inside it.[^deep-process-ostep] Everything else follows from that record being copied or replaced at specific moments.

- **`fork`** creates a second record. The child gets a copy of the parent's address space, so a write to ordinary private memory on either side is invisible to the other. Linux does this lazily with copy-on-write pages, which changes the cost but not the meaning.[^deep-process-fork] The exception is an explicitly shared mapping: with `MAP_SHARED`, updates are visible to every process that maps the region, so parent and child that inherit one still see each other's writes.[^deep-process-mmap]
- **`exec`** keeps the record and swaps what it runs. The process ID stays the same while memory is replaced by the new program's image; man-pages call "executing a new process" a highly misleading description of it.[^deep-process-exec]

The descriptor table is the part that is copied *halfway*. The child gets its own copies of the parent's descriptor numbers, but each one refers to the same open file description, and that object holds the file offset.[^deep-process-fork] So the copy is shallow where the kernel keeps shared state.

| After `fork` | Parent and child |
| --- | --- |
| Variables, heap, stack | Separate copies |
| Process ID | Different; the child's parent ID is the parent's ID |
| Descriptor numbers | Separate table entries |
| Open file description, offset, status flags | **Shared** |
| After `exec` in the child | Same process ID, new program and memory |

<figure class="lesson-figure">
  <a href="/images/terms/process.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/process.svg" width="960" height="440" loading="lazy" alt="A parent and a child process each hold their own copy of memory, where the child's counter is 99 and the parent's is 0. Each has its own descriptor 3 entry, but both entries point to one open file description with a single shared offset. A strip below shows exec replacing the program in a process whose ID stays the same." /></a>
  <figcaption>After fork the memory is two copies, while the descriptor entries lead to one object. Exec changes the program but not the process.</figcaption>
</figure>

## Experiment: three observations

[process.py](/examples/terms/process.py) uses only the Python standard library and runs on Linux or macOS. It forks children, collects what they send through pipes, and waits for each one. The core of the second experiment is:

```python
fd = os.open(__file__, os.O_RDONLY)        # the program reads its own source
first = read_exact(fd, 8)                  # parent: bytes 0..8

def child_reads(w):
    os.write(w, read_exact(fd, 8))         # child: continues from the shared offset

code, child_chunk, _ = run_child(child_reads)   # runs to completion first
parent_chunk = read_exact(fd, 8)           # parent: continues after the child
```

```text
1. child saw counter=99, parent still has counter=0
2. offset after parent, child, parent reads of 8 bytes each: 24
   child read bytes 8..16: True; parent's second read is bytes 16..24: True
3. PID before exec equals PID inside the new program: True; parent PID unchanged: True
OK
```

This output came from two consecutive runs with Python 3.14 on an Apple arm64 Mac; both printed these lines. The program prints booleans, not process IDs, because the IDs differ each run.

Line 1 is the isolation half of the definition: the child set its copy of `counter` to 99 and the parent's stayed 0. Line 2 is the surprise. The parent read 8 bytes, the child read the next 8, and when the parent read again it got bytes 16 to 24, not 8 to 16, and the final offset is 24. The child did not re-read the parent's bytes because there was one offset, advanced by whoever read. Because the parent waits for the child before it reads again, the order is fixed. If both read at the same time, which of them got which bytes would be up to the scheduler. The same shared position is why a parent and child that both write through an inherited descriptor continue from each other's offset instead of starting over. Line 3 shows that `exec` replaced the program without making a new process.

## Where the definition is stretched

"Own address space" is a statement about memory, and people read it as "isolated from everything." A separate address space prevents one process from overwriting another's variables by accident. It does not stop a process from affecting another through the kernel. On Linux, an unprivileged process may send a signal to any process whose real or saved user ID matches its own real or effective user ID,[^deep-process-kill] so two processes of the same user are not strangers to each other. A security boundary comes from credentials and permissions, and further from namespaces, resource limits, and filters, as in [Linux isolation: cgroups and namespaces](/os/linux-isolation-cgroups-and-namespaces/). The process is the unit those mechanisms attach to, not the mechanism.

The other failure is the one in experiment 1 read backward: a program that forks and expects the child's data to appear in the parent. The child's copy of ordinary memory changes and the parent never sees it, so results must travel through a pipe, a file, a socket, or memory mapped as shared. The opposite error comes from experiment 2: assuming descriptors are duplicated deeply. A parent that opens a file, forks, and lets both processes read will see them split the stream. If each needs its own position, each opens the file itself after the fork.

## Related ideas

A [thread](/notebook/thread/) is the contrast case: threads in one process share the address space that `fork` would have copied. [Process lifecycle: fork, exec, and wait](/os/process-lifecycle-fork-exec-and-wait/) follows the same calls through the parent's `wait` and the zombie state, and what the shell does between `fork` and `exec`.

<details class="knowledge-check">
<summary>After a fork, the child calls close(fd) on a descriptor it inherited. Does the parent's descriptor stop working, and what does the child's close have in common with its reads?</summary>

The parent's descriptor keeps working. Each process has its own table entry for the descriptor number, so closing one entry does not remove the other. Both entries point at one open file description, which the kernel releases only when the last entry referring to it is closed. The reads are the opposite case: they go through that shared object, so they share the offset. A descriptor number is private; what it points to may not be.

</details>

## Takeaway

A process is the kernel's record of a running program, and each system call decides whether that record is copied (`fork`), replaced (`exec`), or shared. Ordinary memory is copied (shared mappings stay shared); the open file description is shared; the process ID survives `exec`. Treat the address-space boundary as protection from accidents, not from other processes of the same user.

## References

[^deep-process-ostep]: R. Arpaci-Dusseau and A. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (mixed chapter versions, copyright 2014), ch. 4 "The Abstraction: The Process" and ch. 5 "Interlude: Process API," as cited in the existing OS lessons (v0.91, PDF pp. 47–48 and 58–62). This note reuses those verified locations and did not re-read the book. The description of the kernel's per-process record as a table of resources is this note's framing.
[^deep-process-fork]: Linux man-pages, [fork(2)](https://man7.org/linux/man-pages/man2/fork.2.html), as retrieved: each inherited descriptor refers to the same open file description, so the two share open file status flags and the file offset; Linux uses copy-on-write pages. The POSIX definition is [`fork()`](https://pubs.opengroup.org/onlinepubs/9799919799/functions/fork.html).
[^deep-process-mmap]: Linux man-pages, [mmap(2)](https://man7.org/linux/man-pages/man2/mmap.2.html), as retrieved: for `MAP_SHARED`, updates to the mapping are visible to other processes mapping the same region. [fork(2)](https://man7.org/linux/man-pages/man2/fork.2.html) says memory writes by one process do not affect the other; read together, that describes private memory, and the program in this note does not exercise `MAP_SHARED`.
[^deep-process-exec]: Linux man-pages, [execve(2)](https://man7.org/linux/man-pages/man2/execve.2.html), NOTES, as retrieved: no new process is created, and attributes such as the PID remain unchanged; descriptors stay open across `execve()` unless marked close-on-exec.
[^deep-process-kill]: Linux man-pages, [kill(2)](https://man7.org/linux/man-pages/man2/kill.2.html), as retrieved: an unprivileged sender needs a real or effective user ID that equals the target's real or saved set-user-ID. This is Linux's rule; the conclusion that address-space separation is not a security boundary is this note's.
