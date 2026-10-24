---
title: "The page cache, buffering, and fsync"
subtitle: "Why write() returns before data is safe, what fsync actually waits for, and how to write code that stays correct when only part of a write succeeds."
description: "Understand the page cache and write-back, handle partial writes, use fsync on files and directories, know what O_DIRECT and O_SYNC change, and separate visibility to other processes from durability across a crash."
readingTime: "10 min"
---

When `write` returns success, the kernel has accepted your bytes. It has usually not written them to storage. This is deliberate. Buffering makes writes fast and lets the kernel batch them, and it is the reason a process can write a megabyte in microseconds. It is also the reason that "I called write" does not mean "the data survives a crash".

## Reads and writes go through memory

Most filesystems keep recently used blocks in memory and share that memory with virtual memory as a **unified page cache**. The book explains that caching avoids repeated reads and that writes are buffered for a while, often described as between five and thirty seconds, before being sent to the device.[^ostep-cache] Buffering has three benefits: batching several updates into fewer I/Os, scheduling the I/Os better, and avoiding some writes entirely, as when a file is created and deleted before it is flushed.[^ostep-cache]

The price is a window in which a crash loses accepted writes.[^ostep-write] On Linux, the kernel's flusher threads write dirty data when it ages past a threshold or when too much memory is dirty, and a process that dirties memory too fast can be made to start writeback itself. Those thresholds are tunable through `vm.dirty_*` settings, so measure the machine you run on.[^sysctl] `/proc/meminfo` reports the current `Dirty` and `Writeback` amounts.[^meminfo]

Two consequences follow:

- **Visibility is not durability.** Another process reading the file sees your data at once, because it reads the same cache. The [example](/examples/os/write_durably.c) opens a second descriptor and reads back 25 bytes before any `fsync`.
- **Cache hits hide device cost.** Reading data you just wrote is fast. It says nothing about the device, which matters when you benchmark.

## Partial writes

`write` may transfer fewer bytes than requested, for example when a pipe or socket buffer is full, when a signal interrupts it, or when a resource limit is hit.[^write] On a regular file a short count is rare, but code that assumes it never happens will eventually corrupt a stream. The usual structure is a loop: write the remainder after a short count, retry on `EINTR`, and fail on any other error. A return of 0 for a nonzero request is also no progress; treat it as an error instead of looping forever, as the example's helper does.

The example's second demo makes it visible on a nonblocking pipe. A 1 MiB write is accepted only as 65,536 bytes, and the next write fails with `EAGAIN`. Reads have the matching rule: a short read is not an error and not necessarily end of file.

## What fsync waits for

`fsync(fd)` flushes the file's modified data and metadata to the storage device and blocks until the device reports completion. On Linux, this includes flushing a disk cache if one is present.[^fsync] `fdatasync` skips metadata that is not needed to read the data back, such as timestamps, and so can do less work.[^fsync] The book adds that after creating a file you may also need `fsync` on the **directory**, so the file's name is durably part of it, and that this detail is often missed.[^ostep-fsync]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/write-path-fsync.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/write-path-fsync.svg" width="960" height="540" loading="lazy" alt="A left-to-right path of five stages: application buffer, page cache with dirty pages, filesystem and block layer, device write cache, persistent media. A marker says write returns at the page cache stage, where other readers see the bytes but a crash can lose them. Another marker says fsync returns after the device reports done, and that on macOS fsync alone stops earlier and F_FULLFSYNC asks the drive to flush its cache. Boxes below say the directory entry is separate, errors can arrive late at fsync, and a single test cannot prove power-loss behavior." />
  </a>
  <figcaption>Figure 1. The stages between write() and durable storage. Different calls wait for different stages.</figcaption>
</figure>

| Mechanism | What it changes | What it does not give you |
| --- | --- | --- |
| `write` | Copies into the page cache | Durability, or atomicity of a multi-write update |
| `fsync(fd)` | Waits until that file's data and metadata are on the device | The directory entry of a newly created file, unless that is also synced |
| `fsync(dirfd)` | Persists the directory's own changes, such as a new name | The file's data, which needs its own `fsync` |
| `O_SYNC` | Each write completes with synchronized I/O *file integrity* completion: the data plus the metadata needed to retrieve it, and the other associated metadata updates | A cheaper way to do many small writes |
| `O_DSYNC`, `fdatasync` | *Data integrity* completion: the data plus only the metadata needed to read it back, so a timestamp-only change can be skipped | The full file-integrity guarantee of `O_SYNC` and `fsync` |
| `O_DIRECT` | Bypasses most caching for the data transfer | A guarantee of durability on its own; the man page says to add `O_SYNC` for that, and alignment rules apply |
| macOS `F_FULLFSYNC` | Asks the drive to flush its buffered data | Anything on filesystems that do not support it. A caller that falls back to `fsync` has changed the guarantee and should say so, not treat the two as equal |

The `open(2)` page states that `O_DIRECT` alone does not give the guarantees of `O_SYNC`, and that `O_SYNC` flushes data and all associated metadata while `O_DSYNC` flushes only the metadata needed for a later read to succeed.[^open] On macOS, the local `fsync(2)` page warns that `fsync` does not make the drive flush its cache, and tells programs that need ordering to use `F_FULLFSYNC`.[^macos] The example asks for `F_FULLFSYNC` where it exists and treats a failure as fatal: it does not quietly fall back to `fsync`, which would weaken the promise and could mask an `EIO`. Where `F_FULLFSYNC` is absent it uses `fsync`.

`fsync` is not free. In the example, 64 writes of 4 KiB with a single flush at the end took about 0.004 s, while flushing after each write took about 0.2 s, in three runs on one Apple laptop with `F_FULLFSYNC`:

```text
demo 1: second descriptor read 25 bytes before any fsync: "hello from the page cache"
demo 2: write of 1048576 bytes to a nonblocking pipe accepted 65536 (partial); the next write failed with EAGAIN
demo 3: flush of the file returned 0; fsync of its directory returned 0
        64 x 4096-byte writes: one flush at the end 0.0036 s, a flush after every write 0.1998 s
```

That ratio is specific to this laptop, filesystem, and flush call. Do not carry it to a server. The design lesson is to **group** records and flush once per group, which is what a write-ahead log does as described in [WAL and crash recovery](/system/learn/wal-and-crash-recovery/). The program exits nonzero if either flush fails. To check that path I compiled scratch copies with the file flush and the directory `fsync` forced to fail with `EIO`; both printed the failure, skipped the timing and exited 1. Those were injected failures, not real device errors.

## Errors arrive late

Because writes are buffered, a failure may only appear when the kernel tries to write back. `fsync` can return `EIO`, and the man page notes that since Linux 4.13 write-back errors are reported to all descriptors that might have written the data, with more precise reporting on some filesystems such as NFS.[^fsync] So check the return of `fsync`, and of `close`, and treat a failure as meaning the state of the file is uncertain, rather than just retrying and moving on.

## What the example cannot show

The example only calls the APIs and measures. It does not cut power, kill the machine, or inspect the device. A successful `fsync` is a promise made by the filesystem and storage stack beneath it. That promise holds only if the layers keep it, including drive firmware. Do not run destructive crash tests on a laptop to "prove" it.

## Failure trace: the acknowledged write

1. A service appends an order record with `write`, returns "saved" to the client, and flushes in the background every few seconds.
2. The host loses power 800 ms later.
3. After reboot, the file ends before that record. The client was told it was saved.
4. Nothing malfunctioned. The kernel behaved as designed.
5. The fix is to decide what "acknowledged" means: either `fsync` (file, and directory if new) before acknowledging, or explicitly accept a loss window and say so.

<details class="knowledge-check">
<summary>A process writes a file and then another process reads it successfully. Does that show the data is durable?</summary>

No. Both processes use the page cache, so the reader sees the data immediately. Durability requires that the data reached persistent storage, which is what a successful `fsync` (and a directory `fsync` for a new name) is meant to provide.

</details>

**Takeaway:** write returns when the kernel has the bytes. Loop on partial writes, call `fsync` where an acknowledgment promises durability, sync the directory when the name matters, check every result, and group records to amortize the flush.

## References

[^ostep-cache]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 40 "File System Implementation," footers read as version 0.91, chapter-local pp. 14-15 (PDF pp. 491-492), section 40.7 on caching, buffering, and the unified page cache. Chapter 40 begins at PDF p. 478.
[^ostep-write]: OSTEP ch. 40 (v0.91), chapter-local p. 16 (PDF p. 493), the durability and performance trade-off.
[^ostep-fsync]: OSTEP ch. 39 "Interlude: Files and Directories," footers read as version 0.91, chapter-local pp. 7-8 (PDF pp. 465-466), section 39.6 on `fsync` and the directory. Chapter 39 begins at PDF p. 459.
[^write]: Linux man-pages 6.19, [write(2)](https://man7.org/linux/man-pages/man2/write.2.html): a successful `write` may transfer fewer bytes than requested.
[^fsync]: Linux man-pages 6.19, [fsync(2)](https://man7.org/linux/man-pages/man2/fsync.2.html): flushing data and metadata including a disk cache, `fdatasync`, the directory note, and `EIO` reporting since Linux 4.13.
[^open]: Linux man-pages 6.19, [open(2)](https://man7.org/linux/man-pages/man2/open.2.html): `O_DIRECT` and `O_SYNC`.
[^sysctl]: Linux kernel documentation, [Documentation for /proc/sys/vm](https://docs.kernel.org/admin-guide/sysctl/vm.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): `dirty_ratio`, `dirty_background_ratio`, `dirty_expire_centisecs`, and `dirty_writeback_centisecs`.
[^meminfo]: Linux man-pages 6.19, [proc_meminfo(5)](https://man7.org/linux/man-pages/man5/proc_meminfo.5.html): the `Dirty` and `Writeback` fields.
[^macos]: macOS `fsync(2)` and `fcntl(2)` manual pages as installed on the author's host: `fsync` does not by itself flush the drive's cache, and `F_FULLFSYNC` does where the filesystem supports it. Not a web source; run `man fsync` and `man fcntl` on macOS to confirm for your version.
