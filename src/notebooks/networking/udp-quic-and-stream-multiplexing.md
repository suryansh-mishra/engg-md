---
title: "UDP, QUIC, and stream multiplexing"
subtitle: "UDP keeps message boundaries and promises nothing else; QUIC rebuilds reliability and streams on top of it."
description: "Compare UDP datagrams with TCP's byte stream, then see what QUIC adds above UDP, which loss and ordering costs it isolates between streams, and what stays shared: congestion control, connection flow control and application dependencies."
readingTime: "9 min"
---

UDP is the thinnest transport: it adds ports and a checksum to IP and nothing else. QUIC is among the most elaborate: reliability, congestion control, encryption and many streams, all built in user space on top of UDP. Understanding both clarifies what TCP's byte stream costs and what a new transport can and cannot fix.

## UDP: datagrams in, datagrams out

UDP's original definition says it provides "a procedure for application programs to send messages to other programs with a minimum of protocol mechanism," and that "delivery and duplicate protection are not guaranteed."[^rfc768] The book describes it as a demultiplexer: it extends host-to-host delivery to process-to-process delivery with a (port, host) pair as the key, and adds no other functionality to best-effort IP.[^book-udp]

The programming difference from TCP is **message boundaries**. One `sendto` becomes one datagram, and one `recvfrom` returns exactly one datagram or part of it. A receive buffer smaller than the datagram silently loses the remainder. An empty datagram is a valid message, unlike an empty read on TCP, which means end of stream. The protocol is connectionless: there is no handshake, so no EOF, no retransmission, no ordering, and no flow control; if the receiver's queue is full, datagrams are dropped. That does not mean nothing holds state. The socket has a receive queue, a NAT or firewall on the path usually keeps a mapping with an idle timer for each UDP flow, and a `connect()` on a UDP socket records a default peer.

A program that uses UDP therefore inherits the jobs TCP did for it. RFC 8085 says an application that avoids a congestion-controlled transport should still control its sending rate, summed over all sockets it uses to the same destination.[^rfc8085] Skipping TCP does not exempt a sender from the network's shared capacity.

## What QUIC adds

QUIC, specified in RFC 9000, carries its packets inside UDP datagrams. It supplies:

- **Reliable delivery** with its own packet numbers, acknowledgments and loss detection, and a sender-side congestion controller "similar to TCP NewReno" by default, though a sender may choose another such as CUBIC.[^rfc9002]
- **Encryption**, because QUIC uses TLS 1.3 as its security component; the handshake combines transport and cryptographic setup, so a new connection can often be secured within a single round trip.[^rfc9001]
- **Streams**: lightweight ordered byte streams, created by sending data, many at once, with "no means of ensuring ordering between bytes on different streams."[^rfc9000-streams]
- **Flow control at two levels**: per stream and across the whole connection, both advertised by the receiver.[^rfc9000-flow]

QUIC must not be used on a path that cannot carry a maximum datagram size of at least 1200 bytes, which keeps packets small enough for common paths.[^rfc9000-size] An acknowledgment in QUIC, as in TCP, means received and processed enough to be queued, not consumed: for STREAM data it "does not require that data be delivered and consumed."[^rfc9000-ack]

## What multiplexing isolates

On TCP, HTTP/1.1 and HTTP/2 over one connection share a single ordered byte stream. If one segment is lost, everything after it waits in the receive queue, including data for unrelated requests that already arrived. QUIC orders bytes per stream, so only the streams with data in the lost packet wait. RFC 9000 says so, with a caveat: if data from several streams is in one packet, losing that packet blocks all of them, so implementations are advised to put few streams in each packet.[^rfc9000-hol]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram comparing loss on a single TCP stream with loss on separate QUIC streams">
  <a href="/images/notebooks/networking/stream-loss-isolation.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the stream loss isolation diagram at full size">
    <img src="/images/notebooks/networking/stream-loss-isolation.svg" width="900" height="460" loading="lazy" alt="Top: chunks of requests A, B and C share one TCP stream; chunk A2 is lost, so B and C chunks that arrived wait in the receive queue. Bottom: the same data on three QUIC streams; only stream A waits for A2 while streams B and C deliver. A box lists what is still shared: one congestion controller, connection flow control and application dependencies." />
  </a>
  <figcaption>Figure 1. Loss isolation between streams: the retransmission is awaited only by the streams that need it.</figcaption>
</figure>

It is a narrower promise than "QUIC removes head-of-line blocking." These remain shared:

- **Congestion control.** The controller is per path, not per stream; a loss slows every stream.[^rfc9002]
- **Connection flow control.** A slow reader on one stream can consume the shared allowance that other streams need.[^rfc9000-flow]
- **Application dependencies.** HTTP/3 compresses headers with QPACK, whose references to the dynamic table "risk head-of-line blocking" if the decoder has not received the entry yet.[^rfc9204] A request stream can wait on the header-compression stream even though the transport delivered its bytes. [HTTP/2, HTTP/3, and head-of-line blocking](/networking/#application-protocols) returns to this.

## What I ran

`udp_streams_demo.py` has two parts. Part one uses real UDP sockets on `127.0.0.1` with ephemeral ports. On macOS with Python 3.14 (2026-10-23) it printed:

```text
sent 3 datagrams: 5 bytes, 0 bytes, 22 bytes
recvfrom(3)  -> b'fir'   (the other 2 bytes of 'first' are discarded)
recvfrom(100) -> b''  (empty datagram is a real message, not EOF)
recvfrom(100) -> b'third message, longer'
recvfrom(100) -> timeout: nothing queued, and no end-of-stream signal exists
connected UDP socket to a closed port: the later recv raised ConnectionRefusedError
```

The last line shows an ICMP "port unreachable" being reported on a UDP socket that called `connect()`. That call performs no handshake: it only fixes a default peer for `send()` and makes the kernel discard datagrams from other sources, so it proves nothing about delivery. On macOS the error reaches the connected socket; udp(7) says Linux passes fatal asynchronous errors to the user even when the socket is not connected, possibly for an earlier packet sent on the same socket.[^udp7] I only ran the macOS case. The error is not a delivery guarantee, since a firewall may drop the ICMP message. Part two is a deterministic model of the figure: three streams, one chunk of one stream arriving three ticks late. In the single-stream model all streams finish at tick 4; with per-stream ordering, streams 1 and 2 finish at tick 3. It models ordering only, not QUIC. [Download udp_streams_demo.py](/examples/networking/udp_streams_demo.py).

## Failure trace

| Observation | Likely cause | What to check |
| --- | --- | --- |
| UDP receiver gets truncated messages | Buffer smaller than the datagram | Buffer size; datagram size versus path MTU |
| UDP sender sees no errors, receiver sees nothing | Drops anywhere, no feedback | Receiver queue, firewall, application-level acknowledgments |
| QUIC fails but TCP works | UDP blocked or rate limited on the path | Fallback to TCP; middlebox policy |
| All QUIC streams slow after one loss | Shared congestion window | Path loss, not stream design |
| One request stalls while transport is idle | Waiting on a header-compression dependency | QPACK blocked streams |

<details class="knowledge-check">
<summary>Does moving from HTTP/2 over TCP to HTTP/3 over QUIC mean one lost packet no longer slows other requests?</summary>

Not entirely. It no longer blocks other streams' *ordering*, unless they shared the lost packet. But the congestion window still shrinks for the whole connection, shared flow control limits still apply, and a request can still wait for a QPACK table entry carried elsewhere.

</details>

**Takeaway:** UDP preserves message boundaries and nothing else; QUIC rebuilds reliability, security and streams above it, isolates loss between streams, but keeps congestion control, connection flow control and application dependencies shared.

## References

[^rfc768]: [RFC 768, User Datagram Protocol](https://www.rfc-editor.org/rfc/rfc768), Introduction.
[^book-udp]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§5.1 Simple Demultiplexor (UDP)](https://book.systemsapproach.org/e2e/udp.html) and [§5.2.10 Alternative Design Choices (SCTP, QUIC)](https://book.systemsapproach.org/e2e/tcp.html), read 2026-10-23. Project reports CC BY 4.0.
[^rfc8085]: [RFC 8085, UDP Usage Guidelines](https://www.rfc-editor.org/rfc/rfc8085), §3.1 Congestion Control Guidelines.
[^rfc9002]: [RFC 9002, QUIC Loss Detection and Congestion Control](https://www.rfc-editor.org/rfc/rfc9002), §7 Congestion Control (NewReno-like by default, controller is per path, other controllers such as CUBIC allowed).
[^rfc9001]: [RFC 9001, Using TLS to Secure QUIC](https://www.rfc-editor.org/rfc/rfc9001), §1 Introduction.
[^rfc9000-streams]: [RFC 9000, QUIC: A UDP-Based Multiplexed and Secure Transport](https://www.rfc-editor.org/rfc/rfc9000), §2 Streams.
[^rfc9000-flow]: RFC 9000, §4 Flow Control and §4.1 Data Flow Control (stream and connection limits).
[^rfc9000-size]: RFC 9000, §14 Datagram Size (QUIC MUST NOT be used on a path that cannot support a maximum datagram size of at least 1200 bytes).
[^rfc9000-ack]: RFC 9000, §13.1 Packet Processing.
[^rfc9000-hol]: RFC 9000, §13 Packetization and Reliability, paragraph preceding §13.1 (avoidance of head-of-line blocking across streams, and its limit when streams share a packet).
[^udp7]: Linux man-pages 6.19, [udp(7)](https://man7.org/linux/man-pages/man7/udp.7.html), on error handling (errors are passed even on unconnected sockets; `IP_RECVERR`); documentation only, not run here.
[^rfc9204]: [RFC 9204, QPACK: Field Compression for HTTP/3](https://www.rfc-editor.org/rfc/rfc9204), §2.1 Encoder.
