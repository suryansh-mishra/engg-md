---
title: "HTTP/2, HTTP/3, and head-of-line blocking"
subtitle: "HTTP/2 multiplexes requests over one connection but inherits TCP's single ordered stream. HTTP/3 moves the multiplexing into QUIC, which narrows head-of-line blocking without removing shared limits."
description: "Compare HTTP/1.1, HTTP/2 and HTTP/3: streams, application-layer versus transport-layer head-of-line blocking, what QUIC isolates and what stays shared, QPACK dependencies, GOAWAY and safe retry, with a deterministic model."
readingTime: "10 min"
---

"Head-of-line (HOL) blocking" means something at the front of a line stops everything behind it. HTTP has had it at two different layers, and each protocol version moved the problem rather than deleting it. Knowing which layer is blocked tells you whether a protocol upgrade will help.

## Three versions, three places to wait

**HTTP/1.1** carries one message at a time per connection. Pipelining existed, but responses still have to come back in order, so a slow first response holds up the rest at the application layer. Clients therefore open several connections.[^rfc9113-intro]

**HTTP/2** fixes that layer. It splits messages into binary frames tagged with a stream number, so many requests and responses interleave on one connection, with fewer TCP connections competing for capacity.[^rfc9113-intro][^rfc9113-streams] A peer can cap how many streams may be open at once with `SETTINGS_MAX_CONCURRENT_STREAMS`; exceeding the limit is a stream error.[^rfc9113-conc] But the RFC is direct about what it left alone: TCP head-of-line blocking is not addressed by HTTP/2.[^rfc9113-intro]

That follows from [how TCP delivers bytes](/networking/#transports). The kernel hands the application bytes strictly in order. If one segment is lost, later segments that already arrived wait in the receive queue until the gap is filled, even if they belong to a completely different HTTP/2 stream. HTTP/2 can tell streams apart, but it only sees bytes that TCP has released.

**HTTP/3** maps HTTP onto QUIC. QUIC provides streams, per-stream flow control, reliability at the stream level and congestion control across the whole connection, plus TLS 1.3 integrated into the transport handshake; HTTP/3 delegates stream lifetime and flow control to it and keeps a binary framing like HTTP/2's on each stream.[^rfc9114-quic] The book makes the same point: a loss affects the stream that suffered it, while the lost packet is still a congestion signal for all streams.[^book-http3] The transport-level reason is in RFC 9000: stream data is ordered only within a stream, and a lost packet blocks only streams that had data in it.[^rfc9000-hol]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable comparison of one lost packet over TCP and over QUIC">
  <a href="/images/notebooks/networking/h2-h3-loss-blast-radius.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the loss comparison diagram at full size">
    <img src="/images/notebooks/networking/h2-h3-loss-blast-radius.svg" width="900" height="400" loading="lazy" alt="Six packets for three streams with the first lost. Over TCP, packets 2 to 6 all wait. Over QUIC, only the stream that lost data waits and the others are delivered. A side panel lists what stays shared on QUIC: congestion control, connection flow control, packets with frames from two streams, QPACK table dependencies, and application dependencies." />
  </a>
  <figcaption>Figure 1. The same lost packet, seen through a single TCP byte stream and through QUIC streams.</figcaption>
</figure>

## What HTTP/3 does not remove

"No head-of-line blocking" is too strong. Five things remain:

- **Shared congestion control.** QUIC keeps a congestion controller per active network path, shared by all streams on it; the default is a NewReno-like algorithm and implementations may choose others.[^rfc9002] A loss slows every stream.
- **Shared connection flow control.** Besides per-stream limits (`MAX_STREAM_DATA`), the receiver advertises a connection-wide allowance (`MAX_DATA`); one stream that has not been read can consume it and starve the others.[^rfc9000-flow]
- **Packets that mix streams.** Isolation is per packet: if the lost packet carried frames for two streams, both wait.[^rfc9000-hol]
- **Header compression state.** HTTP/2 compresses fields with HPACK, whose encoder and decoder state is kept per connection.[^rfc9113-hpack] HTTP/3 uses QPACK, designed so an encoder can control how much blocking compression may cause; a field section that references a dynamic-table entry the decoder has not received yet can be blocked.[^rfc9114-qpack][^rfc9204]
- **Application dependencies.** If the page cannot render without the slow response, no transport helps.

The model below makes three of these concrete: shared packets, header-compression dependencies and loss isolation. Cases are deterministic, with one tick per packet and a resend six ticks after the loss.

## What I ran

`hol_model.py` does not touch the network. It only encodes the ordering rules above. Actual output on macOS, Python 3.14:

```text
A. one packet carrying only stream s0 is lost
  stream  TCP-finishes  QUIC-finishes
  s0                 8              8
  s1                 8              6
  s2                 8              7

B. the lost packet carries frames for s0 and s1
  s0                 8              8
  s1                 8              8
  s2                 8              7

C. QPACK: s2 references a table insert that was lost
  s0                 8              6
  s1                 8              7
  s2                 8              8
```

The numbers are ticks in a toy model, not latencies; the pattern is what counts. In case A, QUIC lets two of three streams finish early. In B, a shared packet defeats the isolation. In C, a compression dependency blocks a stream whose data arrived.

[Download hol_model.py](/examples/networking/hol_model.py)

## Operating details that matter

**Fallback.** A client may try QUIC first, but if UDP is blocked and the connection fails, RFC 9114 says clients should try TCP-based HTTP versions.[^rfc9114-discover] HTTP/3 deployments therefore keep HTTP/2 and HTTP/1.1 alive. Because QUIC runs over UDP, some networks treat it differently, so measure real failure and fallback rates rather than assuming.

**Flow control is per hop.** HTTP/2 flow control uses WINDOW_UPDATE credit, starts at 65,535 octets, applies to a single hop rather than end to end, and covers only DATA frames.[^rfc9113-flow] A proxy has its own windows toward the client and the server.

**Cancellation and retry.** HTTP/2's GOAWAY names the highest stream that might have been processed; higher-numbered requests are guaranteed safe to retry, and `REFUSED_STREAM` marks a request not processed. A server must not claim "not processed" otherwise.[^rfc9113-retry] HTTP/3 uses the same idea: `H3_REQUEST_REJECTED` for work not processed, `H3_REQUEST_CANCELLED` for abandoned work, and idempotency rules still apply for anything partly processed.[^rfc9114-cancel] A cancelled stream does not roll back effects the server already caused.

## Failure trace

| Symptom | Layer to suspect | What to check |
| --- | --- | --- |
| All streams on one HTTP/2 connection stall together | TCP loss or receive-window limit | Retransmits on that connection; connection window |
| One HTTP/2 stream stalls while others continue | Stream window or the server's handler | Stream-level flow control; application queue |
| HTTP/3 works for some clients, others slow to connect | UDP blocked, then TCP fallback | Handshake timeouts; fallback rate |
| Many requests refused at connection start | Stream concurrency limit | `SETTINGS_MAX_CONCURRENT_STREAMS` |
| Duplicate side effect after a reset | Non-idempotent request retried | Did GOAWAY or a rejection prove it was not processed? |

<details class="knowledge-check">
  <summary>Why can moving from HTTP/2 to HTTP/3 fail to speed up a page when a packet is lost?</summary>
  <p>QUIC only isolates streams from each other. If the lost packet carried the stream the page is waiting for, that stream waits regardless. Loss still triggers the shared congestion response, a packet with frames from several streams blocks all of them, QPACK references can stall a header block, and the page's own dependencies still serialize the work. HTTP/3 helps when unrelated streams would otherwise be stuck behind a loss they have no part in.</p>
</details>

**Takeaway:** HTTP/2 removed application-layer HOL blocking but kept TCP's single ordered stream. HTTP/3 over QUIC confines loss to the streams that used the lost packet, while congestion control, shared packets, QPACK dependencies and application logic still couple streams.

## References

[^rfc9113-intro]: IETF, [RFC 9113 HTTP/2, §1 Introduction](https://www.rfc-editor.org/rfc/rfc9113#name-introduction), June 2022.
[^rfc9113-streams]: IETF, [RFC 9113, §5 Streams and Multiplexing](https://www.rfc-editor.org/rfc/rfc9113#name-streams-and-multiplexing), June 2022.
[^rfc9113-conc]: IETF, [RFC 9113, §5.1.2 Stream Concurrency](https://www.rfc-editor.org/rfc/rfc9113#name-stream-concurrency), June 2022.
[^rfc9113-flow]: IETF, [RFC 9113, §5.2.1 Flow-Control Principles](https://www.rfc-editor.org/rfc/rfc9113#name-flow-control-principles), June 2022.
[^rfc9113-hpack]: IETF, [RFC 9113, §4.3 Field Section Compression and Decompression](https://www.rfc-editor.org/rfc/rfc9113#name-field-section-compression-a), June 2022.
[^rfc9113-retry]: IETF, [RFC 9113, §8.7 Request Reliability](https://www.rfc-editor.org/rfc/rfc9113#name-request-reliability) and [§6.8 GOAWAY](https://www.rfc-editor.org/rfc/rfc9113#name-goaway), June 2022.
[^rfc9114-quic]: IETF, [RFC 9114 HTTP/3, §1.2 Delegation to QUIC](https://www.rfc-editor.org/rfc/rfc9114#name-delegation-to-quic), June 2022.
[^rfc9114-qpack]: IETF, [RFC 9114, §4.2.1 Field Compression](https://www.rfc-editor.org/rfc/rfc9114#name-field-compression), June 2022.
[^rfc9114-discover]: IETF, [RFC 9114, §3.1 Discovering an HTTP/3 Endpoint](https://www.rfc-editor.org/rfc/rfc9114#name-discovering-an-http-3-endpo), June 2022.
[^rfc9114-cancel]: IETF, [RFC 9114, §4.1.1 Request Cancellation and Rejection](https://www.rfc-editor.org/rfc/rfc9114#name-request-cancellation-and-re) and [§5.2 Connection Shutdown](https://www.rfc-editor.org/rfc/rfc9114#name-connection-shutdown), June 2022.
[^rfc9000-hol]: IETF, [RFC 9000 QUIC, §2 Streams](https://www.rfc-editor.org/rfc/rfc9000#name-streams) and [§13 Packetization and Reliability](https://www.rfc-editor.org/rfc/rfc9000#name-packetization-and-reliabili), May 2021.
[^rfc9000-flow]: [RFC 9000](https://www.rfc-editor.org/rfc/rfc9000), §4 Flow Control and §4.1 Data Flow Control (stream-level and connection-level limits, `MAX_STREAM_DATA` and `MAX_DATA`).
[^rfc9002]: IETF, [RFC 9002 QUIC Loss Detection and Congestion Control, §7 Congestion Control](https://www.rfc-editor.org/rfc/rfc9002#name-congestion-control), May 2021.
[^rfc9204]: IETF, [RFC 9204 QPACK, §2.1 Encoder](https://www.rfc-editor.org/rfc/rfc9204#name-encoder) and [§2.1.2 Blocked Streams](https://www.rfc-editor.org/rfc/rfc9204#name-blocked-streams), June 2022.
[^book-http3]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§9.1.2 World Wide Web (HTTP), "HTTP/3 and QUIC"](https://book.systemsapproach.org/applications/traditional.html#http-3-and-quic), read 2026-10-23. Project reports CC BY 4.0.
