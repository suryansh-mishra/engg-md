"""Model a routing table (longest-prefix match) and a NAT mapping table.

This is a teaching model, not a router: it opens no sockets and sends nothing.

Run: python3 route_lookup.py
"""

import ipaddress

ROUTES = [
    ("10.0.0.0/24", "eth0 (connected)"),
    ("198.51.100.0/24", "via 192.0.2.1 on eth1"),
    ("198.51.100.128/25", "via 192.0.2.77 on eth1"),
    ("0.0.0.0/0", "via 192.0.2.1 on eth1 (default)"),
]


def lookup(dst: str) -> str:
    addr = ipaddress.ip_address(dst)
    matches = [
        (ipaddress.ip_network(prefix), nexthop)
        for prefix, nexthop in ROUTES
        if addr in ipaddress.ip_network(prefix)
    ]
    if not matches:
        return "no route (host unreachable)"
    best = max(matches, key=lambda m: m[0].prefixlen)
    return f"{best[0]} -> {best[1]}"


class NatTable:
    """Source NAT with port translation; entries are made by outbound packets."""

    def __init__(self, public_ip: str, first_port: int = 62001, ttl: float = 120.0):
        self.public_ip = public_ip
        self.next_port = first_port
        self.ttl = ttl
        self.out = {}   # (inside_ip, inside_port, dst_ip, dst_port) -> public_port
        self.back = {}  # (public_port, dst_ip, dst_port) -> (inside_ip, inside_port, expires)

    def outbound(self, src, sport, dst, dport, now):
        key = (src, sport, dst, dport)
        pub = self.out.get(key)
        if pub is None:
            pub, self.next_port = self.next_port, self.next_port + 1
            self.out[key] = pub
        self.back[(pub, dst, dport)] = (src, sport, now + self.ttl)
        return self.public_ip, pub

    def inbound(self, src, sport, pub_port, now):
        entry = self.back.get((pub_port, src, sport))
        if entry is None:
            return None  # no mapping: whether to drop or reject is a filter-policy choice
        inside_ip, inside_port, expires = entry
        if now > expires:
            return None
        return inside_ip, inside_port


def main() -> None:
    for dst in ["10.0.0.9", "198.51.100.20", "198.51.100.200", "203.0.113.5"]:
        print(f"{dst:15} {lookup(dst)}")
    nat = NatTable("203.0.113.7")
    print()
    print("outbound  ", nat.outbound("10.0.0.5", 51000, "198.51.100.20", 443, now=0))
    print("reply     ", nat.inbound("198.51.100.20", 443, 62001, now=10))
    print("unsolicited", nat.inbound("198.51.100.20", 443, 62002, now=10))
    print("reply after idle timeout", nat.inbound("198.51.100.20", 443, 62001, now=500))


if __name__ == "__main__":
    main()
