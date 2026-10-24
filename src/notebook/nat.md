---
title: "NAT"
description: "Address rewriting at a network boundary, and why it is not a firewall."
---

NAT, Network Address Translation, is a device rewriting the addresses, and usually the ports, in packets that cross a network boundary. The common form, NAPT, lets many hosts with [private addresses](/notebook/private-ip/) share one public address by keeping translation mappings between internal and external address-and-port pairs.[^rfc2663] A mapping need not be unique per flow: with endpoint-independent mapping, the same internal address and port keeps one external port whatever the destination, while other NATs choose per destination.[^rfc4787] Replies that match a mapping are translated back; mappings are soft state that expires when idle, with UDP and TCP timeout requirements of their own, so long-lived idle connections can silently stop working unless they send keepalives.[^rfc4787] [^rfc5382] NAT is not a firewall. Unsolicited inbound traffic is often dropped only because no mapping exists, which is a side effect; IETF guidance says IPv4 NAT is not a security mechanism and that a stateful filter is what actually gives protection.[^rfc4864] The pitfall is treating translation as policy, or forgetting that many clients appear behind one source address, which matters for rate limits and allowlists. See [Packet path](/networking/#packet-path).

[^rfc2663]: P. Srisuresh and M. Holdrege, [RFC 2663, "IP Network Address Translator (NAT) Terminology and Considerations"](https://www.rfc-editor.org/rfc/rfc2663.html), §4.1.2 (NAPT).
[^rfc4787]: F. Audet and C. Jennings, [RFC 4787, "NAT Behavioral Requirements for Unicast UDP"](https://www.rfc-editor.org/rfc/rfc4787.html), §4.1 (endpoint-independent mapping, REQ-1) and §4.3 (UDP mapping timers, REQ-5); UDP only.
[^rfc5382]: S. Guha (ed.) et al., [RFC 5382, "NAT Behavioral Requirements for TCP"](https://www.rfc-editor.org/rfc/rfc5382.html), REQ-5: established-connection idle timeout not under 2 hours 4 minutes, transitory not under 4 minutes.
[^rfc4864]: G. Van de Velde et al., [RFC 4864, "Local Network Protection for IPv6"](https://www.rfc-editor.org/rfc/rfc4864.html), §2.2 (perceived security of NAT).
