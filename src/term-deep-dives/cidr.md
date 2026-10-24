---
title: "CIDR"
description: "Reading a prefix as a mask and an aligned range, checking validity, and why routing prefers the longest match."
readingTime: "8 min"
---

The definition gives the arithmetic for one block. This page turns it into the three operations a program or an engineer actually performs: compute the range, reject a block that does not start where it should, and decide which of several overlapping routes a packet uses. Each has an edge case that has caused outages.

## How it works: a mask, an aligned range, a longest match

A prefix of length *n* says the first *n* bits are the network part and the remaining 32 − *n* bits are free.[^deep-cidr-prefix] The mask is *n* ones followed by zeros, so the first address of the block is the address ANDed with the mask, and the last is the first with all host bits set. The count is 2^(32−*n*), so /22 gives 1,024 addresses and each step in the prefix halves or doubles the block.

That makes a valid block *aligned*: its first address has every host bit zero. 10.1.4.0/22 is aligned (the third octet 4 is `00000100`, and the two host bits inside it are 0). 10.1.5.0/22 is not (`00000101` has a 1 in a host bit), so it is not a block start and the block that contains it begins at 10.1.4.0.

Routing then adds one rule. Entries can overlap, and the router uses the matching entry with the longest prefix.[^deep-cidr-lpm] A /32 is a single host, a /0 matches everything and acts as the default route, and anything between lets you carve exceptions out of a larger block.

<figure class="lesson-figure">
  <a href="/images/terms/cidr.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/cidr.svg" width="960" height="440" loading="lazy" alt="The address 10.1.4.0/22 drawn as 32 bits in four octets, with the first 22 bits marked as fixed network bits and the last 10 as host bits that give 1024 addresses. Below, a check shows 10.1.5.0/22 has a 1 in the host bits so it is not a valid block start, and a route list of /0, /8, /16 and /22 entries shows that 10.1.5.9 matches all four and the /22 wins." /></a>
  <figcaption>The prefix splits fixed bits from free bits, and an address with a 1 in the free part is not a block start. Among matching routes the longest prefix wins.</figcaption>
</figure>

## Read the code: mask, range, validity, lookup in C

[cidr.c](/examples/terms/cidr.c) does only integer arithmetic on IPv4 prefixes, with no sockets or files. `inet_pton` and `inet_ntop` convert text, and every result is checked against an expected value (nonzero exit on mismatch). The mask function and the host-bit test are short:

```c
/* Shifting a 32-bit value by 32 is undefined in C, so /0 needs its own case. */
static uint32_t mask_of(int prefix) {
    return prefix == 0 ? 0u : 0xFFFFFFFFu << (32 - prefix);
}

/* ... in parse_cidr: */
*host_bits = (c->addr & ~mask_of(c->prefix)) != 0;
```

Build and run it with `cc -std=c11 -Wall -Wextra -Werror -o cidr cidr.c && ./cidr && rm cidr`. It needs a POSIX system and C compiler. On macOS (Darwin arm64) the build was clean with those flags, and two runs exited 0 with:

```text
1. Mask and range
  10.1.4.0/22      mask 255.255.252.0   10.1.4.0        - 10.1.7.255      1024 addresses
  172.16.0.0/12    mask 255.240.0.0     172.16.0.0      - 172.31.255.255  1048576 addresses
  192.168.0.0/16   mask 255.255.0.0     192.168.0.0     - 192.168.255.255 65536 addresses
  192.0.2.0/31     mask 255.255.255.254 192.0.2.0       - 192.0.2.1       2 addresses
  192.0.2.77/32    mask 255.255.255.255 192.0.2.77      - 192.0.2.77      1 addresses
  0.0.0.0/0        mask 0.0.0.0         0.0.0.0         - 255.255.255.255 4294967296 addresses
2. A block must start on a boundary its size allows
  10.1.5.0/22 has host bits set; the block containing it starts at 10.1.4.0/22
  10.0.0.0/33 and 10.0.0/24 are rejected as malformed
3. Longest-prefix match
  10.1.5.9    -> lab VLAN
  10.1.9.9    -> site 1
  10.200.0.1  -> corp core
  8.8.8.8     -> default gateway
  10.1.8.0    -> site 1
OK
```

Part 1 confirms the 1,024-address count and shows the extremes: /32 is one address, /0 is the entire space (4,294,967,296 needs 64 bits, which the program uses for the count). Part 2 is the validity check, and the program also refuses a prefix above 32 and a shortened dotted address, because `inet_pton` accepts only four full octets. In part 3, 10.1.5.9 matches all four routes and goes to the /22, while 10.1.8.0 is *just outside* the /22 (which ends at 10.1.7.255) and falls back to the /16. That one is the usual off-by-block mistake.

## Failure case: three ways the arithmetic bites

| Mistake | What happens |
| --- | --- |
| Writing a non-aligned block (10.1.5.0/22) | Some tools silently normalise it to 10.1.4.0/22, others reject it. The range you meant and the range installed differ |
| Computing the mask for /0 with `<< 32` | Undefined behaviour in C; the symptom is a wrong mask on some compilers or CPUs, which is why the program special-cases it |
| Counting a /31 or /32 like a LAN | The notation counts every address; whether the first and last are usable hosts is a separate platform rule. IPv4 /31 on point-to-point links is allowed by RFC 3021, and clouds can reserve addresses in a subnet: AWS, for example, makes the first four and the last address of each IPv4 subnet CIDR block unavailable.[^deep-cidr-31][^deep-cidr-aws] |

A shorter prefix also does not mean "more trusted." CIDR is a way to name a range. Using it in an allowlist makes the rule exactly as strong as the claim that only your hosts can source those addresses, as in [private IP addresses](/notebook/private-ip/).

## Related mechanisms

[IP addresses, CIDR and private networks](/networking/ip-addresses-cidr-and-private-networks/) is the full lesson on subnets and special ranges, and [routing, NAT and firewalls](/networking/routing-nat-and-firewalls/) follows the route choice through a forwarding path. The existing experiments [cidr_check.py](/examples/networking/cidr_check.py) and [route_lookup.py](/examples/networking/route_lookup.py) do the same arithmetic in Python for further practice.

<details class="knowledge-check">
<summary>Do 192.168.1.5/25 and 192.168.1.130/25 belong to the same block? Give the first and last address of each block.</summary>

No. A /25 has 7 host bits, so blocks are 128 addresses long. 192.168.1.5 is in 192.168.1.0/25 (192.168.1.0 to 192.168.1.127) and 192.168.1.130 is in 192.168.1.128/25 (192.168.1.128 to 192.168.1.255). In a /25 the top bit of the last octet is the 25th bit, a *network* bit, not a host bit. It is 0 for 5 and 1 for 130, which is what separates the two halves.

</details>

## Takeaway

A prefix is a mask: it gives an aligned range of 2^(32−*n*) addresses, so check that host bits are zero. Overlap is normal, and the longest matching prefix decides. Treat /0 and /32 as edge cases in code, and do not read a range as a permission.

## References

[^deep-cidr-prefix]: IETF, [RFC 4632](https://www.rfc-editor.org/rfc/rfc4632#section-3.1), §3.1 "Basic Concept and Prefix Notation": the prefix length is a decimal value from 0 to 32 giving the number of significant bits; /16 and /24 are defined by masks of that many leading ones.
[^deep-cidr-lpm]: IETF, [RFC 4632](https://www.rfc-editor.org/rfc/rfc4632#section-5.1), §5.1 "Rules for Route Advertisement," rule 1: "Forwarding in the Internet is done on a longest-match basis."
[^deep-cidr-31]: IETF, [RFC 3021](https://www.rfc-editor.org/rfc/rfc3021), "Using 31-Bit Prefixes on IPv4 Point-to-Point Links," which permits /31 on point-to-point links. Reserved addresses inside a cloud subnet are a platform rule, so check your provider's documentation.
[^deep-cidr-aws]: AWS documentation, [Subnet sizing for IPv4](https://docs.aws.amazon.com/vpc/latest/userguide/subnet-sizing.html), Amazon VPC User Guide: "The first four IP addresses and the last IP address in each subnet CIDR block are not available for your use." The page also documents exceptions for BYOIP address space. Other providers differ and were not checked.
