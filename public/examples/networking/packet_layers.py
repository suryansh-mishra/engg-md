"""Build a toy Ethernet/IPv4/UDP frame, then model one router hop.

Nothing here touches the network. It only packs and unpacks bytes, using
documentation addresses (RFC 5737) and locally administered MAC addresses.

Run: python3 packet_layers.py
"""

import struct

HOST_A_MAC = bytes.fromhex("020000000001")
ROUTER_IN_MAC = bytes.fromhex("020000000002")
ROUTER_OUT_MAC = bytes.fromhex("020000000003")
HOST_B_MAC = bytes.fromhex("020000000004")
SRC_IP = bytes([192, 0, 2, 10])
DST_IP = bytes([198, 51, 100, 20])


def checksum16(data: bytes) -> int:
    """Internet checksum: ones'-complement sum of 16-bit words."""
    if len(data) % 2:
        data += b"\x00"
    total = sum(struct.unpack("!%dH" % (len(data) // 2), data))
    while total >> 16:
        total = (total & 0xFFFF) + (total >> 16)
    return ~total & 0xFFFF


def ipv4_header(payload_len: int, ttl: int) -> bytes:
    header = struct.pack(
        "!BBHHHBBH4s4s",
        0x45, 0, 20 + payload_len, 0x1234, 0, ttl, 17, 0, SRC_IP, DST_IP,
    )
    csum = checksum16(header)
    return header[:10] + struct.pack("!H", csum) + header[12:]


def udp_datagram(src_port: int, dst_port: int, data: bytes) -> bytes:
    # Checksum 0 means "none" for UDP over IPv4; fine for a byte-layout demo.
    return struct.pack("!HHHH", src_port, dst_port, 8 + len(data), 0) + data


def ethernet_frame(dst: bytes, src: bytes, payload: bytes) -> bytes:
    return dst + src + struct.pack("!H", 0x0800) + payload  # FCS omitted


def describe(label: str, frame: bytes) -> None:
    dst, src = frame[0:6].hex(":"), frame[6:12].hex(":")
    ip = frame[14:34]
    ttl = ip[8]
    ok = checksum16(ip) == 0
    ip_src, ip_dst = ".".join(map(str, ip[12:16])), ".".join(map(str, ip[16:20]))
    sport, dport = struct.unpack("!HH", frame[34:38])
    print(f"{label}")
    print(f"  Ethernet {src} -> {dst}")
    print(f"  IPv4     {ip_src} -> {ip_dst}  ttl={ttl}  header checksum valid={ok}")
    print(f"  UDP      {sport} -> {dport}  payload={frame[42:]!r}")


def forward(frame: bytes, new_src: bytes, new_dst: bytes) -> bytes:
    """What an IPv4 router does to the headers; the UDP part is untouched."""
    ip = bytearray(frame[14:34])
    if ip[8] <= 1:
        raise ValueError("TTL expired; a real router would drop and send ICMP")
    ip[8] -= 1
    ip[10:12] = b"\x00\x00"
    ip[10:12] = struct.pack("!H", checksum16(bytes(ip)))
    return ethernet_frame(new_dst, new_src, bytes(ip) + frame[34:])


def main() -> None:
    body = udp_datagram(40000, 53, b"example payload")
    sent = ethernet_frame(ROUTER_IN_MAC, HOST_A_MAC, ipv4_header(len(body), 64) + body)
    describe("On the wire from host A", sent)
    after = forward(sent, ROUTER_OUT_MAC, HOST_B_MAC)
    describe("After one router hop", after)
    same_l4 = sent[34:] == after[34:]
    print(f"UDP header and payload identical across the hop: {same_l4}")


if __name__ == "__main__":
    main()
