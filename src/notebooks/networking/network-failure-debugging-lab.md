---
title: "A network failure debugging lab"
subtitle: "Seven misbehaving loopback servers, one client that climbs a diagnostic ladder with a single total deadline, and a prediction written down before each run. Learn which failures look alike and what separates them."
description: "A bounded, runnable lab that reproduces connection refused, accept-queue overflow, an accepting but silent peer, EOF inside a frame, a TCP reset and a slow drip on 127.0.0.1, and shows how a total deadline and a diagnostic ladder tell them apart."
readingTime: "10 min"
---

"The network is broken" is a hypothesis, not a diagnosis. The skill is to turn it into one of a handful of distinguishable symptoms, each pointing at a different layer. This lab builds a small client and seven deliberately misbehaving servers, all on `127.0.0.1`, so you can see the symptoms side by side. It uses what the earlier lessons established: [framing and partial I/O](/networking/#production-networking), the [TCP notebook](/notebook/tcp/), and [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

## The ladder

Work from the cheapest, most local check to the most expensive, and stop at the first rung that fails. Packet capture comes last, not first: it needs privileges, shows only the vantage point where you ran it, and may display offload artifacts rather than what is on the wire.[^wireshark] Capture only traffic you own, and treat any capture command as something to run deliberately, not as a reflex.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of the six-rung diagnostic ladder">
  <a href="/images/notebooks/networking/failure-ladder.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the diagnostic ladder diagram at full size">
    <img src="/images/notebooks/networking/failure-ladder.svg" width="900" height="440" loading="lazy" alt="Six rungs from top to bottom: name lookup, route, connect, TLS handshake, wait for the first reply byte, and read the reply. Beside each rung is the symptom that points at it, from a lookup error to end of file inside a frame." />
  </a>
  <figcaption>Figure 1. Each rung has its own signature. Original diagram.</figcaption>
</figure>

The book's account of connection establishment and of what the transport does and does not promise is the background for rungs 3 to 6.[^book-tcp] The lab covers the shaded rungs, because they can be reproduced without a resolver, certificates or the outside network.

## What each symptom really says

- **`ECONNREFUSED`** means a reset came back to the SYN.[^man-connect] RFC 9293 says a segment for a nonexistent connection is answered with a reset, which is what a host with no listener does.[^rfc-rst] That is fast, but it does not prove the origin host had no listener: a firewall or proxy that rejects, a middlebox, or an overloaded accept queue can also produce a reset, so check who answered.
- **A connect timeout** means no answer at all. The man page warns that the timeout can be long and that a busy server may be the cause.[^man-connect] A full accept queue may show up as a timeout, a refusal, or, on Linux when the server cannot admit the final ACK, a client that is locally connected and then gets silence; the outcomes are platform and setting dependent, so these three are not an exhaustive list. On Linux `tcp_abort_on_overflow` chooses between ignoring and resetting.[^man-listen][^sysctl]
- **Connect succeeded, then silence.** Success proves the *local* socket reached `ESTABLISHED` after the SYN-ACK and its final ACK was sent; the server may not have processed that ACK, and the connection may be queued or dropped. The application may not have called `accept` yet, or may be stuck. The client cannot tell which, and only a deadline ends the wait.
- **EOF inside a frame** means the peer closed after sending part of a message. Your framing code knows the expected length, so it can say "14 of 54 bytes", which is far more useful than "connection closed".
- **A reset after connect** means the peer (or something in between) aborted the connection. Unlike EOF, queued data may be discarded, so the caller must not assume anything arrived. RFC 9293 says the user is advised and the connection goes to CLOSED.[^rfc-rst-proc]
- **A slow drip** keeps arriving, just too slowly. A per-`recv` timeout never fires; a total deadline does.

## What I ran

`network_failure_lab.py` starts each server on an OS-chosen port, runs one probe with a 0.5 s connect timeout and a 1.0 s total deadline for the exchange, and prints what I predicted next to what happened. Every server thread is stopped and joined and every socket closed before the program exits; the whole run takes about three seconds. If any scenario's observed result is not among its anticipated ones, the program prints `FAILED` and exits with status 1; this run exited 0. Actual output on macOS (Python 3.14, loopback only), with the long line shortened:

```text
healthy                anticipated: ok               observed: ok               0.0 s  [match]
nothing listening      anticipated: refused          observed: refused          0.0 s  [match]
accept queue full      anticipated: connect timeout or connect reset or reset by peer or silent peer
                                                     observed: connect reset    0.0 s  [match]
accepts, never answers anticipated: silent peer      observed: silent peer      1.0 s  [match]
                       evidence: connected and sent, no bytes back: 0 bytes arrived before the deadline
EOF inside a frame     anticipated: eof-mid-frame    observed: eof-mid-frame    0.0 s  [match]
                       evidence: EOF inside a 50-byte frame; EOF after 14 bytes
RST instead of reply   anticipated: reset by peer    observed: reset by peer    0.0 s  [match]
slow drip, 1 s total   anticipated: slow peer        observed: slow peer        1.0 s  [match]
                       evidence: 17 bytes arrived before the deadline
7 of 7 scenarios matched what was anticipated
```

Notes on honesty. My first run printed `DIFFERENT` for the accept-queue case: I had predicted only a timeout or a connect-time reset, and a client whose connection was reset after the handshake saw the failure on the write instead. I widened the prediction to the outcomes the documentation allows, now including a locally connected but silent peer, and across further runs the macOS result was a reset at connect time. Linux behavior differs, is not claimed to be exhaustively listed, and was **not executed** here; the `listen` man page and the sysctl documentation describe it, and [connection limits and queues](/networking/#transports) covers the details. The byte count in the slow-drip case varies between runs because it depends on timing. The reset scenario closes the server socket with a zero linger timeout, which on macOS produced a reset; the socket manual page does not state that effect, so treat it as platform behavior.[^man-socket] No latency or throughput numbers are claimed: the times above only show that the 1.0 s deadline fired in the two cases that wait for it.

```text
python3 network_failure_lab.py
```

[Download network_failure_lab.py](/examples/networking/network_failure_lab.py)

## Failure trace

| Observation | First hypothesis | Next check |
| --- | --- | --- |
| Immediate `ECONNREFUSED` | Wrong port, service down, bound to another address, or a policy or middlebox rejecting | Is the process listening on the address and port you used (`lsof -nP -iTCP -sTCP:LISTEN` for your own sockets)? |
| Connect hangs, then times out | Packets dropped, or accept queue overflowing | Compare with another port on the same host; check queue counters if you own the server |
| Connect fine, no reply until deadline | Server stuck, or connection sits un-accepted in the queue | Server thread dumps and accept rate |
| Reply cut short | Peer closed or crashed mid-write | Does the frame length match the bytes received? Check server logs for crashes |
| `ECONNRESET` or `EPIPE` | Peer aborted, idle-timeout in a proxy, restart | Correlate with deploys and proxy timeouts; retry only if the request is idempotent |
| Bytes arrive but call never returns | Missing total deadline | Replace per-`recv` timeouts with one deadline |

<details class="knowledge-check">
  <summary>A client connects instantly but then waits for the full deadline with no reply. Why can't it tell whether the server application ever saw the request?</summary>
  <p>A completed connect only shows the client's own socket is established. Bytes the client sent may be acknowledged by the server's kernel, and an acknowledged byte may still be queued or may already have been read, whether or not the application has called <code>accept</code> or <code>recv</code>. Silence therefore leaves the outcome unknown: the request may be unread, running, or finished with the reply lost. Only an application-level response, or an idempotent retry design, resolves it.</p>
</details>

**Takeaway:** Predict the symptom first, then climb the ladder: refused, timed out, accepted but silent, truncated, reset and slow are different failures with different fixes. Use framing to detect truncation, one total deadline to bound every wait, and remember that a successful connect or acknowledgement says nothing about whether the application processed the request.

## References

[^wireshark]: Wireshark Wiki, [Offloading](https://wiki.wireshark.org/CaptureSetup/Offloading), and tcpdump.org, [tcpdump(1)](https://www.tcpdump.org/manpages/tcpdump.1.html), privileges and checksum notes, read 2026-10-23.
[^book-tcp]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§5.2.3 Connection Establishment and Termination](https://book.systemsapproach.org/e2e/tcp.html#connection-establishment-and-termination) and [§5.2.7 Record Boundaries](https://book.systemsapproach.org/e2e/tcp.html#record-boundaries), read 2026-10-23. Project reports CC BY 4.0.
[^man-connect]: Linux man-pages 6.19, [connect(2)](https://man7.org/linux/man-pages/man2/connect.2.html), errors `ECONNREFUSED` and `ETIMEDOUT`, read 2026-10-23.
[^rfc-rst]: IETF, [RFC 9293, §3.5.2 Reset Generation](https://www.rfc-editor.org/rfc/rfc9293#section-3.5.2), August 2022.
[^man-listen]: Linux man-pages 6.19, [listen(2)](https://man7.org/linux/man-pages/man2/listen.2.html), backlog and queue-full behavior, read 2026-10-23.
[^sysctl]: Linux kernel documentation 7.3.0, [IP sysctl](https://docs.kernel.org/networking/ip-sysctl.html), `tcp_abort_on_overflow`, read 2026-10-23.
[^rfc-rst-proc]: IETF, [RFC 9293, §3.5.3 Reset Processing](https://www.rfc-editor.org/rfc/rfc9293#section-3.5.3), August 2022.
[^man-socket]: Linux man-pages 6.19, [socket(7)](https://man7.org/linux/man-pages/man7/socket.7.html), `SO_LINGER`, read 2026-10-23.
