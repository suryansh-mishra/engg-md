---
title: "Ethernet, ARP, and neighbor discovery"
subtitle: "How a host turns a next-hop IP address into the link address a frame needs."
description: "Learn how switches learn MAC addresses, how ARP and IPv6 neighbor discovery resolve the next hop, and what stale or failed neighbor entries look like."
readingTime: "8 min"
---

An IP packet cannot go onto an Ethernet link by itself; the frame needs a destination MAC address. The host gets it from a small cache that is filled by asking the local link, and that cache is a common hidden cause of "unreachable" errors on a network that looks fine.

## Switches learn from source addresses

A switch (bridge) forwards frames between ports. It builds its forwarding table by reading the *source* address of every frame and recording the port it arrived on.[^book-bridge] If the destination is unknown it forwards the frame out of the other eligible ports in the same VLAN, not literally every physical port, so the table is an optimization, not a correctness requirement. Entries time out, in case a host moves.[^book-bridge] A broadcast frame likewise goes out of the other eligible ports in its VLAN, never back out of the one it entered on.[^book-multicast]

Flooding is safe only on a loop-free topology. If the switches form a cycle, a flooded frame can circulate in both directions indefinitely; the book describes how a spanning tree algorithm lets switches run a distributed protocol that keeps a subset of links forwarding, so redundancy does not become a loop.[^book-stp] Details of the protocol are outside this lesson.

A **VLAN** tags each port or frame with an identifier and restricts forwarding, including broadcasts, to ports in the same VLAN.[^book-vlan] Two hosts in different VLANs share no broadcast domain, so ARP between them cannot succeed; traffic must pass through a router.

## Resolving the next hop

A host first consults its routing table; the most specific matching route decides whether the next hop is the destination itself (an on-link route) or a gateway. The connected prefix derived from the host's own address and mask is usually the on-link route, but a more specific or explicit route can override it, so "same prefix means same link" is only the default case. Either way, the host needs the link address of the *next hop*, never of a remote host.

For IPv4 this is the **Address Resolution Protocol (ARP)**: the host broadcasts a request carrying the IP address it wants, and the owner replies with its link-layer address. The requester caches the mapping and discards it after a timeout.[^book-arp] The request also carries the sender's addresses, so recipients can learn or refresh the sender's entry; a host that is not the target does not add a new entry.[^book-arp]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable sequence diagram of ARP for a default gateway">
  <a href="/images/notebooks/networking/arp-next-hop.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the ARP sequence at full size">
    <img src="/images/notebooks/networking/arp-next-hop.svg" width="900" height="450" loading="lazy" alt="Host A, a switch and a gateway. Host A decides the destination 198.51.100.20 is off-subnet, so it broadcasts an ARP request for the gateway 192.0.2.1. The switch floods it within the VLAN, the gateway replies by unicast, the switch forwards the reply to A, and A sends the IP packet in a frame addressed to the gateway's MAC." />
  </a>
  <figcaption>Figure 1. ARP resolves the gateway's MAC; the IP destination stays the remote address.</figcaption>
</figure>

IPv6 has no ARP. **Neighbor Discovery** uses ICMPv6 Neighbor Solicitation and Advertisement messages; the solicitation goes to a *solicited-node multicast address* derived from the target rather than to every host.[^rfc4861-sol] While resolution runs, the sender keeps a small queue of waiting packets. If no advertisement arrives after the maximum number of multicast solicitations (default 3, spaced about one second apart), resolution fails and the sender returns an "address unreachable" indication for the queued packets.[^rfc4861-fail][^rfc4861-const]

## Neighbor entries have a lifecycle

A neighbor cache entry is not just present or absent. RFC 4861 defines five states: INCOMPLETE (resolution in progress), REACHABLE (recent confirmation), STALE (not recently confirmed but still usable), DELAY, and PROBE (verifying with unicast probes).[^rfc4861-states] Linux exposes a similar set through `ip neigh`, plus FAILED, PERMANENT and NOARP.[^ip-neigh] A STALE entry is still used; it is checked when traffic needs it, which avoids needless probes for idle neighbors.

Plain ARP, as specified in RFC 826, has no authentication of replies.[^rfc826] This is author analysis from that absence, not an RFC statement: any host on the link can answer, so a private LAN or a private address is not proof of identity, and two hosts claiming one IP produce a flapping entry.

## Failure trace: the gateway looks up but does not answer

A server in a new subnet can connect to hosts on its own subnet but not beyond it. Check your own host's neighbor table; these are read-only commands and send no capture:

```text
# Linux
ip route get 198.51.100.20     # which next hop and interface?
ip neigh show                  # does the gateway entry say FAILED or INCOMPLETE?
# macOS
route -n get 198.51.100.20
arp -an
```

| Neighbor entry for the gateway | Likely meaning | Next question |
| --- | --- | --- |
| REACHABLE or STALE with a MAC | Resolution worked | Is the gateway forwarding? See [routing](/networking/#packet-path) |
| INCOMPLETE, later FAILED | Nobody on this link answered | Wrong VLAN, wrong prefix, gateway down, or filtered ARP |
| MAC differs from the gateway's real one | Stale mapping, duplicate IP or spoofing | Compare against the switch or router record |
| No entry, packets leave via another interface | Routing chose a different link | Check the route lookup first |

Note the clue in the first column: resolution for one next hop can fail while the same machine talks to its other neighbors, because each next hop has its own entry.

<details class="knowledge-check">
<summary>Host A (192.0.2.10/24) pings 198.51.100.20 through gateway 192.0.2.1. Whose MAC does A ARP for, and whose MAC is in the frame's destination field?</summary>

A resolves the gateway's address, 192.0.2.1, and puts the gateway's MAC in the frame's destination field. The remote host's IP address stays in the IP header. A never learns the remote host's MAC.

</details>

**Takeaway:** the link layer moves a frame one hop at a time, and ARP or neighbor discovery maps only the next hop's IP address to a MAC address. When a subnet cannot reach its gateway, inspect the neighbor table state before blaming the remote service.

## References

[^book-bridge]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§3.2.1 Learning Bridges](https://book.systemsapproach.org/internetworking/ethernet.html), read 2026-10-23. Project reports CC BY 4.0. Source-address learning, unknown-destination flooding, entry timeouts; the table is an optimization.
[^book-stp]: Peterson and Davie, [§3.2.3 Spanning Tree Algorithm](https://book.systemsapproach.org/internetworking/ethernet.html#spanning-tree-algorithm). Loops make naive flooding forward frames forever; switches run a distributed algorithm to avoid it.
[^book-multicast]: Peterson and Davie, [§3.2.4 Broadcast and Multicast](https://book.systemsapproach.org/internetworking/ethernet.html). Broadcast frames are forwarded on the other ports, within the limits of VLANs and loop prevention.
[^book-vlan]: Peterson and Davie, [§3.2.5 Virtual LANs (VLANs)](https://book.systemsapproach.org/internetworking/ethernet.html). VLAN identifiers restrict forwarding, including broadcast.
[^book-arp]: Peterson and Davie, [§3.3.6 Address Translation (ARP)](https://book.systemsapproach.org/internetworking/basic-ip.html). Broadcast query, cache with timeout, sender information refreshes or adds entries only as described.
[^rfc826]: [RFC 826, An Ethernet Address Resolution Protocol](https://www.rfc-editor.org/rfc/rfc826). The lesson's "no authentication" remark is the author's reading of the specification, which defines no authentication mechanism.
[^rfc4861-sol]: [RFC 4861, Neighbor Discovery for IP version 6](https://www.rfc-editor.org/rfc/rfc4861), §7.2 Address Resolution and the solicited-node multicast address.
[^rfc4861-fail]: RFC 4861, §7.2.2 Sending Neighbor Solicitations: queue for waiting packets, retransmission every RetransTimer, and failure after MAX_MULTICAST_SOLICIT with ICMP address-unreachable for queued packets.
[^rfc4861-const]: RFC 4861, §10 Protocol Constants: MAX_MULTICAST_SOLICIT 3 transmissions, RETRANS_TIMER 1,000 ms. Implementations and administrators can change defaults.
[^rfc4861-states]: RFC 4861, §7.3.2 Neighbor Cache Entry States.
[^ip-neigh]: iproute2 manual as hosted by man7.org, [ip-neighbour(8)](https://man7.org/linux/man-pages/man8/ip-neighbour.8.html): state list `permanent`, `noarp`, `stale`, `reachable`, `none`, `incomplete`, `delay`, `probe`, `failed`.
