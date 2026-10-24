---
title: "Socket programming: framing and partial I/O"
subtitle: "TCP hands you an ordered stream of bytes, not messages. Write the loops that make that safe: length-prefixed frames with a size cap, exact reads that survive short counts and EINTR, bounded writes, and one total deadline."
description: "How to build reliable message exchange on a TCP byte stream: partial send and recv, EOF versus mid-frame EOF, length-prefix framing with a cap, EAGAIN and EINTR handling, and total monotonic deadlines, with runnable Python and C loopback programs."
readingTime: "11 min"
---

Every TCP program has the same hidden contract: a call that returns is only a statement about *this call*, not about the message you had in mind. A `send` that accepts 8 MiB may take it in pieces, a `recv` may return 2 bytes of a 100-byte message, and the connection may end in the middle. This lesson turns that into code. For the kernel's side of the path, see the [TCP notebook](/notebook/tcp/); for what to do when an outcome stays unknown, see [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

## A byte stream has no messages

The book states it plainly: the number of bytes written by the sender need not match the number read by the receiver, and TCP does not insert record boundaries.[^book-records] RFC 9293 even says the PSH bit "is not a record marker" and is independent of segment boundaries.[^rfc9293-send] So two `send` calls can arrive in one `recv`, and one `send` in several. TCP provides an ordered, reliable stream *while the connection lives*; it is not a promise that bytes get through an arbitrarily broken network, because after enough failed retransmissions the connection fails with an error.

## What each event proves

| Event in your program | What it tells you |
| --- | --- |
| `send` returns *n* | The kernel accepted *n* bytes into its send buffer. It may be fewer than you asked for |
| The peer's TCP acknowledges them | The peer's TCP accepted that prefix of the stream; the bytes may still be queued or may already have been read |
| `recv` returns *n* bytes | Your application has taken them out of the kernel's queue |
| The peer replies with a result | Only what the application protocol *defines* that reply to mean; a `202` or "OK" is not a durable commit unless the contract says so, and a lost reply leaves the outcome unknown |

A TCP acknowledgement is not processing, and a successful `send` is normally just local buffering: the man page says no indication of delivery failure is implicit in a `send`.[^man-send] Business commitment is an application-level fact that needs an application-level message.

## Partial I/O and the return values

- **`send` / `write` may accept fewer bytes than requested.** Loop on the remainder. On a non-blocking socket a full buffer gives `EAGAIN` or `EWOULDBLOCK`: wait for writability with `poll` and try again, within your deadline.[^man-send]
- **`recv` returns what is available, up to your buffer size.** A return of 0 means the peer finished sending (EOF). It does not mean "message complete".[^man-recv]
- **`EINTR`.** A signal can interrupt a blocked call. Retry, but recompute the remaining time from the deadline instead of restarting a full timeout, or repeated signals stretch the wait.[^man-signal] `poll` fails with `EINTR` when a signal arrives before an event, and is not restarted automatically.[^man-poll]
- **Readiness is a hint, not a guarantee.** The `select(2)` man page's BUGS section warns about spurious readiness notifications, so a later nonblocking call can still return `EAGAIN`. Treat that as "try again", not an error.[^man-poll]

## Length-prefixed frames

The simplest robust format is a fixed-size length followed by that many bytes. Rules that prevent most bugs:

1. **Fixed byte order**, usually big-endian, with an unsigned length.
2. **Cap the length before reading or allocating.** A header claiming 2 GiB should be rejected immediately, not trusted.
3. **Use `recv_exact`**: loop until you have exactly *n* bytes, and treat EOF after some but not all of them as an error.
4. **Distinguish the two EOFs.** EOF at a frame boundary is a clean close; EOF inside a frame means the message was cut off, including EOF right after a complete header that promised a positive length (expected 100 bytes, got 0 is still truncation).
5. **One total deadline for the whole frame**, computed from a monotonic clock (`CLOCK_MONOTONIC` is not affected by clock changes[^man-clock]). A fresh per-`recv` timeout lets a slow drip hold the call open indefinitely, as [timeouts and deadlines](/networking/#production-networking) showed.
6. **Version or limit-check anything you parse**, since the peer is untrusted input.

Delimiters such as a newline work too, but then the payload must not contain the raw delimiter (it has to be escaped or encoded so the delimiter only appears as a separator) and you still need a maximum line length. A zero-length body is valid when your protocol allows it, so an empty payload is not end-of-file: only a `recv` that returns 0 for a nonzero request length is.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of frame boundaries versus recv result boundaries">
  <a href="/images/notebooks/networking/frames-vs-recv-chunks.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the frames versus recv chunks diagram at full size">
    <img src="/images/notebooks/networking/frames-vs-recv-chunks.svg" width="900" height="420" loading="lazy" alt="Two length-prefixed frames, one with payload one and one with payload two, form a 14-byte stream. Four recv calls return 2, 6, 1 and 5 bytes, cutting across the frame boundaries. A box lists the reader's rules: read exactly four bytes for the length, check a cap, read exactly the payload, and use one total deadline." />
  </a>
  <figcaption>Figure 1. Frame boundaries come from your protocol; recv boundaries come from timing and buffers. Original diagram.</figcaption>
</figure>

## What I ran

`framing_demo.py` and `framing_demo.c` implement the same scenarios on `127.0.0.1` with an OS-chosen port. The Python version uses a thread as the peer; the C version forks a short-lived peer and waits for it. Both exit nonzero if any scenario misses its expected result (an expected `frame too large`, `EOF mid-frame` or `deadline exceeded` counts as success). Both finished cleanly with exit 0 and left no processes behind. The C version compiled with `cc -Wall -Wextra -O2` (Apple clang) without warnings. Actual output on macOS from the C program:

```text
1. three frames in one send : [one] [two] [three] -> clean EOF after 3 frame(s)
2. one frame, byte by byte  : [slowly arriving] -> clean EOF after 1 frame(s)
3. length header of 2 GiB   : -> frame too large after 0 frame(s)
4. EOF mid-frame (40 of 100): -> EOF mid-frame after 0 frame(s)
5. drip, 500 ms total budget: -> deadline exceeded after 0 frame(s)
6. header says 100, then EOF: -> EOF mid-frame after 0 frame(s)
7. timer signals while waiting: ok [worth the wait]; poll was interrupted (EINTR): yes
8. 8 MiB to a slow reader: ok, partial sends seen=yes, would-block seen=yes, peer got every byte=yes
```

The Python output matches in meaning for scenarios 1 to 6 (its scenario 7 is the 8 MiB transfer, without the signal case), for example `EOF after 40 of 100 bytes`, `EOF right after a frame header` and `6 of 30 bytes before the deadline` for the drip (the count of bytes received depends on timing), and `partial sends seen=True, would-block seen=True, all bytes delivered=True` for the 8 MiB transfer to a reader that waits 0.4 s before reading. Both send loops check the absolute deadline on every iteration and treat a zero-progress send as an error, and the C program sets the accepted socket nonblocking so a spurious readiness cannot block it in `recv`. Scenario 7 installs a 50 ms timer signal without `SA_RESTART`, so the wait is interrupted repeatedly and still finishes because the loop recomputes the time left. Buffer sizes and the exact partial counts are platform behavior, so only the presence of partial sends is reported. Neither program was run on Linux.

```text
cc -Wall -Wextra -O2 framing_demo.c -o framing_demo && ./framing_demo
python3 framing_demo.py
```

[Download framing_demo.py](/examples/networking/framing_demo.py) and [framing_demo.c](/examples/networking/framing_demo.c)

## Failure trace

| Symptom | Likely cause | Fix |
| --- | --- | --- |
| Messages merged or truncated under load | Code assumes one `recv` per `send` | Frame the stream; use `recv_exact` |
| Process uses gigabytes after a bad packet | Length field trusted | Cap length before allocating |
| Handler stuck for minutes on one client | Per-`recv` timeout reset by trickle | One total deadline |
| Random `EINTR` errors in C | Signal handlers without retry logic | Retry and recompute remaining time |
| Truncated message treated as complete | EOF not distinguished mid-frame | Separate clean EOF from mid-frame EOF |
| Writer hangs or loses tail bytes | Partial send ignored | Loop until all bytes are accepted |

<details class="knowledge-check">
  <summary>A <code>recv</code> returns 0 in the middle of reading a frame. What should the reader do?</summary>
  <p>Treat it as a protocol error: the peer closed after sending only part of the frame. Report how many of the expected bytes arrived, discard the partial frame, and do not act on it. A 0 at a frame boundary is a normal clean close, but a 0 right after a complete header that promised bytes is still truncation (expected 100, got 0).</p>
</details>

**Takeaway:** TCP gives an ordered byte stream, so the protocol must supply message boundaries, bounds and a total deadline. Loop on short reads and writes, retry `EINTR` with the remaining time, and never confuse a successful `send` or a TCP acknowledgement with the other side having processed your message.

## References

[^book-records]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§5.2.7 Record Boundaries](https://book.systemsapproach.org/e2e/tcp.html#record-boundaries), read 2026-10-23. Project reports CC BY 4.0.
[^rfc9293-send]: IETF, [RFC 9293, §3.9.1.2 Send](https://www.rfc-editor.org/rfc/rfc9293#section-3.9.1.2) and [§3.9.1.3 Receive](https://www.rfc-editor.org/rfc/rfc9293#section-3.9.1.3), August 2022.
[^man-send]: Linux man-pages 6.19, [send(2)](https://man7.org/linux/man-pages/man2/send.2.html), notes and errors, read 2026-10-23.
[^man-recv]: Linux man-pages 6.19, [recv(2)](https://man7.org/linux/man-pages/man2/recv.2.html), return value and errors, read 2026-10-23.
[^man-signal]: Linux man-pages 6.19, [signal(7)](https://man7.org/linux/man-pages/man7/signal.7.html), interruption of system calls, read 2026-10-23.
[^man-poll]: Linux man-pages 6.19, [poll(2)](https://man7.org/linux/man-pages/man2/poll.2.html), errors, read 2026-10-23.
[^man-clock]: Linux man-pages 6.19, [clock_gettime(2)](https://man7.org/linux/man-pages/man2/clock_gettime.2.html), `CLOCK_MONOTONIC`, read 2026-10-23.
