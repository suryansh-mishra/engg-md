"""Private IP deep dive: classify addresses, detect ambiguous overlaps, and see why "internal" is not "trusted".

Pure computation with Python's ipaddress module: no sockets, no files, no network. Runs on any
Python 3.9+; `is_private` follows the IANA special-purpose registries and its exact answers can
change between Python releases, so this program asserts them only for the stable cases listed below.
Run: python3 private-ip.py   (prints OK and exits 0; exits 1 if an expectation fails)

1. Explicit membership in the address blocks that RFC 1918 (IPv4) and RFC 4193 (IPv6) set aside,
   versus Python's broader is_private.
2. Two networks that both use the same private range: nested (can be routed) or identical (ambiguous).
3. A naive "allow if the source address is private" rule, and who passes it.
"""
import ipaddress
import sys

RFC1918 = [ipaddress.ip_network(n) for n in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")]
RFC4193 = [ipaddress.ip_network("fc00::/7")]

# address, in an RFC 1918/4193 block?, Python is_private?
CASES = [
    ("10.2.3.4", True, True),
    ("172.16.0.1", True, True),
    ("172.31.255.254", True, True),
    ("172.32.0.1", False, False),      # one block past 172.16.0.0/12 is public
    ("192.168.1.1", True, True),
    ("100.64.0.1", False, False),      # RFC 6598 shared space: not RFC 1918, not "private" either
    ("127.0.0.1", False, True),        # loopback
    ("169.254.10.1", False, True),     # link-local
    ("192.0.2.7", False, True),        # documentation range (RFC 5737)
    ("8.8.8.8", False, False),
    ("fd12:3456:789a::1", True, True),
    ("fe80::1", False, True),
    ("2001:db8::1", False, True),      # documentation range (RFC 3849)
]


def fail(message):
    print("FAILED:", message)
    sys.exit(1)


def in_reserved_blocks(addr):
    blocks = RFC1918 if addr.version == 4 else RFC4193
    return any(addr in block for block in blocks)


def lookup(routes, dest):
    """Longest-prefix match. Returns every route tied at the longest prefix length."""
    dest = ipaddress.ip_address(dest)
    hits = [(net, via) for net, via in routes if dest in net]
    if not hits:
        return []
    longest = max(net.prefixlen for net, _ in hits)
    return [(str(net), via) for net, via in hits if net.prefixlen == longest]


def main():
    print("1. RFC 1918 / RFC 4193 membership versus Python is_private")
    print(f"  {'address':<20}{'RFC1918/4193':<14}{'is_private':<12}")
    for text, want_rfc, want_private in CASES:
        addr = ipaddress.ip_address(text)
        rfc, private = in_reserved_blocks(addr), addr.is_private
        print(f"  {text:<20}{str(rfc):<14}{str(private):<12}")
        if (rfc, private) != (want_rfc, want_private):
            fail(f"{text}: expected {(want_rfc, want_private)}, got {(rfc, private)}")

    print("2. The same private range on two sides")
    nested = [(ipaddress.ip_network("10.0.0.0/16"), "local VPC"), (ipaddress.ip_network("10.0.4.0/22"), "VPN to office")]
    for dest, want in (("10.0.9.9", "local VPC"), ("10.0.4.9", "VPN to office")):
        got = lookup(nested, dest)
        print(f"  nested ranges: {dest} -> {got}")
        if len(got) != 1 or got[0][1] != want:
            fail("nested ranges should resolve by longest match")
    identical = [(ipaddress.ip_network("10.0.0.0/16"), "local VPC"), (ipaddress.ip_network("10.0.0.0/16"), "peered site")]
    got = lookup(identical, "10.0.9.9")
    print(f"  identical ranges: 10.0.9.9 -> {got}")
    if len(got) != 2:
        fail("identical ranges should tie")
    shadowed = ipaddress.ip_network("10.0.4.0/22").num_addresses
    print(f"  the /22 route shadows {shadowed} addresses of the local /16: packets for them follow the VPN route")

    print("3. 'Allow if the source is private' trusts the number, not the sender")
    allowed = []
    for who, source in (
        ("an app server in the VPC", "10.0.9.9"),
        ("a partner reached over a peering link", "10.77.1.5"),
        ("a laptop on a VPN", "192.168.50.3"),
        ("a process on this same machine", "127.0.0.1"),
        ("a host that answered with a link-local address", "169.254.10.1"),
        ("an unrelated Internet client", "8.8.8.8"),
    ):
        verdict = ipaddress.ip_address(source).is_private
        print(f"  {who:<48}{source:<15}-> {'ALLOWED' if verdict else 'denied'}")
        if verdict:
            allowed.append(source)
    if allowed != ["10.0.9.9", "10.77.1.5", "192.168.50.3", "127.0.0.1", "169.254.10.1"]:
        fail("unexpected allow list: " + repr(allowed))
    print("OK")


if __name__ == "__main__":
    main()
