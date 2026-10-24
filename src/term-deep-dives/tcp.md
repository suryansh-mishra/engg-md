---
title: "TCP"
description: "Where your bytes sit between send() and the peer's application, and what each step lets you conclude."
readingTime: "9 min"
---

The definition says an acknowledgment is not the same as the application having acted. This page makes that gap concrete: which queue holds your bytes at each moment, which events you can observe, and which facts stay invisible however long you wait.

## How it works: two queues and a counter

Think of each end of a connection as a pair of queues in the kernel. Bytes you write wait in a **send queue**, first as unsent and then, after they have gone out, as sent but unacknowledged. They stay until the peer's TCP confirms them. On the other side, arriving bytes wait in a **receive queue** until the application reads them. Every octet carries a sequence number, and an acknowledgment is cumulative: ACK *X* means everything before *X* has been received.[^deep-tcp-seq] "Received" here is a statement about the peer's TCP, because the acknowledgment is produced by the kernel, not by your server's code.

<figure class="lesson-figure">
  <a href="/images/terms/tcp.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/tcp.svg" width="960" height="440" loading="lazy" alt="Six numbered steps across five boxes: the sender app's send returns after copying 10 bytes, the sender TCP keeps them until acknowledged, the receiver TCP queues them unread and replies ACK 10, the ACK returns and frees the sender's copy. A solid bracket marks everything up to the receiver TCP as confirmed by the ACK; a dashed bracket marks the receiver app reading and the effect being applied as not implied." /></a>
  <figcaption>The ACK is produced by the receiver's TCP at step 3. The reads and effects at steps 5 and 6 can still fail or never happen.</figcaption>
</figure>

On Linux you can watch the sender's side of this. The `SIOCOUTQ` ioctl reports bytes not yet acknowledged, meaning unsent plus sent-but-unacked, while `SIOCOUTQNSD` reports only the not-yet-sent part.[^deep-tcp-ioctl] That difference is the sender's own view of "still in flight." The receiver's counterpart, `SIOCINQ`, reports readable bytes. This page's program uses the portable `FIONREAD` form of that last view.

| You observe | You can conclude | You cannot conclude |
| --- | --- | --- |
| `send()` returns *n* | The kernel took *n* bytes into the send queue | That any byte left the machine |
| `connect()` succeeds | The client received the server's SYN-ACK | That the server finished its side of the handshake[^deep-tcp-handshake] |
| ACK arrives (not visible to the app) | The peer's TCP queued the prefix | That the application read, applied, or stored it |
| `recv()` returns bytes | Some bytes arrived | That they are one message; boundaries are not preserved |
| `recv()` returns 0 | The peer sent a FIN | That the request was or was not processed |

## Read the code: queued bytes the application never reads

[tcp.py](/examples/terms/tcp.py) runs a loopback server that misbehaves in scripted ways. Scenario A never calls `recv()`. It only asks its kernel how much the connection holds:

```python
if behaviour == "drop-unread":
    # The application never calls recv(); it only looks at what its kernel is holding.
    while queued_bytes(conn) == 0:
        time.sleep(0.01)
        remaining()
    self.unread_seen = queued_bytes(conn)
    return  # close with unread data: the kernel resets the connection
```

Scenarios B to D change one thing at a time: the server applies the request (appends the key to `applied`) and then closes before replying, the client retries, and finally the retry carries a key the server has already seen. Run it with `python3 tcp.py`. Three consecutive runs on macOS (Darwin arm64, Python 3.14.5) printed identical lines and exit code 0:

```text
A. send returned 10 of 10; server kernel held 10 unread bytes; client saw: reset
B. processed then dropped; client saw: eof; applied so far: ['k2']
C. naive retry of k2 got: reply; applied: ['k2', 'k2']
D. same key retried with dedupe: reply; applied: ['k2', 'k2', 'k3']
OK
```

In A the client's `send()` returned the full 10 and the server's kernel held all 10 bytes, yet the application never saw them. From the client side that looks the same as B, where the application did apply the request. In both, the client saw an end of stream or reset and nothing else. In C the retry ran the work twice, and in D the key made the second attempt harmless. A reset or EOF is platform behaviour: the program accepts either, and RFC 1122 only says that a half-duplex close with received data pending SHOULD send a reset.[^deep-tcp-close] The program does not capture the ACK segment itself. It shows what the receiver's kernel held, which is the part of the model that matters.

## Failure case: "it connected, so it works" and "it timed out, so it did not happen"

Both sentences are wrong. A client counts the connection as established when the SYN-ACK arrives, while the server stays in SYN-RECEIVED until the final ACK reaches it; a refused or lost final ACK is a failure the client's `connect()` has already left behind.[^deep-tcp-handshake] And after a request has been sent, a timeout or reset says only that no reply arrived. The server may have done nothing, half of it, or all of it, which is why C duplicated the effect. The retry is safe only when the operation is idempotent or carries a key the server can deduplicate, as in [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

A second trap is waiting for "the rest". `recv()` returns whatever is available, so a loop that reads until a delimiter or length needs a **total** deadline, not a timeout per call. Otherwise a peer that trickles one byte at a time keeps the loop alive forever. Finally, TCP does not discover a silent peer by itself: keepalives are optional, must default to off, and their default interval must be at least two hours.[^deep-tcp-keepalive] A connection can look healthy long after the other host is gone, so an application-level deadline is the real liveness check.

## Related mechanisms

[Sockets and the kernel TCP path](/networking/sockets-and-the-kernel-tcp-path/) follows the same queues through the stack, and [TCP handshakes, states and close](/networking/tcp-handshakes-states-and-close/) covers the SYN-RECEIVED and reset cases. [Socket programming, framing and partial I/O](/networking/socket-programming-framing-and-partial-io/) is the fix for byte-stream boundaries. For further experiments, [socket_buffers_demo.py](/examples/networking/socket_buffers_demo.py) and [framing_demo.py](/examples/networking/framing_demo.py) exercise buffers and framing. The [socket](/notebook/socket/) page covers the kernel object that owns these queues.

<details class="knowledge-check">
<summary>A client sends a 10-byte request, <code>send()</code> returns 10, and the server's kernel acknowledges it. The server process then crashes before calling <code>recv()</code>. What did the client's TCP get right, and what does the client still not know?</summary>

TCP did its job: the peer's TCP accepted and acknowledged all 10 bytes. The client still does not know that the request was processed. It never reached the application, and the bytes in the receive queue disappear with the process. The client sees an end of stream or a reset and cannot tell this case from "processed, then crashed before replying". It can only retry in a way that is safe in both cases.

</details>

## Takeaway

Each stage in a TCP exchange answers a narrower question than it seems to: `send()` means the bytes were queued locally, an ACK means the peer's TCP holds a prefix, and only an application-level reply tells you the work happened. Put a total deadline around the read, and make the retry safe for both outcomes.

## References

[^deep-tcp-seq]: IETF, [RFC 9293](https://www.rfc-editor.org/rfc/rfc9293.html#section-3.4), §3.4 "Sequence Numbers": every octet is sequenced, acknowledgments are cumulative, and an acknowledgment of X indicates that all octets up to but not including X have been received. That it is the receiving TCP, not the application, that acknowledges is this note's reading of the protocol description.
[^deep-tcp-ioctl]: Linux kernel v6.12, [`tcp_ioctl()` in net/ipv4/tcp.c](https://elixir.bootlin.com/linux/v6.12/source/net/ipv4/tcp.c): `SIOCOUTQ` returns `write_seq - snd_una`, `SIOCOUTQNSD` returns `write_seq - snd_nxt`, and `SIOCINQ` returns the queued readable bytes; the first two are 0 in SYN-SENT and SYN-RECEIVED. This is a source reading and was not executed here; the program runs on macOS only and uses `FIONREAD`.
[^deep-tcp-handshake]: IETF, [RFC 9293](https://www.rfc-editor.org/rfc/rfc9293.html#section-3.5), §3.5 "Establishing a Connection," three-way handshake (Figure 6): the initiator enters ESTABLISHED on receiving the SYN-ACK, while the responder remains in SYN-RECEIVED until the final ACK arrives. This note's conclusion about what a local `connect()` result implies is derived from that sequence.
[^deep-tcp-close]: IETF, [RFC 1122](https://www.rfc-editor.org/rfc/rfc1122#section-4.2.2.13), §4.2.2.13 "Closing a Connection": a host implementing half-duplex close that issues CLOSE while received data is still pending SHOULD send a RST to show that data was lost. Whether a given stack shows a reset or a plain end of stream is implementation-specific; the program accepts either.
[^deep-tcp-keepalive]: IETF, [RFC 9293](https://www.rfc-editor.org/rfc/rfc9293.html#section-3.8.4), §3.8.4 "TCP Keep-Alives": keep-alives are optional (MAY), applications MUST be able to switch them per connection, they MUST default to off, and the default interval MUST be no less than two hours.
