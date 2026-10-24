---
title: "Allocation, fragmentation, and memory mapping"
subtitle: "malloc hands out virtual address ranges from a user-space allocator. Resident memory, mapped size, and committed memory are different quantities."
description: "Explain how allocators sit on top of brk and mmap, why a freed block need not shrink resident memory, how fragmentation strands free space, and how to read virtual, resident, and committed numbers without confusing them."
readingTime: "10 min"
---

"The service uses 8 GB" can mean four different things: bytes the program asked for, address space mapped, pages resident in RAM, or memory the kernel has promised to provide. Each answers a different question. Allocation bugs in production are mostly misread numbers, so this lesson separates them.

## Two levels of allocation

`malloc()` and `free()` are library calls, not system calls. The C library manages space inside your process's address space, and it asks the kernel for more through calls such as `brk()` or `mmap()`.[^ostep-underlying] The book describes the same split: the OS gives memory to processes and reclaims it all when they die, while the allocator manages the heap inside each process. It also warns that application code should not call `brk` or `sbrk` directly.[^ostep-leak]

The kernel interface is coarse: whole pages and whole mappings. The allocator turns that into byte-granular, fast, repeated reuse using free lists and size classes. Its `free()` call puts a block back on its own lists. Whether the underlying pages return to the kernel depends on the implementation. glibc's documentation, for instance, describes a threshold above which larger allocations use `mmap` so they can be released independently, while memory in the heap can be trimmed only at its top end.[^mallopt] Other allocators make different choices.

`malloc()` returns uninitialized memory, and `calloc()` zeroes it and checks the multiplication for overflow.[^malloc3] Neither promises that physical memory is committed at the time of the call.

## Measuring what happened

The [example](/examples/os/malloc_vs_resident.c) reads the process's resident size at several points. The macOS path uses `task_info()`, and the Linux path, which reads `/proc/self/statm`, is included but was not compiled or executed on this host. Compiled with Apple clang 21 and run on macOS, the output was identical across two runs:

```text
start                                        resident    1616 KiB
after malloc(64 MiB), nothing touched        resident    1648 KiB
after writing 32 MiB of it                   resident   34416 KiB
after free(64 MiB block)                     resident   34416 KiB
after 80000 x 512 B blocks, all touched      resident   75248 KiB
after freeing every other block              resident   75248 KiB
after freeing the rest                       resident   42496 KiB
```

Four lessons come from a single run:

1. A 64 MiB `malloc` raised resident size by only 32 KiB. Touching 32 MiB raised it by about 32 MiB.
2. `free()` of the large block did not lower resident size on this system. The pages were released lazily, or kept for reuse.
3. Freeing every other small block released nothing, because each page still holds live neighbors.
4. Freeing the rest dropped residency, but not to the starting level.

These specifics belong to this allocator and OS. On Linux with glibc, the large block would likely be an `mmap` allocation unmapped on `free`, so the third line would differ. Do not treat either result as a rule; treat the experiment as the method.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/malloc-mapped-resident.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/malloc-mapped-resident.svg" width="960" height="540" loading="lazy" alt="Top: four layers from the application's malloc and free, to the in-process allocator with free lists, to kernel mappings created by brk or mmap, to physical frames that exist only for touched pages. Middle: a full-length bar for a 64 MiB mapping above a half-length bar for 32 MiB resident after writing half. Bottom: a heap strip of ten cells alternating used and free, where five free cells in total cannot satisfy a request for two adjacent cells." />
  </a>
  <figcaption>Figure 1. Requested, mapped, and resident memory differ. Scattered free cells cannot satisfy larger requests.</figcaption>
</figure>

## Fragmentation

Free space is not interchangeable. **External fragmentation** occurs when total free bytes suffice but no single contiguous region does. **Internal fragmentation** is the waste inside a block rounded up to its size class.[^ostep-frag] The book's allocators cannot relocate a block once handed out, so a hole persists until neighbors are freed or coalesced, and a long-running process with mixed lifetimes can slowly accumulate holes.[^ostep-assume] The allocator can also split larger free chunks and coalesce adjacent ones, and strategies such as best-fit or segregated size classes trade speed against waste.[^ostep-strategies]

Mixing lifetimes causes the worst fragmentation. A long-lived small object allocated between many short-lived large ones pins a page, and that page cannot return to the kernel. Allocating same-lifetime data together, in an arena or pool released in one step, avoids this and often speeds up code.

## Mapping files and anonymous memory

`mmap()` is the more general primitive. It creates a mapping in the address space, either backed by a file or anonymous (zero-filled on first touch), and either private or shared. The book notes that anonymous mappings can be used like a heap.[^ostep-underlying] Pages are faulted in on demand, which is why a mapped file's cost appears at first access, as the previous lesson showed. When a program knows that it no longer needs a range, `madvise()` can tell the kernel; on Linux `MADV_FREE` allows the kernel to reclaim pages lazily under pressure, and a later write cancels that for the page.[^madvise]

## Reading memory numbers

| Number | Means | Typical source |
| --- | --- | --- |
| Requested | Bytes your code asked for | Allocator statistics |
| Virtual size | Total mapped address space | `VmSize` in `/proc/<pid>/status` on Linux |
| Resident (RSS) | Pages currently in RAM for this process | `VmRSS`, split into `RssAnon`, `RssFile`, `RssShmem` |
| Committed | Address space the kernel has promised to back, for accounting | `Committed_AS` and `CommitLimit` in `/proc/meminfo` |

The Linux man page warns that these RSS values are approximate, and file-backed and shared pages are counted in resident size of every process that maps them.[^status] Linux's overcommit policy decides whether obviously excessive requests fail: the default heuristic mode refuses wild allocations but permits overcommit, while mode 2 caps total commit near swap plus a configurable fraction of RAM, which moves many failures to allocation time as errors rather than to a later out-of-memory kill.[^overcommit] That is a shift, not immunity: the accounting covers only memory the kernel charges to the commit limit, so a cgroup memory limit, kernel allocations, and memory the commit accounting does not cover can still cause reclaim pressure or a kill, and a commit limit that is too tight can fail healthy requests. Either way, "malloc succeeded" does not prove the memory will exist when touched under the default modes.

## Failure trace: memory "leak" that is fragmentation

1. A server's resident size climbs after each traffic peak and never returns to baseline. Heap profilers show live bytes returning to normal.
2. Live data is spread thinly over many pages by interleaved long-lived allocations. Free space exists inside the heap but not in whole pages.
3. After a day, the container hits its memory limit and is restarted.

Evidence is a large gap between live bytes reported by the allocator and RSS, plus allocator statistics showing many free chunks. Fixes include allocating by lifetime, pooling or arenas, restarting workers periodically as a pragmatic measure, trying a different allocator or its tuning, and setting container limits with headroom for allocator overhead.

<details class="knowledge-check">
<summary>A program calls free() on 500 MB of data, but its resident size barely moves. List three explanations that do not involve a leak.</summary>

The allocator kept the pages in its free lists for reuse. Live small blocks pin the pages, so none are wholly free. The kernel may have been told that pages are reclaimable but has not needed to reclaim them yet, as with lazy-free hints. All three leave the process's live data small while resident size stays high.

</details>

**Takeaway:** malloc size, mapped size, resident size, and committed memory are different numbers. Free returns blocks to an allocator, not necessarily to the OS, and fragmentation turns free bytes into unusable bytes. Measure resident and live bytes together before calling anything a leak.

## References

[^ostep-underlying]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 14 "Interlude: Memory API," footers read as version 0.91, chapter-local pp. 7-8 (PDF pp. 147-148), section 14.5 "Underlying OS Support": `malloc`/`free` are library calls built on `brk`, `sbrk`, and `mmap`. Chapter 14 begins at PDF p. 141.
[^ostep-leak]: OSTEP ch. 14 (v0.91), chapter-local p. 7 (PDF p. 147): the aside on why no memory is leaked at process exit, and the two levels of memory management. The advice against calling `brk`/`sbrk` directly is on chapter-local p. 8 (PDF p. 148).
[^mallopt]: Linux man-pages 6.19, [mallopt(3)](https://man7.org/linux/man-pages/man3/mallopt.3.html), `M_MMAP_THRESHOLD`: glibc behavior, including the default threshold and its dynamic adjustment. glibc-specific.
[^malloc3]: Linux man-pages 6.19, [malloc(3)](https://man7.org/linux/man-pages/man3/malloc.3.html): uninitialized memory from `malloc`, zeroed memory and overflow checking in `calloc`.
[^ostep-frag]: OSTEP ch. 17 "Free-Space Management," v0.91, chapter-local p. 2 (PDF p. 179), section 17.1: external and internal fragmentation and the free list. Chapter 17 begins at PDF p. 178.
[^ostep-assume]: OSTEP ch. 17 (v0.91), chapter-local pp. 2-3 (PDF pp. 179-180): assumption that allocated memory cannot be relocated, so compaction is not possible. Real allocators and language runtimes may differ.
[^ostep-strategies]: OSTEP ch. 17 (v0.91), chapter-local pp. 3 and 11 (PDF pp. 180 and 188): splitting and coalescing, and basic allocation strategies in section 17.3.
[^madvise]: Linux man-pages 6.19, [madvise(2)](https://man7.org/linux/man-pages/man2/madvise.2.html), `MADV_FREE` (since Linux 4.5). Linux-specific.
[^status]: Linux man-pages 6.19, [proc_pid_status(5)](https://man7.org/linux/man-pages/man5/proc_pid_status.5.html) for `VmSize`, `VmRSS`, `RssAnon`, `RssFile`, `RssShmem`, and the note that the values are inaccurate; [proc_meminfo(5)](https://man7.org/linux/man-pages/man5/proc_meminfo.5.html) for `CommitLimit` and `Committed_AS`.
[^overcommit]: Linux kernel documentation, [Overcommit Accounting](https://docs.kernel.org/mm/overcommit-accounting.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): heuristic, always, and never overcommit modes, `vm.overcommit_memory`, `vm.overcommit_ratio`.
