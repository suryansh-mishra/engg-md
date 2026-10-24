---
title: "Files, inodes, and atomic replacement"
subtitle: "Why a filename is not a file, what hard links and unlink really do, and how to replace a file so that readers never see half of it."
description: "Separate names, inodes, and open file descriptions, understand hard links and unlink-while-open, and use temp file plus fsync plus rename plus directory fsync for atomic replacement, including what it does not preserve."
readingTime: "9 min"
---

A path like `/etc/app/config.txt` feels like the file itself. It is not. It is a name in a directory, and the file is a separate object that the name points to. Once you hold that distinction, hard links, deleting a file that is still open, and the standard recipe for safely rewriting a configuration file all follow from it.

## Names, inodes, and open files are three things

A Unix filesystem keeps an **inode** for each file. The inode holds the metadata: size, owner, mode, timestamps, link count, and where the data blocks are. It does not hold the name. The book's simple filesystem layout reserves a table of inodes, bitmaps that track which inodes and blocks are in use, and a data region.[^ostep-layout]

A **directory** is itself a file whose contents are a list of (name, inode number) pairs, including entries for `.` and `..`.[^ostep-dir] Looking up `config.txt` means reading the directory and finding the inode number it maps to.

An open file adds a third object. `open` returns a descriptor that refers to an open file description, which refers to the inode, as covered in [file descriptors, pipes, and IPC](/os/#processes). Once open, the descriptor tracks the inode, not the name.

| Thing | Lives in | Identity | Can several exist for one file? |
| --- | --- | --- | --- |
| Name | A directory entry | Path component | Yes, each is a hard link |
| Inode | The filesystem | Inode number, unique within one filesystem | One per file |
| Open file description | The kernel, per successful `open` | A kernel object; process descriptors refer to it, and `dup` or `fork` share one | Yes, one per `open` |

`stat` exposes the inode's fields, including `st_ino` (the inode number), `st_nlink` (the link count), and `st_size`.[^ostep-stat]

## Hard links, unlink, and deleting an open file

`link(old, new)` adds a second directory entry that points to the same inode. There is no "original" and no "copy": both names are equal, and the link count goes up. `unlink(name)` removes one entry and decrements the count. The book describes this reference count in the inode, and the file's data is released only when the count reaches zero.[^ostep-link]

Open descriptors count too. The `unlink(2)` page says that if the removed name was the last link but a process still has the file open, the file continues to exist until the last descriptor is closed.[^unlink] That explains two familiar operational facts. A program can delete a log it is still writing and the disk space does not come back until the process exits or closes it. And a process can create a file, `unlink` it at once, and keep using it as private scratch space that vanishes on a crash.

Hard links have limits. Because they share an inode number, they cannot cross filesystems. A symbolic link stores a path instead and has different failure modes, such as dangling targets.

## What rename guarantees

`rename(old, new)` changes directory entries. If `new` already exists, the `rename(2)` page says it is atomically replaced, so that no other process looking up `new` finds it missing.[^rename] The data blocks are not copied. Only the name-to-inode mapping changes, which is why the operation is cheap and why the old file's other names and open descriptors are unaffected.[^rename] It requires both paths to be on the same mounted filesystem, otherwise it fails with `EXDEV`.[^rename]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/atomic-replace-inodes.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/atomic-replace-inodes.svg" width="960" height="540" loading="lazy" alt="Four steps (temp file, write and fsync, rename, fsync directory) above two diagrams. Before rename, config.txt, config.link and an open descriptor all point to inode A holding version 1. After rename, config.txt points to inode B holding version 2, while config.link and the open descriptor still point to inode A. Three notes cover atomicity, side effects of a new inode, and durability." />
  </a>
  <figcaption>Figure 1. Rename swaps which inode a name points to. Other names and open descriptors keep the old inode.</figcaption>
</figure>

Two different guarantees are in play here, and mixing them up causes real bugs.

- **Atomic visibility.** Other processes see either the old file or the new one. This is what rename gives you while the machine keeps running.
- **Crash durability.** After a power loss, what is on disk depends on what had been flushed. The book says rename is "(usually)" atomic with respect to crashes and that no odd in-between state arises, but it also shows the editor recipe with a flush of the new file before the rename.[^ostep-rename] The wording "usually" is a warning that this depends on the filesystem.

## The replacement recipe

To replace a file so that a crash leaves either the old or the new version complete:

1. Create a temporary file **in the same directory**, so the rename stays on one filesystem. Use `O_EXCL` so you never clobber someone else's temp file.
2. Write the complete new contents, handling partial writes and `EINTR`.
3. Set the mode, and the owner if you are privileged and it matters.
4. `fsync` the temp file. Without this, a crash after the rename can leave the new name pointing at a file whose data never reached disk.
5. `rename` the temp file over the target.
6. `fsync` the directory, so the new directory entry itself is durable.[^fsync] If this step fails, the rename has already happened: other processes may already see the new name, and after a crash either version may be present. Report the uncertainty instead of rolling back or assuming the old file survives.

Step 4 is the one people skip. Some filesystems try to cover for it: ext4's `auto_da_alloc` option detects replace-by-rename and forces the new file's delayed-allocation blocks out at the next journal commit in `data=ordered` mode, to avoid zero-length files after a crash.[^ext4] That is a heuristic added for applications that did not flush. It is specific to ext4, can be turned off, and gives no promise about when the data is durable. Portable code flushes explicitly.

The [example](/examples/os/atomic_replace.c) follows this recipe in a private scratch directory and removes everything afterwards. On macOS, where plain `fsync` does not flush the drive's cache, it asks for `F_FULLFSYNC` and treats any failure as fatal. It does not fall back to `fsync`, because that would silently weaken the promise and could hide an `EIO`. The directory flush is a plain `fsync`. If that flush fails after the rename, the example exits nonzero and says so, because the new name may already be visible and its durability is unknown. It is not a rollback. As covered in [the page cache and fsync](/os/#io-and-production), a flush error means the state is uncertain. Output from one run on macOS arm64, repeated with identical results on later runs:

```text
demo 1: inode changed: yes; the old descriptor reads "version 1", a new open reads "version 2"
demo 2: update failed before rename: yes; destination still reads "version 2"; temp file removed: yes
demo 3: before replace the file had 2 links; after, the name reads "version 4" but the hard link reads "version 2" (links now 1)
```

The program does not crash the machine or test power-loss behaviour, so these results show atomic visibility and inode semantics only. They do not demonstrate durability. To check the error paths I compiled scratch copies that force the file flush to fail with `EIO` or `ENOTSUP` and the directory flush to fail with `EIO`. Each exited with status 1 and the expected message; these were injected failures, not real device errors.

## What replacement costs you

A new inode is a new file, so anything attached to the old inode is lost unless you carry it over.

| Property | After replace by rename |
| --- | --- |
| Permissions | Whatever you set on the temp file; copy them from the old file |
| Owner and group | The creating user's; changing owner usually needs privilege |
| ACLs and extended attributes | Not carried over; copy them if they matter |
| Other hard links | Still point to the old data; the replaced name no longer shares it |
| Open descriptors elsewhere | Keep the old contents; they do not see the update |
| Concurrent writers | Their writes go to the old inode and are silently lost |

The last row is the important one for production. Replacement is the right tool for whole-file publication of configuration or a snapshot, where readers should see a consistent version. It is the wrong tool for a file that several writers append to, or for a file that must keep its identity for hard links, mount points, or file watchers set on the inode. For updates inside a large file, you need a log or journal, as in [crash consistency and journaling](/os/#io-and-production).

## Failure trace

An installer writes `config.txt` with `open(O_TRUNC)`, `write`, and `close`.

1. `O_TRUNC` empties the live file at once. A reader that opens it now sees an empty file.
2. The process is killed halfway through the write. The file is left half-written.
3. Even if the process survives, a power loss before writeback can leave a zero-length or stale file, since `close` does not flush.

The recipe fixes the first two failures: the live name never refers to anything but a complete old or complete new file. The temp-file `fsync` fixes the third. A leftover temp file after a crash is harmless and can be cleaned up on startup.

<details class="knowledge-check">
<summary>Knowledge check: a service replaces a log file's name with a fresh empty file by rename, but the old process keeps writing and disk usage does not drop. Why, and what is the fix?</summary>

The old process holds an open file description for the old inode. Renaming or unlinking the name does not free the inode while that descriptor is open, and the process keeps writing to the old inode, not to the new file at the old name. Disk space returns only when the last descriptor (including duplicates and inherited copies) closes. The usual fix is for the process to reopen its log path after rotation, for example on a signal or a reload command, or to restart it. `copytruncate`-style rotation instead copies the file and truncates the same inode, so the process keeps its descriptor, but writes between the copy and the truncate can be lost. Tools that list open files can show an open-but-unlinked file, so check before assuming the rotation worked.
</details>

**Takeaway:** A name is a directory entry pointing to an inode, and open descriptors point to the inode too. Rename gives atomic visibility by swapping that mapping. For crash safety you still need to flush the temp file before the rename and the directory after it, and you must carry over any metadata the new inode does not inherit.

## References

[^ostep-layout]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 40 "File System Implementation," footers read as version 0.91, chapter-local p. 4 (PDF p. 481), inode and data bitmaps and the superblock. Chapter 40 begins at PDF p. 478.
[^ostep-dir]: OSTEP ch. 40 (v0.91), chapter-local p. 9 (PDF p. 486), section 40.4: a directory holds (name, inode number) pairs including `.` and `..`.
[^ostep-stat]: OSTEP ch. 39 "Interlude: Files and Directories," footers read as version 0.91, chapter-local p. 9 (PDF p. 467), section 39.8 on `stat`. Chapter 39 begins at PDF p. 459.
[^ostep-link]: OSTEP ch. 39 (v0.91), chapter-local pp. 12-13 (PDF pp. 470-471), section 39.13 on hard links: `link` adds a name for the same inode number, and `unlink` checks the inode's reference count.
[^ostep-rename]: OSTEP ch. 39 (v0.91), chapter-local pp. 8-9 (PDF pp. 466-467), section 39.7: rename is "(usually)" atomic with respect to crashes, with the temp-file, flush, and rename editor pattern.
[^rename]: Linux man-pages 6.19, [rename(2)](https://man7.org/linux/man-pages/man2/rename.2.html): atomic replacement of an existing `newpath`, unaffected hard links and open descriptors for `oldpath`, and `EXDEV` across filesystems.
[^unlink]: Linux man-pages 6.19, [unlink(2)](https://man7.org/linux/man-pages/man2/unlink.2.html): a removed file that is still open persists until the last descriptor is closed.
[^fsync]: Linux man-pages 6.19, [fsync(2)](https://man7.org/linux/man-pages/man2/fsync.2.html): calling `fsync` on a file does not necessarily ensure that its directory entry has reached disk, and an explicit `fsync` on a descriptor for the directory is also needed.
[^ext4]: Linux kernel documentation, [ext4 General Information](https://docs.kernel.org/admin-guide/ext4.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): the `auto_da_alloc` mount option and its `data=ordered` behaviour.
