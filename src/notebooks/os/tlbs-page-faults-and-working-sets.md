---
title: "TLBs, page faults, and working sets"
subtitle: "Address translation is cached in hardware, and missing mappings are resolved by the kernel. Performance depends on how many pages you actively use."
description: "Separate TLB hits, TLB misses, minor page faults, and major page faults; measure first-touch faults with getrusage; and use working-set size to explain TLB pressure, paging, and thrashing."
readingTime: "10 min"
---

Translating a virtual address needs table data that lives in memory. If every load and store paid for a full table walk, paging would be unusably slow. Three mechanisms keep it fast: a hardware cache of translations, a kernel handler for pages that are not yet resident, and the program's own locality. Confusing them is a common source of misdiagnosed latency.

## The TLB: a cache of translations

The **translation lookaside buffer (TLB)** is a small, fast cache inside the memory-management unit. On each access the hardware checks it first; a hit yields the physical frame immediately, and a miss triggers a table walk that costs extra memory references before the entry is installed and the access retried.[^ostep-tlb] Like any cache, it works because of locality: temporal (reuse of the same page) and spatial (neighboring accesses landing in one page).[^ostep-locality]

TLB entries carry protection bits too, and in some designs an address-space identifier, because translations are only valid for one address space. After a context switch the hardware or OS must make sure the incoming process cannot use stale entries from the outgoing one, either by flushing or by tagging entries.[^ostep-ctx] This is one hidden cost of switching between processes that the earlier lesson, [Processes, threads, and context switches](/os/#processes), noted without detail. Threads in the same process share an address space and avoid that particular cost.

**TLB reach** is the number of entries times the page size. A program whose hot data spans more pages than the TLB holds keeps missing, even if the data would fit in the processor's data caches. Larger pages reduce this pressure: Linux's transparent huge page documentation notes that a single entry then maps much more memory and a miss can be cheaper. They also have trade-offs in memory use and fragmentation that the document covers.[^thp]

## Page faults: the kernel steps in

A **page fault** happens when the entry says "not present" or forbids the access. The hardware raises an exception and the kernel decides what it means.[^ostep-fault] There are three cases, and the figure follows the path:

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/tlb-walk-fault-paths.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/tlb-walk-fault-paths.svg" width="960" height="540" loading="lazy" alt="Flowchart. A load or store goes to a TLB lookup. A hit translates directly with no table reads. A miss walks the page tables; if the entry is present and allowed, the TLB is filled and the access retried. Otherwise a page fault runs the kernel handler, which ends in one of three outcomes: an invalid or forbidden access causing a fatal signal, a minor fault resolved without storage I/O, or a major fault that waits for storage I/O. A side note says the working set beyond TLB reach causes more walks and beyond RAM causes major faults." />
  </a>
  <figcaption>Figure 1. A TLB miss is cheap compared with a page fault, and a major fault is the expensive kind.</figcaption>
</figure>

- **Invalid or forbidden.** The address has no mapping, or the access violates permissions. The process gets a fatal signal unless it handles one.
- **Minor fault.** The kernel can fix the mapping without waiting for storage. Typical causes are the first touch of anonymous memory (a frame is provided, usually zero-filled), a page already in memory that this process had not yet mapped, and copy-on-write.
- **Major fault.** The page content must come from storage, such as a file-backed page not in the page cache or a page previously swapped out. The faulting thread blocks, and the kernel runs others while the I/O is in flight.[^ostep-major]

Linux's `getrusage(2)` exposes both counters. In its description `ru_minflt` counts faults served without I/O and `ru_majflt` those that required it.[^getrusage] The kernel handles faults in software even on machines with hardware-walked page tables. The book's reasoning is that the I/O dominates the cost, and the hardware would otherwise have to understand swap space and storage.[^ostep-fault]

## Measuring first touch

Mapping memory is not the same as using it. The [example](/examples/os/page_faults.c) maps 32 MiB, touches one byte per page, and touches them again, reading `ru_minflt` between phases. Compiled with Apple clang 21 and run on macOS (16 KiB pages), the output was:

```text
page size 16384 bytes, mapping 2048 pages
faults during mmap call        : 0
faults during first-touch pass : 2048
faults during second pass      : 0
```

The mapping call itself caused no faults, every page faulted exactly once on first touch, and the second pass found everything mapped. The one-to-one count is this host's behavior with anonymous pages. On other systems, fault-around, transparent huge pages, or other kernel policies can change counts. The point is the shape: faults are paid per first use, not per byte allocated.

## Working sets and thrashing

A process's **working set** is the set of pages it is actively using over a short window. When it fits in physical memory, faults occur mainly at startup and phase changes. When the combined working sets of running processes exceed available memory, the kernel must constantly evict pages that are needed again soon. The book calls this **thrashing**: the system is constantly paging and makes little useful progress. It describes admission control, running fewer processes, and the out-of-memory killer as responses.[^ostep-thrash] The next steps in [Memory pressure, swap, and OOM](/os/#memory) cover what current Linux does.

The same idea applies one level up. A working set larger than TLB reach causes table walks, one larger than cache capacity causes cache misses, and one larger than RAM causes major faults. Each boundary is a performance cliff with a different cost scale. Reducing the working set (compact data structures, locality-aware access, removing dead data) often beats tuning any one mechanism.

## Failure trace: p99 spikes after a cache warm-up

1. A service memory-maps a large index file. After a deploy, the first queries touch pages that are not in the page cache.
2. Each miss is a major fault: the thread blocks until storage returns the page. Latency for those requests spikes, while CPU use stays low.
3. After warm-up the pages are resident, and later page touches are minor or none, so latency recovers.

The evidence is `ru_majflt` (or per-process major-fault counters in `/proc` on Linux) rising during the spikes while CPU is idle, together with storage reads. Mitigations are pre-faulting or warming the file before taking traffic, giving the machine enough memory to keep the working set resident, and treating a cold start as a design case rather than an anomaly.

<details class="knowledge-check">
<summary>A job's CPU use is low, latency is high, and its minor-fault count is huge but its major-fault count is near zero. Is it paging from disk?</summary>

Not primarily. Minor faults are resolved without storage I/O, so a large count means many first touches or remappings and some kernel overhead, not waiting on disk. Storage waits show up as major faults and I/O wait. A large minor-fault count suggests checking for memory churn such as repeated allocate-and-free of large blocks.

</details>

**Takeaway:** an access may cost a TLB hit, a table walk, a minor fault, or a major fault, and each is orders of magnitude apart. Distinguish them with counters rather than guessing, and manage the working set, not just the allocation size.

## References

[^ostep-tlb]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 19 "Paging: Faster Translations (TLBs)," footers read as version 0.91, chapter-local pp. 1-2 (PDF pp. 209-210): the TLB as an address-translation cache and the hit and miss control flow. Chapter 19 begins at PDF p. 209.
[^ostep-locality]: OSTEP ch. 19 (v0.91), chapter-local p. 5 (PDF p. 213): temporal and spatial locality as rules of thumb.
[^ostep-ctx]: OSTEP ch. 19 (v0.91), chapter-local pp. 7-9 (PDF pp. 215-217): TLB entry contents (valid bit, protection bits, address-space identifier) and the context-switch issue of section 19.5.
[^thp]: Linux kernel documentation, [Transparent Hugepage Support](https://docs.kernel.org/admin-guide/mm/transhuge.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): one TLB entry maps a larger range with huge pages, reducing TLB misses; availability and policy are configurable and workload-dependent.
[^ostep-fault]: OSTEP ch. 21 "Beyond Physical Memory: Mechanisms," v0.90, chapter-local pp. 4-5 (PDF pp. 244-245): the present bit, the page-fault handler, and why the OS rather than hardware handles faults. Chapter 21 begins at PDF p. 241.
[^ostep-major]: OSTEP ch. 21 (v0.90), chapter-local p. 5 (PDF p. 245): the process is blocked while the fault's I/O is in flight and other processes can run.
[^getrusage]: Linux man-pages 6.19, [getrusage(2)](https://man7.org/linux/man-pages/man2/getrusage.2.html): `ru_minflt` and `ru_majflt` definitions. The macOS host used for the example reports `ru_minflt` for first-touch zero-fill pages; semantics there may differ from Linux in detail.
[^ostep-thrash]: OSTEP ch. 22 "Beyond Physical Memory: Policies," v0.91, chapter-local p. 14 (PDF p. 263), section 22.11 "Thrashing": admission control, working sets, and the out-of-memory killer. Chapter 22 begins at PDF p. 250.
