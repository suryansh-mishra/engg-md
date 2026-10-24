---
title: "Flow control, congestion control, and BDP"
subtitle: "Two different limits decide how much a TCP sender may have in flight: the receiver's room and the path's capacity."
description: "Separate TCP flow control (the receiver's advertised window) from congestion control (the sender's estimate of the path), and use the bandwidth-delay product with units and assumptions to size windows."
readingTime: "9 min"
---

"The transfer is slow" can have three unrelated causes: the receiver is not reading, the network is dropping packets, or the window is simply too small for the distance. They are fixed in different places, so keep them apart. TCP enforces two separate limits on how much unacknowledged data a sender may have outstanding, and the effective limit is the smaller one.

## Flow control: the receiver's room

The receiver advertises a **window** in every ACK: how many more bytes it is willing to accept beyond the acknowledged point. It chooses the value from the memory it has set aside for the connection, to keep the sender from overrunning its buffer.[^book-window] That buffer holds bytes that arrived but that the application has not yet `read()`, so a slow reader shrinks the window, and a window of zero tells the sender to stop. RFC 9293 describes the window as managing that buffer space, and defines **zero-window probing** so the sender can discover when space reopens.[^rfc9293-window]

This is the same effect shown in [sockets and the kernel TCP path](/networking/#transports): when a program stops calling `recv`, the sender's `send` eventually blocks or returns `EAGAIN`. The receiving application's behaviour reached all the way back through the protocol.

The 16-bit window field would cap a window at 65,535 bytes, so RFC 7323 adds a **window scale** option, negotiated in the SYN, that multiplies the field by a power of two. The scale shift is limited to 14, which allows windows up to 2^30 bytes, 1 GiB.[^rfc7323] If either end omits it, the old ceiling applies.

## Congestion control: the path's capacity

The receiver cannot know what the network between you can carry. So the sender keeps a second variable, the **congestion window (`cwnd`)**, its own conservative estimate, and RFC 5681 says "the minimum of cwnd and rwnd governs data transmission."[^rfc5681-min] A new connection starts small, in **slow start**, growing `cwnd` by at most one segment per ACK of new data, which roughly doubles it each round trip. The reaction to loss depends on how it was detected. After three duplicate ACKs, the sender halves its estimate and continues from there (fast recovery). After a retransmission *timeout*, the reaction is much harsher: `ssthresh` is set to no more than `max(FlightSize/2, 2 x SMSS)` and `cwnd` falls to the loss window, one full-sized segment, so the sender re-enters slow start from the bottom.[^rfc5681-ss] The initial window has grown over time: RFC 6928, an Experimental RFC, permits an initial window of up to 10 segments, bounded in bytes by `min(10 x MSS, max(2 x MSS, 14600))`, and many stacks use it, but not every TCP does.[^rfc6928] The book presents the same machinery as additive increase and multiplicative decrease, slow start, and fast recovery.[^book-cc]

Different algorithms adjust the window differently; Linux offers a choice of congestion control modules and its default depends on kernel configuration.[^linux-cc] CUBIC, specified in RFC 9438, reduces its window by a factor of 0.7 at a loss event (the dupACK-style reaction, not the timeout reset) instead of by half.[^rfc9438] I did not test any of these; they are the documented settings.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of the receive window and congestion window limiting a sender">
  <a href="/images/notebooks/networking/flow-vs-congestion-window.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the window diagram at full size">
    <img src="/images/notebooks/networking/flow-vs-congestion-window.svg" width="900" height="440" loading="lazy" alt="A sender with a congestion window and a receiver with a receive buffer are connected by a pipe labeled data in flight, at most min of cwnd and rwnd. ACKs travel back carrying the advertised window. Two cases are described: a small rwnd can mean the receiving application is slow; a small cwnd can mean loss, congestion marks or a young connection." />
  </a>
  <figcaption>Figure 1. Bytes in flight are bounded by both the receiver's advertised window and the sender's congestion window.</figcaption>
</figure>

## Bandwidth-delay product

To keep a path full, the sender needs enough bytes in flight to cover one round trip. This is the **bandwidth-delay product**:

```text
BDP (bytes) = bandwidth (bits/second) x round-trip time (seconds) / 8
```

The book's version uses one-way latency to count bits held "in the pipe"; for window sizing you want the round trip, because acknowledgments take the same trip back.[^book-bdp] Take care with units: link rates are in bits per second and often powers of ten, buffers in bytes and often powers of two.

Assumptions in the formula: a single flow, no competing traffic, no queueing delay, and a constant RTT. Real paths have queues that add delay, and other flows that take capacity, so the BDP is a starting point. An RTT measured while a queue is full will overstate it.

`window_model.py` applies it. For 100 Mbit/s and a 40 ms RTT it prints 500,000 bytes. A 65,535-byte window on that path sustains at most `65,535 x 8 / 0.040 = 13.1` Mbit/s, however fast the link is; a 256 KiB window gives 52.4. On a 0.5 ms LAN the same link needs only 6,250 bytes. In idealized slow start from 10 segments of 1,448 bytes with no loss, `cwnd` passes one BDP in 6 round trips, 240 ms. That is arithmetic from my script, not a measurement of any network. [Download window_model.py](/examples/networking/window_model.py).

## Failure trace

| Symptom | Binding limit | Where to look |
| --- | --- | --- |
| Throughput falls with distance; CPU and link idle | Window below the BDP | Window scaling, buffer sizes, `SO_RCVBUF`/`SO_SNDBUF` caps |
| Sender stalls; receiver reports zero window | `rwnd` | The receiving application is not reading |
| Throughput sawtooths; retransmissions visible | `cwnd` | Loss on the path, queues, competing flows |
| Short transfers always slow | Slow start | Few round trips, initial window, connection reuse |
| Fast on loopback, slow across regions | BDP grows with RTT | Expected if windows are too small; check them before blaming the path |

<details class="knowledge-check">
<summary>A bulk transfer between regions runs at 13 Mbit/s on a 100 Mbit/s link, with no loss. What would you check first?</summary>

Compare the window to the BDP. At a 40 ms RTT, 13 Mbit/s is what a 64 KiB window gives, so check first whether window scaling is on and whether buffer limits cap the receiver's advertised window. No visible loss makes a loss-driven `cwnd` less likely, but does not rule out a small `cwnd` (a young connection, or ECN marks), so inspect both the advertised window and the sender's `cwnd` (for example with `ss -i` on Linux) rather than inferring the cause.

</details>

**Takeaway:** flow control keeps the sender from overrunning the receiver's buffer; congestion control keeps it from overrunning the path; throughput is bounded by the smaller window divided by the round-trip time.

## References

[^book-window]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§5.2.4 Sliding Window Revisited](https://book.systemsapproach.org/e2e/tcp.html), read 2026-10-23. Project reports CC BY 4.0.
[^rfc9293-window]: [RFC 9293, Transmission Control Protocol (TCP)](https://www.rfc-editor.org/rfc/rfc9293), §3.8.6 Managing the Window and §3.8.6.1 Zero-Window Probing.
[^rfc7323]: [RFC 7323, TCP Extensions for High Performance](https://www.rfc-editor.org/rfc/rfc7323), §2.2 Window Scale Option and §2.3 Using the Window Scale Option (shift limited to 14, windows up to 2^30).
[^rfc5681-min]: [RFC 5681, TCP Congestion Control](https://www.rfc-editor.org/rfc/rfc5681), §3.1 Slow Start and Congestion Avoidance.
[^rfc5681-ss]: RFC 5681, §3.1 (slow start increase) and §3.2 equation (4), `ssthresh = max(FlightSize/2, 2*SMSS)` after a retransmission timeout.
[^rfc6928]: [RFC 6928, Increasing TCP's Initial Window](https://www.rfc-editor.org/rfc/rfc6928), Abstract and §2 (IW of 10 segments).
[^book-cc]: Book (Version 6.2-dev), [§6.3 TCP Congestion Control, §6.3.1 to §6.3.4](https://book.systemsapproach.org/congestion/tcpcc.html), read 2026-10-23.
[^linux-cc]: [Linux kernel documentation, IP Sysctl](https://docs.kernel.org/networking/ip-sysctl.html), page version 7.3.0, `tcp_congestion_control`, `tcp_available_congestion_control` and `tcp_window_scaling`; documentation only, not run here.
[^rfc9438]: [RFC 9438, CUBIC for Fast and Long-Distance Networks](https://www.rfc-editor.org/rfc/rfc9438), §4.6 Multiplicative Decrease (β_cubic of 0.7).
[^book-bdp]: Book (Version 6.2-dev), [§1.5.2 Delay x Bandwidth Product](https://book.systemsapproach.org/foundation/performance.html), read 2026-10-23.
