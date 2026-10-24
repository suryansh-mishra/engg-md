---
title: "NAT"
description: "How a port-translating NAT behaves as a table with a lifetime, and why that table explains replies, hole punching, idle drops and port exhaustion."
readingTime: "8 min"
---

The definition describes address rewriting. The behaviour people debug comes from something the rewrite implies in a stateful port-translating NAT (NAPT): the device must remember each flow's translation. A stateless or fixed translation, such as a static one-to-one address mapping, can be computed from the packet alone and need not keep per-flow state.[^deep-nat-basic] The memory in a stateful NAPT is a table with entries that are created by some packets, consulted by others, aged out by a timer, and limited in size. Almost every NAT symptom (a reply that never arrives, a long-lived connection that goes dead, a peer-to-peer app that works on one network and fails on another) is a property of that table.

## How it works: outbound creates state, inbound consults it

In port-translating NAT (NAPT), many private hosts share one public address, and the device tells their flows apart by rewriting the source port as well.[^deep-nat-napt] The sequence for one flow:

1. A private host sends a packet to a server. No entry exists, so the NAT picks a free external port and records which private endpoint and which remote endpoint it belongs to.
2. The packet leaves with the public address and the chosen port as its source.
3. A reply arrives addressed to that public address and port. The NAT looks the port up, and if the entry exists and the sender is acceptable, rewrites the destination back to the private endpoint.
4. If no packet refreshes the entry for long enough, it is deleted and the port returns to the pool.

Two independent choices matter, and they are easy to conflate. **Mapping** decides when a new external port is used. With endpoint-independent mapping the same private socket keeps one external port no matter which server it contacts, while address-and-port-dependent mapping allocates a new port per destination.[^deep-nat-mapping] **Filtering** decides which senders may use an existing mapping. The standard states that the mapping choices "make no difference to the security properties of the NAT," and that security is fully determined by what is filtered.[^deep-nat-mapping] The model below uses the strictest filter (only an endpoint the host already contacted may reply).

<figure class="lesson-figure">
  <a href="/images/terms/nat.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/nat.svg" width="960" height="440" loading="lazy" alt="A laptop and a phone, both using private port 5000, send outbound packets through a NAT whose table maps external port 40000 to the laptop and 40001 to the phone, recording the remote servers contacted and a last-seen time updated only by outbound packets. Three panels show that a reply needs both a mapping and a contacted sender, that endpoint-independent mapping gives one external port for two servers while address-and-port-dependent mapping gives two so a packet from server B to the port seen by server A is dropped, and that an entry idle for 120 seconds is deleted unless a keepalive refreshes it, while a pool of three ports cannot serve a fourth socket." /></a>
  <figcaption>The NAT table is created by outbound packets, checked by inbound ones, aged by a timer and bounded by the port pool. This is a model, not a capture of any real device.</figcaption>
</figure>

## Read the code: a toy table with a fake clock

[nat.py](/examples/terms/nat.py) is a model of a NAPT, not a real device or a packet capture: it keeps the table in a dictionary, takes the time as an argument, and opens no sockets or files. Real NATs differ in mapping, filtering, timers and port choice, and that is exactly what the standards below describe. The inbound path is the core:

```python
def inbound(self, remote, external_port, now):
    self._expire(now)
    entry = self.entries.get(external_port)
    if entry is None or remote not in entry["remotes"]:
        return None  # no mapping, or a sender this host never contacted
    return entry["private"]
```

Run it with `python3 nat.py` (Python 3.9+; it printed OK and exited 0 on Python 3.14.5, macOS Darwin arm64, in repeated runs). It checks each result and exits 1 on a mismatch. Key lines of the output:

```text
  laptop 192.168.1.10:5000 -> A leaves as 203.0.113.1:           -> 40000
  phone  192.168.1.11:5000 -> A leaves as 203.0.113.1:           -> 40001
  unsolicited packet from B to :40000                            -> None
  eim   laptop:5000 -> A uses :40000; the same socket -> B uses :40000
  apdm  laptop:5000 -> A uses :40000; the same socket -> B uses :40001
  apdm: B (also contacted) sends to :40000, the port seen by A   -> None
  reply at t=119 (inside the idle timeout)                       -> ('192.168.1.10', 5000)
  reply at t=121 (idle for 121 s, no keepalive)                  -> None
  the same socket sends again at t=130 and now leaves as :40001 (was :40000)
  reply at t=300 with a keepalive at t=200                       -> ('192.168.1.10', 5000)
  pool of 3 ports, 4 private sockets: allocations 40001, 40002, 40000, then None
```

Read it like this. Two hosts that both use source port 5000 stay distinct because the NAT, not the hosts, makes the external port unique. A packet from an endpoint the host never contacted finds no way in. In the dependent-mapping case the address a peer learned from server A (:40000) is useless to server B, because B would need :40001, which is why hole-punching techniques want endpoint-independent mapping.[^deep-nat-req] After 120 idle seconds the entry is gone, and the next send gets a *different* external port, so a remote that remembered the old one now talks to nothing (in this model, which does not distinguish TCP from UDP). A keepalive sent every 70 seconds keeps it alive. With three ports in the pool, the fourth concurrent private socket gets nothing: this is port exhaustion, and the model's allocator hands out each external port to only one flow, so one address and protocol can support at most about 64,000 ports (the 16-bit port space minus reserved ranges). That is a bound for this allocator, not a universal cap on flows: some real NATs reuse an external port for different remote endpoints, and many apply per-destination or per-host limits.[^deep-nat-ports]

The 120-second timer and the 3-port pool are values in the model. Real ones are device settings, with floors set by standards.

## Failure case: "the connection is open, but the packets stopped"

An idle TCP connection through a NAT that reaps idle entries is the classic bug. Both endpoints still think the connection is established, since nothing told them otherwise. The server's next data packet arrives at an external port with no entry and is dropped. What happens to a later TCP packet depends on the device: the standard leaves open whether a non-SYN packet with no active mapping is silently dropped or answered with a RST,[^deep-nat-nonsyn] so many devices do not create an entry for it at all. Even if a new mapping with a different external port is created, the tuple has changed and the server sees a packet from a source it has no connection for, so a new mapping does not repair the old TCP connection. The client has to open a new one. The standard requires an established-connection idle timeout of at least 2 hours 4 minutes[^deep-nat-tcp] and a UDP mapping timer of at least 2 minutes (unless a specific well-known destination port is configured shorter),[^deep-nat-udp] but those are minimums, and deployed devices, including cloud gateways, may use other values. The usual defence is an application keepalive (or TCP keepalive set below the shortest timer on the path) that crosses the NAT in the outbound direction, because in the model, as in the recommended behaviour, outbound traffic refreshes the mapping.

A common misconception is that NAT is a firewall. The stateful drop of unsolicited packets is a side effect of having no entry. Whether it protects a host depends on the filter, and RFC 4864 notes that translating addresses is not security in itself and that attackers have long since learned to work through it.[^deep-nat-sec]

| | Private host sees | Outside sees | Table consequence |
| --- | --- | --- | --- |
| Endpoint-independent mapping | Its own address and port | One external port for all destinations | One entry per socket |
| Address-and-port-dependent mapping | Same | Different external port per destination | One entry per socket and destination; port use grows faster |
| Idle entry expired | Looks connected | Replies dropped | A UDP send may get a new mapping and port; a TCP non-SYN may be dropped or reset, and a new mapping does not revive the old connection |

## Related mechanisms

The [routing, NAT and firewalls](/networking/routing-nat-and-firewalls/) lesson places NAT in the forwarding path, and [IP addresses, CIDR and private networks](/networking/ip-addresses-cidr-and-private-networks/) covers the private ranges that NAT usually sits behind (see [private IP addresses](/notebook/private-ip/)). Because a stateful NAPT table is per-flow state, [connection limits, queues and TIME_WAIT](/networking/connection-limits-queues-and-time-wait/) shows how port space runs out in a related way on the client side.

<details class="knowledge-check">
<summary>A phone behind a NAT keeps a long-lived UDP socket open to a server. The server sends a notification 5 minutes after the phone last sent anything, and it never arrives. Give one likely cause and one fix.</summary>

The NAT mapping for that flow probably expired because the phone sent no outbound packet within the device's UDP idle timer, so the server's packet hit an external port with no entry and was dropped. The standard only guarantees a UDP timer of at least 2 minutes, so 5 minutes of silence can exceed it. The fix is for the phone to send a small keepalive outbound at an interval shorter than the shortest timer on the path, which refreshes the mapping, or to reconnect and re-register the new address when needed.

</details>

## Takeaway

A stateful NAPT is a table: outbound packets create entries, inbound packets are admitted by consulting them, and entries age out and use a limited port pool. Reason about NAT by asking what mapping, what filter, what timer and how many ports, and do not mistake the drop of unsolicited traffic for a security policy.

## References

[^deep-nat-napt]: IETF, [RFC 3022](https://www.rfc-editor.org/rfc/rfc3022#section-2.2), §2.2 "Overview of NAPT": NAPT translates the tuple of source address and port so that many private hosts can share one registered address.
[^deep-nat-basic]: IETF, [RFC 3022](https://www.rfc-editor.org/rfc/rfc3022#section-2.1), §2.1 "Overview of Basic NAT": addresses may be statically mapped to specific global addresses; NAPT (§2.2) is the variant that translates transport identifiers. The "no per-flow state needed" reading of fixed mappings is my inference from that, not RFC wording.
[^deep-nat-ports]: IETF, [RFC 4787](https://www.rfc-editor.org/rfc/rfc4787#section-4.2.1), §4.2.1 "Port Assignment Behavior": NATs differ in port preservation and range choice, and some use "port overloading" (reusing the same external port despite a collision); ports run 0 to 65535 with ranges as listed there. Per-destination limits are deployment practice that I did not source.
[^deep-nat-nonsyn]: IETF, [RFC 5382](https://www.rfc-editor.org/rfc/rfc5382), §5 "NAT Session Refresh": handling of non-SYN packets with no active mapping "is left unspecified"; the NAT may silently drop them or respond with a TCP RST.
[^deep-nat-mapping]: IETF, [RFC 4787](https://www.rfc-editor.org/rfc/rfc4787#section-4.1), §4.1 "Address and Port Mapping" defines endpoint-independent, address-dependent and address-and-port-dependent mapping, and says these choices "make no difference to the security properties of the NAT"; §5 "Filtering Behavior" defines the filtering behaviours separately.
[^deep-nat-req]: IETF, [RFC 4787](https://www.rfc-editor.org/rfc/rfc4787#section-4.1), REQ-1: "A NAT MUST have an 'Endpoint-Independent Mapping' behavior," with the justification that UNSAF (hole-punching style) methods otherwise force a relay.
[^deep-nat-udp]: IETF, [RFC 4787](https://www.rfc-editor.org/rfc/rfc4787#section-4.3), §4.3 "Mapping Refresh," REQ-5: the UDP mapping timer MUST NOT expire in less than two minutes, with a possible exception for specific destination ports in 0-1023; outbound refresh is discussed in the same section.
[^deep-nat-tcp]: IETF, [RFC 5382](https://www.rfc-editor.org/rfc/rfc5382), REQ-5: the established-connection idle-timeout MUST NOT be less than 2 hours 4 minutes, and the transitory timeout MUST NOT be less than 4 minutes.
[^deep-nat-sec]: IETF, [RFC 4864](https://www.rfc-editor.org/rfc/rfc4864#section-2.2), §2.2 "Simple Security Due to Stateful Filter Implementation": "The act of translating address bits within the header does not provide security in itself."
