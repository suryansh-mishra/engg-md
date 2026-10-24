---
title: "Routing, NAT, and firewalls"
subtitle: "Three different jobs that often share one box: choose a path, rewrite addresses, and decide what is allowed."
description: "Separate forwarding, NAT and firewall rules: how longest-prefix match picks a route, how NAT mappings are created and expire, and why translation is not a security policy."
readingTime: "10 min"
---

When a connection fails at a gateway, three independent mechanisms could be responsible: a **routing** decision, an **address translation** entry, or a **filter** rule. They are frequently implemented in the same appliance or kernel, which is why they get confused.[^book-fw-nat]

## Forwarding and routing

**Forwarding** moves one packet from an input to the correct output. **Routing** builds the tables that forwarding consults.[^book-forward] Each router (and each host) looks up the destination address, takes the longest matching prefix, and sends the packet to that entry's next hop; the table also contains a default route for everything else.[^book-cidr-match] If two matching routes have equal prefix lengths, the longest-match rule does not choose between them; a metric or other implementation-specific rule must.

Routers learn routes in two ways. Inside one administrative domain, protocols such as distance-vector (RIP) and link-state (OSPF) compute paths by link metric.[^book-routing] Between **autonomous systems**, BGP exchanges *reachability* and is shaped by each operator's policy; metrics from different networks are not comparable, so BGP looks for a loop-free, policy-compliant path, not the best one.[^book-bgp]

On your own Linux host, `ip route get ADDRESS` shows the route, source address and interface chosen for one destination without sending traffic.

## NAT is a translation table

**Network Address Translation (NAT)** rewrites addresses and, usually, ports in the headers of packets crossing a boundary. For a typical source NAT, the first outbound packet creates a mapping from the inside address and port to an outside address and port; replies are matched against that mapping and rewritten back.[^rfc3022]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of a gateway with route lookup, NAT table and filter policy">
  <a href="/images/notebooks/networking/route-nat-filter.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the gateway diagram at full size">
    <img src="/images/notebooks/networking/route-nat-filter.svg" width="900" height="470" loading="lazy" alt="An inside host 10.0.0.5 and a server 198.51.100.20 on either side of a gateway box that holds three separate functions: route lookup, NAT translation table, and filter policy. Four packets show 10.0.0.5:51000 becoming 203.0.113.7:62001 outbound and the reverse for the reply." />
  </a>
  <figcaption>Figure 1. One gateway, three jobs; translation is its own table.</figcaption>
</figure>

A mapping is state, and state expires. RFC 4787 says a NAT's UDP mapping timer must not expire in under two minutes unless a specific exception applies.[^rfc4787-timer] Linux's netfilter connection tracker, which implements both stateful filtering and NAT on that platform, has its own timeouts; its documented default for an established TCP connection is five days, though kernels, distributions and appliances differ.[^conntrack] Consumer and cloud NATs choose their own idle timeouts, so an application that stays silent longer than the mapping lifetime can find its connection dead without any packet saying so. Send application keepalives when a path crosses a NAT of unknown lifetime.

NAT also has *behaviors*: whether the same inside endpoint gets the same outside port for every destination (mapping), and which outside senders may use an open mapping (filtering). RFC 4787 requires endpoint-independent mapping (REQ-1) and recommends endpoint-independent filtering when application transparency matters most, or address-dependent filtering when stricter filtering matters more (REQ-8).[^rfc4787-filter] Two NAT products can therefore behave differently under the same name.

## NAT is not a firewall, and a firewall is not authentication

A **firewall** decides which packets may pass. A *stateless* filter judges each packet alone. A *stateful* one remembers connections, so it can allow a server's reply to a client-chosen port while refusing an unsolicited packet to the same port.[^book-fw] The book notes that NAT and firewall functions are logically separate even though they often live in one device.[^book-fw-nat]

The perceived protection of NAT comes from the lack of pre-established mappings; RFC 4864 says that level of protection is also available from a basic firewall, and that translating address bits does not provide security in itself.[^rfc4864] A static port forward to a host, a mapping opened by malware running inside, or any other path around the box defeats it. The book's firewall design advice is the opposite of "private by accident": discard everything not explicitly allowed, and remember that firewall security assumes the firewall is the only way in.[^book-fw] Neither a private address nor a NAT replaces authentication and authorization at the service.

## Companion model

`route_lookup.py` models the lookup and the mapping table above. It is a teaching model with no sockets, run locally with Python 3.14:

```text
$ python3 route_lookup.py
10.0.0.9        10.0.0.0/24 -> eth0 (connected)
198.51.100.20   198.51.100.0/24 -> via 192.0.2.1 on eth1
198.51.100.200  198.51.100.128/25 -> via 192.0.2.77 on eth1
203.0.113.5     0.0.0.0/0 -> via 192.0.2.1 on eth1 (default)

outbound   ('203.0.113.7', 62001)
reply      ('10.0.0.5', 51000)
unsolicited None
reply after idle timeout None
```

[Download route_lookup.py](/examples/networking/route_lookup.py).

## Failure trace: which mechanism failed?

| Symptom at the client | Mechanism to suspect | Evidence on a host you control |
| --- | --- | --- |
| "Network unreachable" immediately | No matching route on the sender | `ip route get ADDRESS` |
| Connect hangs, then times out | Silent drop: routing black hole or a deny rule that drops | Rule counters on the gateway; compare a second path |
| Connection refused | Packet reached a host with no listener, or a rule that rejects | Server `ss -ltn`; rule action |
| Worked, then idle connection dies and the next write fails | Idle NAT or firewall state expired | Keepalive interval versus the mapping timeout |
| Works one way only | Asymmetric routing meets a stateful filter | Compare forward and return routes |

A timeout is the weakest evidence: the same silence fits a missing route, a dropping rule and a dead host.

<details class="knowledge-check">
<summary>An SSH session through a NAT freezes after a lunch break, but a new session works. What changed, and what is the lasting fix?</summary>

The idle mapping or connection-tracking entry expired, so replies for the old connection no longer matched anything, and the client's packets were dropped or reset. A new session creates a fresh mapping. Fix it with periodic keepalives shorter than the shortest idle timeout on the path, or reconnect logic that treats this as an expected failure.

</details>

**Takeaway:** routing chooses a path, NAT keeps an expiring translation table, and a firewall applies policy; one box may do all three, but each fails differently. NAT does not prove who a client is.

## References

[^book-fw-nat]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§8.5.6 Firewalls](https://book.systemsapproach.org/security/systems.html), read 2026-10-23. Project reports CC BY 4.0. NAT and firewall functionality often share a device but are logically separate.
[^book-fw]: Peterson and Davie, §8.5.6 Firewalls (and "Strengths and Weaknesses of Firewalls"): 4-tuple filtering, the discard-unless-allowed design principle, stateless versus stateful, and dependence on being the only connectivity to the site.
[^book-forward]: Peterson and Davie, [§3.3.4 Datagram Forwarding in IP](https://book.systemsapproach.org/internetworking/basic-ip.html): forwarding versus routing.
[^book-cidr-match]: Peterson and Davie, [§3.3.5, "IP Forwarding Revisited"](https://book.systemsapproach.org/internetworking/basic-ip.html): longest-match rule.
[^book-routing]: Peterson and Davie, [§3.4 Routing, §3.4.2 Distance-Vector (RIP) and §3.4.3 Link State (OSPF)](https://book.systemsapproach.org/internetworking/routing.html); headings and introductions read, not the full algorithm derivations.
[^book-bgp]: Peterson and Davie, [§4.1.2 Interdomain Routing (BGP), "Challenges in Interdomain Routing"](https://book.systemsapproach.org/scaling/global.html): autonomous systems, policy, reachability only, and loop-free policy-compliant paths.
[^rfc3022]: [RFC 3022, Traditional IP Network Address Translator (Traditional NAT)](https://www.rfc-editor.org/rfc/rfc3022): sessions are originated from the private side and create the translation state; read selectively. Behavioral requirements are in [RFC 4787](https://www.rfc-editor.org/rfc/rfc4787).
[^rfc4787-timer]: [RFC 4787, NAT Behavioral Requirements for Unicast UDP](https://www.rfc-editor.org/rfc/rfc4787), REQ-5 on UDP mapping timers.
[^rfc4787-filter]: RFC 4787, REQ-1 (endpoint-independent mapping, a MUST for UDP NATs) and REQ-8 (filtering behavior).
[^conntrack]: Linux kernel documentation, [Netfilter Conntrack Sysctls](https://docs.kernel.org/networking/nf_conntrack-sysctl.html) (page version 7.3.0): `nf_conntrack_tcp_timeout_established` default 432000 seconds (5 days). Defaults vary by version and distribution.
[^rfc4864]: [RFC 4864, Local Network Protection for IPv6](https://www.rfc-editor.org/rfc/rfc4864), §2.2 "Simple Security Due to Stateful Filter Implementation": NAT's perceived security comes from the lack of pre-established mapping state, a basic firewall offers the same protection, and the act of translating address bits does not provide security in itself.
