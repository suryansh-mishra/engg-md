"""MTU arithmetic: IPv4 fragment layout, TCP MSS, and a path-MTU black-hole model.

Pure computation; no sockets. Run: python3 mtu_math.py
"""

IPV4_HEADER = 20
IPV6_HEADER = 40
TCP_HEADER = 20


def fragment_ipv4(datagram_len, mtu):
    """Return (offset_in_8_byte_units, data_bytes, more_fragments) for each fragment."""
    data = datagram_len - IPV4_HEADER
    per_fragment = (mtu - IPV4_HEADER) // 8 * 8  # data in a non-final fragment is a multiple of 8
    out, sent = [], 0
    while sent < data:
        size = min(per_fragment, data - sent)
        out.append((sent // 8, size, sent + size < data))
        sent += size
    return out


def tcp_mss(mtu, ip_header, extra_overhead=0, tcp_options=0):
    """Largest TCP payload per segment when every segment must fit in one IP packet."""
    return mtu - extra_overhead - ip_header - TCP_HEADER - tcp_options


def send_with_df(path_mtu, sizes, icmp_delivered):
    """Model packets sent with DF set over a path whose smallest link MTU is path_mtu."""
    for size in sizes:
        if size <= path_mtu:
            print(f"  packet {size:5}: delivered")
        elif icmp_delivered:
            print(f"  packet {size:5}: dropped, sender is told the MTU is {path_mtu} and can resend smaller")
        else:
            print(f"  packet {size:5}: dropped silently; large packets keep vanishing (black hole)")


def main():
    print("4000-byte IPv4 datagram crossing a 1500-byte-MTU link")
    for offset, size, more in fragment_ipv4(4000, 1500):
        print(f"  offset={offset:3} data={size:3} more_fragments={int(more)}")

    print("\nTCP MSS: advertised option (fixed headers only) versus effective payload")
    for label, mtu, header in [("IPv4", 1500, IPV4_HEADER), ("IPv6", 1500, IPV6_HEADER)]:
        print(f"  {label} MTU {mtu}: advertised option {tcp_mss(mtu, header)}; effective payload "
              f"with 12 B TCP options {tcp_mss(mtu, header, tcp_options=12)}, "
              f"inside a 50 B tunnel {tcp_mss(mtu, header, extra_overhead=50)}")

    print("\nPath MTU 1400, DF set, ICMP errors delivered")
    send_with_df(1400, [1200, 1500], icmp_delivered=True)
    print("Path MTU 1400, DF set, ICMP errors filtered")
    send_with_df(1400, [1200, 1500], icmp_delivered=False)


if __name__ == "__main__":
    main()
