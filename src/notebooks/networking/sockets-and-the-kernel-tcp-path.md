---
title: "Sockets and the kernel TCP path"
subtitle: "Follow bytes from send() to a peer's recv(), and see which moments prove what."
description: "Trace a TCP write through the sender's socket buffer, retransmission queue and network path to the receiver's kernel queue and application read, and learn why send, ACK and processing are three separate events."
readingTime: "11 min"
---

A program calls `send()` and gets a positive number back. What has actually happened? Much less than "the other side has it": the bytes were copied into the local kernel, and a long chain of events is still ahead. This lesson walks that chain. Details below are for conventional Linux-style kernels unless stated; other operating systems differ in names, defaults and numbers.

## The path of one write

A TCP **socket** is a kernel object with a **send buffer** and a **receive buffer** per connection. When an application calls `send()`, the kernel copies bytes from the application's memory into the send buffer. If the buffer is full, `send()` blocks, or in nonblocking mode fails with `EAGAIN`/`EWOULDBLOCK`; the man page also says that a successful `send()` gives no indication of delivery, only local errors are reported.[^send2]

The bytes stay in the send buffer after they are transmitted, because TCP might have to **retransmit** them. They leave only when the peer acknowledges them. TCP gives each byte a sequence number and the receiver's cumulative acknowledgment says which bytes it has taken in so far.[^rfc9293-seq] On the receiving host, the TCP layer queues in-order bytes in the socket's **receive queue** and advertises a **window** that reflects the room left there.[^rfc9293-window] The application's `recv()` copies bytes out of that queue, and it "normally returns any data available, up to the requested amount, rather than waiting for receipt of the full amount requested".[^recv2]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of the TCP path between two hosts">
  <a href="/images/notebooks/networking/kernel-tcp-path.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the kernel TCP path diagram at full size">
    <img src="/images/notebooks/networking/kernel-tcp-path.svg" width="900" height="470" loading="lazy" alt="Two host boxes. On the sender, an application passes bytes to a kernel send buffer, then to the TCP/IP output path, driver and NIC. Data segments cross to the receiver's NIC, driver and TCP input, then a kernel receive queue where bytes wait for the application, then the receiving application. A dashed ACK arrow returns to the sender once the peer's TCP has accepted the bytes." />
  </a>
  <figcaption>Figure 1. Three different events: the send call returns, the ACK arrives, the peer application reads.</figcaption>
</figure>

## What each event proves

- **`send()` returned `n`:** the kernel accepted `n` bytes locally. It can be fewer than you asked for (a *partial write*), so loop on the remainder. Nothing is promised about the peer.
- **The ACK arrived:** the peer's TCP accepted the stream up to the acknowledged byte. Those bytes may still be waiting in the receive queue, or the application may already have read some; the ACK does not say which. It does **not** mean the peer application read them, parsed them, or committed any effect. If the peer process crashes with unread bytes queued, the sender has already been told "received" for data that no program ever saw. Only an application-level reply can confirm processing; see [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).
- **`recv()` returned bytes:** the application has them; it frees queue space, so the window can grow.
- **`recv()` returned 0:** the peer performed an orderly shutdown (end-of-file); it is not an error.[^recv2]

TCP is a **reliable, ordered byte stream** between two live endpoints, not a message service. It will not tell you where your `send()` calls began or ended. RFC 9293 even calls the PSH bit "not a record marker" and independent of segment boundaries.[^rfc9293-psh] Neither is it a guarantee against a broken network: if the path stays down, TCP retries for a while and then reports an error such as `ETIMEDOUT` on a later call.[^tcp7-err] "Reliable" here means that, while the connection lives, TCP retransmits until acknowledged and delivers bytes in order. It is not "the data will arrive", and it is not an end-to-end integrity proof: the 16-bit checksum detects many transmission errors but not all, and it says nothing about what the application or an intermediary did with the data.[^rfc9293-cksum] Use an application-level check, or TLS, when integrity matters.

## Buffers have sizes, and the platform chooses them

On Linux, `SO_SNDBUF` and `SO_RCVBUF` set the socket's maximum buffers; the kernel doubles the value you pass to leave room for bookkeeping, and the defaults and maxima come from sysctls.[^socket7] Unless you set them, TCP sizes the buffers automatically, within the `tcp_wmem` and `tcp_rmem` ranges, and setting `SO_RCVBUF`/`SO_SNDBUF` turns that automatic tuning off for that socket.[^ip-sysctl] You can inspect queues with `SIOCINQ` (unread bytes in the receive buffer) and two output-queue calls whose meaning is easy to get wrong. The man page calls `SIOCOUTQ` the amount of "unsent data", but in the Linux v6.12 source `tcp_ioctl` returns `write_seq - snd_una` for it: every byte in the send queue that the peer has not acknowledged, including bytes already transmitted. `SIOCOUTQNSD` returns `write_seq - snd_nxt`: only the bytes not yet sent.[^tcp7-ioctl][^tcp-c] Read from the documentation and source, not executed on Linux here.

Below the socket the path is platform scope: a Linux host may hand the NIC large segments for segmentation offload and may coalesce received packets, so a capture taken on the host can show packets larger than the link MTU.[^seg-off] Whether such offloads exist, and where they run, depends on the kernel, driver and hardware; the lesson on [packet captures](/networking/#production-networking) returns to the artifacts.

## What I ran

`socket_buffers_demo.py` opens a client and server on `127.0.0.1` in one process. The server never reads while the client sends in nonblocking mode. It ran on macOS (Python 3.14) on 2026-10-23:

```text
SO_SNDBUF (client): 146988
SO_RCVBUF (server): 132792
nonblocking sender stopped with EAGAIN after 171564 bytes (1 partial write(s)); the server never called recv()
unread bytes queued in the server's receive buffer: 171564
server then read 171564 bytes; sent == read: True
client can send again after the reader drained: b'after-drain'
two sends, reads of 4 then up to 100 bytes: b'hell' then b'oworld'
after close, reads: b'tail' b''
```

Read these as macOS-on-loopback observations. The 171564 total is just what this OS had accepted into its buffers (and its `FIONREAD` call is the macOS counterpart of Linux's `SIOCINQ`); a Linux kernel will differ, I did not run one. The structure is the portable part: send succeeded into buffers with no reader, `EAGAIN` ended it, every byte was later read, a partial write occurred, `hell` + `oworld` shows the stream ignoring the two `send()` boundaries (this exact split is the reader's `recv(4)` choice, not a guarantee), and the close was seen as an empty read after queued data. [Download socket_buffers_demo.py](/examples/networking/socket_buffers_demo.py).

## Failure trace

| Observation | What it tells you |
| --- | --- |
| `send()` blocks, then succeeds only when the peer reads | The send buffer and the peer's receive window are full: the reader is slow |
| `send()` succeeded, peer says it never received the request | Bytes may sit in buffers, be lost with a dead peer, or be unread; ask the application |
| `recv()` returns less than the frame you expected | Normal; the stream split it; keep reading until the length is satisfied |
| `recv()` returns 0 mid-frame | The peer closed early; treat the partial frame as an error |
| `ETIMEDOUT` on a write after a quiet period | TCP retried unacknowledged data until it gave up |

<details class="knowledge-check">
<summary>A client sends a 4 KB request, gets a successful return, and the server's TCP has ACKed it. The server then crashes before calling recv(). Did the server process the request?</summary>

No. The ACK means the server's kernel accepted the bytes into the receive queue; the application never read them. The client cannot tell this from a case where the server processed the request and crashed before replying, so the request needs an application-level acknowledgment or an idempotent retry.

</details>

**Takeaway:** the kernel copies, buffers and retransmits; the peer's kernel queues and ACKs; only the peer application reads and acts. Treat TCP as an ordered byte pipe, and loop on partial reads and writes.

## References

[^send2]: Linux man-pages, [send(2)](https://man7.org/linux/man-pages/man2/send.2.html) (man-pages 6.19 era; retrieved 2026-10-23): blocking versus `EAGAIN`/`EWOULDBLOCK` when the send buffer is full; "No indication of failure to deliver is implicit in a send()".
[^recv2]: Linux man-pages, [recv(2)](https://man7.org/linux/man-pages/man2/recv.2.html): receive calls return data available up to the requested amount; return value 0 for orderly shutdown on a stream socket.
[^rfc9293-seq]: [RFC 9293, Transmission Control Protocol (TCP)](https://www.rfc-editor.org/rfc/rfc9293), §3.4 Sequence Numbers (octets consume sequence space; cumulative acknowledgment).
[^rfc9293-window]: RFC 9293, §3.8.6 Managing the Window: the window indicates the range of sequence numbers the receiver is prepared to accept, assumed related to available buffer space.
[^rfc9293-psh]: RFC 9293, §3.9.1.2 Send: "The PSH bit is not a record marker and is independent of segment boundaries."
[^tcp7-err]: Linux man-pages, [tcp(7)](https://man7.org/linux/man-pages/man7/tcp.7.html), "Error handling": after unsuccessful resends, `ETIMEDOUT` or the last received error is reported.
[^socket7]: Linux man-pages, [socket(7)](https://man7.org/linux/man-pages/man7/socket.7.html): `SO_SNDBUF`, `SO_RCVBUF`, doubling, `wmem_*`/`rmem_*`.
[^ip-sysctl]: Linux kernel documentation, [IP Sysctl](https://docs.kernel.org/networking/ip-sysctl.html) (page version 7.3.0): `tcp_rmem`, `tcp_wmem`, receive-buffer autotuning. Values are version- and RAM-dependent.
[^tcp7-ioctl]: tcp(7), "Ioctls": `SIOCINQ` (`FIONREAD`) and `SIOCOUTQ`, described there as "unsent data in the socket send queue".
[^tcp-c]: Linux kernel source, [net/ipv4/tcp.c, v6.12, `tcp_ioctl`](https://github.com/torvalds/linux/blob/v6.12/net/ipv4/tcp.c): `SIOCOUTQ` answers `write_seq - snd_una`, `SIOCOUTQNSD` answers `write_seq - snd_nxt`, and both return 0 in SYN_SENT and SYN_RECV. Other kernel versions may differ.
[^rfc9293-cksum]: RFC 9293, §3.1 Header Format, Checksum: a 16-bit ones' complement checksum over the header and text.
[^seg-off]: Linux kernel documentation, [Segmentation Offloads](https://docs.kernel.org/networking/segmentation-offloads.html) (page version 7.3.0), and Wireshark's offloading notes; offload behavior is platform-specific.
