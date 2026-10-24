"""Classify addresses and detect overlapping CIDR blocks (standard library only).

Run: python3 cidr_check.py
No sockets are opened.
"""

import ipaddress

SPECIAL = [
    ("RFC 1918 private", "10.0.0.0/8"),
    ("RFC 1918 private", "172.16.0.0/12"),
    ("RFC 1918 private", "192.168.0.0/16"),
    ("RFC 6598 shared (carrier-grade NAT)", "100.64.0.0/10"),
    ("RFC 4193 unique local (IPv6)", "fc00::/7"),
    ("loopback", "127.0.0.0/8"),
    ("loopback (IPv6)", "::1/128"),
]


def classify(text: str) -> str:
    addr = ipaddress.ip_address(text)
    for label, net in SPECIAL:
        network = ipaddress.ip_network(net)
        if addr.version == network.version and addr in network:
            return label
    return "none of the special blocks listed here"


def overlaps(blocks):
    """Return every pair of blocks that share at least one address."""
    nets = [ipaddress.ip_network(b) for b in blocks]
    found = []
    for i, a in enumerate(nets):
        for b in nets[i + 1:]:
            if a.version == b.version and a.overlaps(b):
                found.append((str(a), str(b)))
    return found


def main() -> None:
    for text in ["10.20.30.40", "172.31.255.1", "172.32.0.1", "100.64.1.1",
                 "192.168.1.9", "fd12:3456:789a::1", "2001:db8::1"]:
        print(f"{text:20} {classify(text)}")
    print()
    plan = ["10.0.0.0/16", "10.0.128.0/17", "10.1.0.0/16", "172.16.0.0/12",
            "172.20.0.0/16"]
    for a, b in overlaps(plan):
        print(f"overlap: {a} and {b}")
    n = ipaddress.ip_network("192.0.2.130/26", strict=False)
    print(f"\n192.0.2.130/26 -> network {n.network_address}, "
          f"broadcast {n.broadcast_address}, usable {n.num_addresses - 2}")


if __name__ == "__main__":
    main()
