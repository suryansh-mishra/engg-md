---
title: "Private IP addresses"
description: "Address ranges reserved for use inside a network, and why they are not a security boundary."
---

A private IP address is one from a block reserved for use inside an organization's own network, so many networks can reuse the same numbers. For IPv4, RFC 1918 reserves 10.0.0.0/8, 172.16.0.0/12, and 192.168.0.0/16; the IPv6 counterpart is unique local addresses in fc00::/7, where in practice the locally assigned part is fd00::/8.[^rfc1918] [^rfc4193] These addresses are not expected to be routed across the public Internet, so a host that has only one needs [NAT](/notebook/nat/) or a proxy to reach outside. A private address is an addressing convention, not authentication. Being "on a private IP" proves nothing about who is calling, and any host that shares the network, or any peer reached through a VPN or peering link, can use it. The common pitfall is trusting a request because its source address looks internal; authenticate the caller and authorize the action instead. Overlapping private ranges also bite when two networks must later be connected. See [Packet path](/networking/#packet-path).

[^rfc1918]: Y. Rekhter et al., [RFC 1918, "Address Allocation for Private Internets"](https://www.rfc-editor.org/rfc/rfc1918.html), §3 (the three reserved blocks).
[^rfc4193]: R. Hinden and B. Haberman, [RFC 4193, "Unique Local IPv6 Unicast Addresses"](https://www.rfc-editor.org/rfc/rfc4193.html), §1 and §3.1 (FC00::/7, L bit): not expected to be routable on the global Internet.
