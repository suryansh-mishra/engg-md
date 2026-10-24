---
title: "Crash consistency and journaling"
subtitle: "What a power failure can leave on disk, how a write-ahead journal makes filesystem metadata recoverable, and why that still does not make your application's updates atomic."
description: "Enumerate crash states for a multi-block filesystem update, see why commit ordering and barriers matter, compare data, ordered, and writeback journaling, and separate filesystem consistency from application-level transactions."
readingTime: "10 min"
---

A single `write` call can change several blocks on disk, and the disk makes no promise to finish all of them. After a power failure the filesystem has to find itself in a state it can use. That is the crash-consistency problem. Many widely used filesystems answer it with a journal, and others avoid overwriting in place altogether with copy-on-write designs.[^ostep-cow] The journaling answer is narrower than people tend to assume, so this lesson is about where its guarantees stop.

## One append, three writes

Take a simple update: append one block to an existing file. The filesystem must change three on-disk structures: the inode, which now points at a new block and records a larger size; the allocation bitmap, which marks that block used; and the data block itself.[^ostep-example] These sit in the page cache first and reach the device later, in whatever order the filesystem and the drive choose, as the [previous lessons](/os/#io-and-production) covered.

If power fails after only some of those writes, the book walks through each case:[^ostep-crash]

- **Data only:** harmless. Nothing points at it, so it is as if the write never happened, though the user lost data.
- **Inode only:** the inode points at a block the bitmap calls free, and the block holds stale contents. The structures disagree.
- **Bitmap only:** a block is marked used but belongs to no file. This is a space leak.
- **Inode and bitmap, no data:** the metadata is consistent, but the file contains garbage.

The other pairs fail in similar ways. The ideal is an atomic move from one consistent state to another, but the device commits one write at a time and power can fail between any two.[^ostep-problem]

The older fix is `fsck`: scan the whole filesystem after a crash and repair inconsistencies. It works, but its cost grows with the size of the volume, which the book describes as wasteful as disks grew.[^ostep-fsck]

## Write-ahead logging

Journaling borrows from databases. Before overwriting structures in place, write a note describing the update to a separate log area. If a crash interrupts the in-place writes, recovery reads the log and redoes the update, instead of scanning the disk.[^ostep-journal] A transaction has a begin record, the blocks to write, and a commit record. The protocol, in the form the book builds up, is:[^ostep-protocol]

1. **Journal write:** write the transaction contents to the log and wait.
2. **Journal commit:** write the commit record and wait. The transaction is now committed.
3. **Checkpoint:** write the blocks to their final locations.
4. **Free:** later, once the checkpointed blocks are durable, release the journal space for reuse.

Recovery after a crash scans the log. A transaction without a valid commit is skipped, and the update never happened. A committed one is replayed, and replaying is safe to repeat because it writes the same final contents again. This is **redo logging**.[^ostep-recovery]

The unit here is a **journal transaction**, which the filesystem forms. It is not one arbitrary system call. The filesystem may split a large `write` across several transactions or group many operations into one, so a journal does not make each call atomic. What goes into a transaction also depends on the mode below: in the common ordered and writeback modes, file data is not journaled at all.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/journal-commit-ordering.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/journal-commit-ordering.svg" width="960" height="540" loading="lazy" alt="Four phases left to right: write data and journaled metadata, commit record, checkpoint to final locations, free journal space once the checkpoint is durable, with barriers after the first two. Below, three crash windows: before the commit is durable recovery discards the transaction and the old state remains, during the checkpoint recovery replays and the new state results, after the checkpoint the new state is already in place. Two notes say what the journal protects and what it does not." />
  </a>
  <figcaption>Figure 1. Commit ordering with barriers. A crash before the commit record is durable yields the old state; after it, recovery rolls the update forward.</figcaption>
</figure>

## Ordering is the whole point

The protocol only works if the commit record reaches disk after everything it vouches for. Drives have write caches and may complete a large batch of writes in any order. If the commit record lands but a data block in the transaction does not, the journal contains a transaction that looks valid and recovery will replay garbage into place.[^ostep-aside] The book gives the fix as two steps: write everything except the commit record, wait, then write the commit.[^ostep-aside] Filesystems enforce that wait with write barriers or cache flushes. The book also warns that some drives were found to ignore such requests to look faster.[^ostep-barrier] The ext4 documentation describes barriers as the thing that enforces on-disk ordering of journal commits and makes volatile write caches safe to use, at a performance cost.[^ext4]

A transaction checksum is an alternative to the barrier between payload and commit. Put a checksum of the contents in the commit record, and recovery can detect a half-written transaction and discard it, so the filesystem need not wait for the payload before it issues the commit record.[^ostep-checksum] That removes one ordering wait, not every durability wait. Everything the transaction needs, payload and commit record, must still be durable before the filesystem checkpoints it, reuses its log space, or tells a caller the update is durable. A checksum only lets recovery reject a torn transaction. It does not make a commit record safe to act on while its payload is still in a volatile cache.

## Data, ordered, and writeback modes

Journaling every data block doubles write traffic. Hence the common modes, which the book describes for ext3 and the ext4 documentation describes for ext4:[^ostep-modes][^ext4]

| Mode | What goes in the journal | After a crash |
| --- | --- | --- |
| Data | Metadata and file data | Metadata and data consistent; data written twice |
| Ordered (ext4 default) | Metadata only; newly allocated data blocks are written out before the metadata that points to them commits | Metadata consistent; committed metadata never points at uninitialized new blocks |
| Writeback | Metadata only; no data ordering | Metadata consistent; a file may contain stale data |

Ordered mode's promise concerns blocks that are newly allocated: they are written before the metadata that makes them reachable. It does not make an in-place overwrite of existing file data atomic. After a crash a partly overwritten block range can hold a mix of old and new data. The ext4 documentation warns that writeback can leave stale data exposed in recently written files after an unclean shutdown, which can be a security exposure.[^ext4] It also marks `data=journal` as deprecated, so check your kernel's documentation before choosing it.[^ext4] All of these keep **metadata** consistent. They differ only in what they say about your data.[^ostep-modes]

## Try every crash point

The [simulator](/examples/os/journal_sim.py) models the three-block append on a toy disk. It is not ext4 and no real disk is touched. It enumerates every state a crash could leave: all earlier barrier epochs are persisted, and any subset of the current epoch is. Then it runs a recovery for each. Output from one run on macOS arm64, using Python 3.14:

```text
in-place, no journal: 9 crash states
      1  consistent metadata, wrong data
      2  inconsistent: inode points at a free block
      2  inconsistent: leaked block
      2  new state
      2  old state
data journal, barrier before commit: 27 crash states
     10  new state
     17  old state
data journal, no barrier, no checksum: 41 crash states
      1  consistent metadata, wrong data
      6  corrupt metadata replayed from stale journal slot
     10  new state
     24  old state
data journal, no barrier, checksum: 41 crash states
     10  new state
     31  old state
ordered metadata journal: 23 crash states
      6  new state
     17  old state
metadata journal, data unordered: 19 crash states
      5  consistent metadata, wrong data
      5  new state
      9  old state
two separate operations: 3 crash points, 1 with a + b != 100
one replaced record: 2 crash points, 0 with a + b != 100
```

Reading the table, with its limits stated: this is a toy with one data block, a single transaction, and a device that persists whole epochs in order. Within that model, with no journal 5 of 9 crash states are damaged, and with a barrier before the commit every state is cleanly old or new. "Old or new" is a property of this model, where the new data block is journaled or written to a previously free block. It is not a promise that a real in-place overwrite is atomic. Dropping the barrier produces corrupt states, and a checksum lets recovery reject the torn transaction without the barrier. Even in the checksum case the model keeps the checkpoint in a later epoch than the journal write, so the whole payload and commit record are durable before the in-place writes begin. The checksum removes the wait between payload and commit, not the wait before the checkpoint. Writeback ordering recovers consistent metadata but can expose stale data, as the ext4 warning says. These counts come from the model's choices, so they show the shape of the argument, not real failure rates.

## What journaling does not give you

The last two lines of the output are the important ones for application code. A journal makes each *journal transaction* atomic with respect to recovery, and the filesystem decides how your calls map onto transactions. It does not make a sequence of your operations atomic. An application that debits one file and credits another can crash between the two operations, even if the filesystem recovers each one cleanly. The invariant `a + b = 100` is broken in one of three crash points, and the filesystem has no idea that invariant exists.

Journaling also does not mean your data is durable when `write` returns. It protects consistency of what reached disk, while durability still needs `fsync` and a device that honours it. And what is guaranteed depends on the filesystem and its mount options, so do not carry guarantees from ext4 `data=ordered` to another filesystem.

The usual ways to get an application-level atomic update are the ones from [files, inodes, and atomic replacement](/os/#io-and-production), which replace a single self-contained file, or an application write-ahead log, which is exactly the technique a database uses.[^wal] See [WAL and crash recovery](/system/learn/wal-and-crash-recovery/) for that design.

## Failure trace

A service appends a record to a data file and then updates a separate index file, with no `fsync`.

1. Both writes sit in the page cache. The filesystem journals each file's metadata correctly.
2. Power fails after the data file's blocks and metadata are committed but before the index is.
3. After recovery the filesystem is consistent. The data file has the record and the index does not mention it.
4. The service restarts and trusts the index, and the record is invisible, or worse, a later append reuses its position.

The filesystem did its job. The missing piece was an application-level commit point, for example a single log whose entries are checksummed and replayed at startup.

<details class="knowledge-check">
<summary>Knowledge check: a filesystem mounted in ordered mode recovers cleanly after a crash, yet a file the application just created is empty. Is the filesystem broken?</summary>

Not necessarily. Ordered mode keeps the metadata consistent and ensures data is written before the metadata that points to it commits. It does not promise that data you never flushed will be there. If the application never called `fsync`, the whole creation may have been lost or an empty file may be visible, depending on the filesystem and its heuristics. The fix is in the application: flush the file, and the directory when the name must survive, before treating the update as durable.
</details>

**Takeaway:** A journal turns filesystem metadata updates into redo-able transactions, and correctness depends on the commit record's payload being durable before anything acts on that commit: a checksum can drop one barrier, not the durability wait. It keeps filesystem metadata consistent. It does not make arbitrary system calls or multi-step application updates atomic, and it does not make unflushed data durable.

## References

[^ostep-example]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 42 "Crash Consistency: FSCK and Journaling," footers read as version 0.91, chapter-local pp. 2-3 (PDF pp. 509-510), section 42.1. Chapter 42 begins at PDF p. 508.
[^ostep-crash]: OSTEP ch. 42 (v0.91), chapter-local pp. 3-4 (PDF pp. 510-511), the six crash scenarios.
[^ostep-problem]: OSTEP ch. 42 (v0.91), chapter-local p. 5 (PDF p. 512), the crash-consistency problem.
[^ostep-cow]: OSTEP ch. 42 (v0.91), chapter-local p. 17 (PDF p. 524): copy-on-write file systems never overwrite files or directories in place and flip a root structure after the updates, as an alternative to journaling.
[^ostep-fsck]: OSTEP ch. 42 (v0.91), chapter-local pp. 5-7 (PDF pp. 512-514), section 42.2 on the file system checker.
[^ostep-journal]: OSTEP ch. 42 (v0.91), chapter-local p. 7 (PDF p. 514), section 42.3 on write-ahead logging.
[^ostep-protocol]: OSTEP ch. 42 (v0.91), chapter-local pp. 8, 11, 13 (PDF pp. 515, 518, 520), the journal write, commit, checkpoint, and free steps.
[^ostep-recovery]: OSTEP ch. 42 (v0.91), chapter-local p. 11 (PDF p. 518), recovery and redo logging.
[^ostep-aside]: OSTEP ch. 42 (v0.91), chapter-local pp. 9-10 (PDF pp. 516-517), the asides on forcing writes and optimizing log writes.
[^ostep-barrier]: OSTEP ch. 42 (v0.91), chapter-local p. 9 (PDF p. 516), write barriers and drives that ignore them.
[^ostep-checksum]: OSTEP ch. 42 (v0.91), chapter-local p. 10 (PDF p. 517), transaction checksums.
[^ostep-modes]: OSTEP ch. 42 (v0.91), chapter-local pp. 13-15 (PDF pp. 520-522), data journaling, metadata (ordered) journaling, and the statement that all modes keep metadata consistent and vary in data semantics.
[^ext4]: Linux kernel documentation, [ext4 General Information](https://docs.kernel.org/admin-guide/ext4.html) (docs.kernel.org, Linux 7.3.0 build as retrieved): the `data=journal`, `data=ordered` (default), and `data=writeback` modes, the `barrier` option, and the stale-data warning for writeback.
[^wal]: OSTEP ch. 42 (v0.91), chapter-local p. 7 (PDF p. 514): the book describes filesystem journaling as write-ahead logging borrowed from databases.
