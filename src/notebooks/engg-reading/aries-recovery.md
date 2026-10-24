---
title: "ARIES: recovery through repeated crashes"
subtitle: "How a database can crash while recovering from a crash, and still avoid redoing or re-undoing the wrong work."
description: "A guided reading of the ARIES recovery paper: write-ahead logging, pageLSN, the dirty-pages table and recLSN, fuzzy checkpoints, analysis-redo-undo, and why compensation log records carry an UndoNxtLSN."
readingTime: "14 min"
---

A recovery algorithm has to survive the worst moment for a database: a crash that happens while it is already repairing the damage from an earlier crash. ARIES is the paper that made that case the design center. This guide follows its central trick, then walks a small restart by hand.

## The source and what was read

C. Mohan, D. Haderle, B. Lindsay, H. Pirahesh, and P. Schwarz, "ARIES: A Transaction Recovery Method Supporting Fine-Granularity Locking and Partial Rollbacks Using Write-Ahead Logging," *ACM Transactions on Database Systems* 17(1), March 1992, pp. 94–162. The [IBM Research publication page](https://research.ibm.com/publications/aries-a-transaction-recovery-method-supporting-fine-granularity-locking-and-partial-rollbacks-using-write-ahead-logging) is the bibliographic entry; I did not use it as a source. I read the 69-page PDF hosted [on the Stanford course site](https://web.stanford.edu/class/cs345d-01/rl/aries.pdf), retrieved 2026-10-23 UTC, using its embedded text layer; no OCR was used, and I read the figures through their captions and surrounding text. Citations give PDF page numbers; the journal's printed page is the PDF page plus 93.

I read §1.1 and §1.4, §3 through §7, and §10.1 and §10.2 closely. I did not read media recovery (§8), nested top actions (§9), the survey of other methods (§11), or the attributes and summary sections (§12–13) in detail, so this guide makes no claims about them.[^source]

Footnotes record what the paper says. Paragraphs marked **Our analysis** are my own explanation or caution.

## The problem the paper is solving

Earlier restart schemes in the paper's survey worked when whole pages were the unit of locking. The authors wanted record-level locking, partial rollbacks to savepoints, a buffer manager that may write uncommitted pages to disk ("steal") and need not force pages at commit ("no-force"), and in-place updates.[^goals] Those choices create awkward states after a crash: a page on disk may hold an uncommitted change, or lack a committed one, and the same page may hold changes from several transactions. The paper's answer is to log everything, including undo work, and to make restart repeat what happened before it repairs anything.[^overview]

## Suggested reading order

1. **§1.1 and §1.4** (PDF pp. 2–5, 10–11): write-ahead logging, steal, force.
2. **§3** (PDF pp. 16–19): a short overview of the idea, with Figure 3 on partial rollback.
3. **§4.1–§4.4** (PDF pp. 19–22): the log record fields, the page's pageLSN, the transaction table and the dirty-pages table.
4. **§5.2 and §5.4** (PDF pp. 24–29): rollback and fuzzy checkpoints.
5. **§6.1–§6.3** (PDF pp. 29–35): the three restart passes. Pause at **Figure 13** (PDF p. 35), the worked example used below.
6. **§7** (PDF p. 37): checkpoints during restart.
7. **§10.1–§10.2** (PDF pp. 43–49): why repeating history is the design, and why compensation records are not undone.

## The mechanism

**Write-ahead logging.** The log is an ever-growing sequence of records identified by log sequence numbers (LSNs). The paper's rule: log records describing a change must be on stable storage before the changed page replaces its previous version on disk. To let the buffer manager check this, every page stores the LSN of the log record for its latest update, its page-LSN.[^wal]

**Three different durability rules.** They are easy to blur, so keep them apart.[^force]

- **WAL before a dirty page is written:** the log must reach stable storage up to that page's page-LSN before the page overwrites its disk copy.
- **Force the log at commit:** a transaction is not complete until the log is forced to stable storage up to its commit record's LSN. Several transactions may share one such force; the paper says forces happen at certain times such as commit, without describing group commit in detail. Only the log is forced, so this also covers every earlier record of that transaction.
- **No-force for data pages:** commit does not wait for the transaction's modified data pages to be written. Restart redo is what makes a committed update survive when its page was never flushed.

**Log records.** An update record carries a transaction ID, the page ID, redo and undo data, and a PrevLSN that links to the previous record of the same transaction, so a transaction's records form a chain. When a transaction rolls back, each undo is itself logged as a **compensation log record (CLR)**. A CLR holds redo information only, "since they are never undone," and an **UndoNxtLSN**: the PrevLSN of the record it compensates, which names the next record that rollback still has to process.[^logrec]

**Two tables.** The transaction table holds, for each active transaction, its last LSN and its UndoNxtLSN. The dirty-pages table holds, for each page that may differ from its disk version, a **RecLSN**: set to the end-of-log LSN when a clean page is first dirtied, and meaning that updates before this point are known to be on disk. The smallest RecLSN gives the earliest log point redo may need.[^tables]

**Fuzzy checkpoint.** A checkpoint writes a begin-checkpoint record, then an end-checkpoint record containing copies of both tables, while transactions keep running. The master record points to the begin record only after the end record is stable, and a checkpoint cut short by a crash is ignored. No dirty page has to be flushed.[^ckpt]

**Restart in three passes.**

- **Analysis** scans forward from the last checkpoint's begin record, rebuilding both tables. The smallest RecLSN is where redo begins. A transaction whose record shows it was neither committed nor in-doubt is a loser to be rolled back; an `end` record removes a finished transaction from the table.[^analysis]
- **Redo** scans forward from there. A logged update or CLR is redone only if its page is in the dirty-pages table, its LSN is at least that page's RecLSN, and the page's page-LSN is lower than the record's LSN. Redo writes no log records. The paper says this includes updates of loser transactions: it repeats history.[^redo]
- **Undo** is one backward sweep over the losers. Each undoable update gets a CLR whose UndoNxtLSN is the update's PrevLSN. When the sweep meets a CLR, it follows that CLR's UndoNxtLSN instead of undoing the CLR.[^undo]

**Our analysis (winners and losers).** A transaction whose commit record is durable is a winner even if its `end` record was never written: restart redoes its updates if pages lack them, and does not roll it back. Bookkeeping such as writing a missing `end` record differs from undo. An active transaction with no durable commit, or one already aborting, is a loser whose remaining updates are undone. In the pseudocode I read (Figure 10), a transaction in the rolled-back state with nothing left to undo just gets its missing `end` record. The figure shows how the paper handles prepare, rollback, and end records; I did not find it spelling out the committed-without-`end` case, so that case rests on the paper's loser definition in §3 rather than a figure.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/paper-aries-recovery.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/paper-aries-recovery.svg" width="960" height="540" loading="lazy" alt="A row of log records 1, 2, 3, 4, CLR 4', CLR 3', 5 and 6 with a page written to disk after record 2 and a crash after 6. A bracket marks the redo pass over 3, 4, 4', 3', 5, 6. A second row shows the undo pass: undo 6, undo 5, see CLR 3' and jump to 2, undo 2, undo 1, each writing a new CLR. A callout explains how a crash during undo resumes from the last durable CLR. A note says labels such as 4' and 3' are symbolic record names, not decreasing LSNs." />
  </a>
  <figcaption>An original sketch of the restart example in the paper's Figure 13. Redo repeats everything the disk copy lacks, including the earlier rollback's CLRs; undo then walks backward and skips work already compensated. Labels like 4' are symbolic, not LSNs.</figcaption>
</figure>

## Worked trace: a crash after a partial rollback

The paper's Figure 13 uses one transaction and one page. Before the crash, the log holds updates 1, 2, 3, 4. The page was written to disk after update 2. Then a partial rollback undid 4 and 3, logging CLRs 4' and 3', and the transaction continued with updates 5 and 6 before the crash. The transaction never committed.[^fig13]

**Labels, not numbers.** In the figure, 4' and 3' are symbolic names for the CLRs of records 4 and 3. They are not LSNs that decrease. Real LSNs only increase along the log, so the CLR for 4 has a larger LSN than record 4, and records 5 and 6 are larger still. Below, "page-LSN 2" means the page-LSN of record 2.

1. **Analysis.** The transaction has no commit record, so it is a loser. Its last record is update 6, so its UndoNxtLSN is 6. The page is in the dirty-pages table.
2. **Redo.** The disk copy has the page-LSN of record 2. Records 3, 4, 4', 3', 5 and 6 are each newer, so each is reapplied in log order. The page returns to the exact state it had at the crash, including the rolled-back and then continued work. The paper lists this as "3, 4, 4', 3', 5 and 6."
3. **Undo.** The sweep undoes 6 and logs CLR 6', then undoes 5 and logs 5'. Record 5's PrevLSN is CLR 3', so the sweep reads 3', sees it is a CLR, and jumps to its UndoNxtLSN, which is 2. Records 4 and 3 are not touched again. It undoes 2, then 1, and the transaction ends. The paper lists this as "6, 5, 2 and 1."

**Our analysis (a second crash).** Suppose the system crashes after CLRs 6' and 5' have been forced to the stable log, not merely appended to the volatile log buffer. On the next restart, analysis reads 5' and takes its UndoNxtLSN, 3', as the transaction's next undo target. Redo repeats 6' and 5' where the page lacks them. Undo resumes at 3', goes to 2, and carries on. Those durable CLRs are never undone, so the paper's claim that each update is matched with at most one CLR holds across repeated crashes. If the crash instead loses 6' and 5' from the buffer, restart cannot see them, and undo of 6 and 5 happens again; that is correct, because no durable compensation exists. "Never re-undone" therefore means durable compensation, not undo work that was only in memory.[^repeat]

**Scope.** This trace shows the simple PrevLSN-to-UndoNxtLSN case from Figure 13. Nested top actions and their dummy CLRs (§9, PDF p. 42) are separate mechanisms I did not read closely, and I do not claim they reduce to this example.

Taking a checkpoint during restart makes a later crash cheaper: for example, a checkpoint at the end of analysis saves the rebuilt tables so a second restart starts from them.[^restartckpt]

## Why repeat history at all?

§10.1 sets selective redo against ARIES: redo only winners' updates and undo losers, as System R and some DB2 designs did. The paper argues this breaks with record-level locking and page-LSN checks. In the paper's example, undoing an earlier update logs a CLR that raises the page's LSN above a later update. If the page is then written and the system fails again, the next restart can think the page contains that later update and try to undo it.[^selective] Repeating history keeps the page state consistent with the log, so the LSN comparison stays meaningful. §10.2 explains why CLRs exist at all and why undoing them would make rollback work repeat after a crash.[^clr]

## Limits and cautions

- **A 1992 method, not a product spec.** The paper presents ARIES as a recovery method with an implementation basis in IBM systems. It does not state that any engine you run today follows it exactly. For a modern engine, read that engine's own documentation.
- **What I did not verify.** Media recovery, nested top actions, logical undo details and the comparisons with other systems (§8, §9, §11) were not read closely. Nested top actions and their dummy CLRs are not covered by the simple CLR example above.
- **Our analysis.** The three-pass structure is the part most likely to carry over: log first, redo what the page lacks, then undo losers with logged compensation. The details that differ between engines (log formats, undo representation, locking, checkpoint cost) matter and should be checked per engine.

## How this connects to the core course

[WAL and crash recovery](/system/learn/wal-and-crash-recovery/) gives the working model this paper elaborates; [Buffer pools and page management](/system/learn/buffer-pools-and-page-management/) explains why dirty pages are written back late and why the log must lead them. The record-level locking that motivates the design is the subject of [Isolation and anomalies](/system/learn/isolation-and-anomalies/), and [Transaction boundaries](/system/learn/transaction-boundaries/) explains why commit and rollback are the events the log must capture. For the corruption side of durability see [Durability, repair, and corruption](/system/learn/durability-repair-and-corruption/).

<details class="knowledge-check">
<summary>Knowledge check: redo after a flush</summary>

After a crash, one page's disk copy has page-LSN 90, and the page is in the restart dirty-pages table with RecLSN 80. Later log records for that page are: an update at LSN 85 by a committed transaction, an update at LSN 100 by transaction T, which never committed, and a CLR at LSN 120 written when T rolled that update back. Which records does redo apply, and what does the undo pass then do about T's update at 100?

**Answer:** Redo skips LSN 85: it is at least the RecLSN, but the page-LSN of 90 shows the page already has it. It applies 100 and then 120, because 90 is below both, even though 100 belongs to a loser: ARIES repeats history. Undo then reaches T's chain, finds the CLR at 120 whose UndoNxtLSN is that update's PrevLSN, and follows it, so the update at 100 is not compensated a second time, provided that CLR reached the stable log before the crash. If it was only in the volatile buffer and lost, restart would not see it and would undo the update again.
</details>

**Takeaway:** ARIES logs first, forces the log (not the data pages) before acknowledging commit, repeats all history the page lacks, then undoes losers with redo-only compensation records whose UndoNxtLSN means a crash during recovery does not re-undo compensation that is already durable.

## References

[^source]: Mohan, Haderle, Lindsay, Pirahesh, and Schwarz, ARIES, *ACM TODS* 17(1), March 1992, pp. 94–162. Read from the [Stanford-hosted PDF](https://web.stanford.edu/class/cs345d-01/rl/aries.pdf), 69 PDF pages, retrieved 2026-10-23 UTC; the printed page number equals the PDF page plus 93. Sections read: §1.1, §1.4, §3–§7, §10.1, §10.2. Not read in detail: §8, §9, §11–§13. A second mirror I tried did not connect.
[^goals]: Same paper, Abstract and §1.1, PDF pp. 1–5, and §1.4, PDF pp. 10–11: fine-granularity locking, partial rollbacks, steal and no-force, and in-place updating.
[^overview]: Same paper, §3, PDF pp. 16–19: the overview, including repeating history and the CLR chaining; Figure 3 is on PDF p. 17.
[^wal]: Same paper, §1.1, PDF p. 4 (printed 97): the WAL rule and the page's LSN; §4.2, PDF p. 20 (printed 113): the page-LSN field, steal, and in-place updating.
[^force]: Same paper, PDF p. 3 (printed 96): log records go first to volatile buffers and are forced to stable storage up to an LSN at certain times, such as commit; PDF p. 5 (printed 98): a transaction is not complete until its log is forced up to its commit record's LSN, so recovery can redo transactions whose pages were not written; §1.4, PDF pp. 10–11: no-force for data pages. Group commit is not described in the passages I read; mentioning it is our gloss.
[^logrec]: Same paper, §4.1, PDF pp. 19–20 (printed 112–113): fields including PrevLSN, UndoNxtLSN ("present only in CLRs"), and the statement that CLRs contain only redo information since they are never undone.
[^tables]: Same paper, §4.3 and §4.4, PDF pp. 21–22 (printed 114–115): the transaction table, the dirty-pages table, and RecLSN set to the current end-of-log LSN when a clean page is fixed for modification.
[^ckpt]: Same paper, §5.4, PDF pp. 28–29 (printed 121–122): begin-checkpoint and end-checkpoint records, the master record, the incomplete checkpoint case, and no required page flushing.
[^analysis]: Same paper, §3 (PDF p. 18) on losers as transactions neither committed nor in-doubt; §6.1, PDF pp. 29–31 (printed 122–124), Figures 9 and 10 (Figure 10, PDF p. 31): the analysis pass, the redo starting point as the minimum RecLSN, `end` records removing table entries, and an end record written for rolled-back transactions with UndoNxtLSN 0. The committed-without-`end` reading is ours, as the text above says.
[^redo]: Same paper, §6.2, PDF pp. 31–32 (printed 124–125), Figure 11: the three tests and no logging in redo; the text states "Even updates performed by loser transactions are redone."
[^undo]: Same paper, §6.3, PDF pp. 33–34 (printed 126–127), Figure 12: a single backward undo sweep, CLRs for undone updates, and jumping to the UndoNxtLSN on meeting a CLR.
[^fig13]: Same paper, §6.3 and Figure 13, PDF pp. 34–35 (printed 127–128): the one-page example; the paper lists redone records "3, 4, 4', 3', 5 and 6" and undone records "6, 5, 2 and 1." The step-by-step trace and the LSN of the page on disk are my reading of that figure.
[^repeat]: Same paper, PDF p. 34 (printed 127): "Each update log record will be matched with at most one CLR, regardless of how many times restart recovery is performed." The second-crash walk-through, including the durability condition on the CLRs, is our application of the transaction-table rule in §4.3 (PDF p. 21): when the latest record is a CLR, the table's UndoNxtLSN is taken from that CLR. The "symbolic labels" reading of 4' and 3' is also ours.
[^restartckpt]: Same paper, §7, PDF p. 37 (printed 130): a checkpoint at the end of analysis, and corresponding options in redo and undo.
[^selective]: Same paper, §10.1, PDF pp. 43–45 (printed 136–138): selective redo, the System R and DB2 comparison, and the page-LSN problem with CLRs.
[^clr]: Same paper, §10.2, PDF pp. 46–49 (printed 139–142): rollback state, the role of CLRs, and the cost of undoing CLRs after a failure.
