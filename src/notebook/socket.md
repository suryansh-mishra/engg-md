---
title: "Socket"
description: "The operating-system endpoint a program uses to talk over a network; not the same thing as a port."
---

A socket is an operating-system endpoint for communication. In the POSIX and Linux socket API, a program creates one with the socket call and gets back a file descriptor it reads and writes like other open files; other systems' socket APIs may expose it differently.[^socket] For TCP and UDP, an address-and-port pair names where the socket is bound, but the socket is the kernel object holding state such as buffers, the connection state, and the peer address. A [port](/notebook/port/) is only a 16-bit number. A listening socket does not carry the traffic itself: accepting a connection returns a new, separate connected socket, so one server port can serve thousands of connections.[^accept] A TCP connection is identified by the pair of endpoints, local and remote.[^rfc9293] The common pitfall is saying a server "uses one port per client"; clients differ by their address and ephemeral port, not by the server port. See [Transports](/networking/#transports) and [I/O and production](/os/#io-and-production).

[^socket]: Linux man-pages, [socket(2)](https://man7.org/linux/man-pages/man2/socket.2.html) (creates an endpoint, returns a file descriptor) and [ip(7)](https://man7.org/linux/man-pages/man7/ip.7.html) (an IP socket address is an interface address plus a port).
[^accept]: Linux man-pages, [accept(2)](https://man7.org/linux/man-pages/man2/accept.2.html): creates a new connected socket for the first pending connection of a listening socket.
[^rfc9293]: W. Eddy (ed.), [RFC 9293, "Transmission Control Protocol (TCP)"](https://www.rfc-editor.org/rfc/rfc9293.html), §3.4.1: a connection is defined by a pair of sockets.
