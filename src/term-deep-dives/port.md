---
title: "Port"
description: "Follow a port number through bind and connect: what claims it, what happens when it is claimed twice, and why a reachable port is weak evidence of a working service."
readingTime: "7 min"
---

The definition gives the range and the idea of a number that picks an endpoint. A port only becomes interesting at two moments: when a process *binds* it, and when a client *connects* to it. This page runs both and looks at the errors and the silence, because those are what you see in an outage.

## How it works: a key at bind time, a state at connect time

**Bind** claims a key. The key is not the number alone: it is the protocol, the local address and the number, inside one network namespace. TCP, UDP and the other transports each have their own 16-bit port registry,[^deep-port-registry] so a TCP socket and a UDP socket can hold the same number. A second TCP socket that asks for an overlapping address and the same number fails with `EADDRINUSE` ("the given address is already in use") unless a deliberate reuse option such as `SO_REUSEADDR` or `SO_REUSEPORT` applies; different addresses or protocols are separate keys.[^deep-port-bind][^deep-port-reuse] The demo below uses no reuse option. Binding port 0 asks the kernel to choose an ephemeral port, which is how a client socket, or a test, gets a free number. If every ephemeral port is taken, that request can itself fail with `EADDRINUSE`.[^deep-port-bind]

**Connect** meets a state. Nothing in the packet says whether the program behind the port is healthy, only whether the kernel will take the connection:

1. The connect is explicitly refused, `ECONNREFUSED`, "no one listening on the remote address."[^deep-port-connect] The usual cause is no listener at that destination, but a socket that is bound and not listening, a listener queue that rejects the connection, or a firewall or middlebox that sends a reject can produce the same error.
2. A socket is listening. The connect can succeed whether or not the application ever calls `accept`: pending connections wait in the listener's queue, whose length is bounded by the `backlog`, and a full queue makes the client see an error or silence instead.[^deep-port-listen]
3. No reply arrives. Packets may be dropped on the way (a firewall, for instance), lost, or ignored by an overloaded or full listener, and the client waits until it times out: `ETIMEDOUT`.[^deep-port-connect] A timeout does not identify which. This case is not run on this page.

<figure class="lesson-figure">
  <a href="/images/terms/port.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/port.svg" width="960" height="440" loading="lazy" alt="Left: inside one network namespace, a TCP port table holds a listening socket on 127.0.0.1 port P, a second TCP bind to the same address and port fails with EADDRINUSE, and a wildcard bind also failed on macOS; a separate UDP port table holds another socket on the same number that coexists. Right: three cases for a client connecting to port P. With no listener the connect is refused at once. With a listener that never accepts, connect and send succeed and recv times out. With an application that accepts and replies, a request gets an answer, the only evidence the service works. A note says another namespace has its own tables." /></a>
  <figcaption>Bind claims a protocol, address and port in a namespace. Connect then meets whatever state sits behind that key: refusal, an unattended queue, or a working service.</figcaption>
</figure>

## Read the code: refused, and connected but silent

[port.py](/examples/terms/port.py) uses loopback only, ephemeral ports, a 15-second `signal.alarm` as the total deadline, and short socket timeouts. The last section creates a listener and never calls `accept()`:

```python
wedged = listener(backlog=1)
wedged_port = wedged.getsockname()[1]
client = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
client.settimeout(2)
client.connect((LOOP, wedged_port))  # completes in the kernel; nothing has called accept()
client.sendall(b"PING\n")
client.settimeout(0.3)
try:
    data = client.recv(16)
except socket.timeout:
    print("  recv() timed out after 0.3 s: connect succeeded, but no reply arrived")
```

Run it with `python3 port.py` (stdlib only, exits 0 and prints OK, or exits 1 on a wrong result). It uses `signal.alarm`, so it is POSIX-only. It was run three times on macOS (Darwin arm64, Python 3.14.5), always with this result, though the port numbers change:

```text
1. The same number in two protocols
  TCP listener and UDP socket both bound to 127.0.0.1:61079
2. A second owner of the same address and port
  second TCP bind to 127.0.0.1:61079 -> EADDRINUSE
  (observed, not asserted) wildcard bind to 0.0.0.0:61079 -> EADDRINUSE
3. A port with no listener
  connect to 127.0.0.1:61080 -> ConnectionRefusedError after 0.000 s
4. A listener that never accepts
  connect() and send() to 127.0.0.1:61082 succeeded; local port is 61083
  recv() timed out after 0.3 s: connect succeeded, but no reply arrived
OK
```

Interpretation. The TCP and UDP sockets share a number, so a UDP check does not tell you whether the TCP port is free. The second bind fails with the error the man page describes. The wildcard line is deliberately "observed, not asserted": on this macOS machine the wildcard bind conflicted with the specific one, but how overlapping wildcard and specific binds behave, and what socket options change that, differs by OS, so the program prints the result without requiring it. The refused connect returns immediately because loopback gives an instant answer; across a real network it would take at least a round trip, and in the dropped-packet case it would time out. Section 4 is the important one: the client has a *successful* connect and send, and still gets nothing. A port scan or a TCP connect health check would report this service as up.

## Failure case: "the port is open" as a health signal

A load balancer or monitor that only checks the TCP connection will keep sending traffic to a process that is deadlocked, out of worker threads, or stuck before it reaches `accept`, because the kernel completes connections without the application. The signal that matters is an application-level request with a deadline and a check on the answer, as in the [health checks lesson](/system/learn/load-balancing-and-health-checks/). The reverse mistake is equally common: a refused connect is not proof that nothing is bound in that namespace. It usually means no listener at the destination, which might be a crashed service or a client in the wrong network namespace, but it can also come from a bound-but-not-listening socket, a rejecting queue or a firewall.

| Observation from a client | What it tells you | What it does not tell you |
| --- | --- | --- |
| `ECONNREFUSED` | The connection was explicitly refused, commonly because no listener is at the destination | That nothing is bound (a non-listening socket, queue rejection or a firewall reject look the same) |
| connect succeeds | The client side completed its handshake state (the peer kernel accepted it into a queue) | That the application accepted, will read, or processed anything |
| connect times out | No reply arrived within the deadline | Whether packets were lost, filtered, or the listener was overloaded |
| A request gets a correct reply | The application behaved as its protocol states for that request | A generic commit, or that every request will work |

Scope matters here too. On Linux, port numbers are isolated per network namespace,[^deep-port-netns] so the same number can be bound again in another namespace without a conflict. Kubernetes documentation says containers in a Pod share network resources such as ports,[^deep-port-k8s] so two containers in one Pod that make overlapping binds of 8080 (same protocol, same or wildcard address) without deliberate reuse will conflict. Different addresses or protocols, or `SO_REUSEPORT`, are exceptions. These two points come from documentation; the program ran only on macOS, which has no network namespaces.

## Related mechanisms

[Connection limits, queues and TIME_WAIT](/networking/connection-limits-queues-and-time-wait/) covers the listener queue and running out of ephemeral ports. [Networking in containers and services](/networking/networking-in-containers-and-services/) covers port mapping and namespaces. The experiment [accept_queue_demo.py](/examples/networking/accept_queue_demo.py) shows the queue filling in more detail, and the term [socket](/notebook/socket/) explains the object that owns the port.

<details class="knowledge-check">
<summary>You bind a UDP socket to port 5353 and then a TCP socket to port 5353 on the same address, and both succeed. A teammate says that should be impossible because "the port is already in use." What is wrong with the claim?</summary>

Ports belong to a protocol's own registry and bind table: the key is the protocol, the local address and the number (inside one namespace), so UDP 5353 and TCP 5353 are different endpoints. Only a second bind of the *same* protocol to an overlapping address and number, without deliberate reuse, conflicts, and then the error is `EADDRINUSE`. The program in this page does exactly this on loopback in its first section.

</details>

## Takeaway

Bind claims a protocol, address and number in one namespace, and a second overlapping claim without deliberate reuse fails. Connect then meets a state: explicit refusal, a queue nobody is reading, or a working service. Only a real request with a deadline tells you the application answered, and only for that request's semantics.

## References

[^deep-port-registry]: IETF, [RFC 6335](https://www.rfc-editor.org/rfc/rfc6335.html#section-6), §6 "Port Number Ranges": TCP, UDP, UDP-Lite, SCTP and DCCP each use a 16-bit port registry, divided into System, User and Dynamic ranges.
[^deep-port-bind]: Linux man-pages, [bind(2)](https://man7.org/linux/man-pages/man2/bind.2.html), Errors: `EADDRINUSE` "The given address is already in use," and for Internet sockets also when port 0 was requested but all ephemeral ports are in use.
[^deep-port-reuse]: Linux man-pages, [socket(7)](https://man7.org/linux/man-pages/man7/socket.7.html), `SO_REUSEADDR` and `SO_REUSEPORT`: options that allow overlapping binds under stated conditions (e.g. same effective UID for `SO_REUSEPORT`). Not exercised by the program.
[^deep-port-connect]: Linux man-pages, [connect(2)](https://man7.org/linux/man-pages/man2/connect.2.html), Errors: `ECONNREFUSED` ("found no one listening on the remote address") and `ETIMEDOUT` ("Timeout while attempting connection").
[^deep-port-listen]: Linux man-pages, [listen(2)](https://man7.org/linux/man-pages/man2/listen.2.html), Description: `backlog` is the maximum length of the queue of pending connections; when it is full, "the client may receive an error with an indication of ECONNREFUSED or ... the request may be ignored so that a later reattempt at connection succeeds"; and [accept(2)](https://man7.org/linux/man-pages/man2/accept.2.html), which extracts the first connection from that queue.
[^deep-port-netns]: Linux man-pages, [network_namespaces(7)](https://man7.org/linux/man-pages/man7/network_namespaces.7.html), Description: network namespaces isolate "port numbers (sockets)," among other networking resources.
[^deep-port-k8s]: Kubernetes documentation, [Pods](https://kubernetes.io/docs/concepts/workloads/pods/): containers in a Pod have shared network resources, such as ports. Not run on Kubernetes for this page.
