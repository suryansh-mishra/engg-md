---
title: "Network models and packet paths"
subtitle: "Which headers travel end to end, and which are rewritten at every hop."
description: "Follow one message through the layers on the sending host, across a router, and up the receiving host, and learn which fields survive the whole trip."
readingTime: "8 min"
---

A program calls `send()` with some bytes. Before a switch or router sees anything, the stack has typically wrapped those bytes in several headers, each addressed to a different reader. Knowing which reader owns which header explains most "it can reach X but not Y" problems.

## Layers are interfaces plus peer rules

A **protocol** has two faces: a *service interface* that local software calls, and a *peer interface*, the rules for messages exchanged with the same protocol on another machine.[^book-layering] Each layer asks the one below to carry its messages and treats them as opaque bytes. This wrapping is **encapsulation**: a header (and sometimes a trailer) is added in front of the payload, and the receiver strips it in the reverse order.[^book-layering]

The Internet architecture is not strictly layered. IP is the narrow waist; many transports sit above it and many link technologies below, and an application may bypass the transport layer if it chooses.[^book-internet] Treat "layer 3" and "layer 4" as useful names for these parts, not a rigid law.

| Unit | Added by | Identifies | Who reads it |
| --- | --- | --- | --- |
| Application message | Your code or library | Request, field, frame | The peer application |
| TCP segment or UDP datagram | Transport (kernel or library) | Source and destination ports | The destination host's transport |
| IP packet | IP layer | Source and destination IP addresses, TTL | Every router, and the destination host |
| Link frame (for example Ethernet) | Driver and NIC | Next-hop link addresses | The next device on one link only |

Ports let one host run many conversations. Each protocol includes a *demultiplexing key* so the receiver can hand a message to the correct upper protocol or process.[^book-demux]

## What a router changes

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of a frame before and after one router hop">
  <a href="/images/notebooks/networking/layers-and-hops.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the router hop diagram at full size">
    <img src="/images/notebooks/networking/layers-and-hops.svg" width="900" height="430" loading="lazy" alt="Two rows, each an Ethernet header, IPv4 header, UDP header and payload. Between rows a router replaces the Ethernet addresses, decrements the IPv4 TTL from 64 to 63 and recomputes the IPv4 checksum. The IP addresses, UDP ports and payload are the same in both rows." />
  </a>
  <figcaption>Figure 1. A router rewrites the link header and updates the IP header; the transport header and payload ride through.</figcaption>
</figure>

On every link the frame carries *that link's* source and destination addresses. A router receives the frame, removes the link header, chooses a next hop from the IP destination, decrements the **time to live (TTL)** and rebuilds a new link header for the outgoing link.[^book-forward] The IPv4 TTL was specified in seconds, but because every forwarding module must subtract at least one, in practice it works as a limit on hops.[^rfc791] It is a loop guard, not a lifetime or delivery deadline: a packet with TTL 64 carries no wall-clock promise, neither that it arrives within some time nor that it is discarded after some number of seconds. IPv6 renames the field *Hop Limit* and says plainly that each forwarding node decrements it by one.[^rfc8200]

Without NAT, the IP source and destination are the same end to end; [the NAT section](/networking/#packet-path) covers the exception.

## The sending host's part

On Linux, an ordinary buffered `send()` on a TCP socket normally copies bytes into kernel memory and returns; zero-copy options and `sendfile` take different paths, and UDP has no send buffer to retransmit from. The TCP code later builds segments, IP picks the outgoing interface, source address and next hop, a neighbor lookup finds the next hop's link address, and the driver passes the frame to the NIC. Details vary by operating system, kernel version and hardware. Offloads are one example: the kernel's segmentation docs describe TSO, GSO and GRO, where a device or software layer splits or merges data to match the MSS, so the stack may handle buffers larger than one frame.[^kernel-offload] That is why a capture on the host can show a 2,900-byte "packet" on a 1,500-byte-MTU link.[^wireshark-offload]

A companion script builds a toy Ethernet, IPv4 and UDP frame with `struct`, then models one router hop. It never touches the network. It uses documentation addresses and locally administered MAC addresses, and was run on the macOS development host with Python 3.14:

```text
$ python3 packet_layers.py
On the wire from host A
  Ethernet 02:00:00:00:00:01 -> 02:00:00:00:00:02
  IPv4     192.0.2.10 -> 198.51.100.20  ttl=64  header checksum valid=True
  UDP      40000 -> 53  payload=b'example payload'
After one router hop
  Ethernet 02:00:00:00:00:03 -> 02:00:00:00:00:04
  IPv4     192.0.2.10 -> 198.51.100.20  ttl=63  header checksum valid=True
  UDP      40000 -> 53  payload=b'example payload'
UDP header and payload identical across the hop: True
```

[Download packet_layers.py](/examples/networking/packet_layers.py).

## A failure trace by layer

A client reports "the service is down". Work from the top of the packet's life to the bottom, using your own host's tools:

| Observation | What it narrows | Check on your own machine |
| --- | --- | --- |
| Name does not resolve | Naming, before any packet to the target | Resolver configuration; see [DNS](/notebook/dns/) |
| Resolves, but no route | Host routing table | `ip route get ADDRESS` (Linux), `route -n get ADDRESS` (macOS) |
| Route exists, connect times out | Next hop, firewall, or silent drop | Neighbor table; later lessons |
| Connect refused | A reset came back. Often a reachable host with no listener on that port, but a firewall, proxy or other middlebox can also reject, and an overloaded accept queue can reset too | On the server, `ss -ltn` (Linux); then check which device answered |
| Connected, request hangs | Application or transport buffering | Server logs; [sockets lesson](/networking/#transports) |

Each row tells you the first layer where the evidence changes, so you stop guessing.

<details class="knowledge-check">
<summary>A packet crosses three routers. Which of the source IP address, the destination Ethernet address and the TTL are the same when it arrives as when it left?</summary>

Only the source IP address is the same, and only when no NAT is involved. The destination Ethernet address is replaced on every link, and the TTL is decremented at every router.

</details>

**Takeaway:** link headers are per hop, IP addresses are end to end unless NAT changes them, and ports identify conversations at the endpoints. Diagnose a failure by finding the layer where the evidence changes.

## References

[^book-layering]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (shown as "Version 6.2-dev"), [§1.3.1 Layering and Protocols and §1.3.2 Encapsulation](https://book.systemsapproach.org/foundation/architecture.html), read 2026-10-23. Project reports CC BY 4.0. Used for service versus peer interfaces, headers and payloads, and encapsulation.
[^book-demux]: Peterson and Davie, [§1.3.3 Multiplexing and Demultiplexing](https://book.systemsapproach.org/foundation/architecture.html), same web book. Demux keys direct messages to higher protocols or applications.
[^book-internet]: Peterson and Davie, [§1.3.5 Internet Architecture](https://book.systemsapproach.org/foundation/architecture.html). The Internet architecture does not imply strict layering and has an hourglass shape with IP at the waist.
[^book-forward]: Peterson and Davie, [§3.3.4 Datagram Forwarding in IP](https://book.systemsapproach.org/internetworking/basic-ip.html), read in part. Forwarding chooses a next hop from the destination address; this lesson's description of rebuilding the link header is the author's synthesis with §1.3.2.
[^rfc791]: [RFC 791, Internet Protocol](https://www.rfc-editor.org/rfc/rfc791), "Time to Live": specified in seconds, but every module must decrease it by at least one; treating it as a hop limit is the practical consequence, not a wall-clock guarantee.
[^rfc8200]: [RFC 8200, IPv6 Specification](https://www.rfc-editor.org/rfc/rfc8200), "Hop Limit": decremented by 1 by each node that forwards the packet.
[^kernel-offload]: Linux kernel documentation, [Segmentation Offloads](https://docs.kernel.org/networking/segmentation-offloads.html) (page version 7.3.0), TSO, GSO and GRO sections. Behaviour depends on the device and driver; this is not a universal hardware claim.
[^wireshark-offload]: Wireshark wiki, [CaptureSetup/Offloading](https://wiki.wireshark.org/CaptureSetup/Offloading), "Segmentation Offload": larger-than-MTU packets can appear in captures.
