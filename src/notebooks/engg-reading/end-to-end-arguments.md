---
title: "End-to-End Arguments in System Design"
subtitle: "A function that only the endpoints can complete correctly should not be justified at a lower layer by correctness. It may still earn a place there for speed."
description: "A guided reading of Saltzer, Reed and Clark's end-to-end argument: the careful file transfer, the gateway that corrupted data despite hop-by-hop checks, the performance case for lower-layer help, and why a network acknowledgment is not application success."
readingTime: "11 min"
---

Every networked system eventually faces the question of where a guarantee should live. Should the network deliver data reliably so applications can trust it, or should applications verify results themselves? This paper gives a short and often misquoted answer. Read it for how the argument is built, including the part that keeps lower layers in business.

## The source and what was read

J. H. Saltzer, D. P. Reed, and D. D. Clark, "End-to-End Arguments in System Design," *ACM Transactions on Computer Systems* 2(4), November 1984, pp. 277–288. The [author's posted PDF](https://web.mit.edu/Saltzer/www/publications/endtoend/endtoend.pdf) states that it is a revised version of a 1981 conference paper from the Second International Conference on Distributed Computing Systems. It has ten pages numbered 1–10 in the author's layout, and the citations below use those numbers, not the journal's page numbers. I read all ten pages, retrieved 2026-10-23 UTC.[^source]

Footnotes record what the paper says. Paragraphs marked **Our analysis** add arithmetic or modern context that the paper does not contain.

## The question and the claim

The paper starts from a design choice: a function such as reliable delivery could be built into the communication subsystem, by its clients, or both. Its argument is that if the function "can completely and correctly be implemented only with the knowledge and help of the application standing at the end points," then supplying it inside the communication system is not possible as a complete solution. The same sentence allows that an incomplete version provided by the lower layer "may be useful as a performance enhancement."[^claim]

Hold both halves of that sentence in mind. The paper later calls the principle "not an absolute rule, but rather a guideline."[^guideline]

## Suggested reading order

1. **Introduction and "End-to-end caretaking"** (PDF pp. 1–3). The file-transfer example carries the whole argument.
2. **"A too-real example"** (PDF pp. 3–4). A short incident that tests the argument.
3. **"Performance aspects"** (PDF pp. 4–5). The part that people leave out when they summarize the paper.
4. **"Other examples of the end-to-end argument"**: delivery guarantees, then duplicate suppression, FIFO and transactions (PDF pp. 5–7).
5. **"Identifying the ends"** (PDF p. 7). It shows that the answer depends on what the application needs.
6. **"History, and application to other system areas"** (PDF pp. 8–9), as a skim.

## The mechanism: check at the ends, retry, commit

The paper's "careful file transfer" moves a file from one host's disk to another's through five steps: read from disk, hand to the transfer program, move across the network, receive, write to disk. It lists five threats: the stored file may be read back with errors; software in the file system, transfer program or communication system may be wrong; the processor or its memory may make a transient error while copying; the communication system may drop or change bits; and either host may crash partway through, after an unknown amount of the work.[^careful]

The paper's solution is "end-to-end check and retry." A checksum is stored with the file; after the transfer, host B reads the stored copy back from its disk, recomputes the checksum, and sends it to A. Only if it matches the original does the transfer program declare the transfer committed; otherwise it retries. The point it draws out is that making the network more reliable can lower how often retries happen, but does not remove the need for the check.[^e2echeck]

**Our analysis: reading the check on a modern system.** The paper's "read the stored copy back" is a 1980s file-system setting. Today, three details decide whether the check proves what you want. First, a read through the operating system can be served from the page cache and so may show the bytes you just wrote, not what a crash would leave on disk; to claim crash durability, the receiver must cross an appropriate persistence boundary (for example `fsync` on the file and its directory entry) before the check or before it reports success. See [The page cache, buffering, and fsync](/os/page-cache-buffering-and-fsync/). Second, the check is only meaningful against an immutable, version-bound expected value: compare the stored bytes with a digest of the exact version the sender meant to send, not with whatever the file currently holds. Third, an unkeyed CRC or hash detects the accidental corruption it was chosen to catch, such as flipped bits or swapped bytes. It does not stop a malicious party who can replace both the data and the checksum; where that matters, authenticate the expected digest with a MAC or signature.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/paper-end-to-end-check.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/paper-end-to-end-check.svg" width="960" height="540" loading="lazy" alt="Five boxes in a row: host A disk, host A transfer program, a gateway, host B transfer program, host B disk. Dashed arrows around the gateway mark per-hop checksums, and the gateway is annotated as a place where a memory fault is covered by no per-hop check. A bold line runs from the host B disk back to the host A program for the end-to-end check, in three steps." />
  </a>
  <figcaption>An original layout of the paper's file-transfer example. Per-hop checks help, but the check that settles the question runs between the two applications and reads the final stored copy.</figcaption>
</figure>

## A worked failure: the gateway

The paper reports a case at M.I.T. in which several local networks were joined by gateways that checked a checksum on each hop, on the assumption that bit corruption in transit was the main threat. A gateway developed a transient error: while copying data from an input buffer to an output buffer, it swapped a byte pair about once in every million bytes. The hop checksums were valid on each link, because the damage occurred between them. Source files of an operating system passed through the gateway repeatedly, some were corrupted, and the owners ended up comparing them by hand against old listings.[^gateway]

**Our analysis.** For a 3 MB file at that rate, one would expect about three swaps in a single transfer. Every per-hop check passes. Only a comparison of the final stored bytes against the original catches it. A detail worth noting for your own checksums: a plain additive sum cannot detect two swapped bytes, so the end-to-end check should use a function sensitive to order, such as a CRC or a cryptographic hash. The paper says the checksum needs "sufficient redundancy," and the choice of function is the reader's design decision; as noted above, none of these unkeyed functions defends against deliberate tampering.

## What the paper does not say: lower layers are useless

The performance section is explicit. If a network drops one message in every hundred, and the application's only recovery is to retransmit the whole file, the probability that all packets of a file arrive decreases exponentially with file length, so the expected transfer time grows exponentially. The paper concludes that some effort at the lower levels can have a significant effect, but that they need not provide perfect reliability. It treats the amount of that effort as "an engineering tradeoff based on performance, rather than a requirement for correctness," and says the argument does not tell us where to put the early checks: either layer can do it.[^performance]

**Our analysis.** A concrete number: at a 1% loss rate, a file of 100 packets arrives untouched with probability 0.99^100 ≈ 0.37, and one of 500 packets with probability about 0.007. If packets are lost independently, that is about three tries on average for the first file and over a hundred for the second. Local, hop-by-hop recovery turns that into cheap retransmissions of single packets. This is what the paper means by keeping lower layers for performance without making them the arbiter of correctness.

## Beyond bytes: acknowledgments, duplicates, order

The same pattern recurs. A delivery acknowledgment from the network, such as the ARPANET's "Request for Next Message," says a message reached the target host. The paper says what applications want is whether the target *acted* on the message, an acknowledgment of the form "I did it" or "I didn't" that only the target application can originate.[^ack] Duplicate suppression is similar: even if the network suppresses duplicates, an application that retries after a failure creates new messages that look different to the network and must detect its own duplicates. FIFO delivery on one connection does not order actions across several sites.[^dup]

**Our analysis.** For TCP-based services, keep three events apart. A TCP acknowledgment means the remote host's TCP stack received the bytes, not that its application did. A successful `send()` normally means only that the local kernel accepted the bytes into a send buffer; it says nothing about the peer. A successful `recv()` does mean your own application has read those bytes from its socket buffer, but not that it has validated them, stored them, or finished any business work. The paper's 1984 claim is about delivery acknowledgments at that time; the TCP statements here are modern engineering practice, not the paper's. The [TCP refresher](/terms/tcp/) and [Sockets and the kernel TCP path](/networking/sockets-and-the-kernel-tcp-path/) explain the buffers. When a request times out, the sender cannot tell whether the work happened, so the service needs an application-level outcome, such as a request ID, a stored result or a read-back; see [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) and [Errors and retry contracts](/system/learn/errors-and-retry-contracts/).

## Limits and how to apply it

- **Identify the ends first.** The paper contrasts live voice, where delay hurts more than a damaged packet, with stored voice messages, where accuracy matters more and low-level reliability is welcome.[^ends] The right placement depends on the application's requirement.
- **It is a guideline.** The paper lists encryption, delivery acknowledgment, duplicate suppression and transactions as examples; it does not claim every function belongs at the top.[^guideline]
- **Age and scope.** The paper is from 1981/1984 and addresses the networks of that time. It is a design argument, not a measurement of any present protocol; whether a modern layer is a useful early check is a question about that layer's cost and failure model.

## How this connects to the core course

The storage-side version of an end-to-end check is in [Binary formats and checksums](/system/learn/binary-formats-and-checksums/) and [Durability, repair, and corruption](/system/learn/durability-repair-and-corruption/): verifying data at read time, not trusting the write path alone. The same logic about duplicate work is in [Idempotent consumers](/system/learn/idempotent-consumers/). [The Google File System](/system/reading/google-file-system/) reading shows an application protocol that carries its own checksums and record IDs, by the paper's own account.

<details class="knowledge-check">
<summary>Knowledge check: where does the check go?</summary>

A service copies a 2 GB backup between data centers over a connection that already uses a transport-level checksum and retransmission. A teammate says the application does not need to verify the file because "the network is reliable." Give two reasons from the paper why the application still needs an end-to-end check, one modern caveat about the check itself, and one reason the lower layer's reliability is still worth having.

**Answer:** First, the paper's gateway case: damage can occur in a buffer copy, in memory, or on disk where no per-hop check applies, so only comparing the stored result with the original detects it. Second, a successful send or TCP acknowledgment does not show the receiver's application stored the data correctly or finished, and an application retry can create duplicates the network cannot recognize. Also, an unkeyed checksum catches accidental damage, not tampering, and a read-back may hit the page cache unless the copy was flushed first. The lower layer still matters for performance: on a lossy path, retrying whole large files wastes time exponentially with file size, so local retransmission keeps the end-to-end check from failing and retrying constantly.
</details>

**Takeaway:** Put the final correctness check where the application's meaning lives, at the endpoints, and treat lower-layer reliability as a performance tool chosen by cost, not as the thing that makes the result correct.

## References

[^source]: Saltzer, Reed, and Clark, ["End-to-End Arguments in System Design,"](https://web.mit.edu/Saltzer/www/publications/endtoend/endtoend.pdf) ACM TOCS 2(4), November 1984, pp. 277–288. Author's PDF of ten pages, title page notes it is a revised version of the 1981 ICDCS paper (Paris, April 8–10, 1981, pp. 509–512) and gives the TOCS citation. Read in full, retrieved 2026-10-23 UTC. Page numbers cited here are the PDF's own 1–10 header numbers, not the journal's.
[^claim]: Same paper, Introduction, PDF pp. 1–2: the statement of the argument and the parenthetical about incomplete lower-level functions as a performance enhancement.
[^guideline]: Same paper, "Identifying the ends," PDF p. 7: "the end-to-end argument is not an absolute rule, but rather a guideline."
[^careful]: Same paper, "End-to-end caretaking," PDF pp. 2–3: the five-step careful file transfer and the five threats.
[^e2echeck]: Same paper, PDF p. 3: the "end-to-end check and retry" approach, with the receiver re-reading the stored copy, recomputing the checksum, and A committing only on a match, and the argument about a reliable communication system only reducing the retry frequency.
[^gateway]: Same paper, "A too-real example," PDF pp. 3–4: per-hop gateway checksums, a transient byte-pair interchange at about one in a million bytes, corrupted operating-system source files, and manual comparison with old listings. The 3 MB estimate in the text is our arithmetic.
[^performance]: Same paper, "Performance aspects," PDF pp. 4–5: a network dropping one message in a hundred, exponential growth of the expected time to transmit a file, the statement that lower layers need not be perfect, the engineering-tradeoff framing, and the note that either layer can host the early retry. The probabilities 0.99^100 and 0.99^500 and the expected-tries figures are our arithmetic and assume independent loss and whole-file retries.
[^ack]: Same paper, "Delivery guarantees," PDF p. 5: the ARPANET RFNM acknowledgment and the argument for an application-originated acknowledgment.
[^dup]: Same paper, "Duplicate message suppression" and "Guaranteeing FIFO message delivery," PDF p. 6: application-originated duplicates look like different messages to the network, and FIFO ordering covers messages on one virtual circuit, not actions at several sites.
[^ends]: Same paper, "Identifying the ends," PDF p. 7: packet voice versus stored speech, and the SWALLOW example on the same page of a system that omits low-level duplicate suppression and delivery acknowledgments.
