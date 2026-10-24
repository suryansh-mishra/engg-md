---
title: "MTU, fragmentation, and path MTU"
subtitle: "Every link has a size limit, and the smallest one on the path decides what a packet can be."
description: "Learn what MTU and MSS mean, how IPv4 fragmentation differs from IPv6, how classic path MTU discovery depends on ICMP, and why a filtered ICMP message can turn a size limit into a silent hang."
readingTime: "9 min"
---

A connection that opens fine, handles small requests, and then freezes on a larger response is a classic MTU symptom. The cause is arithmetic: packets have a maximum size on every link, and something has to deal with a packet that is too large.

## MTU, MSS and header arithmetic

The **MTU** of a link is the largest IP datagram that the link can carry in one frame; it is smaller than the largest frame because the datagram must fit inside the link-layer payload.[^book-mtu] Classic Ethernet carries 1500 bytes of IP; jumbo-frame variants carry much more, but only where every device on the path agrees.[^book-mtu]

TCP's **MSS** is a different number: the largest *TCP payload* in one segment. Keep two figures apart. The **advertised MSS option** a host puts in its SYN is normally computed from the fixed headers: `MTU - IP header - TCP header`, which is 1460 for IPv4 on a 1500 MTU (20 and 20 bytes) and 1440 for IPv6 (40 and 20). The **effective sending payload** is smaller whenever a segment also carries TCP options (timestamps take bytes from the payload), IP options or extension headers, or the path adds tunnel encapsulation. RFC 9293 defines the effective send MSS as reduced by the TCP and IP options in use.[^rfc9293-mss] `mtu_math.py` computes both; for example, a 12-byte TCP option block brings the IPv4 effective payload to 1448 even though the advertised option remains 1460.

## Fragmentation: IPv4 and IPv6 differ

An IPv4 router that must forward a datagram onto a link with a smaller MTU may **fragment** it, if the sender has not set the Don't Fragment (DF) flag. Each fragment is itself a datagram, carries the original identifier plus an offset counted in 8-byte units, and is reassembled only at the final destination; if any fragment is missing, the reassembly is abandoned and the rest wasted.[^book-frag] The 4000-byte datagram in `mtu_math.py` crossing a 1500-byte link becomes data lengths 1480, 1480 and 1020 at offsets 0, 185 and 370.

IPv6 changed the rule: there is no DF flag in the IPv6 header,[^rfc8201-nodf] and **only the source** fragments; a router that cannot forward a too-big packet drops it and returns an ICMPv6 Packet Too Big message. Every IPv6 link must support at least 1280 bytes.[^rfc8200] Fragmentation is considered fragile in general: it causes extra state, fragments can be filtered or lost independently, and BCP 230 recommends that applications avoid depending on it.[^rfc8900]

## Classic path MTU discovery depends on ICMP

The **path MTU** is the minimum link MTU along the path. Classic **Path MTU Discovery (PMTUD)** finds it by sending IPv4 packets with DF set (IPv6 needs no flag, since routers never fragment): a router that cannot forward one drops it and sends ICMP "Fragmentation Needed" (IPv4, RFC 1191) or Packet Too Big (IPv6, RFC 8201), and the sender lowers its packet size.[^rfc1191][^rfc8201] TCP implementations are recommended to use PMTUD.[^rfc9293-pmtud]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of path MTU discovery and an ICMP black hole">
  <a href="/images/notebooks/networking/path-mtu-black-hole.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the path MTU diagram at full size">
    <img src="/images/notebooks/networking/path-mtu-black-hole.svg" width="900" height="400" loading="lazy" alt="A sender, two routers and a receiver connected by links of MTU 1500, 1400 and 1500. A 1500-byte packet with DF set is dropped at the first router, which sends an ICMP too-big message with limit 1400 back to the sender. A box explains that if the ICMP message is filtered, small packets work while large ones vanish." />
  </a>
  <figcaption>Figure 1. PMTUD needs the router's ICMP message to reach the sender.</figcaption>
</figure>

The dependency is the weakness of the classic method. If a firewall drops ICMP, a sender relying only on those messages never learns the limit. RFC 8201 describes exactly this outcome: connections that complete the TCP handshake (small packets) and then hang when data is transferred.[^rfc8201-bh] RFC 4821 defines **packetization-layer** discovery (PLPMTUD), which probes with real transport data and so does not rely on ICMP delivery, though it must detect loss to infer the limit.[^rfc4821] Do not "fix" a black hole by dropping the DF flag everywhere or by blocking ICMP errors; allow the specific ICMP messages that PMTUD needs and clamp MSS where a tunnel is known to shrink the path.

`mtu_math.py` also models the classic case: with a 1400-byte path, a 1500-byte DF packet is dropped, and whether the sender recovers depends only on `icmp_delivered`. It is arithmetic and a model, not a packet test. Run on this Mac with Python 3.14:

```text
4000-byte IPv4 datagram crossing a 1500-byte-MTU link
  offset=  0 data=1480 more_fragments=1
  offset=185 data=1480 more_fragments=1
  offset=370 data=1020 more_fragments=0

TCP MSS: advertised option (fixed headers only) versus effective payload
  IPv4 MTU 1500: advertised option 1460; effective payload with 12 B TCP options 1448, inside a 50 B tunnel 1410
  IPv6 MTU 1500: advertised option 1440; effective payload with 12 B TCP options 1428, inside a 50 B tunnel 1390

Path MTU 1400, DF set, ICMP errors filtered
  packet  1200: delivered
  packet  1500: dropped silently; large packets keep vanishing (black hole)
```

[Download mtu_math.py](/examples/networking/mtu_math.py).

## Failure trace

| Observation | Interpretation |
| --- | --- |
| TCP connects, TLS or HTTP hangs on a big response | Large packets are lost; small handshake packets are not: suspect path MTU |
| Small requests work, uploads stall | Same, in the other direction; the path may be asymmetric |
| Works from the office, not from a VPN | The tunnel adds header bytes, so its effective MTU is lower |
| Retransmissions of the same large segment only | The sender keeps resending a size that never fits |
| Lowering interface MTU or clamping MSS fixes it | A strong clue for a path MTU problem, not proof that excludes every other bug; confirm with probes of known sizes |

To measure on your own machines, tools that send DF-marked probes of different sizes (for example `tracepath` or `ping` with the don't-fragment option on Linux) find the limit. I did not run them here: they send probe packets to a remote address, and this lesson only ran loopback code.

<details class="knowledge-check">
<summary>An IPv6 router receives a 1500-byte packet for a 1400-byte link. What does it do, and who fragments?</summary>

It does not fragment. It discards the packet and sends ICMPv6 Packet Too Big, naming the 1400-byte limit, to the source. The source host either sends smaller packets or fragments at the source using the Fragment header. If the Packet Too Big message is filtered, classic ICMP-based discovery cannot learn the limit; packetization-layer probing or an MSS clamp can still find or avoid it.

</details>

**Takeaway:** MTU limits packets, MSS limits TCP payload (the advertised option and the effective payload differ), and classic PMTUD finds the path limit only if ICMP errors get back; packetization-layer probing does not need them. A hang after a successful handshake should make you suspect size.

## References

[^book-mtu]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§3.3.2 Service Model, "Fragmentation and Reassembly"](https://book.systemsapproach.org/internetworking/basic-ip.html), read 2026-10-23. Project reports CC BY 4.0. MTU is the largest IP datagram that a link can carry in a frame.
[^book-frag]: Peterson and Davie, §3.3.2, "Fragmentation and Reassembly": identifier, offset in 8-byte units, reassembly at the receiver, abandonment on a missing fragment, and the advice to avoid fragmentation through path MTU discovery. The numeric example here is my own.
[^rfc9293-mss]: [RFC 9293, Transmission Control Protocol (TCP)](https://www.rfc-editor.org/rfc/rfc9293), §3.7.1 (maximum segment size; effective send MSS is reduced by IP and TCP options) and §3.7.2.
[^rfc8200]: [RFC 8200, Internet Protocol, Version 6 (IPv6) Specification](https://www.rfc-editor.org/rfc/rfc8200), §4.5 (fragmentation is performed only by source nodes) and §5 (minimum link MTU of 1280 octets).
[^rfc8900]: [RFC 8900, IP Fragmentation Considered Fragile (BCP 230)](https://www.rfc-editor.org/rfc/rfc8900), abstract and §6 recommendations; read selectively.
[^rfc1191]: [RFC 1191, Path MTU Discovery](https://www.rfc-editor.org/rfc/rfc1191): sending with DF set and reacting to the router's "Fragmentation Needed" message.
[^rfc8201]: [RFC 8201, Path MTU Discovery for IP version 6](https://www.rfc-editor.org/rfc/rfc8201), §1: Packet Too Big, and the path MTU as the minimum link MTU along the path.
[^rfc9293-pmtud]: RFC 9293, §3.7.2 Path MTU Discovery: PMTUD and PLPMTUD are strongly recommended for TCP.
[^rfc8201-bh]: RFC 8201, §1: blocked ICMPv6 produces connections that complete the three-way handshake and then hang when data is transferred, called a black-hole connection.
[^rfc8201-nodf]: RFC 8201, Appendix A, "Don't Fragment bit": "there is no DF bit in IPv6 packets".
[^rfc4821]: [RFC 4821, Packetization Layer Path MTU Discovery](https://www.rfc-editor.org/rfc/rfc4821): a method for paths where ICMP delivery is not assured.
