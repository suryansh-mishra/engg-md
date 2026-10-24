---
title: "IP addresses, CIDR, and private networks"
subtitle: "Prefixes, overlapping blocks, and why a private address is not a trust boundary."
description: "Read a CIDR prefix, spot overlapping address plans before they break routing, and tell RFC 1918, carrier-grade NAT and IPv6 unique local ranges apart."
readingTime: "9 min"
---

An IP address names an interface and says where it sits in the network. The prefix length, the `/26` in `192.0.2.130/26`, tells a router or host how much of the address names the *network* and how much names the host on it. Most address-plan mistakes are a misread prefix or two plans that quietly share space.

## Network part, host part, prefix

IP addresses have a network part and a host part, and because a router may have an interface on several networks, addresses belong to interfaces, not hosts.[^book-global] The original class A, B and C boundaries were too rigid. **Classless Inter-Domain Routing (CIDR)** lets a prefix be any length, written `/X` after the address, so a block can be sized to need, and a provider can announce one aggregate route for many customers.[^book-cidr] Routers match the destination against every prefix and use the **longest match**; 171.69.10 beats 171.69 for 171.69.10.5.[^book-cidr]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of a CIDR prefix split and two overlapping blocks">
  <a href="/images/notebooks/networking/cidr-prefix-and-overlap.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the CIDR diagram at full size">
    <img src="/images/notebooks/networking/cidr-prefix-and-overlap.svg" width="900" height="470" loading="lazy" alt="Top: the 32 bits of 192.0.2.130 with the split after bit 26, giving network 192.0.2.128, broadcast 192.0.2.191 and hosts .129 to .190. Bottom: the block 10.0.128.0/17 drawn inside 10.0.0.0/16. Nesting like this is normal and longest match picks the more specific block; ambiguity needs the same address in two sites." />
  </a>
  <figcaption>Figure 1. A prefix length is a split point; two blocks overlap when their ranges intersect.</figcaption>
</figure>

For a `/26`, 26 bits are fixed and 6 bits vary, so the block holds 2<sup>6</sup> = 64 addresses. On an ordinary IPv4 subnet the first (network) and last (broadcast) addresses are not assigned to hosts, leaving 62. Special cases exist, such as `/31` point-to-point links[^rfc3021] and `/32` host routes, so treat "minus two" as the usual LAN rule, not a law.

## Which ranges are private

| Range | Defined by | What it is |
| --- | --- | --- |
| `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16` | RFC 1918 | Private IPv4. Not coordinated with a registry; reusable by many networks[^rfc1918] |
| `100.64.0.0/10` | RFC 6598 | Shared address space for carrier-grade NAT. **Not** RFC 1918 space; distinct and usable only in service-provider or translating equipment[^rfc6598] |
| `fc00::/7` (in practice `fd00::/8`) | RFC 4193 | IPv6 unique local addresses with a pseudo-random 40-bit global ID. Collisions are unlikely but not impossible, so still check when merging sites; routable within a site and between cooperating sites[^rfc4193] |
| `192.0.2.0/24`, `198.51.100.0/24`, `203.0.113.0/24`, `2001:db8::/32` | RFC 5737, RFC 3849 | Documentation examples only[^rfc5737] |

`172.16.0.0/12` ends at `172.31.255.255`; `172.32.0.1` is outside it. RFC 1918 says private addresses have no global meaning, that routing information about them should not cross inter-enterprise links, and that providers should filter it.[^rfc1918] That makes them *scoped*, not *secure*: any machine that can reach that network, through a VPN, a peering link, a compromised host or a misconfigured router, can send to a private address. A private address is not authentication and not a firewall rule; NAT also does not turn it into one, as [the routing lesson](/networking/#packet-path) explains.

## Overlap: sometimes normal, sometimes ambiguous

Overlap alone is not an error. A routing table routinely holds a `/16` and a more specific `/17` inside it, and aggregation depends on exactly that; longest match picks the `/17` for its addresses. The trouble is a different case: networks that were assigned independently, then must be interconnected, may contain *duplicate destination addresses*: the same `10.0.5.9` exists in both. Longest match can choose a more specific route, but it cannot tell which of two sites an address means when both claim it. This is an expected cost of private space: RFC 1918 notes that moving a host between private and public space means renumbering, and merging networks can bring conflicts.[^rfc1918] The companion script uses Python's `ipaddress` module and opens no sockets. It lists intersecting blocks so you can decide which kind of overlap each one is. It was run locally with Python 3.14:

```text
$ python3 cidr_check.py
10.20.30.40          RFC 1918 private
172.31.255.1         RFC 1918 private
172.32.0.1           none of the special blocks listed here
100.64.1.1           RFC 6598 shared (carrier-grade NAT)
192.168.1.9          RFC 1918 private
fd12:3456:789a::1    RFC 4193 unique local (IPv6)
2001:db8::1          none of the special blocks listed here

overlap: 10.0.0.0/16 and 10.0.128.0/17
overlap: 172.16.0.0/12 and 172.20.0.0/16

192.0.2.130/26 -> network 192.0.2.128, broadcast 192.0.2.191, usable 62
```

[Download cidr_check.py](/examples/networking/cidr_check.py). Run a check like it over every VPC, VPN, office and cluster range *before* connecting them, then review each hit: a nested block you route deliberately is fine, two sites using the same addresses is not.

## Failure trace: the VPN that reaches the wrong network

A laptop at home uses `192.168.1.0/24` for its LAN. A VPN then offers a route to the office's `192.168.1.0/24`, which also holds the file server at `192.168.1.20`.

| Step | What the host sees | Result |
| --- | --- | --- |
| 1 | Destination `192.168.1.20` matches the on-link home route and the VPN route, both `/24` | Equal prefix lengths; longest match cannot choose |
| 2 | Operating system policy decides: interface metric, route order or VPN-client settings (platform dependent) | Either route can win; the home interface often does, but a VPN may be given priority |
| 3 | If the home route wins, the host ARPs on the home LAN for `192.168.1.20`. If the VPN route wins, the packet goes to the office and home devices become unreachable | No answer, the wrong device, or the other site |
| 4 | User sees a timeout or the wrong service | One of the two sites is silently unreachable by that address |

A longer prefix, such as a `/32` host route or two `/25`s, can steer particular destinations, and policy routing or separate routing tables can too. None of these makes two different machines with the same address both reachable by that address. The durable fixes are to renumber one side, translate addresses at the boundary, or choose non-overlapping plans up front. On your own machine, `ip route` (Linux) or `netstat -rn` (macOS) shows the competing routes.

<details class="knowledge-check">
<summary>A team picks 172.32.4.0/24 for an internal network, believing it is within RFC 1918. What goes wrong?</summary>

`172.32.0.0` lies outside `172.16.0.0/12`, which ends at `172.31.255.255`. The address is ordinary public space owned by someone else, so internal traffic to it can reach or be filtered as a real Internet destination, and external hosts using it cannot be reached.

</details>

**Takeaway:** a prefix divides network from host, and longest match chooses among nested routes. That cannot separate two sites that use the *same* addresses, so check independently assigned ranges before interconnecting them. RFC 1918, 100.64.0.0/10 and `fc00::/7` are different ranges with different rules, and none is an authentication boundary.

## References

[^book-global]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§3.3.3 Global Addresses](https://book.systemsapproach.org/internetworking/basic-ip.html), read 2026-10-23. Project reports CC BY 4.0. Network/host parts and interface addressing.
[^book-cidr]: Peterson and Davie, [§3.3.5 Subnetting and Classless Addressing, "Classless Addressing" and "IP Forwarding Revisited"](https://book.systemsapproach.org/internetworking/basic-ip.html). CIDR prefixes of any length, aggregation, `/X` notation, and longest match.
[^rfc1918]: [RFC 1918, Address Allocation for Private Internets](https://www.rfc-editor.org/rfc/rfc1918), §3 Private Address Space (the three blocks, no registry coordination, no global meaning, filtering) and §4.
[^rfc6598]: [RFC 6598, IANA-Reserved IPv4 Prefix for Shared Address Space](https://www.rfc-editor.org/rfc/rfc6598): 100.64.0.0/10 is similar to but distinct from RFC 1918 space, with usage limits.
[^rfc4193]: [RFC 4193, Unique Local IPv6 Unicast Addresses](https://www.rfc-editor.org/rfc/rfc4193), §3: FC00::/7, L bit, 40-bit pseudo-random Global ID. The RFC lists the prefix as having a "high probability of uniqueness" (§3.2.3 gives collision probabilities), not a registry guarantee; routability is limited to a site and any explicit routing agreements.
[^rfc5737]: [RFC 5737, IPv4 Address Blocks Reserved for Documentation](https://www.rfc-editor.org/rfc/rfc5737) and [RFC 3849, IPv6 Address Prefix Reserved for Documentation](https://www.rfc-editor.org/rfc/rfc3849). Public example endpoints in this lesson use these ranges; the private-range examples (10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16, `fd12:3456:789a::/48`) are deliberate RFC 1918 and RFC 4193 illustrations.
[^rfc3021]: [RFC 3021, Using 31-Bit Prefixes on IPv4 Point-to-Point Links](https://www.rfc-editor.org/rfc/rfc3021).
