---
title: "Port"
description: "A 16-bit number that lets TCP and UDP deliver traffic to the right endpoint on a host."
---

A port is a 16-bit number, 0 to 65535, that TCP and UDP use with an IP address to pick the receiving endpoint on a host. IANA divides it into system ports 0-1023, user ports 1024-49151, and dynamic ports 49152-65535; the range an operating system uses for outgoing connections is configurable.[^rfc6335] A service on a well-known port, such as 443 for HTTPS, is a convention. A port is not a [socket](/notebook/socket/): the socket is the kernel object, and the port is one part of the address it is bound to. On Linux, bind conflicts are checked per transport protocol and network namespace, so TCP and UDP sockets can share a number and containers with separate namespaces have separate port spaces.[^ip7] [^netns] Two listeners cannot normally bind the same local address and port, but accepted TCP connections do not conflict: they share the listener's local address and port and differ by the peer's.[^rfc9293] Pitfalls: an open port says nothing about service health, and many outgoing connections to one destination can exhaust ephemeral ports. See [Transports](/networking/#transports).

[^rfc6335]: M. Cotton et al., [RFC 6335, "IANA Procedures for the Management of the Service Name and Transport Protocol Port Number Registry"](https://www.rfc-editor.org/rfc/rfc6335.html), §6 (port number ranges).
[^ip7]: Linux man-pages, [ip(7)](https://man7.org/linux/man-pages/man7/ip.7.html): one IP socket per bound local (address, port) pair, ephemeral ports, and privileged ports below 1024; [RFC 6335](https://www.rfc-editor.org/rfc/rfc6335.html), §7.2, assigns port numbers per transport protocol.
[^netns]: Linux man-pages, [network_namespaces(7)](https://man7.org/linux/man-pages/man7/network_namespaces.7.html): port numbers are isolated per network namespace.
[^rfc9293]: W. Eddy (ed.), [RFC 9293, "Transmission Control Protocol (TCP)"](https://www.rfc-editor.org/rfc/rfc9293.html), §3.4.1: a connection is identified by a pair of sockets.
