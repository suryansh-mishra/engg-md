---
title: "Copy-on-write and process memory"
subtitle: "Fork duplicates mappings, not bytes. Pages are shared read-only until someone writes, and that deferred cost shows up as faults and memory growth."
description: "Follow copy-on-write through fork and private mappings, measure the faults it causes, and reason about shared versus private memory and snapshot-style workloads where writes after fork multiply memory use."
readingTime: "9 min"
---

Copying a process's address space eagerly would be wasteful, especially when the child often calls `exec` immediately and discards it. Operating systems avoid the copy with **copy-on-write (COW)**: share the pages, mark them read-only in both processes, and copy a page only when someone writes to it. The cost does not disappear. It moves from `fork()` to the first write on each shared page.

## The mechanism

The book gives the clean description. When the OS needs to copy a page between address spaces, it instead maps the same page into both and marks it read-only. If both only read it, nothing else happens. A write traps into the kernel, which recognizes a COW page, allocates a new one, fills it with the data, and maps it into the writer's address space; the process continues with its own private copy.[^ostep-cow] The same chapter explains why Unix needs this: `fork()` semantically copies the entire address space, and `exec()` usually overwrites it immediately.[^ostep-cow]

Linux's `fork(2)` states the consequence directly: because `fork()` uses copy-on-write pages, the only penalty is the time and memory to duplicate the parent's page tables and to create a task structure for the child.[^fork2] That is not free. The cost scales with the parent's mapping metadata and its *populated* page tables, not with raw virtual size: a huge sparse mapping that was never touched has few page-table entries to copy, while a fully touched heap has many. The earlier lesson, [Process lifecycle: fork, exec, and wait](/os/#processes), explains why a small helper process or `posix_spawn` is often a better choice than forking a huge heap.

COW applies to **private** writable mappings: the anonymous heap and stack, and `MAP_PRIVATE` file mappings. A `MAP_SHARED` mapping stays shared across `fork()`: writes by either process are visible to the other, with no copying.[^mmap] The "page 5" in the figure is a private page.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/copy-on-write-fork.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/copy-on-write-fork.svg" width="960" height="540" loading="lazy" alt="Three stages. Before fork, the parent's page 5 maps to frame F1, writable. After fork, parent and child both map page 5 to F1, read-only and shared. After the child writes, a fault makes the kernel copy the data to a new frame F2, mapping the child's page 5 to F2 as writable while the parent's page 5 still maps F1. Notes say fork still duplicates mapping metadata and populated page tables, private writable pages are copied on first write while a sole remaining owner may just regain write access, and a dirty parent can see a burst of faults after fork." />
  </a>
  <figcaption>Figure 1. Copy-on-write shares frames of private mappings after fork. The first write to a shared page copies it.</figcaption>
</figure>

`MAP_PRIVATE` mappings use the same mechanism, which is why private file mappings and anonymous memory both get copy-on-write across `fork()`: updates are private to the process and are not carried to the underlying file. Pages of a private file mapping are shared with the page cache until written.[^mmap] Shared libraries benefit from this as well, since code pages stay read-only and are shared by every process that maps them.[^ostep-cow]

## Measuring it

The [example](/examples/os/cow_fork.c) fills 16 MiB, forks, and has the child read every page and then write every page, counting the child's minor faults in each phase. It also checks that the parent's data is unchanged. Compiled with Apple clang 21 and run on macOS (16 KiB pages, 1,024 pages), the output was:

```text
parent: 1024 pages written before fork (page size 16384)
child: read pass faults  1024 (checksum 7168)
child: write pass faults 1024
parent: pages changed by the child's writes: 0
```

Two things are worth reading carefully. The last line is the semantic guarantee: after the child scribbled over every page, the parent saw none of it. The fault counts are this system's mechanism. Here the child took a fault on each page just to read it, and another to write it. On other kernels the read pass may take no faults, because the page-table entries were already copied at fork. Treat the counts as an observation, and do not generalize the read-pass number.

## What COW does to memory accounting

Shared pages complicate "how much memory does this process use?" Resident size counts a shared page in every process that maps it, so summing RSS across a parent and its children overstates real use. Linux's per-mapping `smaps` file reports the proportional share (`Pss`), which divides shared pages among the processes sharing them, and separates clean and dirty shared pages from private ones.[^smaps] That is the better number for forked worker pools.

The accounting also changes over time. Right after `fork()` the child costs little. When either process writes a shared private page, the writer gets a new frame, while the other keeps the original. If the other process is by then the only mapper of the original frame, the kernel may simply restore write permission when it next writes, without allocating or copying anything. So the combined footprint grows toward at most twice the shared pages, reached when both sides have rewritten everything. The new copy is charged to whichever process wrote first, but the physical cost is the same either way: the original frames stay pinned by the other process until it writes or exits.

## Failure trace: snapshot fork on a busy store

1. A key-value server forks a child to write a consistent snapshot to disk while the parent keeps serving writes.
2. At fork the child's cost is mostly page-table duplication, so the fork looks cheap. The parent has a 20 GB heap.
3. Under heavy writes, the parent touches many pages. Each first write to a still-shared page copies the page and adds a fault to the request's latency.
4. Memory grows by the volume of distinct pages written during the snapshot, and with a tight memory limit the kernel's out-of-memory handling may kill a process.

The evidence is a latency bump and rising minor-fault counts in the parent during the snapshot, with resident memory growing in proportion to the write rate and duration. Mitigations are leaving headroom for the worst-case dirty fraction, snapshotting during lower write periods, making the snapshot window short, or using a data structure that supports consistent snapshots without a fork. [Memory pressure, swap, and OOM](/os/#memory) explains what happens when that headroom runs out.

<details class="knowledge-check">
<summary>After a fork, the child never writes to a 2 GB private region that the parent keeps modifying. Does the child cost 2 GB?</summary>

Not at fork time, and not as an eager copy, but it is not free either. The child's mapping keeps the original frames pinned. As the parent dirties each shared page, it gets a new frame, charged to the parent's RSS, while the child's page still occupies the old one. If the parent eventually rewrites all 2 GB, up to about 2 GB of *additional* physical memory is needed, and the child's pinned originals are the reason. The child's own cost is its page tables plus its hold on those frames; the bytes of the new copies show up in the parent. Pages the parent never touches cost nothing extra, and a `MAP_SHARED` region would not be copied at all.

</details>

**Takeaway:** copy-on-write makes `fork` cheap to start for private mappings and defers the cost to first writes, so look for fault bursts and memory growth after forking, use proportional memory numbers for shared pages, and plan headroom for up to twice the dirtied pages while the child lives. `MAP_SHARED` stays shared.

## References

[^ostep-cow]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 23 "The VAX/VMS Virtual Memory System," footers read as version 0.90, chapter-local p. 7 (PDF p. 274), the "Be lazy" tip and copy-on-write discussion, including shared libraries and `fork()`/`exec()`. Chapter 23 begins at PDF p. 268.
[^fork2]: Linux man-pages 6.19, [fork(2)](https://man7.org/linux/man-pages/man2/fork.2.html), NOTES: Linux implements `fork()` with copy-on-write pages. Linux-specific statement.
[^mmap]: Linux man-pages 6.19, [mmap(2)](https://man7.org/linux/man-pages/man2/mmap.2.html), `MAP_PRIVATE`: private copy-on-write mapping, updates not carried to the file; `MAP_SHARED`: updates visible to other processes mapping the same region and carried through to the file; also POSIX.1. The sole-owner write-permission remark describes common kernel behaviour and is not taken from the book or this page.
[^smaps]: Linux man-pages 6.19, [proc_pid_smaps(5)](https://man7.org/linux/man-pages/man5/proc_pid_smaps.5.html): `Rss`, `Pss`, shared and private clean and dirty pages.
