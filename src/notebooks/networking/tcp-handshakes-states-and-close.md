---
title: "TCP handshakes, states, and close"
subtitle: "Opening, half-closing and ending a connection are separate events, each visible to the program."
description: "Read the TCP three-way handshake, the state names that appear in socket tools, half-close, orderly FIN versus RST, and TIME_WAIT, with a loopback demo that shows real states."
readingTime: "10 min"
---

Most TCP surprises in production are state surprises: a socket stuck in `CLOSE_WAIT`, a client that sees `ECONNRESET` instead of end-of-file, a server full of `TIME_WAIT` entries. Each name is one position in the state machine of [RFC 9293](https://www.rfc-editor.org/rfc/rfc9293), and each tells you who is waiting for whom.

## Opening: three segments, two sequence numbers

The **three-way handshake** lets the two ends agree on starting sequence numbers. The client sends a SYN carrying its initial sequence number; the server answers with a SYN and ACK carrying its own number and acknowledging the client's plus one; the client acknowledges the server's number.[^book-handshake] The two ends do not become `ESTABLISHED` at the same moment: the client does once it has the SYN-ACK and sends its final ACK, while the server does only when that ACK arrives. If the final ACK is delayed or lost, the server stays in `SYN_RECEIVED` for a while and retransmits its SYN-ACK. Initial sequence numbers are chosen so a late segment from an earlier incarnation of the same connection is unlikely to be mistaken for a new one.[^rfc9293-isn]

From the program's view, `connect()` returning success means the *local* socket reached `ESTABLISHED` after the SYN-ACK and its final ACK was sent. It does not prove the server's kernel has seen that ACK, and it says even less about the server application, which may not have called `accept()` yet; the queues that sit in between are the subject of [connection limits and queues](/networking/#transports). If nothing is listening on the port, the peer's stack normally answers the SYN with an RST and the client sees "connection refused", a quick and informative failure; a firewall or other middlebox can also reject with a reset. Silence instead, with no RST, ends as a timeout.

## Closing: each direction ends on its own

Closing is where the model differs most from intuition. RFC 9293 defines CLOSE as "I have no more data to send"; the closer may continue to receive until the peer closes too.[^rfc9293-close] The two directions end independently, so a connection can be **half-closed**.[^rfc9293-half] In the sockets API, `shutdown(SHUT_WR)` sends a FIN and says "no more from me" while you keep reading. `close()` releases the descriptor altogether.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable sequence diagram of a TCP open, half-close and close">
  <a href="/images/notebooks/networking/tcp-handshake-close.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the TCP handshake and close diagram at full size">
    <img src="/images/notebooks/networking/tcp-handshake-close.svg" width="900" height="500" loading="lazy" alt="A sequence between a client and a server. SYN, SYN ACK and ACK establish the connection. The client sends a FIN and enters FIN_WAIT_1 then FIN_WAIT_2 after the ACK, while the server enters CLOSE_WAIT and can still send reply data. The server then sends its own FIN and enters LAST_ACK, the client enters TIME_WAIT and sends the final ACK, and the server reaches CLOSED." />
  </a>
  <figcaption>Figure 1. A half-close: the client stops sending, the server answers, then the server closes.</figcaption>
</figure>

The state names map to program mistakes:

- **`CLOSE_WAIT`** on a server means the *peer* sent FIN and your application has not closed its side. That is legitimate for a while: the peer may have half-closed, and your code may still be finishing a reply. It is a bug signal when sockets stay in `CLOSE_WAIT` long after their handlers ought to have finished, which usually points to a leaked socket or a read loop that ignores EOF.
- **`FIN_WAIT_2`** on the closer means it sent FIN, was acknowledged, and waits for the peer's FIN.
- **`TIME_WAIT`** belongs to the side that closed *actively*. RFC 9293 requires it to linger for twice the maximum segment lifetime (MSL), which it takes to be two minutes in the specification, so that late segments from the old connection die out and a stray one cannot corrupt a new connection that reuses the same 4-tuple.[^rfc9293-tw] Real systems choose their own constants; Linux's are covered later.

An orderly close delivers every buffered byte before the end-of-file. RFC 9293 says a program that has issued CLOSE can know its earlier data was received at the destination TCP endpoint, which is the kernel; the receiving application can still crash before reading it.[^rfc9293-close] Do not equate that abstract operation with the sockets call `close()`. On Linux, `close()` releases one descriptor, and the connection is only released when the last descriptor referring to it is closed, so a duplicated or inherited descriptor keeps it open and delays the FIN.[^close2] A `close()` that does release the last reference normally returns at once and lets the kernel finish in the background unless `SO_LINGER` says otherwise; its return is not confirmation that the peer got the FIN, the data, or processed anything.[^socket7-linger] `shutdown(SHUT_WR)` sends the FIN regardless of duplicates.

A **reset (RST)** is different: it aborts the connection at once instead of closing it in order. RFC 9293 says reset is sent when a segment arrives that apparently is not for the current connection, and that either side's application may also issue one; the receiver is told "connection reset" and queued operations are failed.[^rfc9293-rst] The RFC model flushes queued segments, but what a sockets implementation does with bytes already in the receive queue varies: some discard them, others let the application read them before the error, so do not rely on either. Typical sockets surface the reset as `ECONNRESET` on a read or write, "connection reset by peer". Telling the two apart matters: EOF is a polite goodbye you must handle in framing logic; a reset means data may have been lost.

## What I ran

`tcp_close_demo.py` opens a connection on `127.0.0.1`, half-closes it, then reads the states of its own sockets with `lsof` limited to its own process. Run on macOS with Python 3.14 (2026-10-23); the state names here come from the macOS stack, which uses the same names as Linux:

```text
1. established
    127.0.0.1:55283->127.0.0.1:55284 (ESTABLISHED)
    127.0.0.1:55284->127.0.0.1:55283 (ESTABLISHED)
2. server reads: b'request' then b'' (empty = EOF)
   client has sent FIN; server has not closed
    127.0.0.1:55283->127.0.0.1:55284 (CLOSE_WAIT)
    127.0.0.1:55284->127.0.0.1:55283 (FIN_WAIT_2)
3. client still reads: b'reply after the client half-closed'
   client reads after server close: b'' (empty = EOF)
4. server closed, client is the active closer
    127.0.0.1:55284->127.0.0.1:55283 (TIME_WAIT)
5. peer closed with linger 0; server recv raised ConnectionResetError
6. connect to a port with no listener raised ConnectionRefusedError
```

Port numbers differ on every run. With an argument, such as `python3 tcp_close_demo.py 8`, the program pauses so you can also see the orphaned `TIME_WAIT` entry with `netstat -an -f inet`; I did, and it appeared there with no owning process. On Linux, `ss -tan` shows the same states; I did not run it. [Download tcp_close_demo.py](/examples/networking/tcp_close_demo.py).

## Failure trace

| You see | State or event | Likely cause |
| --- | --- | --- |
| `connect()`: connection refused at once | RST in reply to SYN | No listener on that port, or a firewall that rejects |
| `connect()` hangs, then times out | SYN unanswered | Silent drop, wrong address, listener overloaded |
| `CLOSE_WAIT` sockets that persist after handlers should have finished | Peer closed, local app has not | Missing `close()`, ignored EOF, stuck handler (a short-lived `CLOSE_WAIT` during a half-close is normal) |
| `ECONNRESET` mid-stream | RST arrived | Peer aborted, crashed, or a middlebox dropped state |
| Read returns empty while you still have a reply to send | Peer half-closed | Valid: send the reply, then close |
| Many `TIME_WAIT` on a client or proxy | Active closer, 2 x MSL | Short connections, no reuse |

<details class="knowledge-check">
<summary>A server shows many sockets in CLOSE_WAIT that remain long after the request handlers ought to have finished. Who closed first, and what is the likely bug?</summary>

The peers closed first; their FINs arrived and the kernel moved the server's sockets to `CLOSE_WAIT`. A few for a short time are normal, for example while the server finishes a reply to a half-closed client. If they persist, the local application is not calling `close()`, usually because it did not treat an empty `recv()` as end-of-file or because handlers leaked or are stuck. Fix the program; tuning the kernel does not release a descriptor the program still holds.

</details>

**Takeaway:** a successful `connect()` means the local side is established, not that the server application is ready; a FIN is an orderly goodbye in one direction; an RST aborts. Read the state name to see which side's code is waiting.

## References

[^book-handshake]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§5.2.3 Connection Establishment and Termination, "Three-Way Handshake"](https://book.systemsapproach.org/e2e/tcp.html), read 2026-10-23. Project reports CC BY 4.0.
[^rfc9293-isn]: [RFC 9293, Transmission Control Protocol (TCP)](https://www.rfc-editor.org/rfc/rfc9293), §3.4.1 Initial Sequence Number Selection and §3.5 Establishing a Connection.
[^rfc9293-close]: RFC 9293, §3.6 Closing a Connection: CLOSE as "I have no more data to send"; reliable delivery of buffers sent before CLOSE.
[^rfc9293-half]: RFC 9293, §3.6.1 Half-Closed Connections.
[^rfc9293-tw]: RFC 9293, §3.6.1 (TIME-WAIT lasts 2xMSL, MUST-13) and §3.4.2 (for the specification, MSL is taken to be 2 minutes).
[^rfc9293-rst]: RFC 9293, §3.5.2 Reset Generation, §3.5.3 Reset Processing and §3.10.7.4 (on RST, outstanding calls get "reset" responses and "all segment queues should be flushed"). That is the abstract model; whether a sockets implementation still lets the application read bytes it had already queued varies by stack.
[^close2]: Linux man-pages 6.19, [close(2)](https://man7.org/linux/man-pages/man2/close.2.html): the open file description is freed only when the last descriptor referring to it is closed.
[^socket7-linger]: Linux man-pages 6.19, [socket(7)](https://man7.org/linux/man-pages/man7/socket.7.html), `SO_LINGER`: without it, close returns immediately and the closing is done in the background.
