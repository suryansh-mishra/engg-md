---
title: "CIDR"
description: "Prefix notation for a block of IP addresses, and how to read its range."
---

CIDR, Classless Inter-Domain Routing, writes a block of addresses as an address plus a prefix length: the first N bits are the network part and the remaining bits vary inside the block.[^rfc4632] So 10.1.4.0/22 fixes 22 bits and leaves 10 free, which is 2^10 = 1,024 addresses, from 10.1.4.0 through 10.1.7.255. Likewise 172.16.0.0/12 covers 172.16.0.0 through 172.31.255.255. A larger prefix number means a smaller block. Routers choose among overlapping routes by longest-match: the most specific prefix wins.[^rfc4632] CIDR is a notation for ranges, not a security rule or a network device. The common pitfall is arithmetic: a block must start on a boundary its size allows, so 10.1.5.0/22 is not a valid block start, and the first and last addresses of a subnet are often reserved by a platform even though the notation counts them. Check what your cloud provider reserves before sizing a subnet. See [Packet path](/networking/#packet-path); [private ranges](/notebook/private-ip/) are written in CIDR.

[^rfc4632]: V. Fuller and T. Li, [RFC 4632, "Classless Inter-domain Routing (CIDR)"](https://www.rfc-editor.org/rfc/rfc4632.html), §3.1 (prefix notation) and its description of longest-match forwarding.
