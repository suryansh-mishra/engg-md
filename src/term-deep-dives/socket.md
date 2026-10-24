---
title: "Socket"
description: "Watch one listening socket spawn per-connection sockets, and see why a file descriptor is only a reference to the kernel object that holds the connection."
readingTime: "8 min"
---

The definition separates the socket from the port and notes that accepting a connection returns a new socket. This page follows two consequences that show up in real servers: what actually identifies a connection when every socket shares one port, and what a file descriptor is, so that "I closed it" and "the connection ended" stop being treated as the same statement.

## How it works: three kinds of thing

Keep three objects apart.

- The **listening socket** is a kernel object bound to a local address and port. It queues incoming connection requests and carries no application data. Its `accept` call takes the first pending connection and returns a *new* connected socket; the listener is "unaffected by this call."[^deep-socket-accept]
- Each **connected socket** holds one connection's state: its buffers, its protocol state, and its peer address. Every connected socket that came from one listener has the *same* local port. Its local address is the concrete address the connection arrived on: with a listener bound to a wildcard address, that is the particular local address the peer used, not the wildcard.[^deep-socket-passive] What differs is the peer, and TCP identifies a connection by the pair of endpoints.[^deep-socket-pair]
- A **file descriptor** is a small integer in a process's table, and a *reference* to a kernel object. Two descriptors can reference the same object, through `dup` or by inheriting across `fork`, and then closing one does nothing to the connection: the open file description is released only when the last descriptor referring to it is closed.[^deep-socket-close] That last close starts the protocol's teardown. It is not the end of every consequence: for TCP the connection state, such as FIN exchange or TIME_WAIT, can outlive the last descriptor.[^deep-socket-tcpclose]

The vocabulary overlaps. The TCP specification calls an address-and-port pair a "socket," and a connection is "a pair of sockets." In the API a socket is the kernel object. The two meanings are consistent, but in a conversation it pays to say which one you mean.

<figure class="lesson-figure">
  <a href="/images/terms/socket.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/socket.svg" width="960" height="440" loading="lazy" alt="Two clients connect to a listening socket on port P. The listener queues requests and carries no data, and accept creates one accepted socket per connection, each with local port P and a different peer port. On the right a descriptor table shows fd 3 for the listener and fd 4 and 5 for the accepted sockets, then fd 6 created by dup of fd 4 referring to the same accepted socket; closing fd 4 leaves the connection open, shutdown for writing through fd 6 gives the peer end of file, and closing fd 6 ends it. A note says ports are scoped by protocol, address and network namespace." /></a>
  <figcaption>The accepted sockets all use the listener's local port; the peer tells them apart. Descriptors are references: the last close starts the teardown, and TCP state may outlive it.</figcaption>
</figure>

## Read the code: loopback, one process, no timing guesses

[socket.c](/examples/terms/socket.c) runs entirely in one process on loopback with an ephemeral port and a 10-second `alarm()` as the total deadline. Every read goes through `poll()` with a timeout, and any unexpected result prints `FAILED` and exits 1. The part that matters is section 4, where the descriptors are duplicated:

```c
int s1b = dup(s1);
CHECK(s1b >= 0, "dup");
CHECK(close(s1) == 0, "close original");
send_text(s1b, "via-dup");
expect_text(c1, "via-dup");
/* ... */
int s2b = dup(s2);
CHECK(shutdown(s2b, SHUT_WR) == 0, "shutdown");
expect_eof(c2, "shutdown on the duplicate should end the stream for the peer");
```

Build and run it with `cc -std=c11 -Wall -Wextra -Werror -o socket_demo socket.c && ./socket_demo && rm socket_demo`. It needs a POSIX system. It was built without warnings and run three times on macOS (Darwin arm64) with exit 0 and the same output apart from port numbers. Linux was not run; the behaviour follows the documented semantics of `accept(2)`, `dup(2)` and `close(2)`. One output, with the ports varying:

```text
1. One listener, two connections
  listener on 127.0.0.1:<port>; accepted sockets reuse that local port
  accepted #1        local 127.0.0.1:60722 peer 127.0.0.1:60723
  accepted #2        local 127.0.0.1:60722 peer 127.0.0.1:60724
2. The listening socket carries no data
  read(listener) returned -1 (Socket is not connected)
3. Bytes follow the connection, not the port
  "one" arrived only on accepted #1 and "two" only on accepted #2, though both use the same local port
4. Two descriptors, one socket
  after close(original) the connection still works through the duplicate
  shutdown(SHUT_WR) on the duplicate gave the client EOF although the original descriptor is still open
  close() of the last descriptor is what finally ended the first connection
OK
```

Interpretation: both accepted sockets report local port 60722, the listener's, and differ only in the peer (60723 and 60724). Reading from the listener fails; the exact error text is the OS's (the program checks only that it fails). Data written by each client reaches only its own accepted socket. After `close(s1)` the connection works through the duplicate, so closing a descriptor is not the same as closing the connection. And `shutdown(SHUT_WR)` half-closes only the sending direction, since further transmissions are disallowed; it acts on the shared object, so the peer sees end-of-file even though the original descriptor is still open, while this side can still read.[^deep-socket-shutdown] The final `close` of the last reference is what made the first client see EOF; the program checks that observable, not the kernel's later TCP state.

## Failure case: the connection that would not end

A server that handles each connection in a child process, or hands a descriptor to a helper, can leave extra references alive. The parent calls `close(fd)` after handing off and the client waits forever for EOF, because another process still holds a reference. `fork` copies the descriptor table, and each descriptor in the child refers to the same open file description as the parent's.[^deep-socket-fork] This is the section 4 experiment with `fork` instead of `dup`. If you need to signal "I am done writing" regardless of who else holds a reference, use `shutdown`, and still close every descriptor you do not need.

| Object | Carries data? | Identified by | Ends when |
| --- | --- | --- | --- |
| Listening socket | No | Local address and port (and protocol) | Last descriptor closed |
| Connected socket | Yes | Local and peer address and port | Last reference closed (teardown starts; TCP state may linger); `shutdown(SHUT_WR)` half-closes sending only |
| File descriptor | No (a reference) | A number in one process | `close(fd)`; frees the socket only if it was the last one |

One scoping rule belongs here. On Linux, port numbers are among the resources isolated by a network namespace, so two sockets in different namespaces can bind the same port.[^deep-socket-netns] Kubernetes documentation says that containers in a Pod share network resources such as ports and can reach one another over `localhost`,[^deep-socket-k8s] so two containers of one Pod that make overlapping binds (same protocol, same or wildcard address, same port) will normally conflict. Binding different addresses or protocols avoids that, and so can deliberate reuse such as `SO_REUSEPORT`.[^deep-socket-reuse] Neither claim was run for this page.

## Related mechanisms

[Sockets and the kernel TCP path](/networking/sockets-and-the-kernel-tcp-path/) follows the queues and buffers behind these objects. [Socket programming, framing and partial I/O](/networking/socket-programming-framing-and-partial-io/) covers what a read returns on top of them. The [file descriptors, pipes and IPC](/os/file-descriptors-pipes-and-ipc/) lesson covers the descriptor table, and [port](/notebook/port/) covers the numbering the listener binds. The existing experiment [socket_buffers_demo.py](/examples/networking/socket_buffers_demo.py) looks inside the buffers.

<details class="knowledge-check">
<summary>A server accepts a connection, forks a worker to handle it, and the parent immediately calls close() on the accepted descriptor. The worker finishes and exits, and the client sees EOF only then, not when the parent closed. Why?</summary>

After `fork` the worker holds its own descriptor for the same connected socket, so the parent's `close` only removed one reference. The socket's open file description is released, and TCP teardown starts, when the last descriptor referring to it is closed, which is when the worker exits or closes its copy. If the worker should have been the only holder, make sure the parent does not hold the descriptor open elsewhere, and use `shutdown(SHUT_WR)` to signal the end of the response explicitly.

</details>

## Takeaway

A listening socket accepts, a connected socket carries one connection and shares the listener's local port, and a file descriptor is only a reference. Teardown starts when the last reference is closed, and `shutdown` half-closes one direction earlier. When you debug a hang, look for the extra reference.

## References

[^deep-socket-accept]: Linux man-pages, [accept(2)](https://man7.org/linux/man-pages/man2/accept.2.html), Description: `accept()` "creates a new connected socket, and returns a new file descriptor referring to that socket. The newly created socket is not in the listening state. The original socket sockfd is unaffected by this call."
[^deep-socket-pair]: IETF, [RFC 9293](https://www.rfc-editor.org/rfc/rfc9293.html#section-3.4.1), §3.4.1: "A connection is defined by a pair of sockets."
[^deep-socket-close]: Linux man-pages, [close(2)](https://man7.org/linux/man-pages/man2/close.2.html), Description: if the descriptor "is the last file descriptor referring to the underlying open file description," the resources associated with it are freed.
[^deep-socket-passive]: IETF, [RFC 9293](https://www.rfc-editor.org/rfc/rfc9293.html#section-3.10.1), §3.10.1 "OPEN Call": a passive OPEN with an unspecified local IP address awaits a request to any local address "and then bind[s] the local IP address of the connection to the particular address that is used." The program ran only with a loopback-specific listener, so it does not itself show the wildcard case.
[^deep-socket-tcpclose]: IETF, [RFC 9293](https://www.rfc-editor.org/rfc/rfc9293.html#section-3.6), §3.6 "Closing a Connection" and §3.3.2 (FIN-WAIT and TIME-WAIT states): closing sends a FIN and the connection passes through closing states after the application has called close. These states were not observed by the program.
[^deep-socket-reuse]: Linux man-pages, [socket(7)](https://man7.org/linux/man-pages/man7/socket.7.html), `SO_REUSEADDR` and `SO_REUSEPORT`: options that allow overlapping binds under stated conditions.
[^deep-socket-shutdown]: Linux man-pages, [shutdown(2)](https://man7.org/linux/man-pages/man2/shutdown.2.html): causes all or part of a full-duplex connection on the socket associated with `sockfd` to be shut down; with `SHUT_WR`, further transmissions are disallowed.
[^deep-socket-fork]: Linux man-pages, [fork(2)](https://man7.org/linux/man-pages/man2/fork.2.html), Notes: "Each file descriptor in the child refers to the same open file description ... as the corresponding file descriptor in the parent."
[^deep-socket-netns]: Linux man-pages, [network_namespaces(7)](https://man7.org/linux/man-pages/man7/network_namespaces.7.html), Description: network namespaces isolate networking resources including "port numbers (sockets)".
[^deep-socket-k8s]: Kubernetes documentation, [Pods](https://kubernetes.io/docs/concepts/workloads/pods/): containers in a Pod have shared network resources, such as ports, and can find each other via `localhost`. Not run on Kubernetes for this page.
