---
title: "Address spaces and page tables"
subtitle: "Every pointer your program holds is a virtual address. Hardware and the kernel translate it through per-process tables that are sparse and permission-checked."
description: "Explain virtual address spaces, page numbers and offsets, multi-level page tables, and permission bits, then see where mapped, reserved, and unmapped ranges differ in a real process."
readingTime: "10 min"
---

When code dereferences a pointer, the address is **virtual**. The processor translates it, on every access, to a physical location using tables the kernel maintains for each process. This one mechanism provides isolation (a process cannot name another's memory), flexibility (the kernel can place pages anywhere), and the sparse, enormous address space that modern programs assume.

## The address space as an abstraction

A process's **address space** is its view of memory: program code, static data, a heap, a stack per thread, and any mapped files or shared regions. The book frames this as the OS's job of virtualizing memory so each program behaves as if it had private memory, with isolation as the central goal.[^ostep-as] The real layout is not the textbook's simple three-region picture. Modern address spaces contain many mappings: shared libraries, thread stacks, memory-mapped files, and guard pages, in addresses that are often randomized per run.

The [example](/examples/os/address_layout.c) prints one address from each region. Compiled with Apple clang 21 and run on macOS (Apple silicon), the first line is already informative:

```text
page size: 16384 bytes
code         0x0001003c84f8  page 0x400f2  offset 0x4f8
global       0x0001003d0000  page 0x400f4  offset 0x000
malloc       0x000100b9d340  page 0x402e7  offset 0x1340
mmap         0x0001003e8000  page 0x400fa  offset 0x000
stack        0x00016fa36724  page 0x5be8d  offset 0x2724
child touching the PROT_NONE page was killed by signal 10 (SIGBUS)
page 0 of the same mapping is still writable
```

The page size is 16 KiB on this machine, not the 4 KiB many tutorials assume, so query it with `sysconf(_SC_PAGESIZE)` instead of hard-coding. A second run printed different addresses, which is address-space randomization at work. A third observation: the deliberately forbidden access in a short-lived child ended with `SIGBUS` here, where Linux would normally report `SIGSEGV`. Both mean "the hardware refused this access," and the code accepts either. These addresses and signals are properties of this host.

## Pages, numbers, and offsets

Memory is translated in fixed-size units called **pages**; physical memory is divided into **frames** of the same size. A virtual address splits into a **virtual page number (VPN)** and an **offset** within the page. Translation replaces the VPN with a **physical frame number** and keeps the offset. The book works through this with a toy 64-byte address space and 16-byte pages, where the top two bits select among four pages.[^ostep-paging] The `page` and `offset` columns above are the same arithmetic with real values.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/virtual-address-page-walk.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/virtual-address-page-walk.svg" width="960" height="540" loading="lazy" alt="A 48-bit virtual address with 4 KiB pages splits into four 9-bit indexes and a 12-bit offset. Each index selects an entry in one of four levels of page tables, from a top-level table down to a leaf table. The leaf entry yields a physical frame number that is combined with the offset. Notes below say empty upper entries mean unmapped regions need no lower tables, and list typical leaf entry fields." />
  </a>
  <figcaption>Figure 1. A virtual address is split into table indexes and an offset. The walk ends in a frame number.</figcaption>
</figure>

## Why tables are trees

A flat table with one entry per virtual page is easy to reason about and ruinous in size. The book's example is a 32-bit address space with 4 KiB pages: a 20-bit page number, so about a million entries, and roughly 4 MB of page table per process at 4 bytes each.[^ostep-pt-size] A 64-bit space cannot be handled that way at all.

The fix is a **multi-level page table**: a tree in which each level's entry points to the next level's table, and an empty entry high in the tree stands for an entire unmapped region with no lower tables allocated.[^ostep-multilevel] That is why a process can have a huge address space and use little memory for the tables. The cost is time: a walk reads one entry per level, which is why processors cache translations in a TLB, the topic of [TLBs, page faults, and working sets](/os/#memory). Linux's kernel documentation describes its generic hierarchy as page global directory, optional 4th-level directory, page upper directory, page middle directory, and page table entries, with the number of real levels set by the architecture. Large mappings can also be mapped by a higher-level entry directly.[^pgtable]

The entries do more than translate. A leaf entry typically includes a valid or present bit, permission bits (read, write, execute, user versus supervisor), and accessed and dirty bits. The valid bit supports sparse address spaces: unused regions are marked invalid and cost no frame.[^ostep-pte] The book's x86 entry layout is one example, and later chips add fields, so read the architecture manual before relying on any bit position.

## Mapped, reserved, committed

Three different statements are easy to conflate:

| State of a range | Has a mapping in the process? | Backed by physical memory? | Access result |
| --- | --- | --- | --- |
| Unmapped | No | No | Fault, usually fatal signal |
| Mapped but not yet touched | Yes | Not necessarily | First touch faults and the kernel supplies a page |
| Mapped, resident | Yes | Yes, a frame holds it | Normal load or store |
| Mapped, access forbidden (guard) | Yes | Irrelevant | Fault from permissions |

Creating a mapping is a promise recorded by the kernel. Physical frames are usually assigned when pages are first touched. That is why allocating a large buffer and using a small part of it can look cheap, and why resident size and virtual size diverge, covered in [Allocation, fragmentation, and memory mapping](/os/#memory).

## Failure trace: the stack that ate its guard

1. A recursive request handler runs in a thread with a fixed-size stack. The kernel and library place an inaccessible guard page below it.
2. A deeply nested request pushes frames until a store lands in the guard page.
3. The hardware raises a permission fault. The kernel finds no legitimate mapping action for it and delivers a fatal signal to the thread, which takes down the process.
4. The core file or crash log shows the faulting address adjacent to the stack mapping, and an unusually deep stack trace.

The check is the faulting address relative to the thread's stack range. Fixes are bounding recursion depth, raising the thread's stack size deliberately, or moving recursion onto the heap. A guard page turns silent corruption of neighboring memory into an immediate, diagnosable crash.

<details class="knowledge-check">
<summary>A process maps 1 GiB of anonymous memory and writes to only 40 MiB of it. What do virtual size and resident size look like, and why does the kernel not need page tables for the untouched part?</summary>

Virtual size reflects the whole 1 GiB mapping, while resident size grows only for pages that were touched and received frames, so it is about 40 MiB plus other regions. Page-table pages are allocated lazily for ranges that actually have entries, and empty upper-level entries cover the rest, so untouched ranges cost little table memory either.

</details>

**Takeaway:** a pointer is a virtual address, translated per access via a per-process tree of tables that carries permissions as well as locations. Query the page size, treat layouts as unstable, and remember that a mapping is a promise about addresses while frames arrive on use.

## References

[^ostep-as]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 13 "The Abstraction: Address Spaces," footers read as version 0.90, chapter-local pp. 3-5 (PDF pp. 134-136): the address space as the running program's view of memory, virtualization of memory, and the isolation principle. Chapter 13 begins at PDF p. 132.
[^ostep-paging]: OSTEP ch. 18 "Paging: Introduction," v0.91, chapter-local pp. 2-3 (PDF pp. 196-197): page tables as per-process structures, splitting an address into VPN and offset with a 64-byte example. Chapter 18 begins at PDF p. 195.
[^ostep-pt-size]: OSTEP ch. 18 (v0.91), chapter-local p. 5 (PDF p. 199), section 18.2: the 4 MB-per-process estimate for a 32-bit address space with 4 KiB pages and 4-byte entries. The numbers are the book's illustration, not a measurement.
[^ostep-multilevel]: OSTEP ch. 20 "Paging: Smaller Tables," v0.91, chapter-local pp. 5-6 (PDF pp. 230-231), the multi-level page table and the page directory figure comparison. Chapter 20 begins at PDF p. 226.
[^ostep-pte]: OSTEP ch. 18 (v0.91), chapter-local p. 6 (PDF p. 200), section 18.3: page-table entry contents, the valid bit for sparse address spaces, and the example x86 entry.
[^pgtable]: Linux kernel documentation, [Page Tables](https://docs.kernel.org/mm/page_tables.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): generic hierarchy of PGD, P4D, PUD, PMD, and PTE, and mapping large ranges from higher-level entries. The 48-bit, four-level, 4 KiB split in Figure 1 is an x86-64 example; other architectures and kernel configurations differ (for example five-level tables and 16 KiB pages on the macOS host used above).
