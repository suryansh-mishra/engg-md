---
title: "Connection limits, queues, and TIME_WAIT"
subtitle: "A server's capacity is bounded by queues, descriptors and port space long before CPU, and each limit fails differently."
description: "Follow a connection through the SYN queue and accept queue, see how ephemeral ports and TIME_WAIT bound a client, with Linux sysctls tied to a kernel version and a loopback accept-queue experiment."
readingTime: "10 min"
---

When a server "runs out of connections," several different limits may be responsible, and each has its own symptom: a queue before your code runs, a file-descriptor cap inside your process, or a pool of ports on the client. Naming which one is hit decides whether you fix the program, the configuration, or the traffic pattern.

## Two queues before accept()

A listening socket does not hand the application a connection at SYN time. On Linux, the kernel tracks it in two stages. An arriving SYN creates a half-open entry; after the client's final ACK the connection is `ESTABLISHED` and sits in a queue until the application calls `accept()`. The `listen(2)` manual says the backlog argument now "specifies the queue length for completely established sockets waiting to be accepted," while incomplete requests are limited by `tcp_max_syn_backlog`, and a backlog larger than `/proc/sys/net/core/somaxconn` "is silently capped to that value."[^listen2]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of the SYN queue and accept queue between a client and the application">
  <a href="/images/notebooks/networking/listen-queues.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the listen queues diagram at full size">
    <img src="/images/notebooks/networking/listen-queues.svg" width="900" height="420" loading="lazy" alt="A client SYN creates a half-open entry in the SYN queue; the final ACK moves the connection to the accept queue, from which the application's accept call takes it. The Linux limit for the SYN queue is tcp_max_syn_backlog and for the accept queue is the smaller of the listen backlog and somaxconn. A box describes what happens when the accept queue is full." />
  </a>
  <figcaption>Figure 1. A connection waits in two kernel queues, and only accept() removes it from the second.</figcaption>
</figure>

The values are version-specific, so cite the kernel you run. The 7.3.0 kernel documentation gives `somaxconn` a default of 4096 (128 before Linux 5.4), and says `tcp_max_syn_backlog` is a per-listener limit that scales with memory.[^sysctl] If the accept queue overflows, the documented default (`tcp_abort_on_overflow` off) is not to reset, so "if overflow occurred due to a burst, connection will recover"; turning it on resets instead and "can harm clients of your server."[^sysctl] `tcp_syncookies` is a fallback for SYN floods that avoids allocating a half-open entry per SYN: the SYN queue in the figure is the normal, stateful path. The documentation says cookies "MUST NOT be used to help highly loaded servers" cope with legitimate load, and that they "do not allow to use TCP extensions"; read that as a warning that options may be restricted, since which extensions survive depends on the kernel version.[^sysctl]

One consequence matters more than any setting. A client's `connect()` succeeding says its *own* kernel reached `ESTABLISHED` after the SYN-ACK and sent the final ACK (see [handshakes and close](/networking/#transports)), and nothing more: the server's kernel may not have processed that ACK, and an established connection can be queued for seconds while the application is stuck. If the accept loop is slow, clients see growing connect latency or timeouts, though no log line on the server says a request was received.

A different limit lives inside the process. Each accepted connection consumes a file descriptor; `accept(2)` reports `EMFILE` when the per-process limit is reached.[^accept2] An accept loop that treats `EMFILE` as fatal, or retries it in a hot loop, turns a resource ceiling into an outage.

## Ephemeral ports and TIME_WAIT on the client side

A connection is identified by its 4-tuple: source address and port, destination address and port. A client connecting repeatedly to a single server IP and port can vary only the **source port**, which the kernel picks from the ephemeral range. On Linux the documented default is 32768 to 60999, which is 28,232 ports;[^sysctl] `sysctl net.inet.ip.portrange.first` and `.last` on the macOS demo machine report 49152 to 65535. A different range, or reserved ports (`ip_local_reserved_ports`), changes the count.

`TIME_WAIT` lingers on the side that closed first. RFC 9293 sets it to twice the MSL, which it fixes for the specification at two minutes (4 minutes total).[^rfc9293-tw] Linux does not follow that value: its kernel source defines `TCP_TIMEWAIT_LEN` as 60 seconds, a compile-time constant rather than a sysctl (checked in the v6.12 `include/net/tcp.h`).[^tcp-h] The arithmetic follows. A single client that actively closes 28,232 connections to one destination in a minute has no free ports left; sustained, that is about 471 new connections per second (28,232 / 60). That is a simplified estimate for one source address, one destination address and port, and no early reuse of a `TIME_WAIT` entry; reuse options, extra addresses or a different range change it, so it is not a universal ceiling. `accept_queue_demo.py` prints this figure.

Hence the usual fix is **not** to tune `TIME_WAIT` away:

- **Reuse connections** with keep-alive or a pool, so there are fewer closes. See [connection pools and database limits](/system/learn/connection-pools-and-database-limits/).
- **Let the server close** only where the protocol allows it, and only as a second choice. It moves *where the local `TIME_WAIT` state sits* to the side that is not short of source ports (a server's connections share one listening port), but it does not abolish `TIME_WAIT` or the 4-tuple reuse rules, and a busy server then holds that state instead. Preferring connection reuse avoids the problem.
- **Widen the tuple**: more destination addresses or more local addresses add more 4-tuples.
- **`tcp_tw_reuse`** permits reusing a `TIME_WAIT` slot for new *outgoing* connections only "when it is safe from protocol viewpoint"; the 7.3.0 documentation lists a default of 2 (loopback only), while the man-pages 6.19 `tcp(7)` page still says "disabled", which shows why you check your own kernel.[^sysctl][^tcp7] The documentation's `tcp_tw_reuse_delay` text ties safety to TCP timestamps and PAWS, and warns not to change `tcp_tw_reuse` "without advice/request of technical experts."
- Do **not** lower `tcp_max_tw_buckets`; the documentation says you "must not lower the limit artificially".[^sysctl] `TIME_WAIT` exists to stop a delayed segment from an old connection corrupting a new one with the same 4-tuple; the book's explanation of closing gives the same reason.[^book-close]

## What I ran

`accept_queue_demo.py` binds `127.0.0.1` on an ephemeral port, calls `listen(2)`, never calls `accept()`, and attempts seven nonblocking connects, then closes everything. On macOS with Python 3.14 (2026-10-23), with `listen(2)` the first two connects completed and later ones were mostly reset, with variation between runs:

```text
listen(backlog=2); the program never calls accept()
  client 1: connected  after  0.0s
  client 2: connected  after  0.0s
  client 3: ECONNRESET after  0.0s
  ...
```

That is the macOS stack's behaviour on loopback, not Linux's: I did not run a Linux accept queue, and the documented Linux default is *not* to reset. The experiment's point is that a program which never calls `accept()` sees clients complete or fail independently of its code. On this Mac, `kern.ipc.somaxconn` is 128 and the ephemeral range is 49152 to 65535. [Download accept_queue_demo.py](/examples/networking/accept_queue_demo.py).

## Failure trace

| Symptom | Where | Check |
| --- | --- | --- |
| Clients time out or connect slowly, server CPU idle | Accept queue full | `accept()` loop speed; backlog and `somaxconn` |
| Resets on connect under a burst | Overflow with abort-on-overflow, or a stack that resets | `tcp_abort_on_overflow`; the platform's behaviour |
| `EMFILE` in accept, then errors | Process descriptor limit | Leaks; the descriptor limit; accept error handling |
| Client `connect()` fails with address not available | Ephemeral ports used up | `TIME_WAIT` count to one destination; reuse connections |
| Many `TIME_WAIT` on a server | Server closes actively | Who closes; keep-alive; not a leak by itself |
| Client connect succeeds, then the server never answers | Final ACK not yet admitted by a full accept queue, or app stuck | Local state is not server progress; read deadline |

<details class="knowledge-check">
<summary>A load generator reports "cannot assign requested address" after a minute of opening a new connection per request to one server. A colleague suggests setting TIME_WAIT to zero. What would you do instead?</summary>

The client ran out of ephemeral ports for that one destination. Reuse connections (keep-alive or a pool), spread over more destinations or source addresses, and confirm which side closes first. `TIME_WAIT` protects later connections from stray segments, and on Linux its length is fixed at compile time, so there is no clean knob to set it to zero anyway.

</details>

**Takeaway:** a connection waits in a SYN queue and an accept queue before your code runs, a client has a finite ephemeral port space, and `TIME_WAIT` is a protocol safeguard. Reuse connections rather than tuning it away, and cite the kernel version behind any number.

## References

[^listen2]: [listen(2), Linux man-pages 6.19](https://man7.org/linux/man-pages/man2/listen.2.html), Description (backlog semantics, `tcp_max_syn_backlog`, `somaxconn` default 4096 since Linux 5.4).
[^sysctl]: [Linux kernel documentation, IP Sysctl](https://docs.kernel.org/networking/ip-sysctl.html), page version 7.3.0: `somaxconn`, `tcp_abort_on_overflow`, `tcp_max_syn_backlog`, `tcp_syncookies`, `tcp_max_tw_buckets`, `tcp_tw_reuse`, `tcp_tw_reuse_delay`, `ip_local_port_range`, `ip_local_reserved_ports`. Documentation only; not run here.
[^accept2]: [accept(2), Linux man-pages 6.19](https://man7.org/linux/man-pages/man2/accept.2.html), Errors (`EMFILE`, `ENFILE`).
[^rfc9293-tw]: [RFC 9293](https://www.rfc-editor.org/rfc/rfc9293), §3.6.1 Half-Closed Connections (TIME-WAIT, 2xMSL) and §3.4.2 Knowing When to Keep Quiet (MSL = 2 minutes).
[^tcp-h]: Linux kernel source, [`include/net/tcp.h`](https://github.com/torvalds/linux/blob/v6.12/include/net/tcp.h) at tag v6.12 (`#define TCP_TIMEWAIT_LEN (60*HZ)`), and the same definition on the main branch when read on 2026-10-23.
[^tcp7]: [tcp(7), Linux man-pages 6.19](https://man7.org/linux/man-pages/man7/tcp.7.html), `tcp_tw_reuse`; see also the RFC 1337 pointer in that page for TIME_WAIT assassination hazards.
[^book-close]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§5.2.3 Connection Establishment and Termination](https://book.systemsapproach.org/e2e/tcp.html), read 2026-10-23. Project reports CC BY 4.0.
