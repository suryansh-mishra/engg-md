---
title: "CPU caches, false sharing, and locality"
subtitle: "Memory is accessed in cache lines, and writes need ownership. Layout alone can make independent threads slow each other down."
description: "See how cache lines, locality, and coherence ownership shape performance, how false sharing arises between unrelated variables, and how to measure it without claiming a universal speedup."
readingTime: "9 min"
---

A load that hits in a cache costs a few nanoseconds. A miss that goes to main memory costs tens to hundreds.[^ostep-cache] Much of "performance tuning" at the memory level is arranging data so the hardware's guesses are right. Two ideas explain most of it: **locality** decides how often you hit, and **line ownership** decides how much it costs for several cores to write nearby data.

## Locality

Caches rely on two kinds of locality: temporal (recently used data is likely to be used again) and spatial (data near what you used is likely to be used next).[^ostep-cache] Spatial locality works because hardware moves memory in fixed-size **cache lines**, not single bytes. Touching one `int` loads the rest of its line for free.

That is why traversal order matters. The [example](/examples/os/false_sharing.c) sums a 2048 by 2048 matrix of `int` (16 MiB) stored row by row, once along rows and once along columns. On the author's host (Apple arm64 with 10 cores, Apple clang 21, `-O2`, best of five), row order took about 0.0004 s and column order about 0.012 s. The sums matched. Row order also gives the compiler an easy vectorization opportunity, so the gap is not purely a cache effect, and the ratio is specific to this machine, matrix size, and compiler. The takeaway is the direction, not the number: stride through memory in the order it is laid out.

## Coherence and ownership

With several cores, each core has its own cache holding copies of memory. Hardware keeps those copies consistent so that the program sees one shared memory, for example by invalidating other copies when one core writes.[^ostep-coherence] The details vary by CPU and protocol. A useful mental model is that a core must hold a line **exclusively** to write to it. If another core wants to write to the same line, ownership must move.

Coherence is not synchronization. The book is explicit that even with coherent caches, concurrent updates to shared structures need locks or other primitives, because coherence makes each *location* consistent and not a multi-step operation.[^ostep-coherence] The next lessons, starting with [Data races and happens-before](/os/#concurrency), cover that side.

## False sharing

Coherence works on lines, not variables. Two **logically independent** variables that happen to share a line are, to the hardware, one thing. If thread A repeatedly writes variable `a` and thread B repeatedly writes variable `b`, and both live in the same line, the line ownership bounces between the cores on nearly every write, although the program never reads the other thread's data. This is **false sharing**. **True sharing** is the case where threads really do use the same data, and the contention is part of the design.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/false-sharing-cache-line.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/false-sharing-cache-line.svg" width="960" height="540" loading="lazy" alt="Two panels. Left, adjacent counters: core 1 writes A and core 2 writes B, both inside one cache line, so ownership of the line bounces between cores. Right, padded counters: A is in line 1 and B is in line 2, so each core keeps its own line. A note says both layouts are free of data races, and that 64 bytes is a common line size but 128 bytes occurs." />
  </a>
  <figcaption>Figure 1. False sharing. The data is independent, but the line is shared.</figcaption>
</figure>

The example runs two threads, each incrementing its own relaxed atomic counter 20 million times. Each counter has exactly one writer, so neither layout has a data race. Only the placement differs: eight bytes apart versus 256 bytes apart. Measured on the same host (best of five, two runs):

| Layout | Run 1 | Run 2 |
| --- | --- | --- |
| Adjacent, 8 bytes apart | 0.410 s | 0.403 s |
| Padded, 256 bytes apart | 0.059 s | 0.073 s |

The adjacent layout was several times slower here. Do not turn that into a rule. An earlier variant of this program that replaced the atomic increment with a separate relaxed load and store showed no measurable difference on the same host (about 0.05 s for both layouts), so the instruction sequence and the CPU's store handling matter as well as the layout. A run of the example under clang's ThreadSanitizer reported no races, as expected, since the access pattern is data-race-free by construction. Benchmark your own structure on your own hardware, and expect results to differ between x86 and Arm, and across CPU generations.

Cache line size is hardware-specific. Sixty-four bytes is typical, which is why many codebases pad to 64, but the sysctl on this Apple host reported 128, so padding to 64 would have been too little here. Query the value (on Linux, for example, `coherency_line_size` under the CPU's sysfs cache directory) or pad generously, and keep padding to proven hot data. It wastes memory and can hurt locality for everything else.

## Where it hides

- Per-thread counters or statistics stored in an array indexed by thread number.
- A lock next to the data it protects, or a producer's index next to a consumer's index in a queue.
- A struct whose "read-mostly" fields share a line with a frequently written field, so readers keep losing their copies.
- A thread pool's per-worker state allocated back to back from the same allocator.

Fixes follow from the cause. Give each writer its own line (alignment or padding), shard counters per thread and combine on read, and separate read-mostly from write-hot fields. Moving a thread between CPUs also discards warm cache state, which is the cache-affinity effect described in [Scheduling, fairness, and CPU affinity](/os/#processes).[^ostep-affinity]

## Failure trace: scaling that stalls

1. A metrics library keeps one `uint64_t` counter per worker in a plain array. With one worker, throughput is high.
2. Adding workers raises CPU use but not throughput. Each worker is busy, but a profiler or hardware counters report many cache misses on stores to a few addresses.
3. Per-counter locking was not involved and the code is data-race-free, so a code review finds nothing wrong.
4. Aligning each counter to its own line restores scaling. The program was correct all along. Its memory layout was what limited it.

<details class="knowledge-check">
<summary>Two threads write different fields of one struct. There is no data race. Can this still be slow?</summary>

Yes. Different ordinary members are different memory locations, so the language says there is no race (adjacent nonzero-width bit-fields are the exception: they can form one memory location). But if the fields share a cache line, each write needs exclusive ownership of the same line, so the line moves between cores constantly. That is false sharing, and it appears as stalls on stores and high cache-miss counts, not as incorrect results.

</details>

**Takeaway:** the hardware shares memory by cache line, not by variable, so put data written by different threads on different lines, walk memory in layout order, and measure on your own hardware instead of quoting someone else's speedup.

## References

[^ostep-cache]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 10 "Multiprocessor Scheduling (Advanced)," footers read as version 0.91, chapter-local pp. 2-3 (PDF pp. 118-119), caches, cache hit versus memory latency, temporal and spatial locality. Chapter 10 begins at PDF p. 117.
[^ostep-coherence]: OSTEP ch. 10 (v0.91), chapter-local pp. 3-5 (PDF pp. 119-121), cache coherence, bus snooping, and "Don't Forget Synchronization." The book's cache sizes and latencies are illustrative, not current measurements.
[^ostep-affinity]: OSTEP ch. 10 (v0.91), chapter-local p. 5 (PDF p. 121), "One Final Issue: Cache Affinity."
