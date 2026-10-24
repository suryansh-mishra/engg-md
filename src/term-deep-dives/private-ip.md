---
title: "Private IP addresses"
description: "What 'private' means in a classifier and in a routing table, and why an internal-looking source is not an identity."
readingTime: "8 min"
---

The definition says private ranges are reusable and are not a security boundary. Two questions turn that into practice: how a program should decide that an address is "private," and what happens when two networks that both reused 10.0.0.0/16 have to talk. The first has no single answer, and the second has two very different ones.

## How it works: a reserved block, reused without coordination

RFC 1918 sets aside three IPv4 blocks, 10.0.0.0/8, 172.16.0.0/12 and 192.168.0.0/16, that anyone may use without asking a registry. The price is stated in the same text: such addresses are unique only within an enterprise or a set of cooperating enterprises.[^deep-private-ip-1918] IPv6 has a parallel mechanism, unique local addresses in fc00::/7. The method defined today is fd00::/8: the L bit is 1, meaning locally assigned, and the 40-bit Global ID is pseudo-random so that collisions are unlikely. The other half, fc00::/8 with L=0, is reserved for a method that may be defined in the future, so choosing addresses there by hand is not the specified practice. The lab's membership test uses the whole fc00::/7 block, which is broader than the fd00::/8 range you would actually generate from. Routing protocols at a site boundary should ignore them by default, though an operator may deliberately configure routes for them.[^deep-private-ip-4193]

So "private" can mean three different things in code:

| Question | Test | Surprises |
| --- | --- | --- |
| In the address blocks RFC 1918 or RFC 4193 reserve? | Membership in those blocks | 100.64.0.1 is not in them |
| In any special-purpose range, "not globally reachable"? | `ipaddress` `is_private` | Includes loopback, link-local, documentation ranges |
| Reachable from the Internet? | Neither; ask the routes and firewall | A private address behind NAT can still be reached through a mapping |

Python's `is_private` follows the IANA special-purpose registries, so it is broader than RFC 1918. It also makes a documented exception: the shared address space 100.64.0.0/10 of RFC 6598 is reported as *not* private.[^deep-private-ip-python][^deep-private-ip-6598] Pick the test that matches your policy, write the blocks down explicitly when the policy is about RFC 1918 or RFC 4193, and do not let a library upgrade silently change who is trusted.

<figure class="lesson-figure">
  <a href="/images/terms/private-ip.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/private-ip.svg" width="960" height="440" loading="lazy" alt="Left: a table of five addresses with two tests each. 10.2.3.4 is yes and yes; 100.64.0.1 is no and no; 127.0.0.1 and 192.0.2.7 are no for RFC 1918 or 4193 membership but yes for is_private; 8.8.8.8 is no and no. Right: a nested overlap of 10.0.0.0/16 and 10.0.4.0/22 routes deterministically because the longer prefix wins, though local hosts in the /22 are shadowed, while two identical 10.0.0.0/16 ranges make the destination 10.0.9.9 a tie and ambiguous." /></a>
  <figcaption>Two tests for "private" disagree on loopback and documentation addresses. A nested reused range routes deterministically by longest prefix, but the longer route shadows the local hosts it covers. Identical ranges are ambiguous.</figcaption>
</figure>

## Read the code: classify, then overlap, then trust

[private-ip.py](/examples/terms/private-ip.py) is pure computation with Python's `ipaddress` module, with no sockets. Run `python3 private-ip.py` (Python 3.9 or later). Part 1 compares explicit block membership with `is_private` for 13 addresses:

```python
RFC1918 = [ipaddress.ip_network(n) for n in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")]
RFC4193 = [ipaddress.ip_network("fc00::/7")]

def in_reserved_blocks(addr):
    blocks = RFC1918 if addr.version == 4 else RFC4193
    return any(addr in block for block in blocks)
```

On macOS (Darwin arm64, Python 3.14.5) it exited 0 and printed, abridged:

```text
  address             RFC1918/4193  is_private  
  10.2.3.4            True          True        
  172.32.0.1          False         False       
  100.64.0.1          False         False       
  127.0.0.1           False         True        
  169.254.10.1        False         True        
  192.0.2.7           False         True        
  fd12:3456:789a::1   True          True        
  fe80::1             False         True        
2. The same private range on two sides
  nested ranges: 10.0.9.9 -> [('10.0.0.0/16', 'local VPC')]
  nested ranges: 10.0.4.9 -> [('10.0.4.0/22', 'VPN to office')]
  identical ranges: 10.0.9.9 -> [('10.0.0.0/16', 'local VPC'), ('10.0.0.0/16', 'peered site')]
  the /22 route shadows 1024 addresses of the local /16: packets for them follow the VPN route
3. 'Allow if the source is private' trusts the number, not the sender
  a partner reached over a peering link           10.77.1.5      -> ALLOWED
  a process on this same machine                  127.0.0.1      -> ALLOWED
  an unrelated Internet client                    8.8.8.8        -> denied
OK
```

The full run prints all 13 addresses and six senders. `172.32.0.1` shows that the block 172.16.0.0/12 ends at 172.31.255.255, so one number past it is public. The `127.0.0.1`, `169.254.10.1` and `192.0.2.7` rows are the gap between the two tests. In part 2, a more specific route, here a `/22` that is nested inside the `/16`, resolves by longest-prefix match, so the forwarding decision is deterministic. It is not full reachability: the `/22` shadows the 1,024 local addresses it covers, so a local host with one of those addresses cannot be reached while the route exists, and you cannot reach both copies. Some real cloud peering services reject overlap outright: AWS VPC peering requires that the accepter VPC "cannot have a CIDR block that overlaps with the CIDR block of the requester VPC."[^deep-private-ip-aws] Identical ranges tie, and no rule inside the router can say which host was meant. Part 3 is the trust error: a "private source" check admitted a peer, a VPN user, the local machine and a link-local neighbour, and denied only the one sender that was never inside.

## Failure case: ambiguity discovered at merge time

Reuse costs nothing until two networks connect. RFC 1918 lists renumbering when networks merge and operating with ambiguous addresses among the disadvantages of private space.[^deep-private-ip-1918] A peering, VPN or acquisition where both sides use 10.0.0.0/16 produces the "identical" case. Nested ranges are the milder version: routing is deterministic, but the carve-out hides the shadowed local addresses. Identical ranges leave two choices that cost real effort, renumbering one side or translating between them (see [NAT](/notebook/nat/)). A translated design also has to rewrite or avoid addresses embedded in application data.

A related mistake: treating the private source address as a credential. Any host able to send a packet that arrives with that address can pass such a check, including one reached through the VPN, and the address itself can be forged on a network without filtering. Authenticate the caller (see [authentication and authorization](/system/learn/authentication-and-authorization/)) and use the address only as one input.

## Related mechanisms

[IP addresses, CIDR and private networks](/networking/ip-addresses-cidr-and-private-networks/) is the full lesson on address arithmetic and special ranges. [CIDR](/notebook/cidr/) is the notation used above and the longest-prefix rule that made the nested case work, [routing, NAT and firewalls](/networking/routing-nat-and-firewalls/) covers the translate-between-sites option, and [route_lookup.py](/examples/networking/route_lookup.py) and [cidr_check.py](/examples/networking/cidr_check.py) are further experiments on the same arithmetic.

<details class="knowledge-check">
<summary>A firewall rule says "allow if source is in 10.0.0.0/8." Name two ways an address in that range can reach the service without being one of your own servers.</summary>

A peered or VPN-connected network may route the range to you, because its operator also assigned from 10.0.0.0/8, and an attacker or compromised host that is on any connected network can send from it. Packets with a forged source can also pass wherever the network does not filter them. Reachability from inside the range is the only thing the rule checks, so identity needs a separate step such as mutual authentication.

</details>

## Takeaway

"Private" is a convention about reuse, with at least two plausible definitions in code. Classify with explicit blocks when the policy needs them, expect nested ranges to route deterministically while shadowing the covered addresses, expect identical ranges to be ambiguous, and never treat an internal-looking source as proof of who sent the packet.

## References

[^deep-private-ip-1918]: IETF, [RFC 1918](https://www.rfc-editor.org/rfc/rfc1918), §3 "Private Address Space" (the three blocks; addresses are unique only within an enterprise or a set of cooperating enterprises) and §4 "Advantages and Disadvantages of Using Private Address Space" (renumbering on merge, ambiguous addressing).
[^deep-private-ip-4193]: IETF, [RFC 4193](https://www.rfc-editor.org/rfc/rfc4193), §3.1 (FC00::/7 prefix; the L bit: 1 means locally assigned, 0 "may be defined in the future"; 40-bit Global ID) and §3.2.1 (locally assigned Global IDs are pseudo-random) and §4.1 "Routing": exterior routing protocols ignore FC00::/7 by default, and operators may configure more specific prefixes.
[^deep-private-ip-python]: Python documentation, [`ipaddress`](https://docs.python.org/3/library/ipaddress.html#ipaddress.IPv4Address.is_private), `is_private`: true when the address is allocated for private networks per the IANA special-purpose registries, with the documented exception of the shared address space 100.64.0.0/10. The program asserts only the stable cases it lists, since the registries and the property can change.
[^deep-private-ip-6598]: IETF, [RFC 6598](https://www.rfc-editor.org/rfc/rfc6598), "IANA-Reserved IPv4 Prefix for Shared Address Space": 100.64.0.0/10 is reserved for carrier-grade NAT deployments and is distinct from RFC 1918 space.
[^deep-private-ip-aws]: AWS documentation, [How VPC peering connections work](https://docs.aws.amazon.com/vpc/latest/peering/vpc-peering-basics.html), step 1 of the peering lifecycle. Other providers and other AWS connectivity options were not checked.
