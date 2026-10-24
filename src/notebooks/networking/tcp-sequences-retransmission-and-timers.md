---
title: "TCP sequences, retransmission, and timers"
subtitle: "Numbered bytes, cumulative ACKs and one adaptive timer are how TCP repairs loss without telling your program."
description: "Follow TCP sequence numbers, cumulative and selective acknowledgments, fast retransmit, the RFC 6298 retransmission timer and its backoff, and see what an application observes while the kernel repairs loss."
readingTime: "9 min"
---

A TCP connection hides packet loss from your program, which is its job and also why slow connections are hard to diagnose. The program writes bytes; the kernel numbers them, remembers them until they are acknowledged, and resends them when it infers they were lost. What your code sees is only *time*: a write that takes longer, or a read that stalls.

## Sequence numbers count bytes

Every byte in each direction has a **sequence number**. A segment carries the number of its first byte, and an acknowledgment names the next byte the receiver expects.[^rfc9293-seq] A segment holding 1,000 bytes starting at sequence 5,001 is acknowledged by `ACK 6001`, which means "everything before 6001 is in my kernel". The numbers say nothing about messages. If your program wrote three small requests, TCP may send them as one segment or split one across two; the book's Record Boundaries subsection makes the same point about writes and reads not lining up.[^book-records]

Two limits of an ACK matter later. It is **cumulative**: it names the contiguous prefix received, nothing else. And it reports that the *receiving kernel* has the bytes, not that the application has read or processed them (see [sockets and the kernel TCP path](/networking/#transports)).

## Cumulative ACKs, duplicates, and SACK

When a segment is lost, later segments still arrive but do not extend the contiguous prefix. The receiver therefore repeats the same ACK, and RFC 5681 says a receiver should send such an immediate **duplicate ACK** when out-of-order data arrives.[^rfc5681-dup] Three duplicate ACKs in a row are the usual sign to **fast retransmit**: resend the missing segment without waiting for a timer.[^rfc5681-fast] Duplicates can also come from reordering or duplication in the network, which is why one or two are not treated as proof of loss.

**Selective acknowledgment (SACK)** adds ranges to the ACK so the receiver can say "I also hold data beyond the hole". On the wire a SACK block is a pair of byte sequence numbers, a left edge and a right edge just past the last byte; this lesson's figure and script use whole numbered segments as abstract blocks ("4-8" means segments 4 through 8) so the picture stays readable. With it, the sender can usually resend only the reported gaps. SACK is a hint, not an oracle: a receiver may later discard data it reported (reneging), so the sender keeps the data until the cumulative ACK covers it, and it can still retransmit something that had in fact arrived. SACK (RFC 2018) helps most with multiple losses in one window.[^rfc2018] Newer loss detection, RACK-TLP (RFC 8985), uses transmit timestamps plus SACK and a tail loss probe to avoid timeouts when the last segments of a burst are lost.[^rfc8985] The tail-loss row of the figure and failure table is therefore the *baseline* case, a sender with only duplicate ACKs and an RTO; a connection running RACK-TLP may probe and recover sooner.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of cumulative ACKs, SACK blocks and the retransmission timer">
  <a href="/images/notebooks/networking/loss-detection-acks.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the loss detection diagram at full size">
    <img src="/images/notebooks/networking/loss-detection-acks.svg" width="900" height="470" loading="lazy" alt="Eight segments are sent and segment 3 is lost. The receiver answers segments 4 to 8 with ACK 3 each time, and with abstract SACK blocks of segment numbers that grow from 4 to 4-8. Three duplicate ACKs trigger retransmission of segment 3. Below, in a baseline model with no tail loss probe, if the lost segment was the last one sent, no duplicate ACKs occur and only the retransmission timer fires, waiting 1, 2, 4 and then 8 seconds." />
  </a>
  <figcaption>Figure 1. One lost segment: repeated ACKs reveal it when later data follows; a timer reveals it when nothing does.</figcaption>
</figure>

## The retransmission timer

If no ACK arrives and nothing follows to produce duplicates, a baseline sender can only use a timer to discover the loss. RFC 9293 requires the **retransmission timeout (RTO)** to be computed with the algorithm of RFC 6298, including Karn's rule for taking samples.[^rfc9293-rto] That algorithm keeps a smoothed round-trip time (SRTT) and a variation (RTTVAR):

- The first sample `R` sets `SRTT = R`, `RTTVAR = R/2`.
- Later samples set `RTTVAR = 3/4 RTTVAR + 1/4 |SRTT - R'|` and then `SRTT = 7/8 SRTT + 1/8 R'`, in that order.
- `RTO = SRTT + max(G, 4 x RTTVAR)`, where `G` is the clock granularity. RFC 6298 says to round an RTO below one second up to one second, a conservative rule that real stacks may configure differently.[^rfc6298]
- **Karn's rule**: never take an RTT sample from a segment that was retransmitted, since the ACK could be for either copy, unless a timestamp option removes the ambiguity.
- On expiry, resend the oldest unacknowledged segment and **double** the RTO. A fresh sample on new data collapses it again.[^rfc6298-mgmt]

The doubling matters for diagnosis. With a 1-second RTO, successive waits are 1, 2, 4, 8 seconds, so a path that goes black for half a minute produces only a handful of retransmissions, each far apart. Your program sees one stalled `recv`, not a burst of errors.

## When does TCP give up?

TCP does not retry forever, but the limit is large, and it applies only to data that is *unacknowledged*. RFC 9293 §3.8.3 says an implementation must close the connection once retransmissions reach a threshold R2, that R2 should correspond to at least 100 seconds, and that the application must be able to set it.[^rfc9293-fail] On Linux, `tcp_retries2` defaults to 15, which the kernel documentation says corresponds to a hypothetical 924.6 seconds, about 15 minutes, before the connection is killed with `ETIMEDOUT`; the `TCP_USER_TIMEOUT` socket option lets a program choose a shorter limit.[^linux-retries] I have not run those Linux settings here (the demo machine is macOS), and the SYN limit, `tcp_syn_retries`, is separate.

These limits say nothing about a silent *server*. If the request was already acknowledged and the server then stalls or crashes without a FIN or RST, there is no unacknowledged data to retransmit, so neither `tcp_retries2` nor `TCP_USER_TIMEOUT` fires, and a plain `recv()` can wait indefinitely (keepalive probes are a separate, off-by-default mechanism). An application that needs an answer in two seconds must carry its own read deadline, a theme developed in [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

## What I ran

`rto_and_acks.py` is a pure model: it applies the RFC 6298 formulas to a series of RTT samples, and prints the ACK stream a receiver would produce for one lost segment, with and without SACK blocks; the SACK numbers are abstract segment-number blocks, not byte ranges. It does not touch a socket, so it shows the arithmetic, not a real stack. Run on macOS with Python 3.14 (2026-10-23):

```text
sample 0.100  SRTT 0.100  RTTVAR 0.050  SRTT+4*RTTVAR 0.300  RTO after 1 s floor 1.000
sample 0.600  SRTT 0.163  RTTVAR 0.151  SRTT+4*RTTVAR 0.767  RTO after 1 s floor 1.000
timer expired x1: RTO backs off to 2.000
timer expired x3: RTO backs off to 8.000
...
after seg 4: ACK 3  SACK segs 4-4
after seg 8: ACK 3  SACK segs 4-8
```

One slow 0.6 s sample moves SRTT by only about 60 ms, and the 1-second floor hides the computed value. [Download rto_and_acks.py](/examples/networking/rto_and_acks.py).

## Failure trace

| What the application sees | What the kernel is doing | Reading |
| --- | --- | --- |
| Short stall (about one RTT or less) on a bulk transfer | Fast retransmit after duplicate ACKs | Ordinary loss, repaired quickly |
| Stall of seconds on the last response of a burst | Tail loss, waiting for the RTO (baseline; RACK-TLP may probe sooner) | No later segments to produce duplicate ACKs |
| Stall that doubles each time | Repeated RTO with backoff | Path or peer is down, not just lossy |
| `ETIMEDOUT` after many minutes | Retransmission limit reached on *unacknowledged* data | Default limit is far above your deadline |
| `recv()` blocks with no retransmissions at all | Request was ACKed; the server is silent | Only an application read deadline (or keepalive) bounds this |
| `send()` returned success, peer never got it | Bytes in send buffer, unacknowledged | Success means accepted by the kernel |

<details class="knowledge-check">
<summary>A client writes a request, the network goes silent, and nothing in its logs changes for several minutes. Is TCP broken, and which limit applies?</summary>

Not necessarily. If the request is still unacknowledged, the kernel retransmits with a doubling RTO and gives up at a limit that, on Linux by default, is documented as roughly 15 minutes. If the server already acknowledged the request and then went silent, nothing is retransmitted and no kernel retry limit applies: a blocking `recv()` can wait indefinitely. Either way, bound the wait with an application deadline (`TCP_USER_TIMEOUT` helps only for unacknowledged data), and treat the request's outcome as unknown.

</details>

**Takeaway:** TCP numbers bytes and repairs lost, unacknowledged data with duplicate ACKs, SACK and a doubling timer, silently. Your program sees delay and cannot rely on TCP to bound a silent server, so it must bring its own read deadline.

## References

[^rfc9293-seq]: [RFC 9293, Transmission Control Protocol (TCP)](https://www.rfc-editor.org/rfc/rfc9293), §3.4 Sequence Numbers.
[^book-records]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§5.2.7 Record Boundaries](https://book.systemsapproach.org/e2e/tcp.html), with [§5.2.4 Sliding Window Revisited](https://book.systemsapproach.org/e2e/tcp.html) and [§5.2.6 Adaptive Retransmission](https://book.systemsapproach.org/e2e/tcp.html), read 2026-10-23. Project reports CC BY 4.0.
[^rfc5681-dup]: [RFC 5681, TCP Congestion Control](https://www.rfc-editor.org/rfc/rfc5681), §3.2 Fast Retransmit/Fast Recovery (immediate duplicate ACK on out-of-order data; causes of duplicate ACKs).
[^rfc5681-fast]: RFC 5681, §3.2: fast retransmit uses the arrival of 3 duplicate ACKs.
[^rfc2018]: [RFC 2018, TCP Selective Acknowledgment Options](https://www.rfc-editor.org/rfc/rfc2018), §1 Introduction.
[^rfc8985]: [RFC 8985, The RACK-TLP Loss Detection Algorithm for TCP](https://www.rfc-editor.org/rfc/rfc8985), Abstract.
[^rfc9293-rto]: RFC 9293, §3.8.1 Retransmission Timeout (RTO computed per RFC 6298 with Karn's algorithm, MUST-18).
[^rfc6298]: [RFC 6298, Computing TCP's Retransmission Timer](https://www.rfc-editor.org/rfc/rfc6298), §2 The Basic Algorithm (rules 2.1 to 2.5) and §3 Taking RTT Samples (Karn's algorithm).
[^rfc6298-mgmt]: RFC 6298, §5 Managing the RTO Timer (rules 5.1 to 5.7, including back-off in 5.5).
[^rfc9293-fail]: RFC 9293, §3.8.3 TCP Connection Failures (thresholds R1 and R2; R2 should be at least 100 seconds; SYN R2 at least 3 minutes).
[^linux-retries]: [Linux kernel documentation, IP Sysctl](https://docs.kernel.org/networking/ip-sysctl.html), page version 7.3.0, `tcp_retries2` and `tcp_syn_retries`; [tcp(7), man-pages 6.19](https://man7.org/linux/man-pages/man7/tcp.7.html), `TCP_USER_TIMEOUT`. Values are documentation, not measured here.
